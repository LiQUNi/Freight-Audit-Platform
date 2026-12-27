package com.example.freightaudit.audit.reconciliation;

import com.example.freightaudit.audit.Json;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Explicit wire schema. It contains neither authorization nor source facts. */
public record ReconciliationMessage(UUID eventId,UUID dispatchId,UUID runId,long generation,int schemaVersion) {
    private static final Set<String> FIELDS=Set.of("eventId","dispatchId","runId","generation","schemaVersion");
    public ReconciliationMessage {
        if(eventId==null||dispatchId==null||runId==null||generation<1||schemaVersion!=1)
            throw new IllegalArgumentException("消息标识或版本无效");
    }
    public byte[] bytes(){return Json.write(this).getBytes(StandardCharsets.UTF_8);}
    public static ReconciliationMessage parse(byte[] bytes){
        if(bytes==null||bytes.length==0||bytes.length>4096)throw new IllegalArgumentException("消息大小无效");
        try{
            // Duplicate keys, trailing JSON and scalar coercion are rejected too.
            var reader=Json.MAPPER.reader().with(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
            com.fasterxml.jackson.databind.JsonNode n=reader.readTree(bytes);
            if(!n.isObject()||n.size()!=5)throw new IllegalArgumentException();
            var names=new HashSet<String>();n.fieldNames().forEachRemaining(names::add);
            if(!names.equals(FIELDS)||!n.get("generation").isIntegralNumber()||!n.get("generation").canConvertToLong()
                ||!n.get("schemaVersion").isIntegralNumber()||!n.get("schemaVersion").canConvertToInt())throw new IllegalArgumentException();
            return new ReconciliationMessage(uuid(n.get("eventId")),uuid(n.get("dispatchId")),uuid(n.get("runId")),
                n.get("generation").longValue(),n.get("schemaVersion").intValue());
        }catch(Exception rejected){throw new IllegalArgumentException("消息字段或版本无效");}
    }
    private static UUID uuid(com.fasterxml.jackson.databind.JsonNode n){
        if(!n.isTextual())throw new IllegalArgumentException();
        UUID id=UUID.fromString(n.textValue());
        if(!id.toString().equals(n.textValue()))throw new IllegalArgumentException();
        return id;
    }
}
