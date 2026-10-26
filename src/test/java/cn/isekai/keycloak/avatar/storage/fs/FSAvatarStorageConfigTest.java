package cn.isekai.keycloak.avatar.storage.fs;

import cn.isekai.keycloak.avatar.storage.AvatarLocation;
import cn.isekai.keycloak.avatar.testutil.MapConfigScope;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FSAvatarStorageConfigTest {
    private final AvatarLocation location = new AvatarLocation("realm-id", "my realm", "u1", "a1");

    @Test
    void diskKeysUseRealmIdWhileUrlsUseEncodedRealmName() {
        FSAvatarStorageConfig config = new FSAvatarStorageConfig(new MapConfigScope());

        assertEquals(Path.of("storage/.avatar-versions/realm-id/avatar/a1/avatar-lg.png").toAbsolutePath(),
                config.getAvatarPath(location, "lg"));
        assertEquals("/realms/my%20realm/avatar/a1/avatar-lg.png", config.getAvatarURL(location, "lg"));
        assertEquals("/realms/my%20realm/avatar/a1/avatar-%s.png", config.getAvatarURL(location, "%s"));
    }

    @Test
    void legacyRouteDoesNotChangeNewDiskLayoutOrUrls() {
        FSAvatarStorageConfig config = new FSAvatarStorageConfig(new MapConfigScope()
                .set("route", "/old/{realm}/{user_id}/{avatar_id}-{size}.png")
                .set("default-avatar", "/assets/{realm}/default-{size}.png"));

        assertEquals(Path.of("storage/old/my realm/u1/a1-lg.png").toAbsolutePath(),
                config.getLegacyAvatarPath(location, "lg"));
        assertEquals(Path.of("storage/.avatar-versions/realm-id/avatar/a1/avatar-lg.png").toAbsolutePath(),
                config.getAvatarPath(location, "lg"));
        assertEquals("/realms/my%20realm/avatar/a1/avatar-lg.png", config.getAvatarURL(location, "lg"));
        assertEquals("/realms/my%20realm/avatar/default.png?size=lg",
                config.getDefaultAvatarURL("my realm", "lg"));
        assertEquals(Path.of("storage/assets/my realm/default-lg.png").toAbsolutePath(),
                config.getDefaultAvatarPath("my realm", "lg"));
    }

    @Test
    void emptyAndTrailingSlashBaseUrlsWork() {
        FSAvatarStorageConfig empty = new FSAvatarStorageConfig(new MapConfigScope().set("baseurl", ""));
        FSAvatarStorageConfig cdn = new FSAvatarStorageConfig(new MapConfigScope()
                .set("baseurl", "https://cdn.example.com///"));

        assertEquals("/my%20realm/avatar/a1/avatar-lg.png", empty.getAvatarURL(location, "lg"));
        assertEquals("https://cdn.example.com/my%20realm/avatar/a1/avatar-lg.png",
                cdn.getAvatarURL(location, "lg"));
    }

    @Test
    void rejectsTraversalAndNonSizeFilePaths() {
        FSAvatarStorageConfig config = new FSAvatarStorageConfig(new MapConfigScope());
        assertThrows(IllegalArgumentException.class, () -> config.getAvatarPath(
                new AvatarLocation("../outside", "realm", "user", "avatar"), "lg"));
        assertThrows(IllegalArgumentException.class, () -> config.getAvatarPath(
                new AvatarLocation("realm", "realm", "user", "../outside"), "lg"));
        assertThrows(IllegalArgumentException.class, () -> config.getAvatarPath(location, "../lg"));
        assertThrows(IllegalArgumentException.class, () -> config.getAvatarPath(location, "%s"));
        FSAvatarStorageConfig escape = new FSAvatarStorageConfig(new MapConfigScope()
                .set("route", "/../../outside/{size}.png")
                .set("default-avatar", "/../../outside/default.png"));
        assertThrows(IllegalArgumentException.class, () -> escape.getLegacyAvatarPath(location, "lg"));
        assertThrows(IllegalArgumentException.class, () -> escape.getDefaultAvatarPath("realm", "lg"));
        FSAvatarStorageConfig reserved = new FSAvatarStorageConfig(new MapConfigScope()
                .set("route", "/.avatar-versions/{realm}/avatar/{avatar_id}/avatar-{size}.png")
                .set("default-avatar", "/.avatar-versions/private.png"));
        assertThrows(IllegalArgumentException.class, () -> reserved.getLegacyAvatarPath(location, "lg"));
        assertThrows(IllegalArgumentException.class, () -> reserved.getDefaultAvatarPath("realm", "lg"));
    }
}
