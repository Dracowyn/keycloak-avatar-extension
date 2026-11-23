package cn.isekai.keycloak.avatar.spi;

import cn.isekai.keycloak.avatar.testutil.MapConfigScope;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Covers startup validation, upload admission, and session-independent URL resolution. */
class ConfigServiceTest {

    private ConfigService withPublicBaseUrl(String publicBaseUrl) {
        MapConfigScope scope = new MapConfigScope().set("publicBaseUrl", publicBaseUrl);
        return new ConfigService(scope);
    }

    @Test
    void relativePathIsJoinedToPublicBaseUrlWithoutDoubleSlash() {
        ConfigService configService = withPublicBaseUrl("https://cdn.example.com/");

        String result = configService.toExternalUrl(null, "/myrealm/avatar/a1/avatar-lg.png");

        assertEquals("https://cdn.example.com/myrealm/avatar/a1/avatar-lg.png", result);
    }

    @Test
    void relativePathWithoutLeadingSlashIsJoinedCorrectly() {
        ConfigService configService = withPublicBaseUrl("https://cdn.example.com");

        String result = configService.toExternalUrl(null, "myrealm/avatar/a1/avatar-lg.png");

        assertEquals("https://cdn.example.com/myrealm/avatar/a1/avatar-lg.png", result);
    }

    @Test
    void absoluteUrlIsRewrittenOntoPublicBaseUrlPreservingPathAndQuery() {
        ConfigService configService = withPublicBaseUrl("https://cdn.example.com");

        String result = configService.toExternalUrl(null,
                "http://internal.local:8080/realms/myrealm/avatar/a1/avatar-lg.png?x=1");

        assertEquals("https://cdn.example.com/realms/myrealm/avatar/a1/avatar-lg.png?x=1", result);
    }

    @Test
    void malformedAbsoluteUrlIsReturnedUnchangedInsteadOfThrowing() {
        ConfigService configService = withPublicBaseUrl("https://cdn.example.com");
        String malformed = "http://[invalid";

        String result = assertDoesNotThrow(() -> configService.toExternalUrl(null, malformed));

        assertEquals(malformed, result);
    }

    @Test
    void blankPathReturnsNull() {
        ConfigService configService = withPublicBaseUrl("https://cdn.example.com");

        assertNull(configService.toExternalUrl(null, null));
        assertNull(configService.toExternalUrl(null, ""));
    }


    @Test
    void configuredLimitsAndSizesAreNormalizedAtStartup() {
        ConfigService config = new ConfigService(new MapConfigScope()
                .set("maxUploadBytes", "1024")
                .set("maxImagePixels", "2048")
                .set("maxConcurrentUploads", "3")
                .set("defaultSize", " SM "));

        assertEquals(1024, config.getMaxUploadBytes());
        assertEquals(2048, config.getMaxImagePixels());
        assertEquals(3, config.getMaxConcurrentUploads());
        assertEquals("sm", config.getDefaultSize());
        assertEquals("xl", config.normalizeSize(" XL "));
        assertEquals("sm", config.normalizeSize(null));
        assertEquals("sm", config.normalizeSize(""));
        assertEquals("sm", config.normalizeSize("invalid"));
        assertEquals("sm", config.normalizeSize("../lg"));
    }

    @Test
    void invalidLimitsFailAtStartup() {
        for (String key : new String[]{"maxUploadBytes", "maxImagePixels", "maxConcurrentUploads"}) {
            for (String value : new String[]{"0", "-1", "invalid"}) {
                assertThrows(IllegalArgumentException.class,
                        () -> new ConfigService(new MapConfigScope().set(key, value)), key + "=" + value);
            }
        }
        assertThrows(IllegalArgumentException.class,
                () -> new ConfigService(new MapConfigScope().set("maxUploadBytes", "2147483647")));
        assertThrows(IllegalArgumentException.class,
                () -> new ConfigService(new MapConfigScope().set("maxAge", "-1")));
        for (String value : new String[]{"", " ", "unknown"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ConfigService(new MapConfigScope().set("defaultSize", value)));
        }
    }

    @Test
    void allowedWriteClientsDefaultTrimAndFailClosedWhenBlank() {
        assertEquals(Set.of("account-console"), new ConfigService(new MapConfigScope()).getAllowedWriteClients());

        Set<String> configured = new ConfigService(new MapConfigScope()
                .set("allowedWriteClients", " account-console , ,custom-account,")).getAllowedWriteClients();
        assertEquals(Set.of("account-console", "custom-account"), configured);
        assertThrows(UnsupportedOperationException.class, () -> configured.add("other"));

        for (String blank : new String[]{"", " ", ",", " , "}) {
            ConfigService config = assertDoesNotThrow(
                    () -> new ConfigService(new MapConfigScope().set("allowedWriteClients", blank)), blank);
            assertTrue(config.getAllowedWriteClients().isEmpty(), "'" + blank + "' must reject all writes");
        }
    }

    @Test
    void exhaustedUploadPermitsRejectWithoutConsumingFutureCapacity() {
        ConfigService config = new ConfigService(new MapConfigScope());

        assertTrue(config.tryAcquireUpload());
        assertTrue(config.tryAcquireUpload());
        assertFalse(config.tryAcquireUpload());
        config.releaseUpload();
        assertTrue(config.tryAcquireUpload());
        assertFalse(config.tryAcquireUpload());
        config.releaseUpload();
        config.releaseUpload();
        assertTrue(config.tryAcquireUpload());
        assertTrue(config.tryAcquireUpload());
        assertFalse(config.tryAcquireUpload());
        config.releaseUpload();
        config.releaseUpload();
    }

    @Test
    void cdnAliasAndAbsoluteUrlsRetainExistingBehavior() {
        ConfigService alias = new ConfigService(new MapConfigScope().set("cdnUrl", "https://cdn.example.test/"));
        assertEquals("https://cdn.example.test/avatar/a.png?size=sm#image",
                alias.toExternalUrl(null, "https://internal.example.test/avatar/a.png?size=sm#image"));

        ConfigService unconfigured = new ConfigService(new MapConfigScope());
        assertEquals("https://public.example.test/a.png", unconfigured.toExternalUrl(null,
                "https://public.example.test/a.png"));
    }
}
