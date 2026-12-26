package com.example.freightaudit.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

public final class Json {
    public static final ObjectMapper MAPPER=new ObjectMapper().disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);
    private Json() {}
    public static JsonNode parse(String text){
        try{return MAPPER.readTree(text);}
        catch(Exception failure){throw new IllegalArgumentException("JSON 格式错误",failure);}
    }
    public static String write(Object value){
        try{return MAPPER.writeValueAsString(value);}
        catch(Exception failure){throw new IllegalArgumentException("无法序列化结果",failure);}
    }
}
