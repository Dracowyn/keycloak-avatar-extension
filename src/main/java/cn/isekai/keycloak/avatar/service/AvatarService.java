package cn.isekai.keycloak.avatar.service;

import cn.isekai.keycloak.avatar.jpa.UserAvatarEntity;
import cn.isekai.keycloak.avatar.spi.ConfigService;
import cn.isekai.keycloak.avatar.storage.AvatarCropParams;
import cn.isekai.keycloak.avatar.storage.AvatarLocation;
import cn.isekai.keycloak.avatar.storage.AvatarStorageProvider;
import jakarta.persistence.EntityExistsException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PersistenceException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.InternalServerErrorException;
import org.jboss.logging.Logger;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.UserModel;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/** Coordinates immutable content generations with the request's database transaction. */
public final class AvatarService {
    private static final Logger logger = Logger.getLogger(AvatarService.class);
    private final KeycloakSession session;
    private final ConfigService config;

    public record Avatar(UserAvatarEntity entity, AvatarLocation location, AvatarStorageProvider storage) { }

    public AvatarService(KeycloakSession session, ConfigService config) {
        this.session = session;
        this.config = config;
    }

    public Avatar resolve(UserModel user) {
        return user == null ? null : resolve(UserAvatarEntity.findByUserId(session, user.getId()));
    }

    public Avatar resolve(String avatarId) {
        return resolve(UserAvatarEntity.findByAvatarId(session, session.getContext().getRealm().getId(), avatarId));
    }

    private Avatar resolve(UserAvatarEntity entity) {
        if (entity == null || !session.getContext().getRealm().getId().equals(entity.getRealmId())) {
            return null;
        }
        String storageId = entity.getStorage();
        AvatarStorageProvider storage = storageId == null || storageId.isBlank() ? null
                : session.getProvider(AvatarStorageProvider.class, storageId);
        return new Avatar(entity, location(entity), storage);
    }

    private AvatarLocation location(UserAvatarEntity entity) {
        return new AvatarLocation(entity.getRealmId(), session.getContext().getRealm().getName(),
                entity.getUserId(), entity.getAvatarId());
    }

    public String url(Avatar avatar, String size) {
        if (avatar == null) {
            return defaultUrl(size);
        }
        String path = avatar.storage() == null ? avatar.entity().getFallbackURL()
                : avatar.storage().getAvatarURL(avatar.location(), config.normalizeSize(size));
        return config.toExternalUrl(session, path);
    }

    public String template(Avatar avatar) {
        return avatar == null || avatar.storage() == null ? null : config.toExternalUrl(session,
                avatar.storage().getAvatarURL(avatar.location(), "%s"));
    }

    /** No storage I/O: safe to call from token issuance. The default endpoint handles missing assets. */
    public String defaultUrl(String size) {
        AvatarStorageProvider storage = config.getStorageService(session);
        return config.toExternalUrl(session, storage == null ? config.getDefaultAvatar()
                : storage.getDefaultAvatarURL(session.getContext().getRealm().getName(), config.normalizeSize(size)));
    }

    public String defaultFallbackUrl() {
        String fallback = config.toExternalUrl(session, config.getDefaultAvatar());
        if (fallback == null) {
            return null;
        }
        String path = URI.create(fallback).normalize().getPath();
        String realmPath = "/" + session.getContext().getRealm().getName() + "/avatar/";
        if (path != null && (path.endsWith(realmPath + "default") || path.endsWith(realmPath + "default.png"))) {
            return null;
        }
        return fallback;
    }

    public InputStream openDefault(String size) throws IOException {
        AvatarStorageProvider storage = config.getStorageService(session);
        return storage == null ? null : storage.loadDefaultAvatar(session.getContext().getRealm().getName(),
                config.normalizeSize(size));
    }

    public Avatar upload(UserModel user, InputStream input, AvatarCropParams crop) throws IOException {
        if (!session.getTransactionManager().isActive()) {
            throw new IllegalStateException("Avatar writes require an active Keycloak transaction");
        }
        if (!config.tryAcquireUpload()) {
            throw new ClientErrorException("Avatar upload capacity exceeded", 429);
        }
        try {
            // Read the managed revision before doing work: concurrent replacements must not silently win.
            UserAvatarEntity current = UserAvatarEntity.findByUserId(session, user.getId());
            if (current != null && !session.getContext().getRealm().getId().equals(current.getRealmId())) {
                throw new IllegalStateException("Avatar metadata has not been migrated to this realm");
            }
            AvatarStorageProvider storage = config.getStorageService(session);
            if (storage == null) {
                throw new InternalServerErrorException("Configured avatar storage is unavailable");
            }
            BufferedImage image = AvatarImageProcessor.read(input, config);
            AvatarLocation next = new AvatarLocation(session.getContext().getRealm().getId(),
                    session.getContext().getRealm().getName(), user.getId(), UUID.randomUUID().toString());
            AvatarLocation previous = current == null ? null : location(current);
            String previousStorage = current == null ? null : current.getStorage();
            AvatarLifecycle.afterCompletion(session, null, () -> removeQuietly(storage, next));
            try {
                AvatarImageProcessor.save(image, crop, storage, next);
                String url = config.toExternalUrl(session, storage.getAvatarURL(next, config.getDefaultSize()));
                if (url == null || url.length() > 1000) {
                    throw new InternalServerErrorException("Avatar URL is missing or exceeds the metadata limit");
                }
                UserAvatarEntity entity = current == null ? new UserAvatarEntity() : current;
                entity.setUserId(user.getId());
                entity.setRealmId(next.realmId());
                entity.setAvatarId(next.avatarId());
                entity.setUpdateAt(LocalDateTime.now(ZoneOffset.UTC));
                entity.setStorage(config.getStorageServiceName());
                entity.setETag(next.avatarId());
                entity.setFallbackURL(url);
                UserAvatarEntity.save(session, entity);
                user.setSingleAttribute("avatarId", next.avatarId());
                user.setSingleAttribute("avatar", url.length() > 255 ? "provided" : url);
                UserAvatarEntity.flush(session);
                if (previous != null) {
                    AvatarLifecycle.removeAfterCommit(session, previousStorage, previous);
                }
                return new Avatar(entity, next, storage);
            } catch (IOException | RuntimeException ex) {
                session.getTransactionManager().setRollbackOnly();
                // Immediate cleanup bounds failed-request disk usage; rollback cleanup is idempotent.
                removeQuietly(storage, next);
                if (isConflict(ex)) {
                    throw new ClientErrorException("Avatar changed concurrently; reload and retry", 409, ex);
                }
                throw ex;
            }
        } finally {
            config.releaseUpload();
        }
    }

    public void delete(UserModel user) {
        if (!session.getTransactionManager().isActive()) {
            throw new IllegalStateException("Avatar writes require an active Keycloak transaction");
        }
        UserAvatarEntity entity = UserAvatarEntity.findByUserId(session, user.getId());
        if (entity != null && !session.getContext().getRealm().getId().equals(entity.getRealmId())) {
            throw new IllegalStateException("Avatar metadata has not been migrated to this realm");
        }
        try {
            if (entity != null) {
                AvatarLocation previous = location(entity);
                String storageId = entity.getStorage();
                UserAvatarEntity.deleteByUserId(session, user.getId());
                AvatarLifecycle.removeAfterCommit(session, storageId, previous);
            }
            user.removeAttribute("avatar");
            user.removeAttribute("avatarId");
            UserAvatarEntity.flush(session);
        } catch (RuntimeException ex) {
            session.getTransactionManager().setRollbackOnly();
            if (isConflict(ex)) {
                throw new ClientErrorException("Avatar changed concurrently; reload and retry", 409, ex);
            }
            throw ex;
        }
    }

    private static boolean isConflict(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof OptimisticLockException || cause instanceof EntityExistsException) {
                return true;
            }
            if (error instanceof PersistenceException && cause instanceof SQLException sql
                    && "23505".equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private static void removeQuietly(AvatarStorageProvider storage, AvatarLocation location) {
        try {
            storage.removeAvatar(location);
        } catch (IOException | RuntimeException ex) {
            logger.error("Failed to remove uncommitted avatar generation " + location.avatarId(), ex);
        }
    }
}
