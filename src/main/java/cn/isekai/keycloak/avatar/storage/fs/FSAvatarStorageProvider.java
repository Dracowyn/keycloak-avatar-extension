package cn.isekai.keycloak.avatar.storage.fs;

import cn.isekai.keycloak.avatar.spi.ConfigService;
import cn.isekai.keycloak.avatar.storage.AvatarLocation;
import cn.isekai.keycloak.avatar.storage.AvatarStorageProvider;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

public class FSAvatarStorageProvider implements AvatarStorageProvider {
    private static final Pattern GENERATION_ID = Pattern.compile(
            "(?:[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{8}){3}|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})");
    private final FSAvatarStorageConfig config;

    public FSAvatarStorageProvider(FSAvatarStorageConfig config) {
        this.config = config;
    }

    @Override
    public void saveAvatarImage(AvatarLocation location, InputStream input, String size) throws IOException {
        if (input == null) {
            throw new IllegalArgumentException("Avatar input must not be null");
        }
        publish(config.getAvatarPath(location, size), input);
    }

    private void publish(Path destination, InputStream input) throws IOException {
        checkContained(destination);
        Path directory = destination.getParent();
        Files.createDirectories(directory);
        checkContained(destination);
        Path temporary = Files.createTempFile(directory, ".avatar-", ".tmp");
        try {
            try (OutputStream output = Files.newOutputStream(temporary, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
                input.transferTo(output);
            }
            checkContained(destination);
            // ATOMIC_MOVE may replace existing targets even without REPLACE_EXISTING.
            // A same-filesystem hard link publishes the completed inode atomically and
            // fails if the target exists. Never fall back to a partial/overwriting copy.
            try {
                Files.createLink(destination, temporary);
            } catch (UnsupportedOperationException unsupported) {
                throw new IOException("Avatar storage requires same-filesystem hard-link support: " + directory,
                        unsupported);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override
    public InputStream loadAvatarImage(AvatarLocation location, String size) throws IOException {
        return open(config.getAvatarPath(location, size));
    }

    @Override
    public InputStream loadDefaultAvatar(String realmName, String size) throws IOException {
        return open(config.getDefaultAvatarPath(realmName, size));
    }

    private InputStream open(Path path) throws IOException {
        checkContained(path);
        try {
            if (!Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isRegularFile()) {
                throw new IOException("Avatar is not a regular file: " + path);
            }
            return Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    @Override
    public String getAvatarURL(AvatarLocation location, String size) {
        return config.getAvatarURL(location, size);
    }

    @Override
    public String getDefaultAvatarURL(String realmName, String size) {
        return config.getDefaultAvatarURL(realmName, size);
    }

    @Override
    public void removeAvatar(AvatarLocation location) throws IOException {
        IOException failure = null;
        for (String size : ConfigService.sizeList.keySet()) {
            try {
                delete(config.getAvatarPath(location, size));
            } catch (IOException e) {
                failure = collect(failure, e);
            }
        }
        try {
            delete(config.getGenerationPath(location));
        } catch (IOException e) {
            failure = collect(failure, e);
        }
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public void migrateLegacyAvatar(AvatarLocation location) throws IOException {
        for (String size : ConfigService.sizeList.keySet()) {
            Path legacy = config.getLegacyAvatarPath(location, size);
            Path destination = config.getAvatarPath(location, size);
            try (InputStream input = open(legacy)) {
                if (input == null || legacy.equals(destination)) {
                    continue;
                }
                try {
                    publish(destination, input);
                } catch (FileAlreadyExistsException existing) {
                    // A prior startup transaction may have rolled back after copying.
                    // Only identical bytes are safe to reuse; never overwrite a generation.
                    checkContained(destination);
                    if (!Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS)
                            || Files.mismatch(legacy, destination) != -1) {
                        throw new IOException("Legacy migration conflicts with existing avatar: " + destination,
                                existing);
                    }
                }
            }
        }
    }

    @Override
    public void removeLegacyAvatar(AvatarLocation location) throws IOException {
        Set<Path> protectedPaths = new HashSet<>();
        for (String size : ConfigService.sizeList.keySet()) {
            protectedPaths.add(config.getAvatarPath(location, size));
            protectedPaths.add(config.getDefaultAvatarPath(location.realmName(), size));
        }
        IOException failure = null;
        for (String size : ConfigService.sizeList.keySet()) {
            Path legacy = config.getLegacyAvatarPath(location, size);
            if (protectedPaths.contains(legacy)) {
                continue;
            }
            try {
                delete(legacy);
            } catch (IOException e) {
                failure = collect(failure, e);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public void removeOrphans(String realmId, Set<String> activeAvatarIds, Instant olderThan) throws IOException {
        Path base = config.getRealmAvatarPath(realmId);
        checkContained(base);
        IOException failure = null;
        try (DirectoryStream<Path> generations = Files.newDirectoryStream(base)) {
            for (Path generation : generations) {
                String avatarId = generation.getFileName().toString();
                if (!GENERATION_ID.matcher(avatarId).matches() || activeAvatarIds.contains(avatarId)
                        || !Files.isDirectory(generation, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                try {
                    reapGeneration(generation, olderThan);
                } catch (IOException e) {
                    failure = collect(failure, e);
                }
            }
        } catch (NoSuchFileException missing) {
            return;
        }
        if (failure != null) {
            throw failure;
        }
    }

    private void reapGeneration(Path generation, Instant olderThan) throws IOException {
        checkContained(generation);
        if (!Files.getLastModifiedTime(generation, LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(olderThan)) {
            return;
        }
        // Only our own flat generation layout is eligible; never recursively traverse
        // legacy/default directories, unknown entries or symbolic links.
        try (DirectoryStream<Path> files = Files.newDirectoryStream(generation)) {
            for (Path file : files) {
                BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class,
                        LinkOption.NOFOLLOW_LINKS);
                if (!attributes.isRegularFile() || !isGenerationFile(file.getFileName().toString())
                        || !attributes.lastModifiedTime().toInstant().isBefore(olderThan)) {
                    return;
                }
            }
        }
        IOException failure = null;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(generation)) {
            for (Path file : files) {
                try {
                    delete(file);
                } catch (IOException e) {
                    failure = collect(failure, e);
                }
            }
        }
        try {
            delete(generation);
        } catch (IOException e) {
            failure = collect(failure, e);
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static boolean isGenerationFile(String name) {
        if (name.startsWith(".avatar-") && name.endsWith(".tmp")) {
            return true;
        }
        if (!name.startsWith("avatar-") || !name.endsWith(".png")) {
            return false;
        }
        return ConfigService.sizeList.containsKey(name.substring(7, name.length() - 4));
    }

    private void delete(Path path) throws IOException {
        checkContained(path);
        Files.deleteIfExists(path);
    }

    private void checkContained(Path path) throws IOException {
        Path root = config.getStorageRoot();
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) {
            throw new IOException("Avatar path escapes storage root: " + path);
        }
        Path current = root;
        checkNotSymlink(current);
        for (Path segment : root.relativize(normalized)) {
            current = current.resolve(segment);
            checkNotSymlink(current);
        }
    }

    private static void checkNotSymlink(Path path) throws IOException {
        try {
            if (Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isSymbolicLink()) {
                throw new IOException("Symbolic links are not allowed in avatar storage: " + path);
            }
        } catch (NoSuchFileException missing) {
            // Missing paths are valid for creation and idempotent deletion.
        }
    }

    private static IOException collect(IOException failure, IOException next) {
        if (failure == null) {
            return next;
        }
        failure.addSuppressed(next);
        return failure;
    }

    @Override
    public void close() {
    }
}
