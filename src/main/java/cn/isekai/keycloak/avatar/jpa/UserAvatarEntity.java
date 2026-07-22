package cn.isekai.keycloak.avatar.jpa;

import jakarta.persistence.*;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakSession;

import java.time.LocalDateTime;
import java.util.Objects;

@Entity
@Table(name = "USER_AVATAR")
public class UserAvatarEntity {
    @Id
    @Column(name = "USER_ID")
    private String userId;

    @Column(name = "AVATAR_ID")
    private String avatarId;

    @Column(name = "UPDATE_AT", nullable = false)
    private LocalDateTime updateAt;

    @Column(name = "STORAGE")
    private String storage;

    @Column(name = "FALLBACK_URL")
    private String fallbackURL;

    @Column(name = "E_TAG")
    private String eTag;

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getAvatarId() {
        return avatarId;
    }

    public void setAvatarId(String avatarId) {
        this.avatarId = avatarId;
    }

    public LocalDateTime getUpdateAt() {
        return updateAt;
    }

    public void setUpdateAt(LocalDateTime updateAt) {
        this.updateAt = updateAt;
    }

    public String getStorage() {
        return storage;
    }

    public void setStorage(String storage) {
        this.storage = storage;
    }

    public String getFallbackURL() {
        return fallbackURL;
    }

    public void setFallbackURL(String fallbackURL) {
        this.fallbackURL = fallbackURL;
    }

    public String getETag() {
        return eTag;
    }

    public void setETag(String eTag) {
        this.eTag = eTag;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null) {
            return false;
        }
        if (!(o instanceof UserAvatarEntity that)) {
            return false;
        }

        return Objects.equals(userId, that.userId);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(userId);
    }

    private static EntityManager getEntityManager(KeycloakSession session) {
        return session.getProvider(JpaConnectionProvider.class).getEntityManager();
    }

    public static UserAvatarEntity findByUserId(KeycloakSession session, String userId) {
        // userId is the @Id, so a primary-key lookup is sufficient - no query needed.
        return getEntityManager(session).find(UserAvatarEntity.class, userId);
    }

    public static boolean save(KeycloakSession session, UserAvatarEntity entity) {
        // merge() inserts new entities and updates existing ones in a single call,
        // eliminating the find-then-persist race window between two concurrent uploads.
        getEntityManager(session).merge(entity);
        return true;
    }

    public static boolean deleteByUserId(KeycloakSession session, String userId) {
        UserAvatarEntity entity = findByUserId(session, userId);
        if (entity == null) {
            return true;
        }

        getEntityManager(session).remove(entity);
        return true;
    }
}
