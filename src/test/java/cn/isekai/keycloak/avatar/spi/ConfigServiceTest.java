package cn.isekai.keycloak.avatar.spi;

import cn.isekai.keycloak.avatar.testutil.MapConfigScope;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Only covers the branches of {@link ConfigService#toExternalUrl} that do not
 * touch {@link org.keycloak.models.KeycloakSession} (i.e. publicBaseUrl is set),
 * so {@code session} is passed as {@code null} throughout.
 */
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
}
