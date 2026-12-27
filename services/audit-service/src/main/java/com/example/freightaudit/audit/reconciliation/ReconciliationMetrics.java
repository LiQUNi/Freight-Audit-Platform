package com.example.freightaudit.audit.reconciliation;

import io.micrometer.core.instrument.*;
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
 */
@Component
public class ReconciliationMetrics {
    private static final Logger log=LoggerFactory.getLogger(ReconciliationMetrics.class);
    private final Counter dispatchClaimed,dispatchDone,dispatchRetry,dispatchDead;
    private final Counter publishConfirmed,publishUnconfirmed,publishFailed;
    private final Counter confirmAck,confirmNack,confirmTimeout,mandatoryReturn;
    private final Counter outboxRetry,outboxDead,leaseLost;
    private final Timer runDuration,chunkDuration;
    private final AtomicInteger active=new AtomicInteger();
    private final AtomicInteger activeTenants=new AtomicInteger();
    private final AtomicLong queueDepth=new AtomicLong(-1);
    private final AtomicLong queueAgeSeconds=new AtomicLong(-1);
    private final AtomicLong outboxPending=new AtomicLong(-1);
    private final AtomicLong outboxDeadGauge=new AtomicLong(-1);
    private final AtomicLong dispatchReady=new AtomicLong(-1);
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
        outboxRetry=counter(registry,"audit.reconciliation.retry","stage","outbox");
        outboxDead=counter(registry,"audit.reconciliation.dead","stage","outbox");
        leaseLost=counter(registry,"audit.reconciliation.lease.lost","stage","execution");
        runDuration=Timer.builder("audit.reconciliation.run.duration").description("Run execution duration")
            .register(registry);
        chunkDuration=Timer.builder("audit.reconciliation.chunk.duration").description("Chunk transaction duration")
            .register(registry);
        Gauge.builder("audit.reconciliation.active",active,AtomicInteger::get).register(registry);
        Gauge.builder("audit.reconciliation.active.tenants",activeTenants,AtomicInteger::get).register(registry);
        Gauge.builder("audit.reconciliation.queue.depth",queueDepth,AtomicLong::get).register(registry);
        Gauge.builder("audit.reconciliation.queue.age.seconds",queueAgeSeconds,AtomicLong::get).register(registry);
        Gauge.builder("audit.reconciliation.outbox.pending",outboxPending,AtomicLong::get).register(registry);
        Gauge.builder("audit.reconciliation.outbox.dead",outboxDeadGauge,AtomicLong::get).register(registry);
        Gauge.builder("audit.reconciliation.dispatch.ready",dispatchReady,AtomicLong::get).register(registry);
        Gauge.builder("audit.reconciliation.dispatch.dead",dispatchDeadGauge,AtomicLong::get).register(registry);
    }
    private static Counter counter(MeterRegistry registry,String name,String tag,String value){
        return Counter.builder(name).tag(tag,value).register(registry);
    }
    public void dispatchClaimed(String space,UUID dispatch){
        dispatchClaimed.increment();
        int tenant=perTenant.computeIfAbsent(space,key->new AtomicInteger()).incrementAndGet();
        if(tenant==1)activeTenants.incrementAndGet();
        log.info("复算执行活跃 tenant={} activeTenant={} activeGlobal={} dispatch={}",space,tenant,active.incrementAndGet(),dispatch);
    }
    public void dispatchFinished(String space,UUID dispatch,String outcome){
        if("DONE".equals(outcome))dispatchDone.increment();
        else if("READY".equals(outcome)){dispatchRetry.increment();outboxRetry.increment();}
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
    public void leaseLost(UUID run){leaseLost.increment();log.warn("复算执行权已失效 run={}",run);}
    public void runDuration(long millis){runDuration.record(java.time.Duration.ofMillis(Math.max(0,millis)));}
    public void chunkDuration(long millis){chunkDuration.record(java.time.Duration.ofMillis(Math.max(0,millis)));}
    public void queueObserved(long depth,Double ageSeconds){
        queueDepth.set(depth);
        if(ageSeconds!=null)queueAgeSeconds.set(Math.round(ageSeconds));
    }
    public void databaseSnapshot(long pending,long dead,long ready,long dispatchDeadCount,double oldestPendingAge){
        outboxPending.set(pending);outboxDeadGauge.set(dead);dispatchReady.set(ready);dispatchDeadGauge.set(dispatchDeadCount);
        queueAgeSeconds.set(Math.round(oldestPendingAge));
    }
    public int activeCount(){return active.get();}
}
