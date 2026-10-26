package cn.isekai.keycloak.avatar.storage;

/** Stable storage identity plus the current realm name used only in public URLs and migration. */
public record AvatarLocation(String realmId, String realmName, String userId, String avatarId) {
}
