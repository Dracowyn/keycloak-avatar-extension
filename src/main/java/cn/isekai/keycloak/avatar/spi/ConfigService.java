package cn.isekai.keycloak.avatar.spi;

import cn.isekai.keycloak.avatar.storage.AvatarStorageProvider;
import org.jboss.logging.Logger;
import org.keycloak.Config;
import org.keycloak.models.KeycloakSession;
import org.keycloak.provider.Provider;

import java.net.URI;
import java.util.Map;

public class ConfigService implements Provider {
    private static final Logger logger = Logger.getLogger(ConfigService.class);

    public static final Map<String, Integer> sizeList = Map.of(
            "xs", 32,
            "sm", 48,
            "md", 64,
            "lg", 128,
            "xl", 256,
            "xxl", 512
    );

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

            try {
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
            } catch (IllegalArgumentException ex) {
                logger.warn("Cannot parse avatar URL '" + pathOrUrl + "', returning it unchanged", ex);
                return pathOrUrl;
            }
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
