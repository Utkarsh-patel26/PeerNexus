package com.example.jtorrent.web;

import com.example.jtorrent.util.Json;
import java.util.Map;

public final class JsonResponse {

    private JsonResponse() {
    }

    public static String success(Object data) {
        return toJson(Map.of("success", true, "data", data));
    }

    public static String error(String message) {
        return toJson(Map.of("success", false, "error", message));
    }

    /**
     * Read a request body.
     *
     * @param json the body; null or blank means no parameters
     * @return the object's members
     * @throws com.example.jtorrent.util.JsonException if the body is malformed or not an object
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parse(String json) {
        if (json == null || json.isBlank()) {
            return new java.util.HashMap<>();
        }
        Object parsed = Json.parse(json);
        if (!(parsed instanceof Map)) {
            throw new com.example.jtorrent.util.JsonException("The request body must be a JSON object");
        }
        return (Map<String, Object>) parsed;
    }

    public static String toJson(Object obj) {
        return Json.write(obj);
    }
}
