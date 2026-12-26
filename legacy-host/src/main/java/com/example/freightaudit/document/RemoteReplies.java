package com.example.freightaudit.document;

import com.example.freightaudit.Json;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** 远程 document 回复到宿主 HTTP 的映射：保留状态码/内容类型，不构造本地候选。 */
@Component
public class RemoteReplies {
    @SuppressWarnings("unchecked")
    public Map<String,Object> object(RemoteDocumentClient.Reply reply){
        requireOk(reply);
        return Json.MAPPER.convertValue(Json.parse(text(reply)),Map.class);
    }
    @SuppressWarnings("unchecked")
    public List<Map<String,Object>> list(RemoteDocumentClient.Reply reply){
        requireOk(reply);
        return Json.MAPPER.convertValue(Json.parse(text(reply)),List.class);
    }
    /** 宿主保留流式响应形态（异步），内容与长度来自 document。 */
    public ResponseEntity<StreamingResponseBody> stream(RemoteDocumentClient.Reply reply){
        requireOk(reply);
        MediaType type;
        try{type=MediaType.parseMediaType(reply.contentType());}
        catch(Exception failure){type=MediaType.APPLICATION_OCTET_STREAM;}
        byte[] body=reply.body();
        return ResponseEntity.status(200).contentType(type).contentLength(body.length)
            .cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff")
            .body(output->output.write(body));
    }
    /** 小原件同步返回字节，保持宿主“小文件同步、20 MiB 流式”的既有行为。 */
    public ResponseEntity<byte[]> bytes(RemoteDocumentClient.Reply reply){
        requireOk(reply);
        MediaType type;
        try{type=MediaType.parseMediaType(reply.contentType());}
        catch(Exception failure){type=MediaType.APPLICATION_OCTET_STREAM;}
        return ResponseEntity.status(200).contentType(type).contentLength(reply.body().length)
            .cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff")
            .body(reply.body());
    }
    public void requireOk(RemoteDocumentClient.Reply reply){        if(reply.status()>=200&&reply.status()<300)return;
        String message="document 拒绝本次操作";
        try{
            var body=Json.parse(text(reply));
            String detail=body.path("message").asText("");
            if(detail.isBlank())detail=body.path("detail").asText("");
            if(detail.isBlank())detail=body.path("code").asText("");
            if(!detail.isBlank())message=detail;
        }catch(RuntimeException ignored){}
        if(reply.status()>=500)throw new RemoteCallException(message);
        throw new RemoteDeniedException(reply.status(),message);
    }
    private static String text(RemoteDocumentClient.Reply reply){
        return new String(reply.body(),StandardCharsets.UTF_8);
    }
}
