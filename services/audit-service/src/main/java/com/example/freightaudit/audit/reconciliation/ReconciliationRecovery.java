package com.example.freightaudit.audit.reconciliation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Recover expired, unlocked execution leases on startup and during periodic scans.
 * A pending cancellation becomes CANCELLED; other expired runs become INTERRUPTED
 * with checkpoints intact. Live leases remain owned by their current executor.
 */
@Component
public class ReconciliationRecovery {
    private static final Logger log=LoggerFactory.getLogger(ReconciliationRecovery.class);
    private final ParcelRelationRepository relations;
    private final boolean enabled;
    public ReconciliationRecovery(ParcelRelationRepository relations,
            @Value("${audit.recover-on-startup:true}") boolean enabled){
        this.relations=relations;this.enabled=enabled;
    }

    @EventListener(ApplicationReadyEvent.class)
    @org.springframework.scheduling.annotation.Scheduled(fixedDelayString="${audit.reconciliation.recovery-ms:30000}")
    public void ready(){
        if(!enabled)return;
        try{
            int recovered=relations.recoverRuns();
            if(recovered>0)log.info("恢复{}个未完成的复算批次",recovered);
        }catch(Exception failure){
            log.warn("复算批次启动恢复未完成：{}",failure.toString());
        }
    }
}
