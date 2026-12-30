package com.example.freightaudit.audit.reconciliation;

import static org.junit.jupiter.api.Assertions.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Stage 01：复算/批次/Outbox/RabbitMQ 应用侧指标口径回归。
 * 断言名称、类型、标签与语义拆分（任务总耗时 vs 单次执行尝试、队列年龄 vs outbox 年龄），
 * 并确认租户身份不进入标签。
 */
class ReconciliationMetricsTest {
    private final SimpleMeterRegistry registry=new SimpleMeterRegistry();
    private final ReconciliationMetrics metrics=new ReconciliationMetrics(registry);

    @AfterEach void close(){registry.close();}

    @Test void registersBoundedMetricFamiliesWithoutTenantTags(){
        var names=registry.getMeters().stream().map(meter->meter.getId().getName()).distinct().toList();
        for(String required:new String[]{
                "audit.reconciliation.dispatch","audit.reconciliation.publish","audit.reconciliation.confirm",
                "audit.reconciliation.return","audit.reconciliation.dead","audit.reconciliation.lease.lost",
                "audit.reconciliation.run.duration","audit.reconciliation.task.duration",
                "audit.reconciliation.chunk.duration","audit.reconciliation.chunk.items","audit.reconciliation.chunk.outcome",
                "audit.reconciliation.outbox.pending","audit.reconciliation.outbox.oldest.age.seconds",
                "audit.reconciliation.outbox.dead","audit.reconciliation.outbox.retry",
                "audit.reconciliation.queue.depth","audit.reconciliation.queue.age.seconds",
                "audit.reconciliation.dispatch.ready","audit.reconciliation.dispatch.claimed",
                "audit.reconciliation.dispatch.dead","audit.reconciliation.consume",
                "audit.reconciliation.message.delay"}){
            assertTrue(names.contains(required),"缺少低基数指标 "+required);
        }
        registry.getMeters().forEach(meter->assertTrue(
            meter.getId().getTags().stream().noneMatch(tag->tag.getKey().equalsIgnoreCase("tenant")
                ||tag.getKey().equalsIgnoreCase("space")),"租户身份不得进入指标标签"));
    }

    @Test void dispatchAndOutboxSnapshotUseRealDatabaseFields(){
        UUID dispatch=UUID.randomUUID();
        metrics.dispatchClaimed("org:a",dispatch);
        assertEquals(1.0,registry.get("audit.reconciliation.active").gauge().value());
        metrics.dispatchFinished("org:a",dispatch,"READY");
        assertEquals(0.0,registry.get("audit.reconciliation.active").gauge().value());
        assertEquals(1.0,registry.get("audit.reconciliation.dispatch").tag("outcome","claimed").counter().count());
        assertEquals(1.0,registry.get("audit.reconciliation.dispatch").tag("outcome","retry").counter().count());

        metrics.databaseSnapshot(7,2,5,1,4,93.4);
        assertEquals(7.0,registry.get("audit.reconciliation.outbox.pending").gauge().value());
        assertEquals(2.0,registry.get("audit.reconciliation.outbox.dead").gauge().value());
        assertEquals(93.0,registry.get("audit.reconciliation.outbox.oldest.age.seconds").gauge().value());
        assertEquals(5.0,registry.get("audit.reconciliation.dispatch.ready").gauge().value());
        assertEquals(1.0,registry.get("audit.reconciliation.dispatch.claimed").gauge().value());
        assertEquals(4.0,registry.get("audit.reconciliation.dispatch.dead").gauge().value());
        assertEquals(-1.0,registry.get("audit.reconciliation.queue.age.seconds").gauge().value(),
            "outbox 最老年龄不得写入 Broker 队列年龄");
    }

    @Test void taskAndAttemptDurationsAreSeparatelyRecorded(){
        metrics.runDuration(120);
        metrics.taskOutcome("COMPLETED",5_000);
        metrics.taskOutcome("FAILED",1_500);
        metrics.taskOutcome("CANCELLED",900);
        assertEquals(1.0,registry.get("audit.reconciliation.run.duration").timer().count(),
            "单次执行尝试与任务总耗时必须分开统计");
        assertEquals(1.0,registry.get("audit.reconciliation.task.duration").tag("outcome","completed").timer().count());
        assertEquals(1.0,registry.get("audit.reconciliation.task.duration").tag("outcome","failed").timer().count());
        assertEquals(1.0,registry.get("audit.reconciliation.task.duration").tag("outcome","cancelled").timer().count());
        assertEquals(5.0,registry.get("audit.reconciliation.task.duration").tag("outcome","completed").timer().max(java.util.concurrent.TimeUnit.SECONDS));
    }

    @Test void chunkItemsAndOutcomesRecordPerChunkTransaction(){
        metrics.chunkDuration(40);
        metrics.chunkCommitted(500);
        metrics.chunkFailed();
        metrics.chunkCancelled();
        var items=registry.get("audit.reconciliation.chunk.items").tag("outcome","committed").summary();
        assertEquals(1,items.count());
        assertEquals(500.0,items.totalAmount());
        assertEquals(1.0,registry.get("audit.reconciliation.chunk.outcome").tag("outcome","committed").counter().count());
        assertEquals(1.0,registry.get("audit.reconciliation.chunk.outcome").tag("outcome","failed").counter().count());
        assertEquals(1.0,registry.get("audit.reconciliation.chunk.outcome").tag("outcome","cancelled").counter().count());
    }

    @Test void publishRetryAndConsumeOutcomesAreBoundedEnums(){
        metrics.outboxRetry("broker_unavailable");
        metrics.outboxRetry("confirm_failed");
        metrics.outboxRetry("anything-else");
        assertEquals(2.0,registry.get("audit.reconciliation.outbox.retry").tag("reason_class","broker_unavailable").counter().count());
        assertEquals(1.0,registry.get("audit.reconciliation.outbox.retry").tag("reason_class","confirm_failed").counter().count(),
            "未知原因必须归入有限枚举，不得新增标签值");
        for(String outcome:new String[]{"success","duplicate","rejected","unavailable","failure"})
            metrics.consume(outcome);
        for(String outcome:new String[]{"success","duplicate","rejected","unavailable","failure"})
            assertEquals(1.0,registry.get("audit.reconciliation.consume").tag("outcome",outcome).counter().count());
        metrics.messageDelay(250);
        metrics.messageDelay(-5);
        assertEquals(2,registry.get("audit.reconciliation.message.delay").timer().count());
    }
}
