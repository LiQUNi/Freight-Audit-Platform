package com.example.freightaudit.dispute;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.example.freightaudit.dispute.security.EnvelopeVerifier;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-05-B 测试支撑：真实 PostgreSQL + 真实 HTTP 信封，identity 与 audit 用进程内 HTTP stub
 * 模拟契约 1.0（金额与案件事实仍落真实库，不用 mock 替代本地事务）。
 */
abstract class DisputeTestSupport {
    static final String SECRET="test-secret-dispute-0123456789abcdef";
    static final String ENVELOPE_HEADER=EnvelopeVerifier.HEADER_ENVELOPE;
    static final String SIGNATURE_HEADER=EnvelopeVerifier.HEADER_SIGNATURE;
    static final HttpClient CLIENT=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    static final PostgreSQLContainer<?> POSTGRES=new PostgreSQLContainer<>("postgres:16-alpine")
        .withDatabaseName("dispute").withUsername("dispute_owner").withPassword("owner-secret");

    static final Map<String,JsonNode> ASSESSMENTS=new ConcurrentHashMap<>();
    static final Map<String,JsonNode> RESULTS=new ConcurrentHashMap<>();
    static final Map<String,JsonNode> ELIGIBLE=new ConcurrentHashMap<>();
    static final Map<String,Guard> GUARDS=new ConcurrentHashMap<>();
    static volatile boolean auditDown=false;
    static volatile boolean bindDown=false;
    /** 非空时 /bind 直接返回该状态码，用于验证业务拒绝（4xx）触发的建案补偿路径。 */
    static volatile Integer bindFailStatus=null;
    static HttpServer stub;
    static int stubPort;

    static final class Guard {
        String claimKey;String state="FREE";String token="tok";long sourceVersion;String boundCaseId;
    }

    static {
        POSTGRES.start();
        try{
            stub=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            stub.createContext("/",DisputeTestSupport::handle);
            stub.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(4));
            stub.start();
            stubPort=stub.getAddress().getPort();
        }catch(IOException failure){
            throw new IllegalStateException("无法启动测试 stub",failure);
        }
    }

    @LocalServerPort int port;
    @Autowired EnvelopeVerifier verifier;
    @Autowired JdbcTemplate jdbc;

    static void datasource(DynamicPropertyRegistry registry){
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username",POSTGRES::getUsername);
        registry.add("spring.datasource.password",POSTGRES::getPassword);
        registry.add("spring.datasource.hikari.maximum-pool-size",()->10);
        registry.add("spring.flyway.enabled",()->true);
        registry.add("dispute.internal.secret",()->SECRET);
        registry.add("dispute.internal.callers",()->"legacy-host");
        registry.add("dispute.identity.url",()->"http://127.0.0.1:"+stubPort);
        registry.add("dispute.audit.url",()->"http://127.0.0.1:"+stubPort);
        registry.add("dispute.database-allow-owner",()->true);
        registry.add("dispute.binding.retry-ms",()->"3600000");
    }

    /* ---------- stub ---------- */

    static void reset(){
        ASSESSMENTS.clear();RESULTS.clear();ELIGIBLE.clear();GUARDS.clear();
        auditDown=false;bindDown=false;bindFailStatus=null;
    }

    private static void handle(HttpExchange exchange) throws IOException{
        String path=exchange.getRequestURI().getPath();
        String body=new String(exchange.getRequestBody().readAllBytes(),UTF_8);
        try{
            if(path.equals("/internal/identity/verify")){identity(exchange,body);return;}
            if(auditDown){fail(exchange,503,"AUDIT_UNAVAILABLE","audit 不可达");return;}
            if(path.equals("/internal/audit/claims/acquire")){acquire(exchange,body);return;}
            if(path.endsWith("/bind")){bind(exchange,path,body);return;}
            if(path.endsWith("/release")){release(exchange,path);return;}
            if(path.equals("/internal/audit/claims/snapshot")){snapshot(exchange,body);return;}
            if(path.equals("/internal/audit/claims/result-snapshot")){result(exchange,body);return;}
            if(path.equals("/internal/audit/claims/eligibility")){eligibility(exchange,body);return;}
            if(path.startsWith("/internal/audit/claims/")){query(exchange,path);return;}
            fail(exchange,404,"NOT_FOUND","未实现的测试路径 "+path);
        }catch(RuntimeException failure){
            fail(exchange,500,"INTERNAL_ERROR",String.valueOf(failure.getMessage()));
        }
    }

    private static void identity(HttpExchange exchange,String body) throws IOException{
        JsonNode envelope=Json.parse(body);
        String actor=envelope.path("actor").asText();
        String space=envelope.path("space").path("id").asText();
        String kind=envelope.path("space").path("kind").asText("ORGANIZATION");
        String role=envelope.path("organizationRole").isNull()?null:envelope.path("organizationRole").asText();
        if(actor.startsWith("denied")){
            fail(exchange,403,"ACTION_NOT_ALLOWED","当前角色不能执行该动作");
            return;
        }
        var out=new LinkedHashMap<String,Object>();
        out.put("schemaVersion","1.0");
        out.put("decision","ALLOW");
        out.put("reasonCode","");
        out.put("actor",actor);
        out.put("space",Map.of("kind",kind,"id",space));
        out.put("organizationRole","PERSONAL".equals(kind)?null:role);
        out.put("platformRole","ADMIN");
        out.put("revocationEpoch",1);
        write(exchange,200,Json.MAPPER.writeValueAsString(out));
    }

    private static void acquire(HttpExchange exchange,String body) throws IOException{
        JsonNode request=Json.parse(body);
        String space=envelopeSpace(exchange);
        String obligation=request.path("obligationKey").asText();
        String key=space+"|"+request.path("chargeLineId").asText()+"|"+obligation;
        String claimKey=request.path("claimKey").asText();
        long expected=request.path("expectedSourceVersion").asLong(3);
        var guard=GUARDS.computeIfAbsent(key,value->new Guard());
        synchronized(guard){
            if(expected<guard.sourceVersion){
                fail(exchange,409,"CLAIM_STALE","来源版本已变化，许可过期");
                return;
            }
            if(claimKey.equals(guard.claimKey)&&("ACTIVE".equals(guard.state)||"BOUND".equals(guard.state))){
                write(exchange,200,guardJson(guard,claimKey,"ALLOW"));
                return;
            }
            if("ACTIVE".equals(guard.state)||"BOUND".equals(guard.state)){
                fail(exchange,409,"CLAIM_HELD","该收费义务已有生效中的索赔准入（state="+guard.state+"）");
                return;
            }
            guard.claimKey=claimKey;guard.state="ACTIVE";guard.sourceVersion=expected;guard.boundCaseId=null;
            write(exchange,200,guardJson(guard,claimKey,"ALLOW"));
        }
    }

    private static void bind(HttpExchange exchange,String path,String body) throws IOException{
        if(bindDown){fail(exchange,503,"AUDIT_UNAVAILABLE","audit 不可达");return;}
        if(bindFailStatus!=null){fail(exchange,bindFailStatus,"CLAIM_HELD","强制绑定业务拒绝");return;}
        String claimKey=path.substring("/internal/audit/claims/".length(),path.length()-"/bind".length());
        JsonNode request=Json.parse(body);
        var guard=byClaim(claimKey);
        if(guard==null||!"ACTIVE".equals(guard.state)){
            fail(exchange,409,"CLAIM_INACTIVE","许可已释放或过期，请重新取得资格");
            return;
        }
        guard.state="BOUND";guard.boundCaseId=request.path("caseId").asText();
        write(exchange,200,guardJson(guard,claimKey,"ALLOW"));
    }

    private static void release(HttpExchange exchange,String path) throws IOException{
        String claimKey=path.substring("/internal/audit/claims/".length(),path.length()-"/release".length());
        var guard=byClaim(claimKey);
        if(guard==null){fail(exchange,404,"NOT_FOUND","索赔准入不存在");return;}
        guard.state="RELEASED";guard.boundCaseId=null;
        write(exchange,200,guardJson(guard,claimKey,"RELEASED"));
    }

    private static void query(HttpExchange exchange,String path) throws IOException{
        String claimKey=path.substring("/internal/audit/claims/".length());
        var guard=byClaim(claimKey);
        if(guard==null){fail(exchange,404,"NOT_FOUND","索赔准入不存在");return;}
        write(exchange,200,guardJson(guard,claimKey,"ALLOW"));
    }

    private static void snapshot(HttpExchange exchange,String body) throws IOException{
        JsonNode request=Json.parse(body);
        JsonNode snapshot=ASSESSMENTS.get(request.path("assessmentId").asText());
        if(snapshot==null){fail(exchange,404,"NOT_FOUND","评估或来源收费不可见");return;}
        write(exchange,200,snapshot.toString());
    }

    private static void result(HttpExchange exchange,String body) throws IOException{
        JsonNode request=Json.parse(body);
        JsonNode snapshot=RESULTS.get(request.path("runId").asText()+"|"+request.path("tracking").asText());
        if(snapshot==null){fail(exchange,404,"NOT_FOUND","运单结果不可见");return;}
        write(exchange,200,snapshot.toString());
    }

    private static void eligibility(HttpExchange exchange,String body) throws IOException{
        JsonNode request=Json.parse(body);
        JsonNode rows=ELIGIBLE.get(request.path("inputRevisionId").asText());
        var out=Json.MAPPER.createObjectNode();
        out.put("schemaVersion","1.0");
        out.put("inputRevisionId",request.path("inputRevisionId").asText());
        out.set("rows",rows==null?Json.MAPPER.createArrayNode():rows);
        write(exchange,200,out.toString());
    }

    private static Guard byClaim(String claimKey){
        for(var guard:GUARDS.values())if(claimKey.equals(guard.claimKey))return guard;
        return null;
    }
    private static String guardJson(Guard guard,String claimKey,String decision){
        var out=new LinkedHashMap<String,Object>();
        out.put("schemaVersion","1.0");
        out.put("decision",decision);
        out.put("state",guard.state);
        out.put("claimKey",claimKey);
        out.put("guardToken",guard.token);
        out.put("sourceVersion",guard.sourceVersion);
        out.put("expiresAt",DateTimeFormatter.ISO_INSTANT.format(Instant.now().plusSeconds(120)));
        out.put("boundCaseId",guard.boundCaseId);
        return Json.write(out);
    }
    private static String envelopeSpace(HttpExchange exchange){
        // audit stub 只处理 dispute 出站请求，信封头是 X-Audit-Envelope（入站是 X-Dispute-Envelope）。
        String raw=exchange.getRequestHeaders().getFirst("X-Audit-Envelope");
        return raw==null?"":Json.parse(raw).path("space").path("id").asText();
    }
    private static void write(HttpExchange exchange,int status,String body) throws IOException{
        byte[] bytes=body.getBytes(UTF_8);
        exchange.getResponseHeaders().add("Content-Type","application/json");
        exchange.sendResponseHeaders(status,bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
    private static void fail(HttpExchange exchange,int status,String code,String message) throws IOException{
        write(exchange,status,Json.write(Map.of("code",code,"message",message)));
    }

    /* ---------- 来源快照 ---------- */

    record Source(UUID assessment,UUID run,UUID line,UUID revision,String obligation,String difference) {}

    Source source(String space,String obligation,String difference,String currency){
        return source(space,obligation,difference,currency,3);
    }
    Source source(String space,String obligation,String difference,String currency,int sourceVersion){
        UUID assessment=UUID.randomUUID(),run=UUID.randomUUID(),line=UUID.randomUUID(),revision=UUID.randomUUID();
        var node=Json.MAPPER.createObjectNode();
        node.put("schemaVersion","1.0");
        node.put("assessmentId",assessment.toString());
        node.put("runId",run.toString());
        node.put("runStatus","COMPLETED");
        node.put("chargeLineId",line.toString());
        node.put("identityStatus","CONFIRMED");
        node.put("sourceVersion",sourceVersion);
        node.put("chargeRevisionId",revision.toString());
        node.put("revision",1);
        node.put("feeCode","BASE");
        node.put("originalAmount","120.00");
        node.put("originalTracking","CN-1");
        node.put("shipmentId",UUID.randomUUID().toString());
        node.put("trackingNormalized","CN-1");
        node.put("externalLineId","L-1");
        node.put("statementNumber","ST-1");
        node.put("difference",difference);
        node.put("currency",currency);
        node.put("calculationState","RATED");
        node.put("quality","VALID");
        node.put("eligibility","ELIGIBLE");
        node.put("expectedChargeId","DUPLICATE".equals(obligation)?null:obligation);
        node.put("obligationKey",obligation);
        ASSESSMENTS.put(assessment.toString(),node);
        return new Source(assessment,run,line,revision,obligation,difference);
    }

    void result(String space,UUID run,String tracking,String recoverable,String currency,List<String> issues){
        var node=Json.MAPPER.createObjectNode();
        node.put("schemaVersion","1.0");
        node.put("runId",run.toString());
        node.put("tracking",tracking);
        node.put("runStatus","COMPLETED");
        node.put("resultStatus","OVERCHARGE");
        node.put("recoverable",recoverable);
        node.put("currency",currency);
        String fingerprint=EnvelopeVerifier.sha256((run+"|"+tracking+"|"+recoverable).getBytes(UTF_8));
        node.put("claimFingerprint",fingerprint);
        node.put("evidenceDigest",fingerprint);
        ArrayNode quality=node.putArray("qualityIssues");
        issues.forEach(quality::add);
        RESULTS.put(run+"|"+tracking,node);
    }

    void eligible(String space,UUID input,List<Map<String,Object>> rows){
        ArrayNode array=Json.MAPPER.createArrayNode();
        rows.forEach(row->array.add(Json.MAPPER.valueToTree(row)));
        ELIGIBLE.put(input.toString(),array);
    }

    String recoverable(UUID run,String tracking){
        return RESULTS.get(run+"|"+tracking).path("recoverable").asText();
    }

    /* ---------- 请求 ---------- */

    record Signed(String json,String signature){}
    record Response(int status,String text){
        JsonNode json(){return text==null||text.isBlank()?Json.MAPPER.createObjectNode():Json.parse(text);}
        String code(){return json().path("code").asText("");}
    }

    Signed signed(String actor,String space,String role,String action,String body){
        byte[] bytes=body==null?new byte[0]:body.getBytes(UTF_8);
        return signedDigest(actor,space,role,action,EnvelopeVerifier.sha256(bytes));
    }
    Signed signedDigest(String actor,String space,String role,String action,String digest){
        String operation=UUID.randomUUID().toString(),nonce=UUID.randomUUID().toString();
        Instant issued=Instant.now();
        String issuedAt=DateTimeFormatter.ISO_INSTANT.format(issued),expiresAt=DateTimeFormatter.ISO_INSTANT.format(issued.plusSeconds(20));
        String canonical=String.join("|","legacy-host",operation,actor,space,action,digest,issuedAt,expiresAt,nonce);
        var fields=new LinkedHashMap<String,Object>();
        fields.put("schemaVersion","1.0");fields.put("callerService","legacy-host");fields.put("operationId",operation);
        fields.put("actor",actor);
        fields.put("space",Map.of("kind",role==null?"PERSONAL":"ORGANIZATION","id",space));
        fields.put("organizationRole",role);fields.put("action",action);fields.put("requestDigest",digest);
        fields.put("issuedAt",issuedAt);fields.put("expiresAt",expiresAt);fields.put("nonce",nonce);
        return new Signed(Json.write(fields),verifier.sign(canonical));
    }
    Response post(String path,String body,String actor,String space,String role,String action) throws Exception{
        return postSigned(path,body,signed(actor,space,role,action,body));
    }
    Response postSigned(String path,String body,Signed signed) throws Exception{
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(60))
            .header("Content-Type","application/json")
            .header(ENVELOPE_HEADER,signed.json())
            .header(SIGNATURE_HEADER,signed.signature())
            .POST(HttpRequest.BodyPublishers.ofString(body==null?"":body,UTF_8)).build();
        var response=CLIENT.send(request,HttpResponse.BodyHandlers.ofString(UTF_8));
        return new Response(response.statusCode(),response.body());
    }
    Response get(String path,String actor,String space,String role,String action) throws Exception{
        String digestPath=path.contains("?")?path.substring(0,path.indexOf('?')):path;
        Signed signed=signedDigest(actor,space,role,action,EnvelopeVerifier.requestDigest("GET",digestPath));
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(60))
            .header(ENVELOPE_HEADER,signed.json())
            .header(SIGNATURE_HEADER,signed.signature())
            .GET().build();
        var response=CLIENT.send(request,HttpResponse.BodyHandlers.ofString(UTF_8));
        return new Response(response.statusCode(),response.body());
    }

    static String space(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
    /** 以已验证租户身份执行直连 SQL 断言（连接期设置 RLS 变量）。 */
    static <T> T asTenant(String space,java.util.function.Supplier<T> work){
        return com.example.freightaudit.dispute.security.IdentityContext.with(space,"tester","ADMIN",null,work);
    }
    static String money(String value){return new BigDecimal(value).toPlainString();}
    static List<String> none(){return List.of();}
    static List<Map<String,Object>> rows(Map<String,Object>... rows){
        var list=new ArrayList<Map<String,Object>>();
        for(var row:rows)list.add(row);
        return list;
    }
}
