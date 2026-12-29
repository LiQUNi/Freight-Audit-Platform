package com.example.freightaudit.reconciliation;

import com.example.freightaudit.reconciliation.mapper.ReconciliationOutboxMapper;
import com.example.freightaudit.security.TenantTransactions;
import java.util.*;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;

@Repository
public class ReconciliationOutboxRepository {
    private final ReconciliationOutboxMapper mapper;
    private final TenantTransactions tx;
    public ReconciliationOutboxRepository(ReconciliationOutboxMapper mapper,TenantTransactions tx){this.mapper=mapper;this.tx=tx;}
    public record Pending(String space,ReconciliationMessage message){}
    public Pending claim(String owner){
        var ids=mapper.outboxClaim(owner);
        if(ids.isEmpty())return null;
        var id=ids.getFirst();String space=(String)id.get("space");
        return tx.recovery(space,()->{
            var rows=mapper.outboxClaimedRow(space,(UUID)id.get("event_id"),owner);
            if(rows.isEmpty())return null;
            var r=rows.getFirst();
            return new Pending(space,new ReconciliationMessage((UUID)r.get("event_id"),(UUID)r.get("dispatch_id"),(UUID)r.get("run_id"),((Number)r.get("generation")).longValue(),1));
        });
    }
    public void published(Pending p,String owner,boolean confirmed,String failure){
        tx.recovery(p.space(),()->mapper.outboxPublished(confirmed,confirmed?null:failure,p.space(),p.message().eventId(),owner));
    }
    public String space(ReconciliationMessage m){
        var rows=mapper.outboxSpace(m.eventId(),m.dispatchId(),m.runId(),m.generation());
        return rows.isEmpty()?null:(String)rows.getFirst().get("space");
    }
    public Map<String,Object> claimDispatch(UUID id,String owner){
        var rows=mapper.outboxClaimDispatch(owner,id);
        return rows.isEmpty()?null:rows.getFirst();
    }
    /** Capacity and execution retries persist the next wakeup before acknowledging delivery. */
    public void deferIfReady(String space,ReconciliationMessage m){
        tx.recovery(space,()->mapper.outboxDeferIfReady(space,m.eventId()));
    }
    public void reconcile(Boolean brokerBacklog){mapper.outboxReconcile(brokerBacklog);}
    /** Global aggregate counts only; the function never returns tenant rows or message contents. */
    public void refreshMetrics(ReconciliationMetrics metrics){
        var rows=mapper.outboxMetrics();
        if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
        String raw=rows.getFirst();
        var json=com.example.freightaudit.Json.parse(raw);
        metrics.databaseSnapshot(json.path("outboxPending").asLong(0),json.path("outboxDead").asLong(0),
            json.path("dispatchReady").asLong(0),json.path("dispatchDead").asLong(0),
            json.path("oldestPendingAgeSeconds").asDouble(0));
    }
}
