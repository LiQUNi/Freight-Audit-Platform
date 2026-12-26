package com.example.freightaudit.document;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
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
    public static BigDecimal n(JsonNode node, String key) {
        String value = s(node,key);
        return value.isBlank() ? BigDecimal.ZERO : new BigDecimal(value);
    }
    public static boolean b(JsonNode node, String key) { return "true".equalsIgnoreCase(s(node,key)); }
    public static List<JsonNode> rows(JsonNode array) {
        List<JsonNode> result = new ArrayList<>();
        array.forEach(result::add);
        return result;
    }
    public static ObjectNode object(Object value) { return MAPPER.valueToTree(value); }
}
