package com.example.freightaudit.identity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.util.ArrayList;
import java.util.List;

public final class Json {
    public static final ObjectMapper MAPPER = new ObjectMapper().disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);
    private Json() {}
    public static JsonNode parse(String text) {
        try { return MAPPER.readTree(text); }
        catch (Exception e) { throw new IllegalArgumentException("JSON 格式错误", e); }
    }
    public static String write(Object value) {
        try { return MAPPER.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalArgumentException("无法序列化结果", e); }
    }
    public static String s(JsonNode node, String key) { return node.path(key).asText(""); }
    public static List<JsonNode> rows(JsonNode array) {
        List<JsonNode> result = new ArrayList<>();
        array.forEach(result::add);
        return result;
    }
}
