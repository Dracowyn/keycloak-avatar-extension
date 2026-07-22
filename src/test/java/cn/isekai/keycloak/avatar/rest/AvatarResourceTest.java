package cn.isekai.keycloak.avatar.rest;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AvatarResourceTest {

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
