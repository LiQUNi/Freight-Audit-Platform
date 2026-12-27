package com.example.freightaudit.contract;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.Json;
import com.example.freightaudit.auditremote.AuditReplies;
import com.example.freightaudit.auditremote.AuditServiceClient;
import com.example.freightaudit.security.IdentityDirectory;
import com.example.freightaudit.security.SecurityConfiguration;
import com.example.freightaudit.security.TenantAccess;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * V3-04-E：远程草稿/修订必须把含日期的合同参数序列化为 ISO 文本；
 * 旧实现直接序列化 {@code ContractTerms.Request}（含 LocalDate），宿主 Json 无 JavaTime 模块，接口返回 400。
 */
class ContractDraftRemoteTest {
    static final String SECRET="test-secret-0123456789abcdef";

    @Test void draftSerializesIsoDatesInsteadOfFailingOnLocalDate() throws Exception {
        var captured=new AtomicReference<String>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            captured.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            byte[] body="{\"id\":\"00000000-0000-0000-0000-000000000001\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type","application/json");
            exchange.sendResponseHeaders(200,body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try{
            var access=new TenantAccess(identity());
            var authentication=new UsernamePasswordAuthenticationToken("alice",null,
                List.of(new SimpleGrantedAuthority("ROLE_LOGISTICS")));
            authentication.setDetails(new SecurityConfiguration.Organization("org:e04","LOGISTICS"));
            SecurityContextHolder.getContext().setAuthentication(authentication);
            var client=new AuditServiceClient(true,"http://127.0.0.1:"+server.getAddress().getPort(),SECRET);
            var service=new TariffApplicationService(null,null,access,client,new AuditReplies(),true);

            var created=service.draft(request());
            assertEquals("00000000-0000-0000-0000-000000000001",
                String.valueOf(((Map<?,?>)created).get("id")),"草稿必须返回 audit 的版本标识");

            var payload=Json.parse(captured.get());
            assertTrue(payload.path("from").isTextual(),"生效日期必须以 ISO 文本发送："+captured.get());
            assertEquals("2026-10-01",payload.path("from").asText());
            assertEquals("2026-10-31",payload.path("through").asText());
            assertEquals(5600,payload.path("firstCents").asInt());
            assertEquals("C-E04",payload.path("contract").asText());
        }finally{server.stop(0);SecurityContextHolder.clearContext();}
    }

    private static ContractTerms.Request request(){
        return new ContractTerms.Request("CN","C-E04",ContractTerms.ROUTE,ContractTerms.SERVICE,ContractTerms.CURRENCY,
            LocalDate.of(2026,10,1),LocalDate.of(2026,10,31),5000,ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,
            500,100,5600,400,true,"remote list confirmed in shipment facts",1200,800,
            ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED,ContractTerms.ROUNDING,null);
    }

    private static IdentityDirectory identity(){
        return new IdentityDirectory(){
            @Override public Resolved authenticate(String actor,String password){throw new UnsupportedOperationException();}
            @Override public Resolved resolve(String actor,String spaceKind,String spaceId,String organizationRole){
                return new Resolved("org:e04","LOGISTICS",null,0);
            }
            @Override public Map<String,Object> spaces(String actor,String currentSpace){throw new UnsupportedOperationException();}
            @Override public List<Map<String,Object>> users(String actor){throw new UnsupportedOperationException();}
            @Override public Map<String,Object> register(String actor,String username,String password,String key){throw new UnsupportedOperationException();}
            @Override public Map<String,Object> createOrganization(String actor,String name,String key){throw new UnsupportedOperationException();}
            @Override public Map<String,Object> invite(String actor,String space,String username,String role,String key){throw new UnsupportedOperationException();}
            @Override public Map<String,Object> acceptInvitation(String actor,String code,String key){throw new UnsupportedOperationException();}
            @Override public Map<String,Object> removeMember(String actor,String space,String username,String key){throw new UnsupportedOperationException();}
            @Override public Map<String,Object> updateUser(String actor,String username,boolean enabled,String role,String key){throw new UnsupportedOperationException();}
        };
    }
}
