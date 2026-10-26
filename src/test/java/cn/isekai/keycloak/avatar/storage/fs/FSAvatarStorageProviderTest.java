package cn.isekai.keycloak.avatar.storage.fs;

import cn.isekai.keycloak.avatar.spi.ConfigService;
import cn.isekai.keycloak.avatar.storage.AvatarLocation;
import cn.isekai.keycloak.avatar.testutil.MapConfigScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FSAvatarStorageProviderTest {
    @TempDir
    Path root;

    @TempDir
    Path external;

    private FSAvatarStorageConfig config() {
        return new FSAvatarStorageConfig(new MapConfigScope().set("root", root.toString()));
    }

    private AvatarLocation location() {
        return new AvatarLocation("realm-id", "realm-name", "user", UUID.randomUUID().toString());
    }

    private static InputStream bytes(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String load(FSAvatarStorageProvider provider, AvatarLocation location, String size)
            throws IOException {
        try (InputStream input = provider.loadAvatarImage(location, size)) {
            assertNotNull(input);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void failedWriteNeverPublishesPartialFileOrChangesExistingGeneration() throws Exception {
        FSAvatarStorageConfig config = config();
        FSAvatarStorageProvider provider = new FSAvatarStorageProvider(config);
        AvatarLocation old = location();
        AvatarLocation replacement = location();
        provider.saveAvatarImage(old, bytes("original"), "lg");

        InputStream broken = new InputStream() {
            private boolean first = true;

            @Override
            public int read() throws IOException {
                if (first) {
                    first = false;
                    return 42;
                }
                throw new IOException("source failure");
            }
        };
        assertThrows(IOException.class, () -> provider.saveAvatarImage(replacement, broken, "lg"));
        assertEquals("original", load(provider, old, "lg"));
        assertNull(provider.loadAvatarImage(replacement, "lg"));
        try (var paths = Files.list(config.getGenerationPath(replacement))) {
            assertEquals(0, paths.count(), "failed writes must unlink temporary files");
        }
        assertThrows(FileAlreadyExistsException.class,
                () -> provider.saveAvatarImage(old, bytes("overwrite"), "lg"));
        assertEquals("original", load(provider, old, "lg"));
    }

    @Test
    void callerOwnsInputStream() throws Exception {
        boolean[] closed = {false};
        InputStream input = new ByteArrayInputStream(new byte[]{1, 2, 3}) {
            @Override
            public void close() {
                closed[0] = true;
            }
        };
        new FSAvatarStorageProvider(config()).saveAvatarImage(location(), input, "lg");
        assertFalse(closed[0]);
        input.close();
        assertTrue(closed[0]);
    }

    @Test
    void generationDeletionDoesNotTouchReplacementAndIsIdempotent() throws Exception {
        FSAvatarStorageProvider provider = new FSAvatarStorageProvider(config());
        AvatarLocation old = location();
        AvatarLocation replacement = location();
        for (String size : ConfigService.sizeList.keySet()) {
            provider.saveAvatarImage(old, bytes("old-" + size), size);
            provider.saveAvatarImage(replacement, bytes("new-" + size), size);
        }
        provider.removeAvatar(old);
        provider.removeAvatar(old);
        for (String size : ConfigService.sizeList.keySet()) {
            assertNull(provider.loadAvatarImage(old, size));
            assertEquals("new-" + size, load(provider, replacement, size));
        }
    }

    @Test
    void deletionTriesEverySizeAfterAnIndividualFailure() throws Exception {
        FSAvatarStorageConfig config = config();
        FSAvatarStorageProvider provider = new FSAvatarStorageProvider(config);
        AvatarLocation location = location();
        String firstSize = ConfigService.sizeList.keySet().iterator().next();
        for (String size : ConfigService.sizeList.keySet()) {
            if (size.equals(firstSize)) {
                Path blocked = config.getAvatarPath(location, size);
                Files.createDirectories(blocked);
                Files.writeString(blocked.resolve("prevent-directory-deletion"), "keep");
            } else {
                provider.saveAvatarImage(location, bytes(size), size);
            }
        }
        assertThrows(IOException.class, () -> provider.removeAvatar(location));
        for (String size : ConfigService.sizeList.keySet()) {
            if (!size.equals(firstSize)) {
                assertFalse(Files.exists(config.getAvatarPath(location, size)), "still attempted " + size);
            }
        }
        assertTrue(Files.exists(config.getAvatarPath(location, firstSize).resolve("prevent-directory-deletion")));
    }

    @Test
    void realmRenameChangesOnlyPublicUrl() throws Exception {
        FSAvatarStorageProvider provider = new FSAvatarStorageProvider(config());
        AvatarLocation before = location();
        AvatarLocation after = new AvatarLocation(before.realmId(), "renamed realm", before.userId(), before.avatarId());
        provider.saveAvatarImage(before, bytes("stable"), "lg");
        assertEquals("stable", load(provider, after, "lg"));
        assertEquals("/realms/renamed%20realm/avatar/" + after.avatarId() + "/avatar-lg.png",
                provider.getAvatarURL(after, "lg"));
        provider.removeAvatar(after);
        assertNull(provider.loadAvatarImage(before, "lg"));
    }

    @Test
    void urlsArePureEvenWhenDiskRootIsNotADirectory() throws Exception {
        Path notDirectory = root.resolve("file");
        Files.writeString(notDirectory, "not a directory");
        FSAvatarStorageProvider provider = new FSAvatarStorageProvider(new FSAvatarStorageConfig(
                new MapConfigScope().set("root", notDirectory.toString())
                        .set("default-avatar", "/private/asset.png")));
        AvatarLocation location = location();
        assertEquals("/realms/realm-name/avatar/" + location.avatarId() + "/avatar-%s.png",
                provider.getAvatarURL(location, "%s"));
        assertEquals("/realms/realm-name/avatar/default.png?size=sm",
                provider.getDefaultAvatarURL("realm-name", "sm"));
    }

    @Test
    void symlinkedGenerationCannotEscapeOnReadWriteOrDelete() throws Exception {
        FSAvatarStorageConfig config = config();
        FSAvatarStorageProvider provider = new FSAvatarStorageProvider(config);
        AvatarLocation location = location();
        Path outside = external;
        Files.writeString(outside.resolve("avatar-lg.png"), "private");
        Files.createDirectories(config.getRealmAvatarPath(location.realmId()));
        Files.createSymbolicLink(config.getGenerationPath(location), outside);
        assertThrows(IOException.class, () -> provider.loadAvatarImage(location, "lg"));
        assertThrows(IOException.class, () -> provider.saveAvatarImage(location, bytes("overwrite"), "sm"));
        assertThrows(IOException.class, () -> provider.removeAvatar(location));
        assertEquals("private", Files.readString(outside.resolve("avatar-lg.png")));
        assertFalse(Files.exists(outside.resolve("avatar-sm.png")));
    }

    @Test
    void rejectsSymlinkedDefaultAndIndividualAvatarFile() throws Exception {
        FSAvatarStorageConfig config = config();
        FSAvatarStorageProvider provider = new FSAvatarStorageProvider(config);
        AvatarLocation location = location();
        Path secret = root.resolve("secret");
        Files.writeString(secret, "secret");
        Path avatar = config.getAvatarPath(location, "lg");
        Files.createDirectories(avatar.getParent());
        Files.createSymbolicLink(avatar, secret);
        Path fallback = config.getDefaultAvatarPath(location.realmName(), "lg");
        Files.createDirectories(fallback.getParent());
        Files.createSymbolicLink(fallback, secret);
        assertThrows(IOException.class, () -> provider.loadAvatarImage(location, "lg"));
        assertThrows(IOException.class, () -> provider.loadDefaultAvatar(location.realmName(), "lg"));
        assertThrows(IOException.class, () -> provider.removeAvatar(location));
        assertEquals("secret", Files.readString(secret));
    }

    @Test
    void migrationCopiesExistingSizesAndDefersLegacyRemoval() throws Exception {
        FSAvatarStorageConfig config = config();
        FSAvatarStorageProvider provider = new FSAvatarStorageProvider(config);
        AvatarLocation location = location();
        Path legacy = config.getLegacyAvatarPath(location, "lg");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy, "legacy bytes");

        provider.migrateLegacyAvatar(location);
        assertEquals("legacy bytes", load(provider, location, "lg"));
        assertEquals("legacy bytes", Files.readString(legacy), "copy must survive DB rollback");
        assertNull(provider.loadAvatarImage(location, "sm"));
        provider.migrateLegacyAvatar(location); // Retry after a transaction rollback.
        assertArrayEquals(Files.readAllBytes(legacy), Files.readAllBytes(config.getAvatarPath(location, "lg")));
        provider.removeLegacyAvatar(location); // Simulates successful DB commit callback.
        provider.removeLegacyAvatar(location);
        assertFalse(Files.exists(legacy));
        assertEquals("legacy bytes", load(provider, location, "lg"));
    }

    @Test
    void migrationConflictPreservesBothVersions() throws Exception {
        FSAvatarStorageConfig config = config();
        FSAvatarStorageProvider provider = new FSAvatarStorageProvider(config);
        AvatarLocation location = location();
        Path legacy = config.getLegacyAvatarPath(location, "lg");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy, "legacy");
        provider.saveAvatarImage(location, bytes("existing"), "lg");
        assertThrows(IOException.class, () -> provider.migrateLegacyAvatar(location));
        assertEquals("legacy", Files.readString(legacy));
        assertEquals("existing", load(provider, location, "lg"));
    }

    @Test
    void legacyRealmNameCannotAliasAnotherRealmsVersionedFiles() throws Exception {
        FSAvatarStorageConfig config = config();
        FSAvatarStorageProvider provider = new FSAvatarStorageProvider(config);
        String id = UUID.randomUUID().toString();
        AvatarLocation first = new AvatarLocation("a", "ab", "bc", id);
        AvatarLocation second = new AvatarLocation("ab", "b", "c", id);
        for (AvatarLocation location : new AvatarLocation[]{first, second}) {
            Path legacy = config.getLegacyAvatarPath(location, "lg");
            Files.createDirectories(legacy.getParent());
            Files.writeString(legacy, location.userId());
            provider.migrateLegacyAvatar(location);
        }
        provider.removeLegacyAvatar(first);
        provider.removeLegacyAvatar(second);
        assertEquals("bc", load(provider, first, "lg"));
        assertEquals("c", load(provider, second, "lg"));
    }

    @Test
    void migrationCleanupNeverDeletesConfiguredDefaultAsset() throws Exception {
        FSAvatarStorageConfig config = new FSAvatarStorageConfig(new MapConfigScope()
                .set("root", root.toString()).set("route", "/{realm}/avatar/default.png"));
        FSAvatarStorageProvider provider = new FSAvatarStorageProvider(config);
        AvatarLocation location = location();
        Path asset = config.getDefaultAvatarPath(location.realmName(), "lg");
        Files.createDirectories(asset.getParent());
        Files.writeString(asset, "default");
        provider.migrateLegacyAvatar(location);
        provider.removeLegacyAvatar(location);
        assertEquals("default", Files.readString(asset));
        for (String size : ConfigService.sizeList.keySet()) {
            assertEquals("default", load(provider, location, size));
        }
    }

    @Test
    void orphanCleanupRemovesOnlyOldInactiveSafeGenerations() throws Exception {
        FSAvatarStorageConfig config = config();
        FSAvatarStorageProvider provider = new FSAvatarStorageProvider(config);
        AvatarLocation orphan = location();
        AvatarLocation active = location();
        AvatarLocation recent = location();
        AvatarLocation freshFile = location();
        AvatarLocation unknown = location();
        AvatarLocation symlink = location();
        Instant cutoff = Instant.now().minusSeconds(86400);
        FileTime old = FileTime.from(cutoff.minusSeconds(10));
        for (AvatarLocation location : new AvatarLocation[]{orphan, active, recent, freshFile, unknown, symlink}) {
            provider.saveAvatarImage(location, bytes(location.avatarId()), "lg");
            Files.setLastModifiedTime(config.getAvatarPath(location, "lg"), old);
            Files.setLastModifiedTime(config.getGenerationPath(location), old);
        }
        Files.setLastModifiedTime(config.getGenerationPath(recent), FileTime.from(Instant.now()));
        Files.setLastModifiedTime(config.getAvatarPath(freshFile, "lg"), FileTime.from(Instant.now()));
        Files.writeString(config.getGenerationPath(unknown).resolve("unrelated"), "keep");
        Files.setLastModifiedTime(config.getGenerationPath(unknown), old);
        Path outside = root.resolve("outside");
        Files.writeString(outside, "keep");
        Files.createSymbolicLink(config.getGenerationPath(symlink).resolve("avatar-sm.png"), outside);
        Files.setLastModifiedTime(config.getGenerationPath(symlink), old);
        Path defaultAsset = config.getRealmAvatarPath(orphan.realmId()).resolve("default.png");
        Files.writeString(defaultAsset, "default");
        Files.setLastModifiedTime(defaultAsset, old);

        provider.removeOrphans(orphan.realmId(), Set.of(active.avatarId()), cutoff);

        assertFalse(Files.exists(config.getGenerationPath(orphan)));
        for (AvatarLocation location : new AvatarLocation[]{active, recent, freshFile, unknown, symlink}) {
            assertTrue(Files.exists(config.getAvatarPath(location, "lg")));
        }
        assertEquals("keep", Files.readString(outside));
        assertEquals("default", Files.readString(defaultAsset));
    }
}
