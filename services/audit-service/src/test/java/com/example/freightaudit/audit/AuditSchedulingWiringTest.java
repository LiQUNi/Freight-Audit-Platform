package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.ingestion.ReconciliationDispatchWorker;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;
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
}
