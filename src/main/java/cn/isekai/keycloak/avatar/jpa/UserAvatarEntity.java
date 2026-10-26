package cn.isekai.keycloak.avatar.jpa;

import jakarta.persistence.*;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakSession;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

@Entity
@Table(name = "USER_AVATAR", indexes = @Index(name = "IDX_USER_AVATAR_REALM_AVATAR", columnList = "REALM_ID, AVATAR_ID"))
public class UserAvatarEntity {
    @Id
    @Column(name = "USER_ID", length = 255, nullable = false)
    private String userId;

    @Column(name = "REALM_ID", length = 255)
    private String realmId;

    @Version
    @Column(name = "REVISION", nullable = false)
    private Long revision;

    @Column(name = "AVATAR_ID", length = 48, nullable = false)
    private String avatarId;

    @Column(name = "UPDATE_AT", nullable = false)
    private LocalDateTime updateAt;

    @Column(name = "STORAGE", length = 20, nullable = false)
    private String storage;

    @Column(name = "FALLBACK_URL", length = 1000)
    private String fallbackURL;

    @Column(name = "E_TAG", length = 48)
    private String eTag;

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getRealmId() {
        return realmId;
    }

    public void setRealmId(String realmId) {
        this.realmId = realmId;
    }

    public Long getRevision() {
        return revision;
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

    public static UserAvatarEntity findByAvatarId(KeycloakSession session, String realmId, String avatarId) {
        List<UserAvatarEntity> entities = getEntityManager(session).createQuery(
                        "select avatar from UserAvatarEntity avatar where avatar.realmId = :realmId and avatar.avatarId = :avatarId",
                        UserAvatarEntity.class)
                .setParameter("realmId", realmId)
                .setParameter("avatarId", avatarId)
                .setMaxResults(1)
                .getResultList();
        return entities.isEmpty() ? null : entities.getFirst();
    }

    public static List<UserAvatarEntity> findByRealmId(KeycloakSession session, String realmId) {
        return getEntityManager(session).createQuery(
                        "select avatar from UserAvatarEntity avatar where avatar.realmId = :realmId",
                        UserAvatarEntity.class)
                .setParameter("realmId", realmId)
                .getResultList();
    }

    public static void save(KeycloakSession session, UserAvatarEntity entity) {
        EntityManager entityManager = getEntityManager(session);
        if (!entityManager.contains(entity)) {
            if (entity.getRevision() != null) {
                throw new IllegalArgumentException("Avatar updates must use the managed entity loaded in this transaction");
            }
            entityManager.persist(entity);
        }
        entityManager.flush();
    }

    public static void deleteByUserId(KeycloakSession session, String userId) {
        EntityManager entityManager = getEntityManager(session);
        UserAvatarEntity entity = entityManager.find(UserAvatarEntity.class, userId);
        if (entity != null) {
            entityManager.remove(entity);
        }
        entityManager.flush();
    }

    public static void flush(KeycloakSession session) {
        getEntityManager(session).flush();
    }
}
