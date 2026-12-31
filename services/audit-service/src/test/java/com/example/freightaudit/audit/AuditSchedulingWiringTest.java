package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.ingestion.ReconciliationDispatchWorker;
import java.lang.reflect.Method;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * V3-04-E：DB 调度、Rabbit 发布与指标轮询都依赖 {@code @Scheduled}；
 * 入口缺少 {@code @EnableScheduling} 时进程不报错但 run 永远停在 QUEUED。
 */
class AuditSchedulingWiringTest {
    @Test void applicationEnablesScheduling(){
        assertNotNull(AuditServiceApplication.class.getAnnotation(EnableScheduling.class),
            "audit 入口必须启用调度，否则复算分发不会被触发");
    }

    @Test void dispatchWorkerPollIsScheduled() throws Exception {
        Method poll=ReconciliationDispatchWorker.class.getMethod("poll");
        assertNotNull(poll.getAnnotation(Scheduled.class),"DB 调度必须由 Spring 定时触发");
    }

    @Test void defaultPollNeedsNoOptIn() throws Exception {
        assertPollResolvesTo("100", Map.of());
    }

    @Test void environmentCanRestoreSlowerPoll() throws Exception {
        assertPollResolvesTo("1000", Map.of("AUDIT_DISPATCH_POLL_MS", "1000"));
    }

    @Test void explicitPropertyOverridesEnvironment() throws Exception {
        assertPollResolvesTo("250", Map.of("audit.reconciliation.poll-ms", "250",
            "AUDIT_DISPATCH_POLL_MS", "1000"));
    }

    private void assertPollResolvesTo(String expected, Map<String, Object> overrides) throws Exception {
        String scheduled = ReconciliationDispatchWorker.class.getMethod("poll")
            .getAnnotation(Scheduled.class).fixedDelayString();
        for (String module : new String[]{"services/audit-service", "legacy-host"}) {
            MutablePropertySources sources = new MutablePropertySources();
            sources.addLast(new MapPropertySource("overrides", overrides));
            sources.addLast(new PropertiesPropertySource("application", PropertiesLoaderUtils.loadProperties(
                new FileSystemResource(module + "/src/main/resources/application.properties"))));
            assertEquals(expected, new PropertySourcesPropertyResolver(sources)
                .resolveRequiredPlaceholders(scheduled), module);
        }
        if (overrides.isEmpty()) {
            assertEquals(expected, new PropertySourcesPropertyResolver(new MutablePropertySources())
                .resolveRequiredPlaceholders(scheduled), "annotation fallback");
        }
    }
}
