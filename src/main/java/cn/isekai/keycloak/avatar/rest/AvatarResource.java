package cn.isekai.keycloak.avatar.rest;

import cn.isekai.keycloak.avatar.service.AvatarService;
import cn.isekai.keycloak.avatar.spi.ConfigService;
import cn.isekai.keycloak.avatar.storage.AvatarCropParams;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import org.jboss.logging.Logger;
import org.keycloak.http.FormPartValue;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.representations.AccessToken;
import org.keycloak.services.managers.AppAuthManager;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.services.resources.admin.AdminAuth;
import org.keycloak.services.resources.admin.fgap.AdminPermissions;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Date;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static cn.isekai.keycloak.avatar.utils.ResUtils.*;

public class AvatarResource {
    private static final Logger logger = Logger.getLogger(AvatarResource.class);
    private static final Pattern AVATAR_ID_PATTERN = Pattern.compile("^[0-9a-fA-F-]+$");
    private static final AppAuthManager APP_AUTH_MANAGER = new AppAuthManager();
    protected KeycloakSession session;
    private ConfigService config;
    private AvatarService avatars;

    /** Required by RESTEasy/Quarkus resource discovery. */
    public AvatarResource() { }

    public AvatarResource(KeycloakSession session, ConfigService config) {
        this.session = session;
        this.config = config;
        this.avatars = new AvatarService(session, config);
    }

    private static AuthenticationManager.AuthResult checkUserAuthentication(KeycloakSession session) {
        RealmModel realm = session.getContext().getRealm();
        AuthenticationManager.AuthResult auth = APP_AUTH_MANAGER.authenticateIdentityCookie(session, realm);
        return auth == null ? checkBearerAuthentication(session) : auth;
    }

    /** Writes never use ambient cookies: accepting them would expose these endpoints to CSRF. */
    private static AuthenticationManager.AuthResult checkBearerAuthentication(KeycloakSession session) {
        return new AppAuthManager.BearerTokenAuthenticator(session).authenticate();
    }

    /**
     * Current-user writes: bearer only (see above), and the token's azp must be an allowed write client, so other
     * clients in the realm cannot change the user's avatar with a token issued to them. Audience and role checks
     * cannot tell clients apart: on Keycloak 26.8.2 a new full-scope client's token carries aud=account and
     * manage-account just like account-console's. Admin writes use canManageUsers() and are not subject to this list.
     */
    private AuthenticationManager.AuthResult checkUserWriteAuthentication() {
        AuthenticationManager.AuthResult auth = checkBearerAuthentication(session);
        if (auth == null || isAllowedWriteClient(auth.token(), config.getAllowedWriteClients())) {
            return auth;
        }
        logger.debugf("Rejected current-user avatar write for user %s: token azp %s is not an allowed write client",
                auth.user().getId(), auth.token().getIssuedFor());
        return null;
    }

    static boolean isAllowedWriteClient(AccessToken token, Set<String> allowedClients) {
        String azp = token.getIssuedFor();
        // Immutable sets throw on contains(null), and a token without azp is never allowed.
        return azp != null && allowedClients.contains(azp);
    }

    private boolean canManageUsers() {
        AuthenticationManager.AuthResult result = checkBearerAuthentication(session);
        if (result == null) {
            return false;
        }
        AdminAuth auth = new AdminAuth(session.getContext().getRealm(), result.token(), result.user(),
                session.getContext().getClient());
        return AdminPermissions.evaluator(session, auth.getRealm(), auth).users().canManage();
    }

    static boolean isValidAvatarId(String avatarId) {
        return avatarId != null && !avatarId.isEmpty() && avatarId.length() <= 64
                && AVATAR_ID_PATTERN.matcher(avatarId).matches();
    }

    public Response getUserAvatar(UserModel user, String size, boolean isJson) {
        if (user == null) {
            return responseNotFound(isJson);
        }
        size = config.normalizeSize(size);
        AvatarService.Avatar avatar = avatars.resolve(user);
        if (avatar == null) {
            return getDefaultAvatar(size, isJson ? "json" : "raw");
        }
        String url = avatars.url(avatar, size);
        if (isJson) {
            if (url == null) {
                return responseNotFound(true);
            }
            Map<String, Object> result = new HashMap<>();
            result.put("status", 1);
            result.put("avatar", url);
            String template = avatars.template(avatar);
            if (template != null) {
                result.put("avatar_tpl", template);
                result.put("provided_size", ConfigService.sizeList);
            }
            return responseJson(result);
        }
        if (config.isAlwaysRedirect() || avatar.storage() == null) {
            return url == null ? responseNotFound(false) : responseRedirectTo(url, maxAge());
        }
        return serveAvatar(avatar, size, false);
    }

    public Response uploadUserAvatar(UserModel user) {
        if (user == null) {
            return responseNotFound(true);
        }
        try {
            MultivaluedMap<String, FormPartValue> form = session.getContext().getHttpRequest().getMultiPartFormParameters();
            FormPartValue image = form == null ? null : form.getFirst("image");
            if (image == null) {
                return responseBadRequest(true);
            }
            FormPartValue crop = form.getFirst("crop");
            AvatarCropParams cropParams = crop == null ? null : new AvatarCropParams(crop.asString());
            try (InputStream input = image.asInputStream()) {
                AvatarService.Avatar avatar = avatars.upload(user, input, cropParams);
                return responseJson(Map.of("status", 1, "avatar", avatars.url(avatar, config.getDefaultSize()),
                        "avatarId", avatar.location().avatarId()));
            }
        } catch (IllegalArgumentException ex) {
            return responseBadRequest(true);
        } catch (WebApplicationException ex) {
            return responseError(ex.getResponse().getStatus(), "avatarUploadRejected");
        } catch (Exception ex) {
            if (session.getTransactionManager().isActive()) {
                session.getTransactionManager().setRollbackOnly();
            }
            logger.error("Cannot save avatar", ex);
            return responseInternalServerError(true);
        }
    }

    @GET
    @Path("/by-username/{username}")
    public Response getUserAvatarByUserName(@PathParam("username") String userName,
                                            @QueryParam("size") String size, @QueryParam("format") String format) {
        return getUserAvatar(session.users().getUserByUsername(session.getContext().getRealm(), userName),
                size, "json".equals(format));
    }

    @POST
    @Path("/by-username/{username}")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response uploadUserAvatarByUserName(@PathParam("username") String userName) {
        if (!canManageUsers()) {
            return responseNotAuthorized(true);
        }
        return uploadUserAvatar(session.users().getUserByUsername(session.getContext().getRealm(), userName));
    }

    @GET
    @Path("/{avatar_id}/avatar-{size}.png")
    public Response getAvatarByAvatarId(@PathParam("avatar_id") String avatarId, @PathParam("size") String size) {
        if (!isValidAvatarId(avatarId) || !ConfigService.sizeList.containsKey(size)) {
            return responseNotFound(false);
        }
        AvatarService.Avatar avatar = avatars.resolve(avatarId);
        // Never expose uncommitted, replaced, orphaned, or deleted-user generations by filename alone.
        if (avatar == null) {
            return responseNotFound(false);
        }
        if (avatar.storage() == null) {
            // Stored fallback URLs may point to this exact canonical endpoint.
            // Metadata reads can advertise a fallback; the content endpoint cannot redirect to itself.
            return responseError(503, "avatarStorageUnavailable");
        }
        // Direct content must not redirect to itself when alwaysRedirect is enabled.
        return serveAvatar(avatar, size, true);
    }

    @GET
    @Path("/by-userid/{user_id}")
    public Response getUserAvatarById(@PathParam("user_id") String userId,
                                      @QueryParam("size") String size, @QueryParam("format") String format) {
        return getUserAvatar(session.users().getUserById(session.getContext().getRealm(), userId), size,
                "json".equals(format));
    }

    @POST
    @Path("/by-userid/{user_id}")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response uploadUserAvatarById(@PathParam("user_id") String userId) {
        if (!canManageUsers()) {
            return responseNotAuthorized(true);
        }
        return uploadUserAvatar(session.users().getUserById(session.getContext().getRealm(), userId));
    }

    @DELETE
    @Path("/by-userid/{user_id}")
    public Response deleteUserAvatar(@PathParam("user_id") String userId) {
        if (!canManageUsers()) {
            return responseNotAuthorized(true);
        }
        UserModel user = session.users().getUserById(session.getContext().getRealm(), userId);
        if (user == null) {
            return responseNotFound(true);
        }
        try {
            avatars.delete(user);
            return responseJson(Map.of("status", 1));
        } catch (WebApplicationException ex) {
            return responseError(ex.getResponse().getStatus(), "avatarDeleteRejected");
        } catch (Exception ex) {
            logger.error("Cannot delete avatar", ex);
            return responseInternalServerError(true);
        }
    }

    @GET
    @Path("")
    public Response getCurrentUserAvatar(@QueryParam("size") String size, @QueryParam("format") String format) {
        Response response;
        try {
            AuthenticationManager.AuthResult auth = checkUserAuthentication(session);
            response = auth == null ? ("json".equals(format) ? responseNotAuthorized(true) : getDefaultAvatar(size, format))
                    : getUserAvatar(auth.user(), size, "json".equals(format));
        } catch (WebApplicationException ex) {
            response = responseError(ex.getResponse().getStatus(), "avatarReadRejected");
        } catch (Exception ex) {
            logger.error("Cannot read current user avatar", ex);
            response = responseInternalServerError("json".equals(format));
        }
        CacheControl cache = new CacheControl();
        cache.setPrivate(true);
        cache.setNoStore(true);
        cache.setNoCache(true);
        return Response.fromResponse(response).cacheControl(cache).header("Vary", "Cookie, Authorization").build();
    }

    @POST
    @Path("")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response uploadCurrentUserAvatarImage() {
        AuthenticationManager.AuthResult auth = checkUserWriteAuthentication();
        return auth == null ? responseNotAuthorized(true) : uploadUserAvatar(auth.user());
    }

    @GET
    @Path("/default")
    public Response getDefaultAvatar(@QueryParam("size") String size, @QueryParam("format") String format) {
        size = config.normalizeSize(size);
        boolean json = "json".equals(format);
        if (json) {
            String url = avatars.defaultUrl(size);
            return url == null ? responseNotFound(true) : responseJson(Map.of("status", 1, "avatar", url));
        }
        if (config.isAlwaysRedirect()) {
            try (InputStream input = avatars.openDefault(size)) {
                String url = input == null ? avatars.defaultFallbackUrl() : avatars.defaultUrl(size);
                return url == null ? responseNotFound(false) : responseRedirectTo(url, maxAge());
            } catch (IOException ex) {
                logger.error("Cannot read default avatar", ex);
                return responseInternalServerError(false);
            }
        }
        return getDefaultAvatarFile(size);
    }

    /** Canonical asset endpoint always serves bytes, avoiding a redirect loop with /default. */
    @GET
    @Path("/default.png")
    public Response getDefaultAvatarFile(@QueryParam("size") String size) {
        try (InputStream input = avatars.openDefault(config.normalizeSize(size))) {
            if (input == null) {
                String fallback = avatars.defaultFallbackUrl();
                return config.isAlwaysRedirect() && fallback != null
                        ? responseRedirectTo(fallback, maxAge()) : responseNotFound(false);
            }
            byte[] bytes = input.readAllBytes();
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            CacheControl cache = publicCache();
            Response.ResponseBuilder builder = matchesIfNoneMatch(header("If-None-Match"), digest)
                    ? Response.notModified() : Response.ok(bytes, "image/png");
            return builder.tag(digest).cacheControl(cache).build();
        } catch (IOException | NoSuchAlgorithmException ex) {
            logger.error("Cannot read default avatar", ex);
            return responseInternalServerError(false);
        }
    }

    private Response serveAvatar(AvatarService.Avatar avatar, String size, boolean immutableUrl) {
        try {
            InputStream input = avatar.storage().loadAvatarImage(avatar.location(), size);
            if (input == null) {
                return responseNotFound(false);
            }
            String etag = avatar.location().avatarId() + "-" + size;
            Date modified = Date.from(avatar.entity().getUpdateAt().toInstant(ZoneOffset.UTC));
            String ifNoneMatch = header("If-None-Match");
            // HTTP dates cannot distinguish replacements within one second on a mutable user URL.
            boolean notModified = ifNoneMatch != null ? matchesIfNoneMatch(ifNoneMatch, etag)
                    : immutableUrl && notModifiedSince(header("If-Modified-Since"), modified);
            if (notModified) {
                input.close();
                return Response.notModified(etag).lastModified(modified).cacheControl(publicCache()).build();
            }
            try {
                return Response.ok(input, "image/png").tag(etag).lastModified(modified).cacheControl(publicCache()).build();
            } catch (RuntimeException ex) {
                input.close();
                throw ex;
            }
        } catch (IOException ex) {
            logger.error("Cannot read avatar", ex);
            return responseInternalServerError(false);
        }
    }

    private String header(String name) {
        HttpHeaders headers = session.getContext().getRequestHeaders();
        return headers == null ? null : headers.getHeaderString(name);
    }

    private int maxAge() {
        return Math.max(0, config.getMaxAge());
    }

    private CacheControl publicCache() {
        CacheControl cache = new CacheControl();
        cache.setMaxAge(maxAge());
        return cache;
    }

    private static boolean matchesIfNoneMatch(String header, String etag) {
        if (header == null) {
            return false;
        }
        for (String candidate : header.split(",")) {
            candidate = candidate.trim();
            if (candidate.startsWith("W/")) {
                candidate = candidate.substring(2);
            }
            if ("*".equals(candidate) || ("\"" + etag + "\"").equals(candidate)) {
                return true;
            }
        }
        return false;
    }

    private static boolean notModifiedSince(String header, Date modified) {
        if (header == null) {
            return false;
        }
        try {
            return modified.getTime() / 1000 <= ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().getEpochSecond();
        } catch (DateTimeParseException ex) {
            return false;
        }
    }
}
