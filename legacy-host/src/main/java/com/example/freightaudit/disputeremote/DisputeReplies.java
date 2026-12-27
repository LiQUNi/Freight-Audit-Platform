package com.example.freightaudit.disputeremote;

import com.example.freightaudit.Json;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 远程 dispute 回复到宿主 JSON 的映射：保留状态码与中文提示，不构造本地事实。 */
@Component
public class DisputeReplies {
    @SuppressWarnings("unchecked")
    public Map<String,Object> object(DisputeServiceClient.Reply reply){
        requireOk(reply);
        return Json.MAPPER.convertValue(Json.parse(text(reply)),Map.class);
    }
    @SuppressWarnings("unchecked")
    public List<Map<String,Object>> list(DisputeServiceClient.Reply reply){
        requireOk(reply);
        return Json.MAPPER.convertValue(Json.parse(text(reply)),List.class);
    }
    public void done(DisputeServiceClient.Reply reply){requireOk(reply);}
    public void requireOk(DisputeServiceClient.Reply reply){
        if(reply.status()>=200&&reply.status()<300)return;
        String message="dispute 拒绝本次操作";
        try{
            var body=Json.parse(text(reply));
            String detail=body.path("message").asText("");
            if(detail.isBlank())detail=body.path("detail").asText("");
            if(detail.isBlank())detail=body.path("code").asText("");
            if(!detail.isBlank())message=detail;
        }catch(RuntimeException ignored){
            // 非 JSON 错误体保留默认提示
        }
        if(reply.status()>=500)throw new DisputeUnavailableException(message);
        throw new DisputeDeniedException(reply.status(),message);
    }
    private static String text(DisputeServiceClient.Reply reply){
        return new String(reply.body(),StandardCharsets.UTF_8);
    }
}
