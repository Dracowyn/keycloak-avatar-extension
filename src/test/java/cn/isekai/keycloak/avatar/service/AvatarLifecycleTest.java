package cn.isekai.keycloak.avatar.service;

import cn.isekai.keycloak.avatar.jpa.UserAvatarEntity;
import cn.isekai.keycloak.avatar.spi.ConfigService;
import cn.isekai.keycloak.avatar.storage.AvatarLocation;
import cn.isekai.keycloak.avatar.storage.AvatarStorageProvider;
import cn.isekai.keycloak.avatar.storage.fs.FSAvatarStorageConfig;
import cn.isekai.keycloak.avatar.storage.fs.FSAvatarStorageProvider;
import cn.isekai.keycloak.avatar.testutil.MapConfigScope;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.KeycloakTransaction;
import org.keycloak.models.KeycloakTransactionManager;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RealmProvider;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;
import org.keycloak.provider.ProviderEvent;
import org.keycloak.provider.ProviderEventListener;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/** Real database transactions and real files; only the host Keycloak model/session boundary is adapted. */
class AvatarLifecycleTest {
    @TempDir Path root;
    private SessionFactory database;
    private final List<Request> requests = new ArrayList<>();
    private final Map<String, RealmModel> realms = new LinkedHashMap<>();
    private final Map<String, Map<String, UserModel>> users = new HashMap<>();
    private final Map<String, FSAvatarStorageProvider> providers = new LinkedHashMap<>();
    private final List<ProviderEventListener> listeners = new ArrayList<>();
    private RealmModel firstRealm;
    private RealmModel secondRealm;

    @BeforeEach void openDatabase() {
        database = new Configuration().addAnnotatedClass(UserAvatarEntity.class)
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .setProperty("hibernate.show_sql", "false")
                .buildSessionFactory();
        firstRealm = addRealm("realm-one-id", "first-realm");
        secondRealm = addRealm("realm-two-id", "second-realm");
        providers.put("file", storage("file"));
        providers.put("other", storage("other"));
        KeycloakSessionFactory factory = proxy(KeycloakSessionFactory.class, (method, args) -> {
            if (method.getName().equals("register")) listeners.add((ProviderEventListener) args[0]);
            return empty(method);
        });
        AvatarLifecycle.register(factory);
    }

    @AfterEach void closeDatabase() {
        for (Request request : requests) request.close();
        database.close();
    }

    @Test void migrationCommitsRealmMappingAndOnlyThenDeletesLegacyFiles() throws Exception {
        String userId = "f:external-storage-component:an-external-user-id-longer-than-thirty-six-characters";
        addUser(secondRealm, userId);
        AvatarLocation location = seed(userId, secondRealm, null, "file");
        writeLegacy("file", location);
        try (Request request = request()) {
            request.contextRealm = firstRealm;
            AvatarLifecycle.migrateLegacy(request.session);
            UserAvatarEntity migrated = UserAvatarEntity.findByUserId(request.session, userId);
            assertEquals(secondRealm.getId(), migrated.getRealmId());
            assertEquals(1L, migrated.getRevision());
            assertSame(firstRealm, request.contextRealm, "Migration must restore the caller's realm context");
            assertFiles("file", location, true, true);
            request.commit();
        }
        assertFiles("file", location, false, true);
        try (Request reader = request()) {
            assertEquals(userId, UserAvatarEntity.findByAvatarId(reader.session,
                    secondRealm.getId(), location.avatarId()).getUserId());
            assertNull(UserAvatarEntity.findByAvatarId(reader.session, firstRealm.getId(), location.avatarId()));
            assertEquals(1, UserAvatarEntity.findByRealmId(reader.session, secondRealm.getId()).size());
        }
        try (Request repeat = request()) {
            AvatarLifecycle.migrateLegacy(repeat.session);
            repeat.commit();
        }
        assertFiles("file", location, false, true);
    }

    @Test void migrationRollbackRetainsSourcesAndCopiesForIdempotentRetry() throws Exception {
        addUser(firstRealm, "legacy-user");
        AvatarLocation location = seed("legacy-user", firstRealm, null, "file");
        writeLegacy("file", location);
        try (Request request = request()) {
            AvatarLifecycle.migrateLegacy(request.session);
            request.rollback();
        }
        assertFiles("file", location, true, true);
        try (Request retry = request()) {
            UserAvatarEntity before = UserAvatarEntity.findByUserId(retry.session, "legacy-user");
            assertNull(before.getRealmId());
            assertEquals(0L, before.getRevision());
            AvatarLifecycle.migrateLegacy(retry.session);
            retry.commit();
        }
        assertFiles("file", location, false, true);
        try (Request reader = request()) {
            assertEquals(firstRealm.getId(), UserAvatarEntity.findByUserId(reader.session, "legacy-user").getRealmId());
        }
    }

    @Test void migrationFailureRollsBackEarlierRowsWithoutRetiringTheirSources() throws Exception {
        addUser(firstRealm, "a-success");
        addUser(firstRealm, "z-failure");
        AvatarLocation first = seed("a-success", firstRealm, null, "file");
        AvatarLocation failed = seed("z-failure", firstRealm, null, "file");
        writeLegacy("file", first);
        writeLegacy("file", failed);
        FSAvatarStorageConfig config = storageConfig("file");
        providers.put("file", new FSAvatarStorageProvider(config) {
            @Override public void migrateLegacyAvatar(AvatarLocation location) throws IOException {
                super.migrateLegacyAvatar(location);
                if (location.userId().equals("z-failure")) throw new IOException("Injected migration failure");
            }
        });
        try (Request request = request()) {
            request.contextRealm = secondRealm;
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> AvatarLifecycle.migrateLegacy(request.session));
            assertInstanceOf(IOException.class, failure.getCause());
            assertSame(secondRealm, request.contextRealm);
            request.rollback();
        }
        assertFiles("file", first, true, true);
        assertFiles("file", failed, true, true);
        providers.put("file", storage("file"));
        try (Request retry = request()) {
            assertNull(UserAvatarEntity.findByUserId(retry.session, "a-success").getRealmId());
            assertNull(UserAvatarEntity.findByUserId(retry.session, "z-failure").getRealmId());
            AvatarLifecycle.migrateLegacy(retry.session);
            retry.commit();
        }
        assertFiles("file", first, false, true);
        assertFiles("file", failed, false, true);
    }

    @Test void unavailableStorageFailsWithActionableErrorAndLeavesRowRetryable() throws Exception {
        addUser(firstRealm, "missing-storage-user");
        AvatarLocation location = seed("missing-storage-user", firstRealm, null, "missing");
        try (Request request = request()) {
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> AvatarLifecycle.migrateLegacy(request.session));
            assertTrue(failure.getMessage().contains("restore storage provider 'missing'"));
            request.rollback();
        }
        providers.put("missing", storage("missing"));
        writeLegacy("missing", location);
        try (Request retry = request()) {
            assertNull(UserAvatarEntity.findByUserId(retry.session, location.userId()).getRealmId());
            AvatarLifecycle.migrateLegacy(retry.session);
            retry.commit();
        }
        assertFiles("missing", location, false, true);
    }

    @Test void missingAndAmbiguousUsersRemainUnmappedUntilUniqueLookupIsRestored() throws Exception {
        AvatarLocation missing = seed("unavailable-user", firstRealm, null, "file");
        AvatarLocation ambiguous = seed("ambiguous-user", secondRealm, null, "file");
        writeLegacy("file", missing);
        writeLegacy("file", ambiguous);
        addUser(firstRealm, ambiguous.userId());
        addUser(secondRealm, ambiguous.userId());
        try (Request request = request()) {
            request.contextRealm = secondRealm;
            AvatarLifecycle.migrateLegacy(request.session);
            assertSame(secondRealm, request.contextRealm);
            assertNull(UserAvatarEntity.findByUserId(request.session, missing.userId()).getRealmId());
            assertNull(UserAvatarEntity.findByUserId(request.session, ambiguous.userId()).getRealmId());
            request.commit();
        }
        assertFiles("file", missing, true, false);
        assertFiles("file", ambiguous, true, false);
        addUser(firstRealm, missing.userId());
        users.get(firstRealm.getId()).remove(ambiguous.userId());
        try (Request retry = request()) {
            AvatarLifecycle.migrateLegacy(retry.session);
            retry.commit();
        }
        assertFiles("file", missing, false, true);
        assertFiles("file", ambiguous, false, true);
    }

    @Test void globalIdLookupMustBeConfirmedByRealmScopedUsernameAndMatchingId() throws Exception {
        String userId = "globally-keyed-user";
        String username = "shared-username";
        UserModel actualUser = user(userId, username);
        users.get(secondRealm.getId()).put(userId, actualUser);
        users.get(firstRealm.getId()).put("different-user", user("different-user", username));
        AvatarLocation location = seed(userId, secondRealm, null, "file");
        writeLegacy("file", location);
        try (Request request = request()) {
            request.globalIdLookup = actualUser;
            request.contextRealm = firstRealm;
            AvatarLifecycle.migrateLegacy(request.session);
            assertEquals(secondRealm.getId(), UserAvatarEntity.findByUserId(request.session, userId).getRealmId());
            assertSame(firstRealm, request.contextRealm);
            request.commit();
        }
        assertFiles("file", location, false, true);
        try (Request reader = request()) {
            assertEquals(secondRealm.getId(), UserAvatarEntity.findByUserId(reader.session, userId).getRealmId());
        }
    }

    @Test void migrationRefreshesCachedPointerAfterAnotherNodeCommits() throws Exception {
        addUser(firstRealm, "concurrent-migration");
        AvatarLocation location = seed("concurrent-migration", firstRealm, null, "file");
        writeLegacy("file", location);
        try (Request delayed = request()) {
            UserAvatarEntity cached = UserAvatarEntity.findByUserId(delayed.session, location.userId());
            assertNull(cached.getRealmId());
            // The legacy-ID query has run, but the row lock has not yet been acquired.
            delayed.beforeRealmListing = () -> {
                try (Request winner = request()) {
                    AvatarLifecycle.migrateLegacy(winner.session);
                    winner.commit();
                }
            };
            AvatarLifecycle.migrateLegacy(delayed.session);
            assertEquals(firstRealm.getId(), cached.getRealmId());
            assertEquals(1L, cached.getRevision());
            delayed.commit();
        }
        assertFiles("file", location, false, true);
        try (Request reader = request()) {
            assertEquals(1L, UserAvatarEntity.findByUserId(reader.session, location.userId()).getRevision());
        }
    }

    @Test void userRemovalEventRollsBackOrCommitsDatabaseAndFilesTogether() throws Exception {
        AvatarLocation location = seed("removed-user", firstRealm, firstRealm.getId(), "other");
        writeGeneration("other", location);
        try (Request request = request()) {
            fireUserRemoval(request, firstRealm, location.userId());
            assertNull(UserAvatarEntity.findByUserId(request.session, location.userId()));
            assertFiles("other", location, false, true);
            request.rollback();
        }
        try (Request request = request()) {
            assertNotNull(UserAvatarEntity.findByUserId(request.session, location.userId()));
            fireUserRemoval(request, firstRealm, location.userId());
            assertFiles("other", location, false, true);
            request.rejectProviderLookup = true;
            request.commit();
        }
        assertFiles("other", location, false, false);
        try (Request reader = request()) {
            assertNull(UserAvatarEntity.findByUserId(reader.session, location.userId()));
        }
    }

    @Test void userRemovalInAnotherRealmCannotDeleteMappedAvatar() throws Exception {
        AvatarLocation location = seed("realm-scoped-user", firstRealm, firstRealm.getId(), "file");
        writeGeneration("file", location);
        try (Request request = request()) {
            fireUserRemoval(request, secondRealm, location.userId());
            request.commit();
        }
        assertFiles("file", location, false, true);
        try (Request reader = request()) {
            assertNotNull(UserAvatarEntity.findByUserId(reader.session, location.userId()));
        }
    }

    @Test void legacyUserRemovalCleansSourceAndRetryCopiesOnlyAfterCommit() throws Exception {
        AvatarLocation location = seed("legacy-removed", firstRealm, null, "file");
        writeLegacy("file", location);
        writeGeneration("file", location);
        try (Request request = request()) {
            fireUserRemoval(request, firstRealm, location.userId());
            request.rollback();
        }
        assertFiles("file", location, true, true);
        try (Request request = request()) {
            fireUserRemoval(request, firstRealm, location.userId());
            request.commit();
        }
        assertFiles("file", location, false, false);
    }

    @Test void realmRemovalRespectsRollbackStorageRoutingAndOtherRealms() throws Exception {
        AvatarLocation first = seed("first", firstRealm, firstRealm.getId(), "file");
        AvatarLocation second = seed("second", firstRealm, firstRealm.getId(), "other");
        AvatarLocation survivor = seed("survivor", secondRealm, secondRealm.getId(), "file");
        writeGeneration("file", first);
        writeGeneration("other", second);
        writeGeneration("file", survivor);
        try (Request request = request()) {
            fireRealmRemoval(request, firstRealm);
            assertTrue(UserAvatarEntity.findByRealmId(request.session, firstRealm.getId()).isEmpty());
            assertFiles("file", first, false, true);
            assertFiles("other", second, false, true);
            request.rollback();
        }
        try (Request request = request()) {
            assertEquals(2, UserAvatarEntity.findByRealmId(request.session, firstRealm.getId()).size());
            fireRealmRemoval(request, firstRealm);
            request.commit();
        }
        assertFiles("file", first, false, false);
        assertFiles("other", second, false, false);
        assertFiles("file", survivor, false, true);
        try (Request reader = request()) {
            assertTrue(UserAvatarEntity.findByRealmId(reader.session, firstRealm.getId()).isEmpty());
            assertEquals(1, UserAvatarEntity.findByRealmId(reader.session, secondRealm.getId()).size());
        }
    }

    @Test void failedPostCommitRemovalDoesNotUndoDeletionAndRetentionEventuallyReapsFiles() throws Exception {
        AvatarLocation location = seed("cleanup-failure", firstRealm, firstRealm.getId(), "file");
        writeGeneration("file", location);
        providers.put("file", new FSAvatarStorageProvider(storageConfig("file")) {
            @Override public void removeAvatar(AvatarLocation ignored) throws IOException {
                throw new IOException("Injected post-commit cleanup failure");
            }
        });
        try (Request request = request()) {
            fireUserRemoval(request, firstRealm, location.userId());
            assertDoesNotThrow(request::commit);
        }
        assertFiles("file", location, false, true);
        providers.put("file", storage("file"));
        Instant cutoff = Instant.now().minusSeconds(24 * 60 * 60);
        ageGeneration("file", location, cutoff.minusSeconds(60));
        try (Request request = request()) {
            assertNull(UserAvatarEntity.findByUserId(request.session, location.userId()));
            AvatarLifecycle.removeOrphans(request.session, cutoff);
            request.commit();
        }
        assertFiles("file", location, false, false);
    }

    @Test void retentionKeepsActiveAndRecentGenerationsAndRoutesActiveSetsPerBackend() throws Exception {
        Instant cutoff = Instant.now().minusSeconds(24 * 60 * 60);
        AvatarLocation active = seed("active-user", firstRealm, firstRealm.getId(), "file");
        AvatarLocation stale = location(firstRealm, "stale-user");
        AvatarLocation recent = location(firstRealm, "recent-user");
        AvatarLocation recentlyWritten = location(firstRealm, "writing-user");
        writeGeneration("file", active);
        writeGeneration("file", stale);
        writeGeneration("file", recent);
        writeGeneration("file", recentlyWritten);
        writeGeneration("other", active); // Same generation id is not active in a different backend.
        ageGeneration("file", active, cutoff.minusSeconds(60));
        ageGeneration("file", stale, cutoff.minusSeconds(60));
        ageGeneration("other", active, cutoff.minusSeconds(60));
        ageGeneration("file", recentlyWritten, cutoff.minusSeconds(60));
        Files.setLastModifiedTime(storageConfig("file").getAvatarPath(recentlyWritten, "lg"),
                FileTime.from(cutoff.plusSeconds(60)));
        try (Request request = request()) {
            AvatarLifecycle.removeOrphans(request.session, cutoff);
            request.commit();
        }
        assertFiles("file", active, false, true);
        assertFiles("file", stale, false, false);
        assertFiles("other", active, false, false);
        assertFiles("file", recent, false, true);
        assertFiles("file", recentlyWritten, false, true);
    }

    @Test void unresolvedLegacyRowsProtectOldRetryCopiesWithoutBlockingOtherBackends() throws Exception {
        Instant cutoff = Instant.now().minusSeconds(24 * 60 * 60);
        AvatarLocation unresolved = seed("unresolved", firstRealm, null, "file");
        AvatarLocation orphan = location(secondRealm, "orphan");
        writeGeneration("file", unresolved);
        writeGeneration("file", orphan);
        writeGeneration("other", orphan);
        ageGeneration("file", unresolved, cutoff.minusSeconds(60));
        ageGeneration("file", orphan, cutoff.minusSeconds(60));
        ageGeneration("other", orphan, cutoff.minusSeconds(60));
        try (Request request = request()) {
            AvatarLifecycle.removeOrphans(request.session, cutoff);
            request.commit();
        }
        assertFiles("file", unresolved, false, true);
        assertFiles("file", orphan, false, true);
        assertFiles("other", orphan, false, false);
    }

    @Test void callbacksRequireActiveTransactionAndIsolateCleanupFailures() {
        AtomicBoolean committed = new AtomicBoolean();
        AtomicBoolean rolledBack = new AtomicBoolean();
        try (Request request = request()) {
            AvatarLifecycle.afterCompletion(request.session, () -> {
                throw new IllegalStateException("Injected cleanup callback failure");
            }, null);
            AvatarLifecycle.afterCompletion(request.session, () -> committed.set(true), () -> rolledBack.set(true));
            assertFalse(committed.get());
            assertDoesNotThrow(request::commit);
            assertTrue(committed.get());
            assertFalse(rolledBack.get());
            assertThrows(IllegalStateException.class,
                    () -> AvatarLifecycle.afterCompletion(request.session, () -> {}, null));
        }
        committed.set(false);
        try (Request request = request()) {
            AvatarLifecycle.afterCompletion(request.session, () -> committed.set(true), () -> rolledBack.set(true));
            request.rollback();
        }
        assertFalse(committed.get());
        assertTrue(rolledBack.get());
    }

    @Test void detachedEntityCannotOverwriteManagedRevision() {
        AvatarLocation location = seed("detached", firstRealm, firstRealm.getId(), "file");
        UserAvatarEntity detached;
        try (Request reader = request()) {
            detached = UserAvatarEntity.findByUserId(reader.session, location.userId());
            reader.commit();
        }
        detached.setAvatarId(UUID.randomUUID().toString());
        try (Request writer = request()) {
            assertThrows(IllegalArgumentException.class, () -> UserAvatarEntity.save(writer.session, detached));
            assertEquals(location.avatarId(), UserAvatarEntity.findByUserId(writer.session, location.userId()).getAvatarId());
        }
    }

    private RealmModel addRealm(String id, String name) {
        RealmModel realm = proxy(RealmModel.class, (method, args) -> switch (method.getName()) {
            case "getId" -> id;
            case "getName" -> name;
            default -> empty(method);
        });
        realms.put(id, realm);
        users.put(id, new HashMap<>());
        return realm;
    }

    private UserModel addUser(RealmModel realm, String id) {
        UserModel user = user(id);
        users.get(realm.getId()).put(id, user);
        return user;
    }

    private UserModel user(String id) {
        return user(id, id);
    }

    private UserModel user(String id, String username) {
        return proxy(UserModel.class, (method, args) -> switch (method.getName()) {
            case "getId" -> id;
            case "getUsername" -> username;
            default -> empty(method);
        });
    }

    private AvatarLocation location(RealmModel realm, String userId) {
        return new AvatarLocation(realm.getId(), realm.getName(), userId, UUID.randomUUID().toString());
    }

    private AvatarLocation seed(String userId, RealmModel realm, String recordedRealm, String storageId) {
        AvatarLocation location = location(realm, userId);
        try (Request request = request()) {
            UserAvatarEntity entity = new UserAvatarEntity();
            entity.setUserId(userId);
            entity.setRealmId(recordedRealm);
            entity.setAvatarId(location.avatarId());
            entity.setStorage(storageId);
            entity.setUpdateAt(LocalDateTime.now());
            UserAvatarEntity.save(request.session, entity);
            request.commit();
        }
        return location;
    }

    private FSAvatarStorageConfig storageConfig(String storageId) {
        return new FSAvatarStorageConfig(new MapConfigScope().set("root", root.resolve(storageId).toString()));
    }

    private FSAvatarStorageProvider storage(String storageId) {
        return new FSAvatarStorageProvider(storageConfig(storageId));
    }

    private byte[] bytes(String size) {
        return ("avatar-payload-" + size).getBytes(StandardCharsets.UTF_8);
    }

    private void writeLegacy(String storageId, AvatarLocation location) throws IOException {
        for (String size : ConfigService.sizeList.keySet()) {
            Path path = storageConfig(storageId).getLegacyAvatarPath(location, size);
            Files.createDirectories(path.getParent());
            Files.write(path, bytes(size));
        }
    }

    private void writeGeneration(String storageId, AvatarLocation location) throws IOException {
        for (String size : ConfigService.sizeList.keySet()) {
            providers.get(storageId).saveAvatarImage(location, new ByteArrayInputStream(bytes(size)), size);
        }
    }

    private void assertFiles(String storageId, AvatarLocation location, boolean legacy, boolean generation) throws IOException {
        FSAvatarStorageConfig config = storageConfig(storageId);
        for (String size : ConfigService.sizeList.keySet()) {
            Path source = config.getLegacyAvatarPath(location, size);
            Path destination = config.getAvatarPath(location, size);
            assertEquals(legacy, Files.exists(source), "Legacy file: " + source);
            assertEquals(generation, Files.exists(destination), "Generation file: " + destination);
            if (legacy) assertArrayEquals(bytes(size), Files.readAllBytes(source));
            if (generation) assertArrayEquals(bytes(size), Files.readAllBytes(destination));
        }
    }

    private void ageGeneration(String storageId, AvatarLocation location, Instant timestamp) throws IOException {
        FSAvatarStorageConfig config = storageConfig(storageId);
        FileTime time = FileTime.from(timestamp);
        for (String size : ConfigService.sizeList.keySet()) {
            Files.setLastModifiedTime(config.getAvatarPath(location, size), time);
        }
        Files.setLastModifiedTime(config.getGenerationPath(location), time);
    }

    private void fireUserRemoval(Request request, RealmModel realm, String userId) {
        ProviderEvent event = proxy(UserModel.UserRemovedEvent.class, (method, args) -> switch (method.getName()) {
            case "getKeycloakSession" -> request.session;
            case "getRealm" -> realm;
            case "getUser" -> user(userId);
            default -> empty(method);
        });
        listeners.forEach(listener -> listener.onEvent(event));
    }

    private void fireRealmRemoval(Request request, RealmModel realm) {
        ProviderEvent event = proxy(RealmModel.RealmRemovedEvent.class, (method, args) -> switch (method.getName()) {
            case "getKeycloakSession" -> request.session;
            case "getRealm" -> realm;
            default -> empty(method);
        });
        listeners.forEach(listener -> listener.onEvent(event));
    }

    private Request request() {
        return new Request();
    }

    private final class Request implements AutoCloseable {
        final EntityManager em = database.createEntityManager();
        final List<KeycloakTransaction> completions = new ArrayList<>();
        final KeycloakSession session;
        RealmModel contextRealm;
        Runnable beforeRealmListing;
        UserModel globalIdLookup;
        boolean rejectProviderLookup;
        boolean rollbackOnly;
        boolean completed;
        boolean closed;

        Request() {
            requests.add(this);
            em.getTransaction().begin();
            JpaConnectionProvider jpa = proxy(JpaConnectionProvider.class,
                    (method, args) -> method.getName().equals("getEntityManager") ? em : empty(method));
            KeycloakContext context = proxy(KeycloakContext.class, (method, args) -> switch (method.getName()) {
                case "getRealm" -> contextRealm;
                case "setRealm" -> { contextRealm = (RealmModel) args[0]; yield null; }
                default -> empty(method);
            });
            RealmProvider realmProvider = proxy(RealmProvider.class, (method, args) -> {
                if (method.getName().equals("getRealmsStream")) {
                    if (beforeRealmListing != null) {
                        Runnable hook = beforeRealmListing;
                        beforeRealmListing = null;
                        hook.run();
                    }
                    return realms.values().stream();
                }
                return empty(method);
            });
            UserProvider userProvider = proxy(UserProvider.class, (method, args) -> {
                if (method.getName().equals("getUserById")) {
                    RealmModel realm = (RealmModel) args[0];
                    assertSame(realm, contextRealm, "Federated user lookup must use its own realm context");
                    if (globalIdLookup != null && globalIdLookup.getId().equals(args[1])) return globalIdLookup;
                    return users.get(realm.getId()).get((String) args[1]);
                }
                if (method.getName().equals("getUserByUsername")) {
                    RealmModel realm = (RealmModel) args[0];
                    assertSame(realm, contextRealm, "Username lookup must use its own realm context");
                    return users.get(realm.getId()).values().stream()
                            .filter(user -> user.getUsername().equals(args[1])).findFirst().orElse(null);
                }
                return empty(method);
            });
            KeycloakTransactionManager transactions = proxy(KeycloakTransactionManager.class, (method, args) -> switch (method.getName()) {
                case "isActive" -> !completed;
                case "setRollbackOnly" -> { rollbackOnly = true; yield null; }
                case "getRollbackOnly" -> rollbackOnly;
                case "enlistAfterCompletion" -> {
                    KeycloakTransaction transaction = (KeycloakTransaction) args[0];
                    transaction.begin();
                    completions.add(transaction);
                    yield null;
                }
                default -> empty(method);
            });
            session = proxy(KeycloakSession.class, (method, args) -> switch (method.getName()) {
                case "getContext" -> context;
                case "getTransactionManager" -> transactions;
                case "realms" -> realmProvider;
                case "users" -> userProvider;
                case "listProviderIds" -> Set.copyOf(providers.keySet());
                case "getProvider" -> {
                    if (rejectProviderLookup) throw new AssertionError("Completion callbacks must capture providers before commit");
                    if (args[0] == JpaConnectionProvider.class) yield jpa;
                    if (args[0] == AvatarStorageProvider.class) yield providers.get((String) args[1]);
                    yield null;
                }
                default -> empty(method);
            });
        }

        void commit() {
            if (rollbackOnly) {
                rollback();
                throw new IllegalStateException("Rollback only");
            }
            try {
                em.getTransaction().commit();
            } catch (RuntimeException failure) {
                rollback();
                throw failure;
            }
            completed = true;
            completions.forEach(KeycloakTransaction::commit);
        }

        void rollback() {
            if (completed) return;
            if (em.getTransaction().isActive()) em.getTransaction().rollback();
            completed = true;
            completions.forEach(KeycloakTransaction::rollback);
        }

        @Override public void close() {
            if (closed) return;
            rollback();
            em.close();
            closed = true;
        }
    }

    @FunctionalInterface private interface Call {
        Object invoke(Method method, Object[] args) throws Throwable;
    }

    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type, Call call) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (instance, method, args) -> call.invoke(method, args));
    }

    private static Object empty(Method method) {
        if (method.getReturnType() == boolean.class) return false;
        if (method.getReturnType() == int.class) return 0;
        if (method.getReturnType() == long.class) return 0L;
        return null;
    }
}
