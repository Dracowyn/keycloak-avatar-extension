package cn.isekai.keycloak.avatar.storage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public class AvatarCropParams {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    int x;
    int y;
    int size;

    public AvatarCropParams(String paramStr) {
        if (paramStr == null || paramStr.isBlank()) {
            throw new IllegalArgumentException("Crop parameter is empty");
        }

        String trimmed = paramStr.trim();
        if (trimmed.startsWith("{")) {
            parseJson(trimmed);
        } else {
            parseCsv(trimmed);
        }

        if (size <= 0 || x < 0 || y < 0) {
            throw new IllegalArgumentException("Crop parameter is invalid");
        }
    }

    public int getX() {
        return x;
    }

    public int getY() {
        return y;
    }

    public int getSize() {
        return size;
    }

    private void parseCsv(String paramStr) {
        String[] paramStrList = paramStr.split(",");
        if (paramStrList.length < 3) {
            throw new IllegalArgumentException("Crop parameter must contain x,y,size");
        }
        this.x = Integer.parseInt(paramStrList[0].trim());
        this.y = Integer.parseInt(paramStrList[1].trim());
        this.size = Integer.parseInt(paramStrList[2].trim());
    }

    private void parseJson(String paramStr) {
        try {
            JsonNode root = OBJECT_MAPPER.readTree(paramStr);
            this.x = root.path("x").asInt(-1);
            this.y = root.path("y").asInt(-1);
            this.size = root.path("size").asInt(-1);
        } catch (Exception e) {
            throw new IllegalArgumentException("Crop parameter is not valid JSON", e);
        }
    }
}
