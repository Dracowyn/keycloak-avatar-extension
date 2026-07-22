package cn.isekai.keycloak.avatar.storage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AvatarCropParamsTest {

    @Test
    void validCsvIsParsed() {
        AvatarCropParams params = new AvatarCropParams("10,20,100");

        assertEquals(10, params.x);
        assertEquals(20, params.y);
        assertEquals(100, params.size);
    }

    @Test
    void validJsonIsParsed() {
        AvatarCropParams params = new AvatarCropParams("{\"x\":10,\"y\":20,\"size\":100}");

        assertEquals(10, params.x);
        assertEquals(20, params.y);
        assertEquals(100, params.size);
    }

    @Test
    void negativeCoordinateIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new AvatarCropParams("-1,0,100"));
    }

    @Test
    void zeroSizeIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new AvatarCropParams("0,0,0"));
    }

    @Test
    void blankStringIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new AvatarCropParams(""));
    }

    @Test
    void nullStringIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new AvatarCropParams(null));
    }

    @Test
    void garbageStringIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new AvatarCropParams("not-a-valid-value"));
    }

    @Test
    void garbageJsonIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new AvatarCropParams("{not valid json}"));
    }
}
