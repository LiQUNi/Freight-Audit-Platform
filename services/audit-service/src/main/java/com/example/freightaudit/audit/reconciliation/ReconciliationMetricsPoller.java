package com.example.freightaudit.audit.reconciliation;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Refreshes low-cardinality backlog/age gauges from a security-definer aggregate function. */
@Component
public class ReconciliationMetricsPoller {
    private final ReconciliationOutboxRepository outbox;
    private final ReconciliationMetrics metrics;
    private final ReconciliationSchedulingState state;
    private final boolean enabled;
    public ReconciliationMetricsPoller(ReconciliationOutboxRepository outbox,ReconciliationMetrics metrics,
            ReconciliationSchedulingState state,@Value("${audit.bootstrap-only:false}") boolean bootstrap,
            @Value("${audit.reconciliation.metrics-enabled:true}") boolean enabled){
        this.outbox=outbox;this.metrics=metrics;this.state=state;this.enabled=enabled&&!bootstrap;
    }
    @Scheduled(fixedDelayString="${audit.reconciliation.metrics-ms:5000}",
        initialDelayString="${audit.reconciliation.metrics-ms:5000}")
    public void refresh(){
        if(!enabled)return;
        try{outbox.refreshMetrics(metrics);state.recover("DATABASE_UNAVAILABLE");}
        catch(org.springframework.dao.DataAccessException unavailable){state.degrade("DATABASE_UNAVAILABLE");}
    }
}
