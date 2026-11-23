package cn.isekai.keycloak.avatar.rest;

import cn.isekai.keycloak.avatar.spi.ConfigService;
import cn.isekai.keycloak.avatar.testutil.MapConfigScope;
import org.junit.jupiter.api.Test;
import org.keycloak.representations.AccessToken;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AvatarResourceTest {

    private static AccessToken tokenIssuedFor(String azp) {
        AccessToken token = new AccessToken();
        token.issuedFor(azp);
        // Every full-scope client in the realm receives aud=account, so audience must not grant writes.
        token.audience("account");
        return token;
    }

    @Test
    void currentUserWriteRejectsTokenNotIssuedToAllowedClient() {
        Set<String> defaults = new ConfigService(new MapConfigScope()).getAllowedWriteClients();

        assertFalse(AvatarResource.isAllowedWriteClient(tokenIssuedFor("third-party-app"), defaults));
        assertFalse(AvatarResource.isAllowedWriteClient(tokenIssuedFor("Account-Console"), defaults));
        assertFalse(AvatarResource.isAllowedWriteClient(tokenIssuedFor(null), defaults));
        assertFalse(AvatarResource.isAllowedWriteClient(tokenIssuedFor("account-console"), Set.of()));
    }

    @Test
    void currentUserWriteAcceptsTokenIssuedToAllowedClient() {
        Set<String> defaults = new ConfigService(new MapConfigScope()).getAllowedWriteClients();
        Set<String> configured = new ConfigService(new MapConfigScope()
                .set("allowedWriteClients", "custom-account")).getAllowedWriteClients();

        assertTrue(AvatarResource.isAllowedWriteClient(tokenIssuedFor("account-console"), defaults));
        assertTrue(AvatarResource.isAllowedWriteClient(tokenIssuedFor("custom-account"), configured));
        assertFalse(AvatarResource.isAllowedWriteClient(tokenIssuedFor("account-console"), configured));
    }

    @Test
    void segmentedEightEightEightEightFormatIsAccepted() {
        assertTrue(AvatarResource.isValidAvatarId("12345678-90abcdef-12345678-90abcdef"));
    }

    @Test
    void standardUuidFormatIsAccepted() {
        assertTrue(AvatarResource.isValidAvatarId("550e8400-e29b-41d4-a716-446655440000"));
    }

    @Test
    void pathTraversalSequenceIsRejected() {
        assertFalse(AvatarResource.isValidAvatarId("../../etc/passwd"));
        assertFalse(AvatarResource.isValidAvatarId("..%2F..%2Fetc%2Fpasswd"));
    }

    @Test
    void decodedSlashIsRejected() {
        // simulates what the string would look like if a client-supplied "%2F"
        // had already been percent-decoded by the container before reaching us
        assertFalse(AvatarResource.isValidAvatarId("foo/bar"));
    }

    @Test
    void dotIsRejected() {
        assertFalse(AvatarResource.isValidAvatarId("foo.bar"));
    }

    @Test
    void tooLongIsRejected() {
        String tooLong = "a".repeat(65);
        assertFalse(AvatarResource.isValidAvatarId(tooLong));
    }

    @Test
    void maxLengthOfSixtyFourIsAccepted() {
        String exactly64 = "a".repeat(64);
        assertTrue(AvatarResource.isValidAvatarId(exactly64));
    }

    @Test
    void nullIsRejected() {
        assertFalse(AvatarResource.isValidAvatarId(null));
    }

    @Test
    void emptyIsRejected() {
        assertFalse(AvatarResource.isValidAvatarId(""));
    }
}
