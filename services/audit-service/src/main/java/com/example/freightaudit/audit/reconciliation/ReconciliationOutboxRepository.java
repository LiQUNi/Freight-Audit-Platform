package com.example.freightaudit.audit.reconciliation;

import com.example.freightaudit.audit.security.TenantTransactions;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ReconciliationOutboxRepository {
    private final JdbcTemplate jdbc;
    private final TenantTransactions tx;
    private final com.example.freightaudit.audit.reconciliation.mapper.OutboxMapper outboxes;
    public ReconciliationOutboxRepository(JdbcTemplate jdbc,TenantTransactions tx,
            com.example.freightaudit.audit.reconciliation.mapper.OutboxMapper outboxes){
        this.jdbc=jdbc;this.tx=tx;this.outboxes=outboxes;
    }
    public record Pending(String space,ReconciliationMessage message){}
    public Pending claim(String owner){
        var ids=jdbc.queryForList("select * from audit_claim_reconciliation_outbox(?)",owner);
        if(ids.isEmpty())return null;
        var id=ids.getFirst();String space=(String)id.get("space");
        return tx.recovery(space,()->{
            var rows=jdbc.queryForList("select * from reconciliation_outbox where space=? and event_id=? and status='SENDING' and lease_owner=? and lease_until>clock_timestamp()",space,id.get("event_id"),owner);
            if(rows.isEmpty())return null;
            var r=rows.getFirst();
            return new Pending(space,new ReconciliationMessage((UUID)r.get("event_id"),(UUID)r.get("dispatch_id"),(UUID)r.get("run_id"),((Number)r.get("generation")).longValue(),1));
        });
    }
    public void published(Pending p,String owner,boolean confirmed,String failure){
        tx.recovery(p.space(),()->jdbc.update("""
            update reconciliation_outbox set status=case when ? then 'SENT' else 'PENDING' end,
             sent_at=case when ? then clock_timestamp() else sent_at end,
             publish_count=publish_count+case when ? then 1 else 0 end,
             next_attempt_at=clock_timestamp()+make_interval(secs=>least(60,power(2,least(attempts-1,6)))::int),
             attempts=case when ? then 0 else attempts end,lease_owner=null,lease_until=null,last_error_code=?
            where space=? and event_id=? and status='SENDING' and lease_owner=? and lease_until>clock_timestamp()
            """,confirmed,confirmed,confirmed,confirmed,confirmed?null:failure,p.space(),p.message().eventId(),owner));
    }
    public String space(ReconciliationMessage m){
        var rows=jdbc.queryForList("select space from audit_message_dispatch(?,?,?,?)",m.eventId(),m.dispatchId(),m.runId(),m.generation());
        return rows.isEmpty()?null:(String)rows.getFirst().get("space");
    }
    public Map<String,Object> claimDispatch(UUID id,String owner){
        return outboxes.claimDispatch(owner,id);
    }
    /** Capacity and execution retries persist the next wakeup before acknowledging delivery. */
    public void deferIfReady(String space,ReconciliationMessage m){
        tx.recovery(space,()->jdbc.update("""
            update reconciliation_outbox o set status='PENDING',lease_owner=null,lease_until=null,
             next_attempt_at=greatest(clock_timestamp()+interval '5 seconds',d.available_at),last_error_code='EXECUTION_DEFERRED'
            from reconciliation_dispatch d where d.space=o.space and d.id=o.dispatch_id
             and o.space=? and o.event_id=? and d.state='READY' and o.status<>'DEAD'
             and not exists(select 1 from reconciliation_dispatch n where n.space=d.space and n.run_id=d.run_id and n.generation>d.generation)
            """,space,m.eventId()));
    }
    public void reconcile(Boolean brokerBacklog){jdbc.queryForObject("select audit_reconcile_reconciliation_outbox(?)",Object.class,brokerBacklog);}
    /** Global aggregate counts only; the function never returns tenant rows or message contents. */
    public void refreshMetrics(ReconciliationMetrics metrics){
        String raw=jdbc.queryForObject("select audit_reconciliation_metrics()::text",String.class);
        var json=com.example.freightaudit.audit.Json.parse(raw);
        metrics.databaseSnapshot(json.path("outboxPending").asLong(0),json.path("outboxDead").asLong(0),
            json.path("dispatchReady").asLong(0),json.path("dispatchDead").asLong(0),
            json.path("oldestPendingAgeSeconds").asDouble(0));
    }
}
