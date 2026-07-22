package cn.isekai.keycloak.avatar.storage.fs;

import cn.isekai.keycloak.avatar.spi.ConfigService;
import cn.isekai.keycloak.avatar.utils.ResUtils;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.CacheControl;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.EntityTag;
import jakarta.ws.rs.core.Request;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;
import org.keycloak.models.KeycloakSession;

import java.io.File;
import java.util.Date;

@Path("/avatar-file")
public class FSAvatarResource {
    private static final Logger logger = Logger.getLogger(FSAvatarResource.class);

    protected KeycloakSession session;
    private FSAvatarStorageConfig fsConfig;

    /**
     * to fix "Unsatisfied dependency" problem on quarkus
     */
    public FSAvatarResource() {

    }

    public FSAvatarResource(KeycloakSession session,
                            FSAvatarStorageProvider fsProvider) {
        this.session = session;
        this.fsConfig = fsProvider.getConfig();
    }

    @GET
    @Path("/{path:.*\\.png$}")
    public Response getUserAvatarStaticById(@PathParam("path") String path,
                                            @Context Request request) {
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

        // Truncate to seconds: HTTP date headers only have second precision, so
        // comparing against a millisecond-precision value would always evaluate
        // as "modified" and defeat conditional requests.
        Date lastModified = new Date(staticFile.lastModified() / 1000 * 1000);
        long fileSize = staticFile.length();
        String eTag = ResUtils.md5(String.format("%d%d", lastModified.getTime(), fileSize));
        EntityTag entityTag = new EntityTag(eTag);

        CacheControl cc = new CacheControl();
        cc.setMaxAge(Math.max(0, session.getProvider(ConfigService.class).getMaxAge()));
        cc.setPrivate(true);

        Response.ResponseBuilder preconditionBuilder = request.evaluatePreconditions(lastModified, entityTag);
        if (preconditionBuilder != null) {
            return preconditionBuilder.cacheControl(cc).tag(entityTag).lastModified(lastModified).build();
        }

        try {
            return Response
                    .status(Response.Status.OK)
                    .cacheControl(cc)
                    .lastModified(lastModified)
                    .tag(entityTag)
                    .type("image/png")
                    .entity(staticFile)
                    .build();
        } catch (Exception e) {
            logger.error("Cannot load file", e);
        }
        return ResUtils.responseInternalServerError(false);
    }
}
