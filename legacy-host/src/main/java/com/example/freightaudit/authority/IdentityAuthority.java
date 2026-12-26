package com.example.freightaudit.authority;

import com.example.freightaudit.Json;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * V3-03-C：过渡 authority 端点改为转发 identity 服务（契约 identity-directory-and-session §6）。
 * `/internal/identity/verify` 路径与字段不变，document 只需把 DOCUMENT_AUTHORITY_URL 指向 identity；
 * 宿主不再自行裁决动作或读取身份表，不可达按 503 关闭。
 */
@Component
public class IdentityAuthority {
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final String baseUrl;
    private final Duration timeout;
    public IdentityAuthority(@Value("${audit.identity.base-url:}") String baseUrl,
            @Value("${audit.identity.timeout-ms:3000}") long timeoutMs){
        this.baseUrl=baseUrl==null?"":baseUrl.replaceAll("/+$","");
        this.timeout=Duration.ofMillis(Math.min(Math.max(timeoutMs,200),3000));
    }

    /** 原样转发已签名信封；identity 的 ALLOW/DENY 语义与状态码保持不变。 */
    public Map<String,Object> verify(String body){
        if(baseUrl.isBlank())throw new InternalCallException(503,"IDENTITY_UNAVAILABLE","identity 未配置，已关闭内部复核");
        HttpRequest request=HttpRequest.newBuilder(URI.create(baseUrl+"/internal/identity/verify")).timeout(timeout)
            .header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body==null?"":body,StandardCharsets.UTF_8)).build();
        HttpResponse<String> response;
        try{
            response=http.send(request,HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }catch(java.io.IOException failure){
            throw new InternalCallException(503,"IDENTITY_UNAVAILABLE","identity 不可达，已关闭内部复核");
        }catch(InterruptedException failure){
            Thread.currentThread().interrupt();
            throw new InternalCallException(503,"IDENTITY_UNAVAILABLE","identity 调用被中断");
        }
        JsonNode node;
        try{node=Json.parse(response.body());}
        catch(RuntimeException failure){node=Json.MAPPER.createObjectNode();}
        if(response.statusCode()/100==2&&"ALLOW".equals(node.path("decision").asText(""))){
            Map<String,Object> allowed=new LinkedHashMap<>();
            node.fields().forEachRemaining(entry->allowed.put(entry.getKey(),
                Json.MAPPER.convertValue(entry.getValue(),Object.class)));
            return allowed;
        }
        String code=node.path("reasonCode").asText(node.path("code").asText("DENIED"));
        String message=node.path("message").asText("身份复核未通过");
        int status=response.statusCode()>=500?503:(response.statusCode()==409?409:403);
        throw new InternalCallException(status,code,message);
    }
}
