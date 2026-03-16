package cn.isekai.keycloak.avatar.spi;

import cn.isekai.keycloak.avatar.storage.AvatarStorageProvider;
import lombok.Getter;
import org.keycloak.Config;
import org.keycloak.models.KeycloakSession;
import org.keycloak.provider.Provider;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;

@Getter
public class ConfigService implements Provider {
    public static Map<String, Integer> sizeList = new HashMap<>() {
        {
            put("xs", 32);
            put("sm", 48);
            put("md", 64);
            put("lg", 128);
            put("xl", 256);
            put("xxl", 512);
        }
    };

    private static final int MAX_AGE = 1800;

    private final int maxAge;
    private final String defaultAvatar;
    private final boolean alwaysRedirect;
    private final String defaultSize;
    private final String publicBaseUrl;

    private final String storageServiceName;

    public ConfigService(Config.Scope scope) {
        this.maxAge = scope.getInt("maxAge", MAX_AGE);
        this.defaultAvatar = scope.get("defaultAvatar", "/");
        this.alwaysRedirect = scope.getBoolean("alwaysRedirect", false);
        this.defaultSize = scope.get("defaultSize", "lg");
        String configuredPublicBaseUrl = scope.get("publicBaseUrl");
        if (configuredPublicBaseUrl == null || configuredPublicBaseUrl.isBlank()) {
            configuredPublicBaseUrl = scope.get("cdnUrl");
        }
        this.publicBaseUrl = configuredPublicBaseUrl;
        this.storageServiceName = scope.get("storageService", "file");
    }

    public AvatarStorageProvider getStorageService(KeycloakSession session) {
        return session.getProvider(AvatarStorageProvider.class, storageServiceName);
    }

    public int getMaxAge() {
        return maxAge;
    }

    public String getDefaultAvatar() {
        return defaultAvatar;
    }

    public boolean isAlwaysRedirect() {
        return alwaysRedirect;
    }

    public String getDefaultSize() {
        return defaultSize;
    }

    public String getPublicBaseUrl() {
        return publicBaseUrl;
    }

    public String getStorageServiceName() {
        return storageServiceName;
    }

    public String toExternalUrl(KeycloakSession session, String pathOrUrl) {
        if (pathOrUrl == null || pathOrUrl.isBlank()) {
            return null;
        }

        if (pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://")) {
            if (publicBaseUrl == null || publicBaseUrl.isBlank()) {
                return pathOrUrl;
            }

            URI sourceUri = URI.create(pathOrUrl);
            StringBuilder relativePath = new StringBuilder();
            if (sourceUri.getRawPath() != null && !sourceUri.getRawPath().isBlank()) {
                relativePath.append(sourceUri.getRawPath());
            }
            if (sourceUri.getRawQuery() != null && !sourceUri.getRawQuery().isBlank()) {
                relativePath.append('?').append(sourceUri.getRawQuery());
            }
            if (sourceUri.getRawFragment() != null && !sourceUri.getRawFragment().isBlank()) {
                relativePath.append('#').append(sourceUri.getRawFragment());
            }
            return joinBaseUrl(publicBaseUrl, relativePath.toString());
        }

        if (publicBaseUrl != null && !publicBaseUrl.isBlank()) {
            return joinBaseUrl(publicBaseUrl, pathOrUrl);
        }

        return joinBaseUrl(session.getContext().getUri().getBaseUri().toString(), pathOrUrl);
    }

    private String joinBaseUrl(String baseUrl, String path) {
        String cleanBaseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        String cleanPath = path.startsWith("/") ? path : "/" + path;
        return cleanBaseUrl + cleanPath;
    }

    @Override
    public void close() {

    }
}
