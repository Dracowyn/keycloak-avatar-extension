package cn.isekai.keycloak.avatar.utils;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.core.CacheControl;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

public class ResUtils {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public static Response responseJson(Map<String, Object> entity) {
        return responseJson(Response.Status.OK, entity);
    }

    public static Response responseJson(Response.Status status, Map<String, Object> entity) {
        CacheControl cacheControl = new CacheControl();
        cacheControl.setNoCache(true);
        try {
            String jsonStr = OBJECT_MAPPER.writeValueAsString(entity);
            return Response.status(status).entity(jsonStr).cacheControl(cacheControl).type(MediaType.APPLICATION_JSON).build();
        } catch (JsonProcessingException e) {
            return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
                    .entity("{\"status\":500,\"error\":\"internal server error\"}")
                    .cacheControl(cacheControl)
                    .type(MediaType.APPLICATION_JSON)
                    .build();
        }
    }

    public static Response responseBadRequest(boolean isJson) {
        CacheControl cacheControl = new CacheControl();
        cacheControl.setNoCache(true);
        if (isJson) {
            Map<String, Object> res = new HashMap<>();

            res.put("status", 400);
            res.put("error", "bad request");
            res.put("errormsg", "httpBadRequest");

            return responseJson(Response.Status.BAD_REQUEST, res);
        } else {
            return Response.status(Response.Status.BAD_REQUEST).cacheControl(cacheControl).entity("400 - Bad request").build();
        }
    }

    public static Response responseInternalServerError(boolean isJson) {
        CacheControl cacheControl = new CacheControl();
        cacheControl.setNoCache(true);
        if (isJson) {
            Map<String, Object> res = new HashMap<>();

            res.put("status", 500);
            res.put("error", "internal server error");
            res.put("errormsg", "httpInternalServerError");

            return responseJson(Response.Status.INTERNAL_SERVER_ERROR, res);
        } else {
            return Response.status(Response.Status.INTERNAL_SERVER_ERROR).cacheControl(cacheControl).entity("500 - Internal Server Error").build();
        }
    }

    public static Response responseNotAuthorized(boolean isJson) {
        CacheControl cacheControl = new CacheControl();
        cacheControl.setNoCache(true);
        if (isJson) {
            Map<String, Object> res = new HashMap<>();

            res.put("status", 403);
            res.put("error", "access denied");
            res.put("errormsg", "accessDenied");

            return responseJson(Response.Status.FORBIDDEN, res);
        } else {
            return Response.status(Response.Status.FORBIDDEN).cacheControl(cacheControl).entity("403 - Access denied").build();
        }
    }

    public static Response responseNotFound(boolean isJson) {
        CacheControl cacheControl = new CacheControl();
        cacheControl.setNoCache(true);
        if (isJson) {
            Map<String, Object> res = new HashMap<>();

            res.put("status", 404);
            res.put("error", "resource not found");
            res.put("errormsg", "avatarNotFound");

            return responseJson(Response.Status.NOT_FOUND, res);
        } else {
            return Response.status(Response.Status.NOT_FOUND).cacheControl(cacheControl).entity("404 - Resource not found").build();
        }
    }

    public static Response responseRedirectTo(String url) {
        return Response.status(Response.Status.FOUND).header("Location", url).build();
    }

    public static Response responseRedirectTo(String url, int maxAge) {
        CacheControl cacheControl = new CacheControl();
        cacheControl.setMaxAge(Math.max(0, maxAge));
        return Response.status(Response.Status.FOUND).header("Location", url).cacheControl(cacheControl).build();
    }

    public static String bin2hex(byte[] input) {
        BigInteger bigInt = new BigInteger(1, input);
        StringBuilder hashText = new StringBuilder(bigInt.toString(16));
        while (hashText.length() < 32) {
            hashText.insert(0, "0");
        }
        return hashText.toString();
    }

    public static String md5(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            md.update(input.getBytes(StandardCharsets.UTF_8));
            return bin2hex(md.digest());
        } catch (Exception e) {
            return null;
        }
    }
}
