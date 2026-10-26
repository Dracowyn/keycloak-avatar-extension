package cn.isekai.keycloak.avatar.protocol.oidc.mappers;

import cn.isekai.keycloak.avatar.service.AvatarService;
import cn.isekai.keycloak.avatar.spi.ConfigService;
import org.keycloak.models.ClientSessionContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.protocol.oidc.mappers.AbstractOIDCProtocolMapper;
import org.keycloak.protocol.oidc.mappers.OIDCAccessTokenMapper;
import org.keycloak.protocol.oidc.mappers.OIDCAttributeMapperHelper;
import org.keycloak.protocol.oidc.mappers.OIDCIDTokenMapper;
import org.keycloak.protocol.oidc.mappers.UserInfoTokenMapper;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.representations.IDToken;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Resolves committed metadata only; token issuance never probes image storage. */
public class AvatarMapper extends AbstractOIDCProtocolMapper implements OIDCAccessTokenMapper, OIDCIDTokenMapper, UserInfoTokenMapper {
    public static final String PROVIDER_ID = "oidc-avatar-mapper";
    private static final List<ProviderConfigProperty> CONFIG_PROPERTIES = new ArrayList<>();

    static {
        OIDCAttributeMapperHelper.addIncludeInTokensConfig(CONFIG_PROPERTIES, AvatarMapper.class);
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return CONFIG_PROPERTIES;
    }

    @Override
    public String getId() {
        return PROVIDER_ID;
    }

    @Override
    public String getDisplayType() {
        return "User's avatar";
    }

    @Override
    public String getDisplayCategory() {
        return TOKEN_MAPPER_CATEGORY;
    }

    @Override
    public String getHelpText() {
        return "Maps committed avatar metadata to picture and picture_set without accessing image storage.";
    }

    @Override
    protected void setClaim(IDToken token, ProtocolMapperModel mappingModel, UserSessionModel userSession,
                            KeycloakSession session, ClientSessionContext clientSessionCtx) {
        ConfigService config = session.getProvider(ConfigService.class);
        AvatarService service = new AvatarService(session, config);
        AvatarService.Avatar avatar = service.resolve(userSession.getUser());
        String picture = service.url(avatar, config.getDefaultSize());
        if (picture != null) {
            token.getOtherClaims().put("picture", picture);
        }
        if (avatar != null && avatar.storage() != null) {
            Map<String, String> sizes = new HashMap<>();
            ConfigService.sizeList.forEach((name, pixels) -> sizes.put(pixels + "px", service.url(avatar, name)));
            token.getOtherClaims().put("picture_set", sizes);
        }
    }
}
