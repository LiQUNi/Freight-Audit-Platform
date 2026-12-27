package com.example.freightaudit.document.domain;

import com.example.freightaudit.document.Json;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * ExtractionReady outbox 发布器：把已提交的候选交接投递到宿主 inbox。
 * 只有宿主确认消费（含幂等重复确认）才推进 handoff_status=DELIVERED；
 * 失败保留 FAILED 并重试，任务本身仍是 READY，不重做解析、不重复扣额度。
 */
@Component
public class DocumentEventPublisher {
    private static final Logger log=LoggerFactory.getLogger(DocumentEventPublisher.class);
    private final JdbcTemplate jdbc;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final String hostUrl;
    private final byte[] secret;
    private final boolean enabled;
    public DocumentEventPublisher(JdbcTemplate jdbc,@Value("${document.host.url:}") String hostUrl,
            @Value("${document.internal.secret:}") String secret,
            @Value("${document.handoff.enabled:true}") boolean enabled,
            @Value("${document.bootstrap-only:false}") boolean bootstrap){
        this.jdbc=jdbc;this.hostUrl=hostUrl==null?"":hostUrl.replaceAll("/+$","");
        this.secret=secret.getBytes(StandardCharsets.UTF_8);this.enabled=enabled&&!bootstrap;
    }
    public boolean configured(){return enabled&&!hostUrl.isBlank()&&secret.length>=16;}

    @Scheduled(fixedDelayString="${document.handoff-ms:1000}")
    public void poll(){
        if(!configured())return;
        try{flush();}catch(Exception failure){log.warn("文档交接发布未完成：{}",failure.toString());}
    }
    /** 同步提取在提交后立即交付一次：成功则宿主马上可见；失败保留 outbox 由轮询重试。 */
    public boolean publishNow(UUID eventId){
        if(!configured())return false;
        var rows=jdbc.queryForList("select * from document_outbox_event(?)",eventId);
        if(rows.isEmpty())return false;
        var row=rows.getFirst();
        try{
            if(((java.sql.Timestamp)row.get("published_at"))!=null)return true;
            Publish result=publish(eventId,row);
            if(result.delivered()){
                jdbc.queryForObject("select document_outbox_delivered(?)",Boolean.class,eventId);
                return true;
            }
            jdbc.queryForObject("select document_outbox_failed(?,?)",Boolean.class,eventId,result.error());
            return false;
        }catch(Exception failure){
            log.warn("交接事件{}即时交付失败：{}",eventId,failure.toString());
            try{jdbc.queryForObject("select document_outbox_failed(?,?)",Boolean.class,eventId,failure.toString());}
            catch(Exception ignored){}
            return false;
        }
    }
    /** 返回本次成功推进 DELIVERED 的事件数；测试与运维可显式触发。 */
    public int flush(){
        if(!configured())return 0;
        List<Map<String,Object>> rows=jdbc.queryForList("select * from document_outbox_pending(20)");
        int delivered=0;
        for(var row:rows){
            UUID eventId=(UUID)row.get("event_id");
            try{
                Publish result=publish(eventId,row);
                if(result.delivered()){
                    jdbc.queryForObject("select document_outbox_delivered(?)",Boolean.class,eventId);
                    delivered++;
                }else{
                    jdbc.queryForObject("select document_outbox_failed(?,?)",Boolean.class,eventId,result.error());
                }
            }catch(Exception failure){
                log.warn("交接事件{}发布失败：{}",eventId,failure.toString());
                try{jdbc.queryForObject("select document_outbox_failed(?,?)",Boolean.class,eventId,failure.toString());}
                catch(Exception ignored){}
            }
        }
        return delivered;
    }

    private record Publish(boolean delivered,String error){}

    private Publish publish(UUID eventId,Map<String,Object> row){
        String body=Json.write(event(eventId,row));
        String signature=hmac(body.getBytes(StandardCharsets.UTF_8));
        var request=HttpRequest.newBuilder(URI.create(hostUrl+"/internal/document-events"))
            .timeout(Duration.ofSeconds(10)).header("Content-Type","application/json")
            .header("X-Document-Signature",signature)
            .POST(HttpRequest.BodyPublishers.ofString(body,StandardCharsets.UTF_8));
        HttpResponse<String> response;
        try{response=http.send(request.build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));}
        catch(java.io.IOException failure){
            return new Publish(false,"HOST_UNAVAILABLE");
        }catch(InterruptedException failure){
            Thread.currentThread().interrupt();
            return new Publish(false,"INTERRUPTED");
        }
        if(response.statusCode()>=200&&response.statusCode()<300){
            String status;
            try{status=Json.parse(response.body()).path("status").asText("");}
            catch(RuntimeException failure){status="";}
            if("CONSUMED".equals(status)||"DUPLICATE".equals(status))return new Publish(true,"");
            return new Publish(false,"UNEXPECTED_ACK:"+response.statusCode());
        }
        String reason;
        try{reason=Json.parse(response.body()).path("reasonCode").asText("");}
        catch(RuntimeException failure){reason="";}
        return new Publish(false,"HOST_"+response.statusCode()+(reason.isBlank()?"":":"+reason));
    }
    private Map<String,Object> event(UUID eventId,Map<String,Object> row){
        var event=new LinkedHashMap<String,Object>();
        event.put("eventId",eventId.toString());
        event.put("eventType",row.get("event_type"));
        event.put("schemaVersion","1.0");
        event.put("producer","document");
        event.put("occurredAt",DateTimeFormatter.ISO_INSTANT.format(((java.sql.Timestamp)row.get("created_at")).toInstant()));
        event.put("aggregateId",((UUID)row.get("aggregate_id")).toString());
        event.put("aggregateVersion",row.get("aggregate_version"));
        event.put("space",row.get("space"));
        event.put("correlationId",eventId.toString());
        event.put("payload",Json.parse((String)row.get("payload")));
        return event;
    }
    private String hmac(byte[] body){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body));
        }catch(Exception failure){throw new IllegalStateException("无法计算事件签名",failure);}
    }
    static String sha256(byte[] body){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));}
        catch(Exception failure){throw new IllegalStateException("无法计算摘要",failure);}
    }
}
