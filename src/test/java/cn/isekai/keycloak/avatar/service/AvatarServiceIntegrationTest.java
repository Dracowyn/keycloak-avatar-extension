package cn.isekai.keycloak.avatar.service;

import cn.isekai.keycloak.avatar.jpa.UserAvatarEntity;
import cn.isekai.keycloak.avatar.protocol.oidc.mappers.AvatarMapper;
import cn.isekai.keycloak.avatar.rest.AvatarResource;
import cn.isekai.keycloak.avatar.spi.ConfigService;
import cn.isekai.keycloak.avatar.storage.AvatarLocation;
import cn.isekai.keycloak.avatar.storage.AvatarStorageProvider;
import cn.isekai.keycloak.avatar.storage.fs.FSAvatarStorageConfig;
import cn.isekai.keycloak.avatar.storage.fs.FSAvatarStorageProvider;
import cn.isekai.keycloak.avatar.testutil.MapConfigScope;
import jakarta.persistence.EntityManager;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.*;
import org.keycloak.representations.IDToken;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class AvatarServiceIntegrationTest {
    @TempDir Path root;
    private SessionFactory database;
    private final List<Request> requests = new ArrayList<>();
    private final Map<String, String> attributes = new HashMap<>();
    private String realmName = "realm";
    private final RealmModel realm = proxy(RealmModel.class, (m,a) -> switch (m.getName()) {
        case "getId" -> "realm-id";
        case "getName" -> realmName;
        default -> empty(m);
    });
    private final UserModel user = proxy(UserModel.class, (m,a) -> switch (m.getName()) {
        case "getId" -> "user-id";
        case "getFirstAttribute" -> attributes.get((String)a[0]);
        case "setSingleAttribute" -> { attributes.put((String)a[0], (String)a[1]); yield null; }
        case "removeAttribute" -> { attributes.remove((String)a[0]); yield null; }
        default -> empty(m);
    });

    @BeforeEach void openDatabase() {
        database = new Configuration().addAnnotatedClass(UserAvatarEntity.class)
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .setProperty("hibernate.show_sql", "false")
                .buildSessionFactory();
    }

    @AfterEach void closeDatabase() {
        for (Request request : requests) request.close();
        database.close();
    }

    @Test void failedReplacementPreservesCommittedGeneration() throws Exception {
        AvatarLocation original;
        try (Request first = request()) {
            original = first.service.upload(user, image(Color.RED), null).location();
            first.commit();
        }
        byte[] oldBytes = Files.readAllBytes(file(original, "lg"));
        try (Request failed = request()) {
            failed.failSize = "md";
            assertThrows(IOException.class, () -> failed.service.upload(user, image(Color.BLUE), null));
            failed.rollback();
        }
        try (Request read = request()) {
            assertEquals(original.avatarId(), read.service.resolve(user).location().avatarId());
            assertArrayEquals(oldBytes, Files.readAllBytes(file(original, "lg")));
            for (String size : ConfigService.sizeList.keySet()) assertTrue(Files.isRegularFile(file(original, size)));
        }
    }

    @Test void rollbackRemovesNewGenerationAndCommitRetiresOldGeneration() throws Exception {
        AvatarLocation first;
        try (Request request = request()) {
            first = request.service.upload(user, image(Color.RED), null).location(); request.commit();
        }
        AvatarLocation rolledBack;
        try (Request request = request()) {
            rolledBack = request.service.upload(user, image(Color.BLUE), null).location();
            assertTrue(Files.exists(file(first, "lg")));
            request.rollback();
        }
        assertFalse(Files.exists(file(rolledBack, "lg")));
        assertTrue(Files.exists(file(first, "lg")));
        AvatarLocation replacement;
        try (Request request = request()) {
            replacement = request.service.upload(user, image(Color.GREEN), null).location();
            assertNotEquals(first.avatarId(), replacement.avatarId());
            assertTrue(Files.exists(file(first, "lg")));
            request.commit();
        }
        assertFalse(Files.exists(file(first, "lg")));
        try (Request request = request()) {
            assertEquals(replacement.avatarId(), request.service.resolve(user).location().avatarId());
            assertNull(request.service.resolve(first.avatarId()));
        }
    }

    @Test void staleReplacementReturnsConflictWithoutRemovingWinner() throws Exception {
        try (Request seed = request()) { seed.service.upload(user, image(Color.RED), null); seed.commit(); }
        try (Request stale = request(); Request winner = request()) {
            stale.service.resolve(user); // Loads the old managed optimistic revision.
            AvatarLocation chosen = winner.service.upload(user, image(Color.GREEN), null).location();
            winner.commit();
            ClientErrorException conflict = assertThrows(ClientErrorException.class,
                    () -> stale.service.upload(user, image(Color.BLUE), null));
            assertEquals(409, conflict.getResponse().getStatus());
            stale.rollback();
            assertTrue(Files.exists(file(chosen, "lg")));
            try (Request reader = request()) { assertEquals(chosen.avatarId(), reader.service.resolve(user).location().avatarId()); }
        }
    }

    @Test void deletionOnlyRemovesFilesAfterCommitAndRollbackKeepsAvatar() throws Exception {
        AvatarLocation location;
        try (Request seed = request()) { location = seed.service.upload(user, image(Color.RED), null).location(); seed.commit(); }
        try (Request remove = request()) { remove.service.delete(user); remove.rollback(); }
        assertTrue(Files.exists(file(location, "lg")));
        try (Request remove = request()) {
            remove.service.delete(user); assertTrue(Files.exists(file(location, "lg"))); remove.commit();
        }
        assertFalse(Files.exists(file(location, "lg")));
        try (Request read = request()) { assertNull(read.service.resolve(location.avatarId())); }
    }

    @Test void mapperUsesDatabaseEvenWithoutAttributesAndDoesNotReadStorage() throws Exception {
        AvatarLocation location;
        try (Request seed = request()) { location = seed.service.upload(user, image(Color.RED), null).location(); seed.commit(); }
        attributes.clear();
        realmName = "renamed";
        try (Request request = request()) {
            request.rejectReads = true;
            IDToken token = new IDToken();
            new TestMapper().map(token, request.session, user);
            assertEquals("https://cdn.example/realms/renamed/avatar/" + location.avatarId() + "/avatar-lg.png",
                    token.getOtherClaims().get("picture"));
            assertEquals(6, ((Map<?, ?>)token.getOtherClaims().get("picture_set")).size());
            assertTrue(Files.exists(file(location, "lg")));
        }
    }

    @Test void missingStorageKeepsJsonContractAndRewritesOidcFallback() throws Exception {
        try (Request seed = request()) {
            seed.service.upload(user, image(Color.RED), null);
            UserAvatarEntity entity = UserAvatarEntity.findByUserId(seed.session, user.getId());
            entity.setStorage("missing"); entity.setFallbackURL("https://old.example/images/avatar.png");
            UserAvatarEntity.flush(seed.session); seed.commit();
        }
        try (Request request = request()) {
            Response json = request.resource.getUserAvatar(user, "lg", true);
            assertEquals(200, json.getStatus());
            assertTrue(json.getEntity().toString().contains("https://cdn.example/images/avatar.png"));
            assertNull(json.getLocation());
            IDToken token = new IDToken(); new TestMapper().map(token, request.session, user);
            assertEquals("https://cdn.example/images/avatar.png", token.getOtherClaims().get("picture"));
            assertFalse(token.getOtherClaims().containsKey("picture_set"));
            Response content = request.resource.getAvatarByAvatarId(request.service.resolve(user).location().avatarId(), "lg");
            assertEquals(503, content.getStatus());
            assertNull(content.getLocation());
        }
    }

    @Test void directReadsHaveGenerationValidatorsAndRejectRetiredIds() throws Exception {
        AvatarLocation location;
        try (Request seed = request()) { location = seed.service.upload(user, image(Color.RED), null).location(); seed.commit(); }
        try (Request request = request()) {
            Response response = request.resource.getAvatarByAvatarId(location.avatarId(), "lg");
            assertEquals(200, response.getStatus());
            assertNotNull(response.getLastModified());
            assertNotNull(response.getEntityTag());
            ((InputStream) response.getEntity()).close();
            request.headers.put("If-None-Match", "W/" + response.getEntityTag());
            assertEquals(304, request.resource.getAvatarByAvatarId(location.avatarId(), "lg").getStatus());
            request.headers.remove("If-None-Match");
            request.headers.put("If-Modified-Since", response.getHeaderString("Last-Modified"));
            assertEquals(304, request.resource.getAvatarByAvatarId(location.avatarId(), "lg").getStatus());
            request.headers.put("If-Modified-Since", "Wed, 31 Dec 2099 23:59:59 GMT");
            request.headers.put("If-None-Match", "\"different\"");
            Response precedence = request.resource.getAvatarByAvatarId(location.avatarId(), "lg");
            assertEquals(200, precedence.getStatus()); ((InputStream)precedence.getEntity()).close();
            assertEquals(404, request.resource.getAvatarByAvatarId(UUID.randomUUID().toString(), "lg").getStatus());
        }
    }

    @Test void mutableUserUrlDoesNotReuseDateValidatorAcrossGenerations() throws Exception {
        java.time.LocalDateTime sameSecond = java.time.LocalDateTime.of(2026, 10, 26, 12, 0, 0);
        try (Request seed = request()) {
            AvatarService.Avatar avatar = seed.service.upload(user, image(Color.RED), null);
            avatar.entity().setUpdateAt(sameSecond.plusNanos(100_000_000));
            UserAvatarEntity.flush(seed.session);
            seed.commit();
        }
        String previousDate;
        String previousTag;
        try (Request read = request()) {
            Response before = read.resource.getUserAvatar(user, "lg", false);
            previousDate = before.getHeaderString("Last-Modified");
            previousTag = before.getEntityTag().toString();
            ((InputStream) before.getEntity()).close();
        }
        try (Request replace = request()) {
            AvatarService.Avatar avatar = replace.service.upload(user, image(Color.BLUE), null);
            avatar.entity().setUpdateAt(sameSecond.plusNanos(900_000_000));
            UserAvatarEntity.flush(replace.session);
            replace.commit();
        }
        try (Request read = request()) {
            read.headers.put("If-Modified-Since", previousDate);
            Response after = read.resource.getUserAvatar(user, "lg", false);
            assertEquals(200, after.getStatus());
            assertNotEquals(previousTag, after.getEntityTag().toString());
            try (InputStream content = (InputStream) after.getEntity()) {
                assertEquals(Color.BLUE.getRGB(), ImageIO.read(content).getRGB(64, 64));
            }
            read.headers.put("If-None-Match", after.getEntityTag().toString());
            assertEquals(304, read.resource.getUserAvatar(user, "lg", false).getStatus());
        }
    }

    @Test void defaultRedirectUsesConfiguredFallbackAndNormalizesSize() throws Exception {
        try (Request request = new Request(new MapConfigScope().set("publicBaseUrl", "https://cdn.example")
                .set("alwaysRedirect", "true").set("defaultAvatar", "https://old.example/fallback.png"))) {
            Response response = request.resource.getDefaultAvatar("../../escape", "raw");
            assertEquals(302, response.getStatus());
            assertEquals("https://cdn.example/fallback.png", response.getLocation().toString());
        }
    }

    @Test void defaultFallbackCannotRedirectToEitherDefaultAlias() {
        for (String suffix : List.of("default", "default.png?size=lg")) {
            try (Request request = new Request(new MapConfigScope().set("publicBaseUrl", "https://cdn.example")
                    .set("alwaysRedirect", "true").set("defaultAvatar", "/realms/realm/avatar/" + suffix))) {
                assertEquals(404, request.resource.getDefaultAvatar("lg", "raw").getStatus());
                assertEquals(404, request.resource.getDefaultAvatarFile("lg").getStatus());
            }
        }
    }

    @Test void defaultContentDigestChangesForEqualLengthRewrites() throws Exception {
        Path asset = root.resolve("realm/avatar/default.png"); Files.createDirectories(asset.getParent());
        try (Request request = request()) {
            Files.write(asset, new byte[]{1,2,3});
            Response before = request.resource.getDefaultAvatarFile("lg");
            Files.write(asset, new byte[]{4,5,6});
            request.headers.put("If-None-Match", before.getEntityTag().toString());
            Response after = request.resource.getDefaultAvatarFile("lg");
            assertEquals(200, after.getStatus()); assertNotEquals(before.getEntityTag(), after.getEntityTag());
        }
    }

    @Test void failedDecodeReleasesAdmissionAndExhaustionReturns429() throws Exception {
        try (Request request = new Request(new MapConfigScope().set("publicBaseUrl", "https://cdn.example")
                .set("maxConcurrentUploads", "1"))) {
            ClientErrorException malformed = assertThrows(ClientErrorException.class,
                    () -> request.service.upload(user, new ByteArrayInputStream(new byte[]{1, 2, 3}), null));
            assertEquals(400, malformed.getResponse().getStatus());
            ConfigService config = request.session.getProvider(ConfigService.class);
            assertTrue(config.tryAcquireUpload());
            try {
                ClientErrorException busy = assertThrows(ClientErrorException.class,
                        () -> request.service.upload(user, image(Color.RED), null));
                assertEquals(429, busy.getResponse().getStatus());
            } finally {
                config.releaseUpload();
            }
            AvatarLocation created = request.service.upload(user, image(Color.GREEN), null).location();
            request.commit();
            assertTrue(Files.isRegularFile(file(created, "lg")));
        }
    }

    private Request request() { return new Request(new MapConfigScope().set("publicBaseUrl", "https://cdn.example")); }
    private Path file(AvatarLocation location, String size) { return root.resolve(".avatar-versions").resolve(location.realmId()).resolve("avatar").resolve(location.avatarId()).resolve("avatar-" + size + ".png"); }
    private static InputStream image(Color color) throws IOException {
        BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics(); graphics.setColor(color); graphics.fillRect(0,0,32,32); graphics.dispose();
        ByteArrayOutputStream output = new ByteArrayOutputStream(); ImageIO.write(image, "png", output);
        return new ByteArrayInputStream(output.toByteArray());
    }

    private final class Request implements AutoCloseable {
        final EntityManager em = database.createEntityManager();
        final List<KeycloakTransaction> completions = new ArrayList<>();
        final AtomicBoolean rollbackOnly = new AtomicBoolean();
        final Map<String,String> headers = new HashMap<>();
        final KeycloakSession session;
        final AvatarService service;
        final AvatarResource resource;
        final FSAvatarStorageProvider storage;
        String failSize;
        boolean rejectReads;
        boolean completed;
        boolean closed;

        Request(MapConfigScope scope) {
            requests.add(this);
            em.getTransaction().begin();
            ConfigService config = new ConfigService(scope);
            JpaConnectionProvider jpa = proxy(JpaConnectionProvider.class, (m,a) -> m.getName().equals("getEntityManager") ? em : empty(m));
            HttpHeaders requestHeaders = proxy(HttpHeaders.class, (m,a) -> m.getName().equals("getHeaderString") ? headers.get(a[0]) : empty(m));
            KeycloakContext context = proxy(KeycloakContext.class, (m,a) -> switch(m.getName()) {
                case "getRealm" -> realm; case "getRequestHeaders" -> requestHeaders; default -> empty(m);
            });
            KeycloakTransactionManager transactions = proxy(KeycloakTransactionManager.class, (m,a) -> switch(m.getName()) {
                case "isActive" -> !completed;
                case "setRollbackOnly" -> { rollbackOnly.set(true); yield null; }
                case "getRollbackOnly" -> rollbackOnly.get();
                case "enlistAfterCompletion" -> { KeycloakTransaction tx=(KeycloakTransaction)a[0]; tx.begin(); completions.add(tx); yield null; }
                default -> empty(m);
            });
            session = proxy(KeycloakSession.class, (m,a) -> switch(m.getName()) {
                case "getContext" -> context;
                case "getTransactionManager" -> transactions;
                case "getProvider" -> provider(a, config, jpa);
                default -> empty(m);
            });
            storage = new FSAvatarStorageProvider(new FSAvatarStorageConfig(new MapConfigScope().set("root", root.toString()))) {
                @Override public void saveAvatarImage(AvatarLocation location, InputStream input, String size) throws IOException {
                    if (size.equals(failSize)) throw new IOException("Injected size-write failure");
                    super.saveAvatarImage(location,input,size);
                }
                @Override public InputStream loadAvatarImage(AvatarLocation location,String size) throws IOException {
                    if (rejectReads) throw new AssertionError("Token issuance must not access image storage");
                    return super.loadAvatarImage(location,size);
                }
                @Override public InputStream loadDefaultAvatar(String realm,String size) throws IOException {
                    if (rejectReads) throw new AssertionError("Token issuance must not access default storage");
                    return super.loadDefaultAvatar(realm,size);
                }
            };
            service = new AvatarService(session,config); resource = new AvatarResource(session,config);
        }
        private Object provider(Object[] args, ConfigService config, JpaConnectionProvider jpa) {
            if (args[0] == ConfigService.class) return config;
            if (args[0] == JpaConnectionProvider.class) return jpa;
            if (args[0] == AvatarStorageProvider.class) return args.length > 1 && "missing".equals(args[1]) ? null : storage;
            return null;
        }
        void commit() {
            if (rollbackOnly.get()) { rollback(); throw new IllegalStateException("Rollback only"); }
            try { em.getTransaction().commit(); }
            catch (RuntimeException ex) { rollback(); throw ex; }
            completed = true; completions.forEach(KeycloakTransaction::commit);
        }
        void rollback() {
            if (completed) return;
            if (em.getTransaction().isActive()) em.getTransaction().rollback();
            completed = true; completions.forEach(KeycloakTransaction::rollback);
        }
        @Override public void close() {
            if (closed) return;
            rollback(); em.close(); closed = true;
        }
    }

    private static final class TestMapper extends AvatarMapper {
        void map(IDToken token, KeycloakSession session, UserModel user) {
            UserSessionModel userSession = proxy(UserSessionModel.class, (m,a) -> m.getName().equals("getUser") ? user : empty(m));
            setClaim(token, new ProtocolMapperModel(), userSession, session, null);
        }
    }
    @FunctionalInterface private interface Call { Object invoke(Method method,Object[] args) throws Throwable; }
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type,Call call) {
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->call.invoke(m,a));
    }
    private static Object empty(Method method) {
        if(method.getReturnType()==boolean.class) return false;
        if(method.getReturnType()==int.class) return 0;
        if(method.getReturnType()==long.class) return 0L;
        return null;
    }
}
