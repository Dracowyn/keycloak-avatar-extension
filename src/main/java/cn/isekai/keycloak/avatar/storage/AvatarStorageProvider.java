package cn.isekai.keycloak.avatar.storage;

import org.keycloak.provider.Provider;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.Set;

/** Storage operations only; image processing, transactions and HTTP belong to callers. */
public interface AvatarStorageProvider extends Provider {
    /** Atomically publishes a new size without replacing existing bytes. The caller owns input. */
    void saveAvatarImage(AvatarLocation location, InputStream input, String size) throws IOException;

    /** Returns null when absent. The caller closes the returned stream. */
    InputStream loadAvatarImage(AvatarLocation location, String size) throws IOException;

    /** Idempotent; attempts every size even if an individual deletion fails. */
    void removeAvatar(AvatarLocation location) throws IOException;

    /** Pure URL construction; size may be the literal "%s" template. */
    String getAvatarURL(AvatarLocation location, String size);

    InputStream loadDefaultAvatar(String realmName, String size) throws IOException;

    /** Pure URL construction; no asset existence check. */
    String getDefaultAvatarURL(String realmName, String size);

    /** Copies legacy files without removing originals; missing sizes are tolerated. */
    void migrateLegacyAvatar(AvatarLocation location) throws IOException;

    /** Called only after migration has committed. */
    void removeLegacyAvatar(AvatarLocation location) throws IOException;

    /** Removes only inactive, old generation directories from the new layout. */
    void removeOrphans(String realmId, Set<String> activeAvatarIds, Instant olderThan) throws IOException;
}
