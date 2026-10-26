package cn.isekai.keycloak.avatar.service;

import cn.isekai.keycloak.avatar.jpa.UserAvatarEntity;
import cn.isekai.keycloak.avatar.storage.AvatarLocation;
import cn.isekai.keycloak.avatar.storage.AvatarStorageProvider;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.jboss.logging.Logger;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.AbstractKeycloakTransaction;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.KeycloakTransactionManager;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.models.utils.PostMigrationEvent;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** Coordinates database ownership with non-transactional avatar files. */
public final class AvatarLifecycle {
    private static final Logger LOG = Logger.getLogger(AvatarLifecycle.class);
    private static final Duration ORPHAN_GRACE_PERIOD = Duration.ofHours(24);

    private AvatarLifecycle() {
    }

    public static void afterCompletion(KeycloakSession session, Runnable committed, Runnable rolledBack) {
        KeycloakTransactionManager transaction = session.getTransactionManager();
        requireActive(transaction);
        // Keycloak begins an after-completion transaction when it is enlisted in an active transaction.
        transaction.enlistAfterCompletion(new AbstractKeycloakTransaction() {
            @Override
            protected void commitImpl() {
                runCallback(committed, "commit");
            }

            @Override
            protected void rollbackImpl() {
                runCallback(rolledBack, "rollback");
            }
        });
    }

    public static void removeAfterCommit(KeycloakSession session, String storageId, AvatarLocation location) {
        requireActive(session.getTransactionManager());
        AvatarStorageProvider storage = session.getProvider(AvatarStorageProvider.class, storageId);
        if (storage == null) {
            LOG.warnf("Cannot clean avatar %s in realm %s: storage provider '%s' is unavailable",
                    location.avatarId(), location.realmId(), storageId);
            return;
        }
        // Capture the provider now: callbacks must never open providers on a completing/closed session.
        afterCompletion(session, () -> removeFiles(storage, storageId, location, false), null);
    }

    public static void register(KeycloakSessionFactory factory) {
        factory.register(event -> {
            if (event instanceof UserModel.UserRemovedEvent removed) {
                removeUser(removed.getKeycloakSession(), removed.getRealm(), removed.getUser().getId());
            } else if (event instanceof RealmModel.RealmRemovedEvent removed) {
                removeRealm(removed.getKeycloakSession(), removed.getRealm());
            } else if (event instanceof PostMigrationEvent migrated) {
                // Freeze before migration, which may take a long time. Never age files created during
                // this startup into the orphan window by computing the cutoff after migration.
                Instant olderThan = Instant.now().minus(ORPHAN_GRACE_PERIOD);
                KeycloakModelUtils.runJobInTransaction(migrated.getFactory(), AvatarLifecycle::migrateLegacy);
                KeycloakModelUtils.runJobInTransaction(migrated.getFactory(),
                        session -> removeOrphans(session, olderThan));
            }
        });
    }

    private static void removeUser(KeycloakSession session, RealmModel realm, String userId) {
        requireActive(session.getTransactionManager());
        UserAvatarEntity entity = UserAvatarEntity.findByUserId(session, userId);
        if (entity == null || (entity.getRealmId() != null && !realm.getId().equals(entity.getRealmId()))) {
            return;
        }
        scheduleRemoval(session, realm, entity);
        UserAvatarEntity.deleteByUserId(session, userId);
    }

    private static void removeRealm(KeycloakSession session, RealmModel realm) {
        requireActive(session.getTransactionManager());
        EntityManager entityManager = entityManager(session);
        for (UserAvatarEntity entity : UserAvatarEntity.findByRealmId(session, realm.getId())) {
            scheduleRemoval(session, realm, entity);
            entityManager.remove(entity);
        }
        UserAvatarEntity.flush(session);
    }

    private static void scheduleRemoval(KeycloakSession session, RealmModel realm, UserAvatarEntity entity) {
        AvatarLocation location = location(realm, entity);
        String storageId = entity.getStorage();
        removeAfterCommit(session, storageId, location);
        if (entity.getRealmId() == null) {
            AvatarStorageProvider storage = session.getProvider(AvatarStorageProvider.class, storageId);
            if (storage != null) {
                afterCompletion(session, () -> removeFiles(storage, storageId, location, true), null);
            }
        }
    }

    static void migrateLegacy(KeycloakSession session) {
        requireActive(session.getTransactionManager());
        EntityManager entityManager = entityManager(session);
        List<String> legacyUserIds = entityManager.createQuery(
                        "select avatar.userId from UserAvatarEntity avatar where avatar.realmId is null order by avatar.userId",
                        String.class)
                .getResultList();
        if (legacyUserIds.isEmpty()) {
            return;
        }
        List<RealmModel> realms;
        try (Stream<RealmModel> stream = session.realms().getRealmsStream()) {
            realms = stream.toList();
        }
        RealmModel previousRealm = session.getContext().getRealm();
        try {
            for (String userId : legacyUserIds) {
                // Refresh while locking: find(..., PESSIMISTIC_WRITE) alone does not refresh an
                // entity already present in this session's first-level cache. A booting node may
                // have migrated the row since that cached snapshot was loaded.
                UserAvatarEntity entity = entityManager.find(UserAvatarEntity.class, userId);
                if (entity == null) {
                    continue;
                }
                entityManager.refresh(entity, LockModeType.PESSIMISTIC_WRITE);
                if (entity.getRealmId() != null) {
                    continue;
                }
                String storageId = entity.getStorage();
                AvatarStorageProvider storage = session.getProvider(AvatarStorageProvider.class, storageId);
                if (storage == null) {
                    throw new IllegalStateException("Cannot migrate avatar for user '" + userId
                            + "': restore storage provider '" + storageId + "' before starting Keycloak");
                }
                RealmModel realm = findRealm(session, realms, userId);
                if (realm == null) {
                    // A temporarily unavailable federation source is not proof that the user was deleted.
                    LOG.warnf("Preserving legacy avatar for user %s: no unique realm mapping is available; "
                            + "restore the user provider and restart to retry migration", userId);
                    continue;
                }
                session.getContext().setRealm(realm);
                AvatarLocation location = location(realm, entity);
                try {
                    storage.migrateLegacyAvatar(location);
                } catch (IOException failure) {
                    throw new IllegalStateException("Cannot migrate avatar '" + entity.getAvatarId()
                            + "' for user '" + userId + "' using storage '" + storageId + "'", failure);
                }
                entity.setRealmId(realm.getId());
                UserAvatarEntity.save(session, entity);
                afterCompletion(session, () -> removeFiles(storage, storageId, location, true), null);
                // On rollback retain both the source and any copied files. A subsequent startup can
                // retry idempotently; deleting copied files could destroy a concurrent node's data.
            }
        } finally {
            session.getContext().setRealm(previousRealm);
        }
    }

    private static RealmModel findRealm(KeycloakSession session, List<RealmModel> realms, String userId) {
        RealmModel match = null;
        for (RealmModel realm : realms) {
            session.getContext().setRealm(realm);
            UserModel user = session.users().getUserById(realm, userId);
            if (user == null || !userId.equals(user.getId()) || user.getUsername() == null) {
                continue;
            }
            // Confirm ownership independently of how an ID lookup is cached while this
            // session visits multiple realms. Username lookup is realm-scoped; compare IDs
            // too because different realms may legitimately share a username.
            UserModel scopedUser = session.users().getUserByUsername(realm, user.getUsername());
            if (scopedUser == null || !userId.equals(scopedUser.getId())) {
                continue;
            }
            if (match != null) {
                return null;
            }
            match = realm;
        }
        return match;
    }

    static void removeOrphans(KeycloakSession session, Instant olderThan) {
        requireActive(session.getTransactionManager());
        // A fresh transaction after migration commit sees the durable pointers, not an old snapshot.
        // Unresolved legacy records may own existing retry copies in an unknown realm. Retain them.
        Set<String> unresolvedStorage = new HashSet<>(entityManager(session).createQuery(
                        "select distinct avatar.storage from UserAvatarEntity avatar where avatar.realmId is null", String.class)
                .getResultList());
        Map<String, AvatarStorageProvider> providers = new HashMap<>();
        for (String storageId : session.listProviderIds(AvatarStorageProvider.class)) {
            if (unresolvedStorage.contains(storageId)) {
                LOG.warnf("Skipping orphan cleanup for storage '%s': unresolved legacy avatar records remain", storageId);
                continue;
            }
            AvatarStorageProvider storage = session.getProvider(AvatarStorageProvider.class, storageId);
            if (storage != null) {
                providers.put(storageId, storage);
            }
        }
        try (Stream<RealmModel> realms = session.realms().getRealmsStream()) {
            realms.forEach(realm -> {
                Map<String, Set<String>> active = new HashMap<>();
                for (UserAvatarEntity entity : UserAvatarEntity.findByRealmId(session, realm.getId())) {
                    active.computeIfAbsent(entity.getStorage(), ignored -> new HashSet<>()).add(entity.getAvatarId());
                }
                providers.forEach((storageId, storage) -> {
                    try {
                        storage.removeOrphans(realm.getId(), active.getOrDefault(storageId, Set.of()), olderThan);
                    } catch (IOException | RuntimeException failure) {
                        LOG.warnf(failure, "Cannot clean orphan avatars in realm %s using storage '%s'", realm.getId(), storageId);
                    }
                });
            });
        }
    }

    private static AvatarLocation location(RealmModel realm, UserAvatarEntity entity) {
        return new AvatarLocation(realm.getId(), realm.getName(), entity.getUserId(), entity.getAvatarId());
    }

    private static EntityManager entityManager(KeycloakSession session) {
        return session.getProvider(JpaConnectionProvider.class).getEntityManager();
    }

    private static void requireActive(KeycloakTransactionManager transaction) {
        if (!transaction.isActive()) {
            throw new IllegalStateException("Avatar lifecycle operations require an active Keycloak transaction");
        }
    }

    private static void runCallback(Runnable callback, String outcome) {
        if (callback != null) {
            try {
                callback.run();
            } catch (RuntimeException failure) {
                LOG.warnf(failure, "Avatar cleanup failed after transaction %s; database outcome is unchanged", outcome);
            }
        }
    }

    private static void removeFiles(AvatarStorageProvider storage, String storageId, AvatarLocation location, boolean legacy) {
        try {
            if (legacy) {
                storage.removeLegacyAvatar(location);
            } else {
                storage.removeAvatar(location);
            }
        } catch (IOException | RuntimeException failure) {
            LOG.warnf(failure, "Cannot clean %savatar %s in realm %s using storage '%s'; database outcome is unchanged",
                    legacy ? "legacy " : "", location.avatarId(), location.realmId(), storageId);
        }
    }
}
