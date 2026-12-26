package com.example.freightaudit.identity.web;

import com.example.freightaudit.identity.Json;
import com.example.freightaudit.identity.authority.IdentityAuthority;
import com.example.freightaudit.identity.directory.IdentityDirectory;
import com.example.freightaudit.identity.security.EnvelopeVerifier;
import com.example.freightaudit.identity.security.IdentityApiException;
import com.example.freightaudit.identity.security.VerifiedEnvelope;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * identity 内部端点（schema 1.0）。目录写操作只接受 legacy-host；请求体同时承载信封字段与 payload，
 * 写操作要求 payload.idempotencyKey 并在同一事务内落幂等记录。
 */
@RestController
@RequestMapping("/internal/identity")
public class InternalIdentityController {
    private static final Set<String> HOST_ONLY=Set.of("legacy-host");
    private final IdentityAuthority authority;
    private final IdentityDirectory directory;
    private final EnvelopeVerifier verifier;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public InternalIdentityController(IdentityAuthority authority,IdentityDirectory directory,
            EnvelopeVerifier verifier,JdbcTemplate jdbc,TransactionTemplate tx){
        this.authority=authority;this.directory=directory;this.verifier=verifier;this.jdbc=jdbc;this.tx=tx;
    }

    @PostMapping("/verify")
    public ResponseEntity<Map<String,Object>> verify(@RequestBody(required=false) String body){
        try{
            return ResponseEntity.ok(authority.verify(body));
        }catch(IdentityApiException failure){
            return deny(failure);
        }catch(IllegalArgumentException failure){
            return deny(IdentityApiException.unauthenticated("复核请求不是有效 JSON"));
        }
    }

    @PostMapping("/authenticate")
    public Map<String,Object> authenticate(@RequestBody(required=false) String body){
        VerifiedEnvelope envelope=verifyBody(body,"IDENTITY_AUTHENTICATE");
        JsonNode payload=payload(body);
        return directory.authenticate(envelope.actor(),payload.path("password").asText(""));
    }

    @PostMapping("/space/resolve")
    public Map<String,Object> resolve(@RequestBody(required=false) String body){
        VerifiedEnvelope envelope=verifyBody(body,"IDENTITY_SPACE_RESOLVE");
        JsonNode payload=payload(body);
        String kind=payload.path("space").path("kind").asText("");
        String spaceId=payload.path("space").path("id").asText("");
        String role=payload.path("organizationRole").isNull()?null:payload.path("organizationRole").asText("");
        if(!Set.of("PERSONAL","ORGANIZATION").contains(kind))
            throw IdentityApiException.validation("空间类型无效");
        return directory.resolveSpace(envelope.actor(),kind,spaceId,role);
    }

    @GetMapping("/spaces")
    public Map<String,Object> spaces(@RequestHeader(value=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelopeJson,
            @RequestHeader(value=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestParam(value="space",required=false) String space){
        VerifiedEnvelope envelope=verifyHeaders(envelopeJson,signature,"IDENTITY_SPACE_LIST");
        return directory.spaces(envelope.actor(),space);
    }

    @GetMapping("/users")
    public Map<String,Object> users(@RequestHeader(value=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelopeJson,
            @RequestHeader(value=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        VerifiedEnvelope envelope=verifyHeaders(envelopeJson,signature,"IDENTITY_USER_LIST");
        return directory.users(envelope.actor());
    }

    @PostMapping("/accounts")
    public Map<String,Object> account(@RequestBody(required=false) String body){
        VerifiedEnvelope envelope=verifyBody(body,"IDENTITY_ACCOUNT_REGISTER");
        JsonNode payload=payload(body);
        return idempotent(envelope,payload,()->directory.register(envelope.actor(),
            payload.path("username").asText(""),payload.path("password").asText("")));
    }

    @PostMapping("/organizations")
    public Map<String,Object> organization(@RequestBody(required=false) String body){
        VerifiedEnvelope envelope=verifyBody(body,"IDENTITY_ORGANIZATION_CREATE");
        JsonNode payload=payload(body);
        return idempotent(envelope,payload,()->directory.createOrganization(envelope.actor(),
            payload.path("name").asText("")));
    }

    @PostMapping("/invitations")
    public Map<String,Object> invitation(@RequestBody(required=false) String body){
        VerifiedEnvelope envelope=verifyBody(body,"IDENTITY_INVITATION_CREATE");
        JsonNode payload=payload(body);
        return idempotent(envelope,payload,()->directory.invite(envelope.actor(),
            payload.path("space").asText(""),payload.path("username").asText(""),payload.path("role").asText("")));
    }

    @PostMapping("/invitations/accept")
    public Map<String,Object> acceptInvitation(@RequestBody(required=false) String body){
        VerifiedEnvelope envelope=verifyBody(body,"IDENTITY_INVITATION_ACCEPT");
        JsonNode payload=payload(body);
        return idempotent(envelope,payload,()->directory.acceptInvitation(envelope.actor(),
            payload.path("code").asText("")));
    }

    @DeleteMapping("/memberships")
    public Map<String,Object> removeMembership(@RequestBody(required=false) String body){
        VerifiedEnvelope envelope=verifyBody(body,"IDENTITY_MEMBERSHIP_REMOVE");
        JsonNode payload=payload(body);
        return idempotent(envelope,payload,()->directory.removeMember(envelope.actor(),
            payload.path("space").asText(""),payload.path("username").asText("")));
    }

    @PostMapping("/users")
    public Map<String,Object> updateUser(@RequestBody(required=false) String body){
        VerifiedEnvelope envelope=verifyBody(body,"IDENTITY_USER_UPDATE");
        JsonNode payload=payload(body);
        return idempotent(envelope,payload,()->directory.updateUser(envelope.actor(),
            payload.path("username").asText(""),payload.path("enabled").asBoolean(false),
            payload.path("role").asText("")));
    }

    /** 幂等：同 key 同请求摘要返回既有结果；同 key 不同摘要 409；业务写与幂等记录同一事务。 */
    private Map<String,Object> idempotent(VerifiedEnvelope envelope,JsonNode payload,Supplier<Map<String,Object>> action){
        String key=payload.path("idempotencyKey").asText("");
        if(key.isBlank())throw IdentityApiException.validation("写操作缺少 idempotencyKey");
        if(key.length()>80)throw IdentityApiException.validation("idempotencyKey 过长");
        String digest=envelope.requestDigest();
        try{
            return tx.execute(status->{
                var rows=jdbc.queryForList("select request_digest,response::text as response from identity_idempotency where idem_key=?",key);
                if(!rows.isEmpty()){
                    if(!digest.equalsIgnoreCase(String.valueOf(rows.getFirst().get("request_digest"))))
                        throw IdentityApiException.duplicate("同一幂等键对应不同请求");
                    return Json.MAPPER.convertValue(Json.parse(String.valueOf(rows.getFirst().get("response"))),Map.class);
                }
                Map<String,Object> response=action.get();
                jdbc.update("insert into identity_idempotency(idem_key,request_digest,response) values(?,?,?::jsonb)",
                    key,digest,Json.write(response));
                return response;
            });
        }catch(DuplicateKeyException conflict){
            var rows=jdbc.queryForList("select request_digest,response::text as response from identity_idempotency where idem_key=?",key);
            if(rows.isEmpty())throw IdentityApiException.duplicate("重复请求正在处理，请重试");
            if(!digest.equalsIgnoreCase(String.valueOf(rows.getFirst().get("request_digest"))))
                throw IdentityApiException.duplicate("同一幂等键对应不同请求");
            return Json.MAPPER.convertValue(Json.parse(String.valueOf(rows.getFirst().get("response"))),Map.class);
        }
    }

    private VerifiedEnvelope verifyBody(String body,String action){
        if(body==null||body.isBlank())throw IdentityApiException.unauthenticated("缺少服务信封");
        String signature;
        try{signature=Json.parse(body).path("signature").asText("");}
        catch(IllegalArgumentException failure){throw IdentityApiException.unauthenticated("信封格式无效");}
        return verifier.verify(body,signature,action,HOST_ONLY);
    }
    private VerifiedEnvelope verifyHeaders(String envelopeJson,String signature,String action){
        return verifier.verify(envelopeJson,signature,action,HOST_ONLY);
    }
    private JsonNode payload(String body){
        JsonNode payload=Json.parse(body).path("payload");
        if(!payload.isObject())throw IdentityApiException.validation("缺少 payload 对象");
        return payload;
    }
    private static ResponseEntity<Map<String,Object>> deny(IdentityApiException failure){
        var response=new LinkedHashMap<String,Object>();
        response.put("schemaVersion","1.0");response.put("decision","DENY");
        response.put("reasonCode",failure.code());response.put("message",failure.getMessage());
        return ResponseEntity.status(failure.status()).body(response);
    }

    /** 目录契约错误：稳定 code 与中文提示；不泄露 SQL 或堆栈。 */
    @ExceptionHandler(IdentityApiException.class)
    public ResponseEntity<Map<String,Object>> contract(IdentityApiException failure){
        return ResponseEntity.status(failure.status())
            .body(Map.of("code",failure.code(),"message",String.valueOf(failure.getMessage())));
    }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String,Object>> invalid(IllegalArgumentException failure){
        return ResponseEntity.badRequest()
            .body(Map.of("code","VALIDATION_FAILED","message",String.valueOf(failure.getMessage())));
    }
}
