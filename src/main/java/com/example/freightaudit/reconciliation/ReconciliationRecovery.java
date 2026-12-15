package com.example.freightaudit.reconciliation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * D09: on startup every RUNNING reconciliation run is locatable again. A run whose
 * cancel was requested becomes CANCELLED; any other run becomes INTERRUPTED with its
 * checkpoint intact and can be continued from the page.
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
    public void ready(){
        if(!enabled)return;
        try{
            int recovered=relations.recoverRuns(true);
            if(recovered>0)log.info("恢复{}个未完成的复算批次",recovered);
        }catch(Exception failure){
            log.warn("复算批次启动恢复未完成：{}",failure.toString());
        }
    }
}
