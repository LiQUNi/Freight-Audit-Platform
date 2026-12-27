package com.example.freightaudit.audit;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.example.freightaudit.audit.security.EnvelopeVerifier;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;

/** V3-04-B 测试支撑：真实 HTTP + 签名信封 + 真实库断言（金额与并发不接受 mock）。 */
abstract class AuditTestSupport {
    static final String SECRET="test-secret-audit-0123456789abcdef";
    static final String CALLER="dispute-host";
    static final HttpClient CLIENT=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    @LocalServerPort int port;
    @Autowired EnvelopeVerifier verifier;
    @Autowired JdbcTemplate jdbc;

    static void datasource(DynamicPropertyRegistry registry,org.testcontainers.containers.PostgreSQLContainer<?> pg){
        registry.add("spring.datasource.url",pg::getJdbcUrl);
        registry.add("spring.datasource.username",pg::getUsername);
        registry.add("spring.datasource.password",pg::getPassword);
        registry.add("spring.datasource.hikari.maximum-pool-size",()->10);
        registry.add("spring.flyway.enabled",()->true);
        registry.add("spring.batch.jdbc.initialize-schema",()->"always");
        registry.add("spring.batch.job.enabled",()->false);
        registry.add("audit.schedule.enabled",()->false);
        registry.add("audit.recover-on-startup",()->false);
        registry.add("audit.internal.secret",()->SECRET);
        registry.add("audit.internal.callers",()->"dispute-host,legacy-host");
        registry.add("audit.database-allow-owner",()->true);
    }

    record Signed(String json,String signature){}
    record Response(int status,String text){
        JsonNode json(){return Json.parse(text);}
        String code(){return json().path("code").asText("");}
    }

    Signed signed(String actor,String space,String role,String action,String body,long ttlSeconds){
        byte[] bytes=body==null?new byte[0]:body.getBytes(UTF_8);
        return signedDigest(actor,space,role,action,EnvelopeVerifier.sha256(bytes),ttlSeconds);
    }
    Signed signedDigest(String actor,String space,String role,String action,String digest,long ttlSeconds){
        String operation=UUID.randomUUID().toString();
        String nonce=UUID.randomUUID().toString();
        Instant issued=Instant.now();
        String issuedAt=DateTimeFormatter.ISO_INSTANT.format(issued);
        String expiresAt=DateTimeFormatter.ISO_INSTANT.format(issued.plusSeconds(ttlSeconds));
        String canonical=String.join("|",CALLER,operation,actor,space,action,digest,issuedAt,expiresAt,nonce);
        var fields=new LinkedHashMap<String,Object>();
        fields.put("schemaVersion","1.0");fields.put("callerService",CALLER);fields.put("operationId",operation);
        fields.put("actor",actor);fields.put("space",Map.of("kind","ORGANIZATION","id",space));
        fields.put("organizationRole",role);fields.put("action",action);fields.put("requestDigest",digest);
        fields.put("issuedAt",issuedAt);fields.put("expiresAt",expiresAt);fields.put("nonce",nonce);
        return new Signed(Json.write(fields),verifier.sign(canonical));
    }
    Response post(String path,String body,String actor,String space,String role,String action) throws Exception {
        return postSigned(path,body,signed(actor,space,role,action,body,20));
    }
    Response postSigned(String path,String body,Signed signed) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(60))
            .header("Content-Type","application/json")
            .header(EnvelopeVerifier.HEADER_ENVELOPE,signed.json())
            .header(EnvelopeVerifier.HEADER_SIGNATURE,signed.signature())
            .POST(HttpRequest.BodyPublishers.ofString(body==null?"":body,UTF_8)).build();
        var response=CLIENT.send(request,HttpResponse.BodyHandlers.ofString(UTF_8));
        return new Response(response.statusCode(),response.body());
    }
    Response get(String path,String actor,String space,String role,String action) throws Exception {
        String digestPath=path.contains("?")?path.substring(0,path.indexOf('?')):path;
        Signed signed=signedDigest(actor,space,role,action,EnvelopeVerifier.requestDigest("GET",digestPath),20);
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(60))
            .header(EnvelopeVerifier.HEADER_ENVELOPE,signed.json())
            .header(EnvelopeVerifier.HEADER_SIGNATURE,signed.signature())
            .GET().build();
        var response=CLIENT.send(request,HttpResponse.BodyHandlers.ofString(UTF_8));
        return new Response(response.statusCode(),response.body());
    }
    Response acquire(String space,String actor,String body) throws Exception {
        return post("/internal/audit/claims/acquire",body,actor,space,"LOGISTICS","AUDIT_CLAIM_ACQUIRE");
    }
    Response bind(String space,String actor,String claimKey,UUID caseId) throws Exception {
        var body=Json.write(Map.of("caseId",caseId.toString()));
        return post("/internal/audit/claims/"+claimKey+"/bind",body,actor,space,"LOGISTICS","AUDIT_CLAIM_BIND");
    }
    Response release(String space,String actor,String claimKey,String reason) throws Exception {
        var body=Json.write(reason==null?Map.of():Map.of("reason",reason));
        return post("/internal/audit/claims/"+claimKey+"/release",body,actor,space,"LOGISTICS","AUDIT_CLAIM_RELEASE");
    }
    Response query(String space,String actor,String claimKey) throws Exception {
        return get("/internal/audit/claims/"+claimKey,actor,space,"LOGISTICS","AUDIT_CLAIM_QUERY");
    }
    Response adjust(String space,String actor,UUID line,UUID revision,BigDecimal amount) throws Exception {
        var body=Json.write(Map.of("sourceRevisionId",revision.toString(),"amount",amount.toPlainString()));
        return post("/internal/audit/sources/"+line+"/adjustments",body,actor,space,"LOGISTICS","AUDIT_SOURCE_ADJUST");
    }
    Response resolveAdjustment(String space,String actor,String adjustmentId,String state) throws Exception {
        var body=Json.write(Map.of("state",state));
        return post("/internal/audit/source-adjustments/"+adjustmentId+"/resolve",body,actor,space,
            "LOGISTICS","AUDIT_SOURCE_RESOLVE");
    }

    /* ---------- 种子 ---------- */

    record Source(UUID run,UUID line,UUID revision,UUID assessment){}

    Source seed(String space){
        UUID run=UUID.randomUUID(),line=UUID.randomUUID(),revision=UUID.randomUUID(),assessment=UUID.randomUUID();
        jdbc.update("insert into audit_run(id,space,status) values(?,?,'COMPLETED')",run,space);
        jdbc.update("insert into charge_line(id,space,statement_number,external_line_id,identity_status) values(?,?,?,?,'CONFIRMED')",
            line,space,"ST-1","L-1");
        jdbc.update("""
            insert into charge_revision(id,space,charge_line_id,line_kind,fee_code,original_amount)
            values(?,?,?,'ORIGINAL','FREIGHT',120.00)
            """,revision,space,line);
        jdbc.update("""
            insert into charge_assessment(id,space,run_id,charge_revision_id,difference,currency,
             calculation_state,quality,eligibility) values(?,?,?,?,25.00,'CNY','RATED','VALID','ELIGIBLE')
            """,assessment,space,run,revision);
        return new Source(run,line,revision,assessment);
    }
    UUID assessment(String space,Source source,String difference,String currency,String eligibility){
        UUID id=UUID.randomUUID();
        jdbc.update("""
            insert into charge_assessment(id,space,run_id,charge_revision_id,difference,currency,
             calculation_state,quality,eligibility) values(?,?,?,?,?::numeric,?, 'RATED','VALID',?)
            """,id,space,source.run(),source.revision(),difference,currency,eligibility);
        return id;
    }
    String claimKey(String space,UUID line,String obligation){
        return "sha256:"+EnvelopeVerifier.sha256((space+"|"+line+"|"+obligation).getBytes(UTF_8));
    }
    String acquireBody(String claimKey,UUID line,String obligation,UUID assessment,UUID run,
            String currency,String difference,Long expectedVersion){
        var fields=new LinkedHashMap<String,Object>();
        fields.put("claimKey",claimKey);fields.put("chargeLineId",line.toString());
        fields.put("obligationKey",obligation);fields.put("assessmentId",assessment.toString());
        fields.put("publishedRunId",run.toString());fields.put("currency",currency);
        fields.put("difference",difference);
        if(expectedVersion!=null)fields.put("expectedSourceVersion",expectedVersion);
        return Json.write(fields);
    }
    String acquireBody(String space,Source source,String obligation){
        return acquireBody(claimKey(space,source.line(),obligation),source.line(),obligation,
            source.assessment(),source.run(),"CNY","25.00",null);
    }
    static String space(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
}
