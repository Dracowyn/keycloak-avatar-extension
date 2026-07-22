package cn.isekai.keycloak.avatar.storage.fs;

import cn.isekai.keycloak.avatar.testutil.MapConfigScope;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FSAvatarStorageConfigTest {

    @Test
    void defaultConfigBuildsExpectedPathAndUrl() {
        FSAvatarStorageConfig config = new FSAvatarStorageConfig(new MapConfigScope());

        assertEquals("storage/myrealm/avatar/a1/avatar-lg.png",
                config.getAvatarPath("myrealm", "u1", "a1", "lg"));
        assertEquals("/realms/myrealm/avatar/a1/avatar-lg.png",
                config.getAvatarURL("myrealm", "u1", "a1", "lg"));
    }

    @Test
    void trailingSlashInBaseUrlIsDeduplicated() {
        MapConfigScope scope = new MapConfigScope().set("baseurl", "https://cdn.example.com/");
        FSAvatarStorageConfig config = new FSAvatarStorageConfig(scope);

        String url = config.getAvatarURL("myrealm", "u1", "a1", "lg");

        assertEquals("https://cdn.example.com/myrealm/avatar/a1/avatar-lg.png", url);
        assertFalse(url.contains("//myrealm"), "expected no duplicated slash before the realm segment");
    }

    @Test
    void emptyBaseUrlDoesNotThrow() {
        MapConfigScope scope = new MapConfigScope().set("baseurl", "");
        FSAvatarStorageConfig config = new FSAvatarStorageConfig(scope);

        String url = assertDoesNotThrow(() -> config.getAvatarURL("myrealm", "u1", "a1", "lg"));

        assertEquals("/myrealm/avatar/a1/avatar-lg.png", url);
    }
}
