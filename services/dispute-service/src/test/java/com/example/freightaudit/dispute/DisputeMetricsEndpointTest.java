package com.example.freightaudit.dispute;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Stage 01 出口：dispute 服务补齐 Prometheus Registry 后 /actuator/prometheus 可访问，
 * 暴露 JVM/HTTP 真实指标且不暴露敏感 Actuator 端点。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class DisputeMetricsEndpointTest extends DisputeTestSupport {
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry){datasource(registry);}

    private HttpResponse<String> get(String path) throws Exception{
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .timeout(Duration.ofSeconds(30)).GET().build(),HttpResponse.BodyHandlers.ofString());
    }

    @Test void prometheusEndpointIsAvailable() throws Exception{
        var response=get("/actuator/prometheus");
        assertEquals(200,response.statusCode(),"dispute 指标端点必须可访问");
        String body=response.body();
        for(String metric:List.of("jvm_memory_used_bytes","http_server_requests_seconds"))
            assertTrue(body.contains(metric),"缺少真实暴露指标 "+metric);
        java.nio.file.Files.createDirectories(java.nio.file.Path.of("reports/v4-monitoring/01"));
        java.nio.file.Files.writeString(java.nio.file.Path.of("reports/v4-monitoring/01/prometheus-dispute.txt"),body);
    }

    @Test void sensitiveActuatorEndpointsAreNotExposed() throws Exception{
        for(String path:List.of("/actuator/env","/actuator/configprops","/actuator/beans","/actuator/heapdump")){
            var response=get(path);
            // 未纳入 exposure 的端点不返回配置内容；未知路径可能被统一异常处理映射为 500。
            assertNotEquals(200,response.statusCode(),"不得暴露敏感端点 "+path);
            assertFalse(response.body().contains("spring.datasource"),"不得返回配置内容 "+path);
        }
        assertEquals(200,get("/actuator/health").statusCode());
    }
}
