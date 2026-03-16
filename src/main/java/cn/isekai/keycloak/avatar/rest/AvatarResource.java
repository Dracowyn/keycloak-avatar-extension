package cn.isekai.keycloak.avatar.rest;

import cn.isekai.keycloak.avatar.jpa.UserAvatarEntity;
import cn.isekai.keycloak.avatar.spi.ConfigService;
import cn.isekai.keycloak.avatar.storage.AvatarCropParams;
import cn.isekai.keycloak.avatar.storage.AvatarStorageProvider;
import cn.isekai.keycloak.avatar.utils.ResUtils;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import org.jboss.logging.Logger;
import org.keycloak.http.FormPartValue;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.services.managers.AppAuthManager;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.services.resources.admin.AdminAuth;
import org.keycloak.services.resources.admin.fgap.AdminPermissionEvaluator;
import org.keycloak.services.resources.admin.fgap.AdminPermissions;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import static cn.isekai.keycloak.avatar.utils.ResUtils.*;


public class AvatarResource {
    private static final Logger logger = Logger.getLogger(AvatarResource.class);

    public static final String STATE_CHECKER_ATTRIBUTE = "state_checker";
    public static final String STATE_CHECKER_PARAMETER = "stateChecker";

    public static String DEFAULT_SIZE = "lg";
    protected static final String RESPONSE_FORMAT_PARAMETER = "image";
    protected static final String AVATAR_IMAGE_PARAMETER = "image";
    protected static final String AVATAR_CROP_PARAMETER = "crop";

    private static final AppAuthManager APP_AUTH_MANAGER = new AppAuthManager();
    private AdminPermissionEvaluator realmAuth;

    protected KeycloakSession session;
    private ConfigService config;

    /**
     * to fix "Unsatisfied dependency" problem on quarkus
     */
    public AvatarResource() {

    }

    public AvatarResource(KeycloakSession session, ConfigService config) {
        this.session = session;
        this.config = config;

        DEFAULT_SIZE = config.getDefaultSize();
    }

    public AvatarStorageProvider getAvatarStorageProvider() {
        return this.config.getStorageService(this.session);
    }

    public String generateAvatarId(String realmId, String userId) {
        String hash = ResUtils.md5(realmId + userId);
        if (hash == null) {
            return userId;
        } else {
            return String.format("%s-%s-%s-%s",
                    hash.substring(0, 8), hash.substring(8, 16), hash.substring(16, 24), hash.substring(24, 32));
        }
    }

    private static AuthenticationManager.AuthResult checkUserAuthentication(KeycloakSession session) {
        RealmModel realm = session.getContext().getRealm();
        AuthenticationManager.AuthResult authResult = APP_AUTH_MANAGER.authenticateIdentityCookie(session, realm);
        if (authResult == null) {
            authResult = new AppAuthManager.BearerTokenAuthenticator(session).authenticate();
        }
        return authResult;
    }

    private static AdminAuth checkAdminAuthentication(KeycloakSession session) {
        AuthenticationManager.AuthResult authResult = checkUserAuthentication(session);
        if (authResult != null) {
            return new AdminAuth(session.getContext().getRealm(), authResult.token(), authResult.user(),
                    session.getContext().getClient());
        } else {
            return null;
        }
    }

    private static ByteArrayInputStream convertImage(InputStream inputStream) {
        try {
            BufferedImage bufferedImage = ImageIO.read(inputStream);
            if (bufferedImage == null) {
                throw new BadRequestException("Uploaded file is not a supported image");
            }
            ByteArrayOutputStream byteArrayOut = new ByteArrayOutputStream();
            ImageIO.write(bufferedImage, "png", byteArrayOut);
            return new ByteArrayInputStream(byteArrayOut.toByteArray());
        } catch (BadRequestException e) {
            throw e;
        } catch (IOException e) {
            throw new InternalServerErrorException(e);
        }
    }

    private int getMaxAge() {
        return Math.max(0, config.getMaxAge());
    }

    public Response getUserAvatar(UserModel user, String size, boolean isJson) {
        if (size == null) {
            size = config.getDefaultSize();
        }
        if (user == null) {
            return responseNotFound(isJson);
        }

        if (!ConfigService.sizeList.containsKey(size)) {
            size = config.getDefaultSize();
        }

        String realmId = session.getContext().getRealm().getId();
        String realmName = session.getContext().getRealm().getName();
        UserAvatarEntity userAvatar = UserAvatarEntity.findByUserId(session, user.getId());
        String avatarId;
        AvatarStorageProvider storageProvider = getAvatarStorageProvider();
        if (userAvatar != null) {
            avatarId = userAvatar.getAvatarId();
            boolean tryFallback = false;
            if (userAvatar.getStorage() == null || userAvatar.getStorage().isBlank()) {
                tryFallback = true;
            } else if (!Objects.equals(userAvatar.getStorage(), config.getStorageServiceName())) {
                storageProvider = session.getProvider(AvatarStorageProvider.class, userAvatar.getStorage());

                if (storageProvider == null) {
                    tryFallback = true;
                }
            }

            if (tryFallback) {
                if (userAvatar.getFallbackURL() == null || userAvatar.getFallbackURL().isBlank()) {
                    logger.error("Cannot find storage provider: " + userAvatar.getStorage());
                    return responseInternalServerError(isJson);
                }

                return responseRedirectTo(userAvatar.getFallbackURL());
            }
        } else {
            avatarId = generateAvatarId(realmId, user.getId());
        }

        if (isJson) {
            String avatarUrl = config.toExternalUrl(session, storageProvider
                    .getAvatarURL(realmName, user.getId(), avatarId, size, false));
            String avatarTpl = config.toExternalUrl(session, storageProvider.getAvatarURLTemplate(realmName, user.getId(), avatarId));

            if (avatarUrl != null) {
                Map<String, Object> res = new HashMap<>();
                res.put("status", 1);
                res.put("avatar", avatarUrl);
                res.put("avatar_tpl", avatarTpl);
                res.put("provided_size", ConfigService.sizeList);

                return responseJson(res);
            }
        } else {
            if (config.isAlwaysRedirect()) {
                String avatarUrl = storageProvider
                        .getAvatarURL(realmName, user.getId(), avatarId, size, true);
                if (avatarUrl == null && config.getDefaultAvatar() != null) {
                    return responseRedirectTo(config.getDefaultAvatar());
                }
                if (avatarUrl != null) {
                    return responseRedirectTo(avatarUrl);
                }
            } else {
                try {
                    InputStream stream = storageProvider
                            .loadAvatarImage(realmName, user.getId(), avatarId, size, true);
                    CacheControl cacheControl = new CacheControl();
                    cacheControl.setMaxAge(getMaxAge());
                    if (stream != null) {
                        return Response.ok(stream).type("image/png").cacheControl(cacheControl).build();
                    } else {
                        return responseNotFound(false);
                    }
                } catch (Exception e) {
                    logger.error("Get avatar error", e);
                }
            }
        }
        return responseNotFound(isJson);
    }

    public Response uploadUserAvatar(UserModel user) {
        if (user == null) {
            return Response.status(404).build();
        }
        MultivaluedMap<String, FormPartValue> input = session.getContext().getHttpRequest().getMultiPartFormParameters();
        if (input == null || !input.containsKey(AVATAR_IMAGE_PARAMETER)) {
            return responseBadRequest(true);
        }

        String realmId = session.getContext().getRealm().getId();
        String realmName = session.getContext().getRealm().getName();
        String userId = user.getId();

        String avatarId = generateAvatarId(realmId, userId);
        try {
            AvatarCropParams cropParams = null;
            if (input.containsKey(AVATAR_CROP_PARAMETER)) {
                String cropParamStr = input.getFirst(AVATAR_CROP_PARAMETER).asString();
                cropParams = new AvatarCropParams(cropParamStr);
            }
            ByteArrayInputStream byteArrayIn;
            try (InputStream imageInputStream = input.getFirst(AVATAR_IMAGE_PARAMETER).asInputStream()) {
                byteArrayIn = convertImage(imageInputStream);
            }
            AvatarStorageProvider storageProvider = getAvatarStorageProvider();
            if (storageProvider == null) {
                logger.error("Cannot save avatar because no storage provider is configured");
                return responseInternalServerError(true);
            }

            boolean saved = storageProvider.saveOriginalAvatarImage(realmName, user.getId(), avatarId, byteArrayIn, cropParams,
                    ConfigService.sizeList);
            if (!saved) {
                logger.error("Storage provider failed to save avatar for user " + userId);
                return responseInternalServerError(true);
            }

            // save avatar info to database
            String avatarUrl = config.toExternalUrl(session, storageProvider.getAvatarURL(realmName, user.getId(), avatarId, config.getDefaultSize(), false));
            if (avatarUrl == null) {
                logger.error("Storage provider returned null avatar URL after saving avatar for user " + userId);
                storageProvider.removeAvatar(realmName, userId, avatarId, ConfigService.sizeList.keySet());
                return responseInternalServerError(true);
            }
            LocalDateTime modifiedTime = LocalDateTime.now();
            String eTag = ResUtils.md5(String.valueOf(modifiedTime));

            UserAvatarEntity userAvatar = new UserAvatarEntity();
            userAvatar.setUserId(userId);
            userAvatar.setAvatarId(avatarId);
            userAvatar.setUpdateAt(modifiedTime);
            userAvatar.setStorage(config.getStorageServiceName());
            userAvatar.setETag(eTag);
            userAvatar.setFallbackURL(avatarUrl);
            UserAvatarEntity.save(session, userAvatar);

            try {
                user.setSingleAttribute("avatarId", avatarId);
                user.setSingleAttribute("avatar", avatarUrl);
            } catch (Exception ex) { // user attributes can only accept 255 chars
                user.setSingleAttribute("avatar", "provided");
            }

            Map<String, Object> res = new HashMap<>();
            res.put("status", 1);
            res.put("avatar", avatarUrl);
            res.put("avatarId", avatarId);
            return responseJson(res);
        } catch (IllegalArgumentException | BadRequestException ex) {
            logger.warn("Invalid avatar upload request", ex);
            return responseBadRequest(true);
        } catch (Exception ex) {
            logger.error("Cannot save avatar", ex);
            return responseInternalServerError(true);
        }
    }

    /**
     * Get user avatar by username.
     *
     * @param userName the username of the user whose avatar is being requested
     * @param size     the size of the avatar, can be "sm", "md", "lg", "xl", or "xxl"
     * @param format   the format of the response, can be "json" or null
     * @return Response containing the user avatar image or an error message
     */
    @GET
    @Path("/by-username/{username}")
    public Response getUserAvatarByUserName(@PathParam("username") String userName,
                                            @QueryParam("size") String size,
                                            @QueryParam("format") String format) {
        UserModel user = session.users().getUserByUsername(session.getContext().getRealm(), userName);
        boolean isJson = "json".equals(format);
        if (isJson && user == null) {
            return responseNotFound(true);
        }
        return getUserAvatar(user, size, isJson);
    }

    /**
     * Upload user avatar by username.
     * This method allows users to upload an avatar image for a user identified by their username.
     *
     * @param userName the username of the user whose avatar is being uploaded
     * @return Response containing the status of the upload operation
     */
    @POST
    @Path("/by-username/{username}")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response uploadUserAvatarByUserName(@PathParam("username") String userName) {
        AdminAuth auth = checkAdminAuthentication(session);
        if (auth == null) {
            return responseNotAuthorized(true);
        }

        realmAuth = AdminPermissions.evaluator(session, auth.getRealm(), auth);
        if (cannotManageUsers(realmAuth)) {
            return responseNotAuthorized(true);
        }

        UserModel user = session.users().getUserByUsername(session.getContext().getRealm(), userName);
        if (user == null) {
            return responseNotFound(true);
        }
        return uploadUserAvatar(user);
    }

    /**
     * Get user avatar by avatar ID.
     *
     * @param avatarId avatar ID
     * @param size     size of the avatar, can be "sm", "md", "lg", "xl", or "xxl"
     * @return Response containing the user avatar image or an error message
     */
    @GET
    @Path("/{avatar_id}/avatar-{size}.png")
    public Response getAvatarByAvatarId(@PathParam("avatar_id") String avatarId,
                                        @PathParam("size") String size) {
        String realmName = this.session.getContext().getRealm().getName();
        CacheControl cacheControl = new CacheControl();
        cacheControl.setMaxAge(getMaxAge());
        try {
            AvatarStorageProvider storageProvider = getAvatarStorageProvider();
            InputStream stream = storageProvider
                    .loadAvatarImage(realmName, "Not used", avatarId, size, true);
            if (stream != null) {
                return Response.ok(stream).type("image/png").cacheControl(cacheControl).build();
            } else {
                return responseNotFound(false);
            }
        } catch (Exception e) {
            logger.error("Get avatar error", e);
        }
        return responseNotAuthorized(true);
    }

    /**
     * Get user avatar by user ID.
     *
     * @param userId user ID
     * @param size   size of the avatar, can be null
     * @param format format of the response, can be "json" or null
     * @return Response containing the user avatar or an error message
     */
    @GET
    @Path("/by-userid/{user_id}")
    public Response getUserAvatarById(@PathParam("user_id") String userId,
                                      @QueryParam("size") String size,
                                      @QueryParam("format") String format) {
        boolean isJson = "json".equals(format);
        UserModel user = session.users().getUserById(session.getContext().getRealm(), userId);
        if (isJson && user == null) {
            return responseNotFound(true);
        }
        return getUserAvatar(user, size, isJson);
    }

    /**
     * Upload user avatar by user ID.
     *
     * @param userId user ID
     * @return Response containing the status of the upload operation
     */
    @POST
    @Path("/by-userid/{user_id}")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response uploadUserAvatarById(@PathParam("user_id") String userId) {
        AdminAuth auth = checkAdminAuthentication(session);
        if (auth == null) {
            return responseNotAuthorized(true);
        }

        realmAuth = AdminPermissions.evaluator(session, auth.getRealm(), auth);
        if (cannotManageUsers(realmAuth)) {
            return responseNotAuthorized(true);
        }

        UserModel user = session.users().getUserById(session.getContext().getRealm(), userId);
        if (user == null) {
            return responseNotFound(true);
        }
        return uploadUserAvatar(user);
    }

    @DELETE
    @Path("/by-userid/{user_id}")
    public Response deleteUserAvatar(@PathParam("user_id") String userId) {
        UserModel user = session.users().getUserById(session.getContext().getRealm(), userId);
        CacheControl cacheControl = new CacheControl();
        cacheControl.setNoCache(true);
        if (user == null) {
            return responseNotFound(true);
        }

        AdminAuth auth = checkAdminAuthentication(session);
        if (auth == null) {
            return responseNotAuthorized(true);
        }

        realmAuth = AdminPermissions.evaluator(session, auth.getRealm(), auth);
        if (cannotManageUsers(realmAuth)) {
            return responseNotAuthorized(true);
        }

        String realmId = session.getContext().getRealm().getId();
        String realmName = session.getContext().getRealm().getName();
        UserAvatarEntity userAvatar = UserAvatarEntity.findByUserId(session, userId);
        String avatarId;
        AvatarStorageProvider storageProvider = getAvatarStorageProvider();
        if (userAvatar != null) {
            avatarId = userAvatar.getAvatarId();
            if (userAvatar.getStorage() != null && !userAvatar.getStorage().isBlank() &&
                    !Objects.equals(userAvatar.getStorage(), config.getStorageServiceName())) {
                storageProvider = session.getProvider(AvatarStorageProvider.class, userAvatar.getStorage());

                if (storageProvider == null) {
                    logger.error("Cannot find storage provider: " + userAvatar.getStorage());
                    return responseInternalServerError(true);
                }
            }
        } else {
            avatarId = generateAvatarId(realmId, userId);
        }

        if (storageProvider.removeAvatar(realmName, userId, avatarId, ConfigService.sizeList.keySet())) {
            UserAvatarEntity.deleteByUserId(session, userId);
            user.removeAttribute("avatar");
            user.removeAttribute("avatarId");
            return Response.ok().type(MediaType.APPLICATION_JSON).cacheControl(cacheControl).build();
        }
        return responseInternalServerError(true);
    }

    @GET
    @Path("")
    public Response getCurrentUserAvatar(@QueryParam("size") String size,
                                         @QueryParam("format") String format) {
        boolean isJson = "json".equals(format);
        if (size == null) {
            size = config.getDefaultSize();
        }

        AuthenticationManager.AuthResult auth = checkUserAuthentication(session);
        if (auth == null) {
            if (isJson) {
                return responseNotAuthorized(true);
            } else {
                return getDefaultAvatar(size, format);
            }
        }

        return getUserAvatar(auth.user(), size, isJson);
    }

    @POST
    @Path("")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response uploadCurrentUserAvatarImage(@Context UriInfo uriInfo) {
        AuthenticationManager.AuthResult auth = checkUserAuthentication(session);
        if (auth == null) {
            return responseNotAuthorized(true);
        }

        UserModel user = auth.user();
        if (user == null) {
            return responseNotFound(true);
        }

        return uploadUserAvatar(user);
    }

    @GET
    @Path("/default")
    public Response getDefaultAvatar(@QueryParam("size") String size, @QueryParam("format") String format) {
        if (size == null) {
            size = config.getDefaultSize();
        }
        boolean isJson = "json".equals(format);
        String realmName = session.getContext().getRealm().getName();

        if (isJson) {
            String defaultAvatar = config.toExternalUrl(session, getAvatarStorageProvider().getAvatarURL(realmName, "", "", size, true));
            if (defaultAvatar != null) {
                Map<String, Object> res = new HashMap<>();
                res.put("status", 1);
                res.put("avatar", defaultAvatar);
                return responseJson(res);
            }
        } else {
            if (config.isAlwaysRedirect()) {
                if (config.getDefaultAvatar() != null) {
                    String defaultAvatar = getAvatarStorageProvider().getAvatarURL(realmName, "", "", size, true);
                    if (defaultAvatar != null) {
                        return responseRedirectTo(defaultAvatar);
                    }
                }
            } else {
                try {
                    InputStream stream = getAvatarStorageProvider().
                            loadAvatarImage(realmName, "", "", size, true);
                    CacheControl cacheControl = new CacheControl();
                    cacheControl.setMaxAge(getMaxAge());
                    if (stream == null) {
                        return responseNotFound(false);
                    }
                    return Response.ok(stream).type("image/png").cacheControl(cacheControl).build();
                } catch (Exception e) {
                    logger.error("Get avatar error", e);
                }
            }
        }
        return responseNotFound(isJson);
    }

    private boolean isValidStateChecker() {
        try {
            MultivaluedMap<String, FormPartValue> input = session.getContext().getHttpRequest().getMultiPartFormParameters();
            String actualStateChecker = null;
            if (input.containsKey(STATE_CHECKER_PARAMETER)) {
                actualStateChecker = input.getFirst(STATE_CHECKER_PARAMETER).asString();
            }
            String requiredStateChecker = (String) session.getAttribute(STATE_CHECKER_ATTRIBUTE);

            return Objects.equals(requiredStateChecker, actualStateChecker);
        } catch (Exception ex) {
            return false;
        }
    }

    private static boolean cannotManageUsers(AdminPermissionEvaluator realmAuth) {
        return !realmAuth.users().canManage();
    }

    @Path("")
    public Object getProviderResource() {
        AvatarStorageProvider sp = getAvatarStorageProvider();
        if (sp == null) {
            return responseNotFound(false);
        }

        Object res = sp.getResource();
        if (res == null) {
            return responseNotFound(false);
        }
        return res;
    }
}
