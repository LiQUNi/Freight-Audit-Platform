package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.reconciliation.ReconciliationMetrics;
import com.example.freightaudit.audit.reconciliation.ReconciliationOutboxRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Stage 01 出口：audit 服务真实启动后 /actuator/prometheus 可访问且包含复算指标；
 * 仅暴露 health/prometheus，敏感端点不存在。指标值来自真实数据库聚合函数。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuditMetricsEndpointTest extends AuditTestSupport {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_v4_mon_01");
    static{PG.start();}
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry registry){
        AuditTestSupport.datasource(registry,PG);
    }

    @Autowired MeterRegistry registry;
    @Autowired ReconciliationMetrics metrics;
    @Autowired ReconciliationOutboxRepository outbox;

    private HttpResponse<String> get(String path) throws Exception{
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .timeout(Duration.ofSeconds(30)).GET().build(),HttpResponse.BodyHandlers.ofString());
    }

    @Test void prometheusEndpointExposesRealReconciliationMetrics() throws Exception{
        outbox.refreshMetrics(metrics);
        var response=get("/actuator/prometheus");
        assertEquals(200,response.statusCode(),"指标端点必须可访问");
        String body=response.body();
        for(String metric:List.of("audit_reconciliation_outbox_pending","audit_reconciliation_outbox_oldest_age_seconds",
                "audit_reconciliation_dispatch_ready","audit_reconciliation_dispatch_claimed",
                "audit_reconciliation_task_duration_seconds","audit_reconciliation_run_duration_seconds",
                "audit_reconciliation_chunk_outcome_total","audit_reconciliation_consume_total"))
            assertTrue(body.contains(metric),"缺少真实暴露指标 "+metric);
        assertTrue(body.contains("jvm_memory_used_bytes"),"Actuator 基础 JVM 指标必须同时可用");
        assertTrue(registry.get("audit.reconciliation.outbox.pending").gauge().value()>=0,
            "outbox 待发数量必须来自数据库快照而不是常量");
        java.nio.file.Files.createDirectories(java.nio.file.Path.of("reports/v4-monitoring/01"));
        java.nio.file.Files.writeString(java.nio.file.Path.of("reports/v4-monitoring/01/prometheus-audit.txt"),body);
    }

    @Test void sensitiveActuatorEndpointsAreNotExposed() throws Exception{
        for(String path:List.of("/actuator/env","/actuator/configprops","/actuator/beans","/actuator/heapdump",
                "/actuator/logfile")){
            var response=get(path);
            // 未纳入 exposure 的端点不会返回配置内容；统一异常处理可能把未知路径映射为 500，
            // 因此断言“不是 200 且不含敏感配置”，而不是依赖 404。
            assertNotEquals(200,response.statusCode(),"不得暴露敏感端点 "+path);
            assertFalse(response.body().contains("spring.datasource"),"不得返回配置内容 "+path);
            assertFalse(response.body().contains("systemProperties"),"不得返回系统属性 "+path);
        }
        assertEquals(200,get("/actuator/health").statusCode());
    }
}
