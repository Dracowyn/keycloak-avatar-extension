package cn.isekai.keycloak.avatar.spi;

import cn.isekai.keycloak.avatar.storage.AvatarStorageProvider;
import org.jboss.logging.Logger;
import org.keycloak.Config;
import org.keycloak.models.KeycloakSession;
import org.keycloak.provider.Provider;

import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Semaphore;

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
    private final int maxUploadBytes;
    private final long maxImagePixels;
    private final int maxConcurrentUploads;
    private final Semaphore uploadPermits;

    private final String storageServiceName;

    public ConfigService(Config.Scope scope) {
        this.maxAge = scope.getInt("maxAge", MAX_AGE);
        if (maxAge < 0) {
            throw new IllegalArgumentException("maxAge must not be negative");
        }
        this.defaultAvatar = scope.get("defaultAvatar", "/");
        this.alwaysRedirect = scope.getBoolean("alwaysRedirect", false);
        this.defaultSize = scope.get("defaultSize", "lg").trim().toLowerCase(Locale.ROOT);
        if (!sizeList.containsKey(defaultSize)) {
            throw new IllegalArgumentException("defaultSize must be one of " + sizeList.keySet());
        }
        this.maxUploadBytes = scope.getInt("maxUploadBytes", 5 * 1024 * 1024);
        if (maxUploadBytes <= 0 || maxUploadBytes == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("maxUploadBytes must be between 1 and " + (Integer.MAX_VALUE - 1));
        }
        this.maxImagePixels = scope.getLong("maxImagePixels", 16_777_216L);
        if (maxImagePixels <= 0) {
            throw new IllegalArgumentException("maxImagePixels must be positive");
        }
        this.maxConcurrentUploads = scope.getInt("maxConcurrentUploads", 2);
        if (maxConcurrentUploads <= 0) {
            throw new IllegalArgumentException("maxConcurrentUploads must be positive");
        }
        this.uploadPermits = new Semaphore(maxConcurrentUploads);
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

    public String normalizeSize(String size) {
        if (size == null) {
            return defaultSize;
        }
        String normalized = size.trim().toLowerCase(Locale.ROOT);
        return sizeList.containsKey(normalized) ? normalized : defaultSize;
    }

    public int getMaxUploadBytes() {
        return maxUploadBytes;
    }

    public long getMaxImagePixels() {
        return maxImagePixels;
    }

    public int getMaxConcurrentUploads() {
        return maxConcurrentUploads;
    }

    public boolean tryAcquireUpload() {
        return uploadPermits.tryAcquire();
    }

    public void releaseUpload() {
        uploadPermits.release();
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
