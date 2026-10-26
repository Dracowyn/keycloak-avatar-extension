package cn.isekai.keycloak.avatar.storage.fs;

import cn.isekai.keycloak.avatar.spi.ConfigService;
import cn.isekai.keycloak.avatar.storage.AvatarLocation;
import org.keycloak.Config;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

public class FSAvatarStorageConfig {
    private final Path storageRoot;
    private final String pathFormat;
    private final String urlRoot;
    private final String defaultAvatar;

    public FSAvatarStorageConfig(Config.Scope scope) {
        storageRoot = Path.of(scope.get("root", "storage")).toAbsolutePath().normalize();
        pathFormat = scope.get("route", "/{realm}/avatar/{avatar_id}/avatar-{size}.png");
        urlRoot = scope.get("baseurl", "/realms/").replaceAll("/+$", "");
        defaultAvatar = scope.get("default-avatar", "/{realm}/avatar/default.png");
    }

    public Path getStorageRoot() {
        return storageRoot;
    }

    /** Legacy migration route; never used for new generation writes or public URLs. */
    public String getPathFormat() {
        return pathFormat;
    }

    public String getUrlRoot() {
        return urlRoot;
    }

    public String getDefaultAvatar() {
        return defaultAvatar;
    }

    public Path getRealmAvatarPath(String realmId) {
        return storageRoot.resolve(".avatar-versions").resolve(segment(realmId)).resolve("avatar");
    }

    public Path getGenerationPath(AvatarLocation location) {
        return getRealmAvatarPath(location.realmId()).resolve(segment(location.avatarId()));
    }

    public Path getAvatarPath(AvatarLocation location, String size) {
        requireSize(size, false);
        return getGenerationPath(location).resolve("avatar-" + size + ".png");
    }

    public Path getLegacyAvatarPath(AvatarLocation location, String size) {
        requireSize(size, false);
        String route = pathFormat.replace("{realm}", segment(location.realmName()))
                .replace("{avatar_id}", segment(location.avatarId())).replace("{size}", size);
        if (route.contains("{user_id}")) {
            route = route.replace("{user_id}", segment(location.userId()));
        }
        return resolveTemplate(route);
    }

    public Path getDefaultAvatarPath(String realmName, String size) {
        requireSize(size, false);
        return resolveTemplate(defaultAvatar.replace("{realm}", segment(realmName))
                .replace("{user_id}", "").replace("{avatar_id}", "").replace("{size}", size));
    }

    public String getAvatarURL(AvatarLocation location, String size) {
        requireSize(size, true);
        return urlRoot + "/" + encodeSegment(location.realmName()) + "/avatar/"
                + encodeSegment(segment(location.avatarId())) + "/avatar-" + size + ".png";
    }

    public String getDefaultAvatarURL(String realmName, String size) {
        requireSize(size, true);
        return urlRoot + "/" + encodeSegment(realmName) + "/avatar/default.png?size=" + size;
    }

    private Path resolveTemplate(String template) {
        // Leading slashes in legacy templates are relative to the configured root.
        Path path = storageRoot.resolve(template.replaceFirst("^/+", "")).normalize();
        if (!path.startsWith(storageRoot) || path.equals(storageRoot)) {
            throw new IllegalArgumentException("Avatar path escapes storage root: " + template);
        }
        if (path.startsWith(storageRoot.resolve(".avatar-versions"))) {
            throw new IllegalArgumentException("Legacy/default paths cannot use the reserved .avatar-versions namespace");
        }
        return path;
    }

    private static void requireSize(String size, boolean templateAllowed) {
        if (!(templateAllowed && "%s".equals(size))
                && (size == null || !ConfigService.sizeList.containsKey(size))) {
            throw new IllegalArgumentException("Invalid avatar size: " + size);
        }
    }

    private static String segment(String value) {
        if (value == null || value.isEmpty() || value.equals(".") || value.equals("..")
                || value.indexOf('/') >= 0 || value.indexOf('\\') >= 0 || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid avatar path segment");
        }
        return value;
    }

    private static String encodeSegment(String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("Missing avatar URL segment");
        }
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
