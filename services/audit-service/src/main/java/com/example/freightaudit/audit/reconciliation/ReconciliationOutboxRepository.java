package com.example.freightaudit.audit.reconciliation;

import com.example.freightaudit.audit.security.TenantTransactions;
import java.util.*;
import org.springframework.stereotype.Repository;

@Repository
public class ReconciliationOutboxRepository {
    private final TenantTransactions tx;
    private final com.example.freightaudit.audit.reconciliation.mapper.OutboxMapper outboxes;
    public ReconciliationOutboxRepository(TenantTransactions tx,
            com.example.freightaudit.audit.reconciliation.mapper.OutboxMapper outboxes){
        this.tx=tx;this.outboxes=outboxes;
    }
    public record Pending(String space,ReconciliationMessage message){}
    public Pending claim(String owner){
        var ids=outboxes.claim(owner);
        if(ids.isEmpty())return null;
        var id=ids.getFirst();String space=(String)id.get("space");
        return tx.recovery(space,()->{
            var r=outboxes.sending(space,(UUID)id.get("event_id"),owner);
            if(r==null)return null;
            return new Pending(space,new ReconciliationMessage((UUID)r.get("event_id"),(UUID)r.get("dispatch_id"),(UUID)r.get("run_id"),((Number)r.get("generation")).longValue(),1));
        });
    }
    public void published(Pending p,String owner,boolean confirmed,String failure){
        tx.recovery(p.space(),()->outboxes.published(p.space(),p.message().eventId(),owner,confirmed,confirmed?null:failure));
    }
    public String space(ReconciliationMessage m){
        return outboxes.messageSpace(m.eventId(),m.dispatchId(),m.runId(),m.generation());
    }
    public Map<String,Object> claimDispatch(UUID id,String owner){
        return outboxes.claimDispatch(owner,id);
    }
    /** Capacity and execution retries persist the next wakeup before acknowledging delivery. */
    public void deferIfReady(String space,ReconciliationMessage m){
        tx.recovery(space,()->outboxes.deferIfReady(space,m.eventId()));
    }
    public void reconcile(Boolean brokerBacklog){outboxes.reconcile(brokerBacklog);}
    /** Global aggregate counts only; the function never returns tenant rows or message contents. */
    public void refreshMetrics(ReconciliationMetrics metrics){
        String raw=outboxes.metrics();
        var json=com.example.freightaudit.audit.Json.parse(raw);
        metrics.databaseSnapshot(json.path("outboxPending").asLong(0),json.path("outboxDead").asLong(0),
            json.path("dispatchReady").asLong(0),json.path("dispatchClaimed").asLong(0),
            json.path("dispatchDead").asLong(0),json.path("oldestPendingAgeSeconds").asDouble(0));
    }
}
