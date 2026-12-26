package com.example.freightaudit.identity;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.example.freightaudit.identity.security.EnvelopeVerifier;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;

/** V3-03-B 测试公共支撑：真实 HTTP、签名信封、真实库断言。 */
abstract class IdentityTestSupport {
    static final String SECRET="test-secret-0123456789abcdef";
    static final HttpClient CLIENT=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    @LocalServerPort int port;
    @Autowired EnvelopeVerifier verifier;
    @Autowired JdbcTemplate jdbc;

    static void datasource(DynamicPropertyRegistry registry,org.testcontainers.containers.PostgreSQLContainer<?> pg){
        registry.add("spring.datasource.url",pg::getJdbcUrl);
        registry.add("spring.datasource.username",pg::getUsername);
        registry.add("spring.datasource.password",pg::getPassword);
        registry.add("spring.datasource.hikari.maximum-pool-size",()->6);
        registry.add("identity.internal.secret",()->SECRET);
        registry.add("identity.internal.callers",()->"legacy-host,document,audit,dispute,gateway");
        registry.add("identity.database-allow-owner",()->true);
    }

    record Signed(String json,String signature){}
    record Response(int status,String text){
        JsonNode json(){return Json.parse(text);}
    }

    Signed signed(String caller,String actor,String kind,String spaceId,String role,String action,
            Map<String,Object> payload,Instant issued,long ttlSeconds){
        String operation=UUID.randomUUID().toString();
        String digest=EnvelopeVerifier.sha256(Json.write(payload).getBytes(UTF_8));
        String issuedAt=DateTimeFormatter.ISO_INSTANT.format(issued);
        String expiresAt=DateTimeFormatter.ISO_INSTANT.format(issued.plusSeconds(ttlSeconds));
        String nonce=UUID.randomUUID().toString();
        String canonical=String.join("|",caller,operation,actor,spaceId==null?"":spaceId,action,digest,issuedAt,expiresAt,nonce);
        var fields=new LinkedHashMap<String,Object>();
        fields.put("schemaVersion","1.0");fields.put("callerService",caller);fields.put("operationId",operation);
        fields.put("actor",actor);
        if(spaceId!=null&&!spaceId.isBlank())fields.put("space",Map.of("kind",kind,"id",spaceId));
        fields.put("organizationRole",role);fields.put("action",action);fields.put("requestDigest",digest);
        fields.put("issuedAt",issuedAt);fields.put("expiresAt",expiresAt);fields.put("nonce",nonce);
        fields.put("signature",verifier.sign(canonical));
        fields.put("payload",payload);
        return new Signed(Json.write(fields),String.valueOf(fields.get("signature")));
    }
    Signed signed(String caller,String actor,String kind,String spaceId,String role,String action,Map<String,Object> payload){
        return signed(caller,actor,kind,spaceId,role,action,payload,Instant.now().truncatedTo(ChronoUnit.SECONDS),20);
    }
    Signed signed(String actor,String kind,String spaceId,String role,String action,Map<String,Object> payload){
        return signed("legacy-host",actor,kind,spaceId,role,action,payload,Instant.now().truncatedTo(ChronoUnit.SECONDS),20);
    }
    Signed hostSigned(String actor,String action,Map<String,Object> payload){
        return signed("legacy-host",actor,"PERSONAL","",null,action,payload);
    }

    Response post(String path,String body) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .timeout(Duration.ofSeconds(30)).header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body,UTF_8)).build();
        var response=CLIENT.send(request,HttpResponse.BodyHandlers.ofString(UTF_8));
        return new Response(response.statusCode(),response.body());
    }
    Response post(String path,Signed envelope) throws Exception {return post(path,envelope.json());}
    Response delete(String path,Signed envelope) throws Exception {return delete(path,envelope.json());}
    Response delete(String path,String body) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .timeout(Duration.ofSeconds(30)).header("Content-Type","application/json")
            .method("DELETE",HttpRequest.BodyPublishers.ofString(body,UTF_8)).build();
        var response=CLIENT.send(request,HttpResponse.BodyHandlers.ofString(UTF_8));
        return new Response(response.statusCode(),response.body());
    }
    Response get(String path,Signed envelope) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .timeout(Duration.ofSeconds(30))
            .header(EnvelopeVerifier.HEADER_ENVELOPE,envelope.json())
            .header(EnvelopeVerifier.HEADER_SIGNATURE,envelope.signature())
            .GET().build();
        var response=CLIENT.send(request,HttpResponse.BodyHandlers.ofString(UTF_8));
        return new Response(response.statusCode(),response.body());
    }

    static Map<String,Object> read(Object... pairs){return fields(false,pairs);}
    static Map<String,Object> write(Object... pairs){return fields(true,pairs);}
    private static Map<String,Object> fields(boolean idempotent,Object... pairs){
        var fields=new LinkedHashMap<String,Object>();
        for(int index=0;index+1<pairs.length;index+=2)fields.put(String.valueOf(pairs[index]),pairs[index+1]);
        if(idempotent)fields.putIfAbsent("idempotencyKey",UUID.randomUUID().toString());
        return fields;
    }

    void seedAccount(String username,String password,String role,String space,boolean enabled){
        jdbc.update("insert into app_user(username,password_hash,role,enabled,space) values(?,?,?,?,?)",
            username,new BCryptPasswordEncoder().encode(password),role,enabled,space);
    }
    void seedOrganization(String space,String creator,String... members){
        jdbc.update("insert into organization(space,name,created_by) values(?,?,?)",space,space,creator);
        for(int index=0;index+1<members.length;index+=2)
            jdbc.update("insert into membership(space,username,role) values(?,?,?)",space,members[index],members[index+1]);
    }
    static String org(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
}
