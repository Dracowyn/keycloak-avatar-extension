package cn.isekai.keycloak.avatar.storage.fs;

import cn.isekai.keycloak.avatar.spi.ConfigService;
import cn.isekai.keycloak.avatar.utils.ResUtils;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.CacheControl;
import jakarta.ws.rs.core.Response;
import org.apache.http.client.utils.DateUtils;
import org.jboss.logging.Logger;
import org.keycloak.models.KeycloakSession;

import java.io.File;
import java.util.Date;

@Path("/avatar-file")
public class FSAvatarResource {
    private static final Logger logger = Logger.getLogger(FSAvatarResource.class);

    public static final int MAX_AGE = 86400;
    public static String DEFAULT_SIZE = "lg";

    protected KeycloakSession session;
    private FSAvatarStorageConfig fsConfig;

    /**
     * to fix "Unsatisfied dependency" problem on quarkus
     */
    public FSAvatarResource() {

    }

    public FSAvatarResource(KeycloakSession session,
                            ConfigService config,
                            FSAvatarStorageProvider fsProvider) {
        this.session = session;
        this.fsConfig = fsProvider.getConfig();

        DEFAULT_SIZE = config.getDefaultSize();
    }

    @GET
    @Path("/{path:.*\\.png$}")
    public Response getUserAvatarStaticById(@PathParam("path") String path,
                                            @HeaderParam("if-none-match") String ifNoneMatch,
                                            @HeaderParam("if-modified-since") String ifModifiedSince) {
        String realmName = session.getContext().getRealm().getName();
        String rootPath = fsConfig.getStorageRoot();
        java.nio.file.Path avatarBasePath = java.nio.file.Path.of(rootPath, realmName, "avatar").toAbsolutePath().normalize();
        java.nio.file.Path requestedPath = avatarBasePath.resolve(path).normalize();
        if (!requestedPath.startsWith(avatarBasePath)) {
            return ResUtils.responseNotFound(false);
        }

        File staticFile = requestedPath.toFile();
        if (!staticFile.exists()) {
            return ResUtils.responseNotFound(false);
        }

        if (!staticFile.canRead()) {
            return ResUtils.responseNotAuthorized(false);
        }

        Date lastModified = new Date(staticFile.lastModified());
        long fileSize = staticFile.length();
        String eTag = ResUtils.md5(String.format("%d%d", lastModified.getTime(), fileSize));

        boolean shouldReturnContent = true;
        if (ifModifiedSince != null) {
            Date clientLastModified = DateUtils.parseDate(ifModifiedSince);
            if (clientLastModified != null) {
                long clientLastModifiedTime = clientLastModified.getTime() / 1000;
                long lastModifiedTime = lastModified.getTime() / 1000;
                if (clientLastModifiedTime >= lastModifiedTime) {
                    shouldReturnContent = false;
                }
            }
        }

        if (ifNoneMatch != null && ifNoneMatch.equals(eTag)) {
            shouldReturnContent = false;
        }

        if (ifModifiedSince == null && ifNoneMatch == null) {
            shouldReturnContent = true;
        }

        if (!shouldReturnContent) {
            return Response
                    .status(Response.Status.NOT_MODIFIED)
                    .type("image/png")
                    .header("E-Tag", eTag)
                    .lastModified(lastModified)
                    .build();
        }

        try {
            CacheControl cc = new CacheControl();
            cc.setMaxAge(Math.max(0, session.getProvider(ConfigService.class).getMaxAge()));
            cc.setPrivate(true);

            return Response
                    .status(Response.Status.OK)
                    .cacheControl(cc)
                    .lastModified(lastModified)
                    .header("E-Tag", eTag)
                    .type("image/png")
                    .entity(staticFile)
                    .build();
        } catch (Exception e) {
            logger.error("Cannot load file", e);
        }
        return ResUtils.responseInternalServerError(false);
    }
}
