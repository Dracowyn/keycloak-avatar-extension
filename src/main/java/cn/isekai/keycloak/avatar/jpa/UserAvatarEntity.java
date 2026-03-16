package cn.isekai.keycloak.avatar.jpa;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.keycloak.connections.jpa.JpaConnectionProvider;
import org.keycloak.models.KeycloakSession;

import java.time.LocalDateTime;
import java.util.Date;
import java.util.Objects;

@ToString
@RequiredArgsConstructor
@Entity
@Table(name = "USER_AVATAR")
@NamedQueries({
        @NamedQuery(
                name = "getAvatarByUser",
                query = "SELECT a FROM UserAvatarEntity a WHERE a.userId=:user_id"
        )
})
public class UserAvatarEntity {
    @Id
    @Column(name = "USER_ID")
    @Getter
    @Setter
    private String userId;

    @Column(name = "AVATAR_ID")
    @Getter
    @Setter
    private String avatarId;

    @Column(name = "UPDATE_AT", nullable = false)
    @Getter
    @Setter
    private LocalDateTime updateAt;

    @Column(name = "STORAGE")
    @Getter
    @Setter
    private String storage;

    @Column(name = "FALLBACK_URL")
    @Getter
    @Setter
    private String fallbackURL;

    @Column(name = "E_TAG")
    @Getter
    @Setter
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
        return userId.hashCode();
    }

    private static EntityManager getEntityManager(KeycloakSession session) {
        return session.getProvider(JpaConnectionProvider.class).getEntityManager();
    }

    public static UserAvatarEntity findByUserId(KeycloakSession session, String userId) {
        try {
            return getEntityManager(session)
                    .createNamedQuery("getAvatarByUser", UserAvatarEntity.class)
                    .setParameter("user_id", userId)
                    .getSingleResult();
        } catch (NoResultException ignored) {
            return null;
        }
    }

    public static boolean save(KeycloakSession session, UserAvatarEntity entity) {
        EntityManager em = getEntityManager(session);

        // insert
        if (findByUserId(session, entity.getUserId()) == null) {
            em.persist(entity);
        } else { // update
            em.merge(entity);
        }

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
