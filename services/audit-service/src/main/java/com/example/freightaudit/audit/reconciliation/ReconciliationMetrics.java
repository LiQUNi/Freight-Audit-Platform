package com.example.freightaudit.audit.reconciliation;

import io.micrometer.core.instrument.*;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Low-cardinality reconciliation metrics. Tenant identities are never metric tags; active per
 * tenant is emitted only as diagnostic logs with run/dispatch IDs.
 *
 * <p>口径（Stage 01）：
 * <ul>
 *   <li>{@code audit.reconciliation.task.duration}：任务端到端耗时，起止取 audit_run.created_at 与
 *       finished_at（数据库真实时间），每个终态任务记录一次，标签 outcome=completed/failed/cancelled。</li>
 *   <li>{@code audit.reconciliation.run.duration}：单次执行尝试耗时（dispatch 领取到结束），重试会多次记录。</li>
 *   <li>{@code audit.reconciliation.chunk.duration}：单个 500 票块事务耗时；{@code chunk.items} 记录该块票数。</li>
 *   <li>{@code audit.reconciliation.outbox.oldest.age.seconds}：最老待发送 outbox 记录年龄；
 *       {@code queue.age.seconds} 只表示 Broker 队列观测年龄，两者不混用。</li>
 *   <li>{@code audit.reconciliation.consume}：消费结果 success/duplicate/rejected/unavailable/failure。</li>
 * </ul>
 */
@Component
public class ReconciliationMetrics {
    private static final Logger log=LoggerFactory.getLogger(ReconciliationMetrics.class);
    private final Counter dispatchClaimed,dispatchDone,dispatchRetry,dispatchDead;
    private final Counter publishConfirmed,publishUnconfirmed,publishFailed;
    private final Counter confirmAck,confirmNack,confirmTimeout,mandatoryReturn;
    private final Counter outboxDead,leaseLost;
    private final Counter outboxRetryBroker,outboxRetryConfirm;
    private final Counter chunkCommit,chunkFailure,chunkCancel;
    private final Counter consumeOk,consumeDuplicate,consumeRejected,consumeUnavailable,consumeFailure;
    private final Timer runDuration,chunkDuration,messageDelay;
    private final Timer taskCompleted,taskFailed,taskCancelled;
    private final DistributionSummary chunkItems;
    private final AtomicInteger active=new AtomicInteger();
    private final AtomicInteger activeTenants=new AtomicInteger();
    private final AtomicLong queueDepth=new AtomicLong(-1);
    private final AtomicLong queueAgeSeconds=new AtomicLong(-1);
    private final AtomicLong outboxPending=new AtomicLong(-1);
    private final AtomicLong outboxOldestAgeSeconds=new AtomicLong(-1);
    private final AtomicLong outboxDeadGauge=new AtomicLong(-1);
    private final AtomicLong dispatchReady=new AtomicLong(-1);
    private final AtomicLong dispatchClaimedGauge=new AtomicLong(-1);
    private final AtomicLong dispatchDeadGauge=new AtomicLong(-1);
    private final ConcurrentHashMap<String,AtomicInteger> perTenant=new ConcurrentHashMap<>();
    public ReconciliationMetrics(MeterRegistry registry){
        dispatchClaimed=counter(registry,"audit.reconciliation.dispatch","outcome","claimed");
        dispatchDone=counter(registry,"audit.reconciliation.dispatch","outcome","done");
        dispatchRetry=counter(registry,"audit.reconciliation.dispatch","outcome","retry");
        dispatchDead=counter(registry,"audit.reconciliation.dispatch","outcome","dead");
        publishConfirmed=counter(registry,"audit.reconciliation.publish","outcome","confirmed");
        publishUnconfirmed=counter(registry,"audit.reconciliation.publish","outcome","unconfirmed");
        publishFailed=counter(registry,"audit.reconciliation.publish","outcome","failed");
        confirmAck=counter(registry,"audit.reconciliation.confirm","outcome","ack");
        confirmNack=counter(registry,"audit.reconciliation.confirm","outcome","nack");
        confirmTimeout=counter(registry,"audit.reconciliation.confirm","outcome","timeout");
        mandatoryReturn=counter(registry,"audit.reconciliation.return","outcome","returned");
        outboxDead=counter(registry,"audit.reconciliation.dead","stage","outbox");
        leaseLost=counter(registry,"audit.reconciliation.lease.lost","stage","execution");
        outboxRetryBroker=counter(registry,"audit.reconciliation.outbox.retry","reason_class","broker_unavailable");
        outboxRetryConfirm=counter(registry,"audit.reconciliation.outbox.retry","reason_class","confirm_failed");
        chunkCommit=counter(registry,"audit.reconciliation.chunk.outcome","outcome","committed");
        chunkFailure=counter(registry,"audit.reconciliation.chunk.outcome","outcome","failed");
        chunkCancel=counter(registry,"audit.reconciliation.chunk.outcome","outcome","cancelled");
        consumeOk=counter(registry,"audit.reconciliation.consume","outcome","success");
        consumeDuplicate=counter(registry,"audit.reconciliation.consume","outcome","duplicate");
        consumeRejected=counter(registry,"audit.reconciliation.consume","outcome","rejected");
        consumeUnavailable=counter(registry,"audit.reconciliation.consume","outcome","unavailable");
        consumeFailure=counter(registry,"audit.reconciliation.consume","outcome","failure");
        runDuration=Timer.builder("audit.reconciliation.run.duration")
            .description("Single execution-attempt duration (dispatch claim to finish)").register(registry);
        chunkDuration=Timer.builder("audit.reconciliation.chunk.duration")
            .description("Chunk transaction duration including checkpoint commit").register(registry);
        messageDelay=Timer.builder("audit.reconciliation.message.delay")
            .description("Publisher timestamp to consumer start delay").register(registry);
        taskCompleted=taskTimer(registry,"completed");
        taskFailed=taskTimer(registry,"failed");
        taskCancelled=taskTimer(registry,"cancelled");
        chunkItems=DistributionSummary.builder("audit.reconciliation.chunk.items")
            .description("Shipments processed in a committed chunk").tag("outcome","committed").register(registry);
        Gauge.builder("audit.reconciliation.active",active,AtomicInteger::get).register(registry);
        Gauge.builder("audit.reconciliation.active.tenants",activeTenants,AtomicInteger::get).register(registry);
        Gauge.builder("audit.reconciliation.queue.depth",queueDepth,AtomicLong::get).register(registry);
        Gauge.builder("audit.reconciliation.queue.age.seconds",queueAgeSeconds,AtomicLong::get).register(registry);
        Gauge.builder("audit.reconciliation.outbox.pending",outboxPending,AtomicLong::get).register(registry);
        Gauge.builder("audit.reconciliation.outbox.oldest.age.seconds",outboxOldestAgeSeconds,AtomicLong::get)
            .register(registry);
        Gauge.builder("audit.reconciliation.outbox.dead",outboxDeadGauge,AtomicLong::get).register(registry);
        Gauge.builder("audit.reconciliation.dispatch.ready",dispatchReady,AtomicLong::get).register(registry);
        Gauge.builder("audit.reconciliation.dispatch.claimed",dispatchClaimedGauge,AtomicLong::get).register(registry);
        Gauge.builder("audit.reconciliation.dispatch.dead",dispatchDeadGauge,AtomicLong::get).register(registry);
    }
    private static Counter counter(MeterRegistry registry,String name,String tag,String value){
        return Counter.builder(name).tag(tag,value).register(registry);
    }
    private static Timer taskTimer(MeterRegistry registry,String outcome){
        return Timer.builder("audit.reconciliation.task.duration")
            .description("End-to-end task duration from audit_run.created_at to finished_at")
            .tag("outcome",outcome).register(registry);
    }
    public void dispatchClaimed(String space,UUID dispatch){
        dispatchClaimed.increment();
        int tenant=perTenant.computeIfAbsent(space,key->new AtomicInteger()).incrementAndGet();
        if(tenant==1)activeTenants.incrementAndGet();
        log.info("复算执行活跃 tenant={} activeTenant={} activeGlobal={} dispatch={}",space,tenant,active.incrementAndGet(),dispatch);
    }
    public void dispatchFinished(String space,UUID dispatch,String outcome){
        if("DONE".equals(outcome))dispatchDone.increment();
        else if("READY".equals(outcome))dispatchRetry.increment();
        else if("DEAD".equals(outcome)){dispatchDead.increment();outboxDead.increment();}
        active.decrementAndGet();
        var counter=perTenant.get(space);
        int tenant=counter==null?0:counter.decrementAndGet();
        if(tenant<=0&&counter!=null){perTenant.remove(space,counter);activeTenants.decrementAndGet();}
        log.info("复算执行结束 tenant={} activeTenant={} activeGlobal={} dispatch={} outcome={}",space,Math.max(tenant,0),active.get(),dispatch,outcome);
    }
    public void publishConfirmed(){publishConfirmed.increment();}
    public void publishUnconfirmed(){publishUnconfirmed.increment();}
    public void publishFailed(){publishFailed.increment();}
    public void confirmAck(){confirmAck.increment();}
    public void confirmNack(){confirmNack.increment();}
    public void confirmTimeout(){confirmTimeout.increment();}
    public void mandatoryReturn(){mandatoryReturn.increment();}
    public void outboxDead(){outboxDead.increment();}
    /** 发布未确认后由 outbox 重试；reason_class 只允许 broker_unavailable/confirm_failed。 */
    public void outboxRetry(String reasonClass){
        ("confirm_failed".equals(reasonClass)?outboxRetryConfirm:outboxRetryBroker).increment();
    }
    public void leaseLost(UUID run){leaseLost.increment();log.warn("复算执行权已失效 run={}",run);}
    /** 单次执行尝试耗时；与任务端到端耗时分开定义。 */
    public void runDuration(long millis){runDuration.record(Duration.ofMillis(Math.max(0,millis)));}
    public void chunkDuration(long millis){chunkDuration.record(Duration.ofMillis(Math.max(0,millis)));}
    public void chunkCommitted(int items){
        chunkCommit.increment();
        if(items>0)chunkItems.record(items);
    }
    public void chunkFailed(){chunkFailure.increment();}
    public void chunkCancelled(){chunkCancel.increment();}
    /** 任务终态耗时（毫秒），起止来自数据库 audit_run 时间列。 */
    public void taskOutcome(String status,long millis){
        var timer=switch(Objects.toString(status,"")){
            case "COMPLETED"->taskCompleted;
            case "CANCELLED"->taskCancelled;
            default->taskFailed;
        };
        timer.record(Duration.ofMillis(Math.max(0,millis)));
    }
    /** 消费结果只使用有限枚举，不携带 eventId/tenant 等标签。 */
    public void consume(String outcome){
        switch(Objects.toString(outcome,"failure")){
            case "success"->consumeOk.increment();
            case "duplicate"->consumeDuplicate.increment();
            case "rejected"->consumeRejected.increment();
            case "unavailable"->consumeUnavailable.increment();
            default->consumeFailure.increment();
        }
    }
    /** 发布端时间戳到消费者开始处理；不是 Broker 内部排队时间。 */
    public void messageDelay(long millis){messageDelay.record(Duration.ofMillis(Math.max(0,millis)));}
    public void queueObserved(long depth,Double ageSeconds){
        queueDepth.set(depth);
        if(ageSeconds!=null)queueAgeSeconds.set(Math.round(ageSeconds));
    }
    public void databaseSnapshot(long pending,long dead,long ready,long claimed,long dispatchDeadCount,
            double oldestPendingAge){
        outboxPending.set(pending);outboxDeadGauge.set(dead);dispatchReady.set(ready);
        dispatchClaimedGauge.set(claimed);dispatchDeadGauge.set(dispatchDeadCount);
        outboxOldestAgeSeconds.set(Math.round(oldestPendingAge));
    }
    public int activeCount(){return active.get();}
}
