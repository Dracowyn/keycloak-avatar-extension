package cn.isekai.keycloak.avatar.utils;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.core.CacheControl;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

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

    public static Response responseError(int status, String error) {
        Response.Status responseStatus = Response.Status.fromStatusCode(status);
        if (responseStatus == null) {
            responseStatus = Response.Status.INTERNAL_SERVER_ERROR;
        }
        return responseJson(responseStatus, Map.of("status", responseStatus.getStatusCode(),
                "error", responseStatus.getReasonPhrase(), "errormsg", error));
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

    public static Response responseRedirectTo(String url, int maxAge) {
        CacheControl cacheControl = new CacheControl();
        cacheControl.setMaxAge(Math.max(0, maxAge));
        return Response.status(Response.Status.FOUND).header("Location", url).cacheControl(cacheControl).build();
    }
}
