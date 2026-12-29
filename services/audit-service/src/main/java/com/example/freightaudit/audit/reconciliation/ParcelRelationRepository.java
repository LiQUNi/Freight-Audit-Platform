package com.example.freightaudit.audit.reconciliation;

import static com.example.freightaudit.audit.Json.*;
import com.example.freightaudit.audit.security.*;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Relation-based parcel input and recalculation storage. Every method requires a
 * verified tenant; the import runs in one transaction owned by the application service.
 */
@Repository
public class ParcelRelationRepository {
    public static final String KIND="PARCEL_RELATIONS", RULE_VERSION="parcel-relations-1";
    private static final int BATCH_ROWS=500;
    private final JdbcTemplate jdbc;
    private final TenantTransactions transactions;
    private final com.example.freightaudit.audit.reconciliation.mapper.RelationQueryMapper queries;
    private final com.example.freightaudit.audit.reconciliation.mapper.SourceFactMapper facts;
    private final com.example.freightaudit.audit.reconciliation.mapper.RunMapper runs;
    private final com.example.freightaudit.audit.reconciliation.mapper.RatingReadMapper ratings;
    private final com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper results;
    private final com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper events;
    public ParcelRelationRepository(JdbcTemplate jdbc,TenantTransactions transactions,
            com.example.freightaudit.audit.reconciliation.mapper.RelationQueryMapper queries,
            com.example.freightaudit.audit.reconciliation.mapper.SourceFactMapper facts,
            com.example.freightaudit.audit.reconciliation.mapper.RunMapper runs,
            com.example.freightaudit.audit.reconciliation.mapper.RatingReadMapper ratings,
            com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper results,
            com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper events){
        this.jdbc=jdbc;this.transactions=transactions;this.queries=queries;this.facts=facts;this.runs=runs;
        this.ratings=ratings;this.results=results;this.events=events;
    }

    public <T> T inRead(TenantContext tenant,Supplier<T> action){return transactions.read(tenant,action);}
    public <T> T inWrite(TenantContext tenant,Supplier<T> action){return transactions.write(tenant,action);}
    public <T> T inExecution(TenantContext tenant,int seconds,Supplier<T> action){return transactions.execution(tenant,seconds,action);}

    /* ---------- published contracts ---------- */

    public List<Map<String,Object>> contracts(TenantContext tenant){
        return queries.contracts(tenant.tenant());
    }
    public List<Map<String,Object>> published(TenantContext tenant,String carrier,String contract){
        return queries.published(tenant.tenant(),carrier,contract);
    }

    /* ---------- input list and detail ---------- */

    public List<Map<String,Object>> inputs(TenantContext tenant){
        return queries.inputs(tenant.tenant());
    }
    public Map<String,Object> input(TenantContext tenant,UUID input){
        var row=queries.input(tenant.tenant(),input);
        if(row==null)throw new org.springframework.dao.EmptyResultDataAccessException(1);
        return row;
    }
    public List<Map<String,Object>> usedContracts(TenantContext tenant,UUID input,List<String> contractIds){
        if(contractIds!=null&&!contractIds.isEmpty())
            return queries.usedContractsByIds(tenant.tenant(),contractIds);
        return queries.usedContractsByInput(tenant.tenant(),input);
    }
    /** Contract versions stamped on this input; frozen into the run statistics at completion. */
    public List<String> usedContractIds(TenantContext tenant,UUID input){
        return queries.usedContractIds(tenant.tenant(),input);
    }
    public Map<String,Object> totals(TenantContext tenant,UUID input,UUID run){
        var row=new LinkedHashMap<>(ratings.totals(tenant.tenant(),input,run));
        BigDecimal billed=(BigDecimal)row.get("billed_total"),net=(BigDecimal)row.get("net_billed_total");
        row.put("adjustment_total",net.subtract(billed));
        row.put("run",run);
        return row;
    }
    /** The finished run's frozen totals; null for runs that never completed. */
    public Map<String,Object> storedTotals(TenantContext tenant,UUID run){
        var text=ratings.storedStatistics(tenant.tenant(),run);
        if(text==null)return null;
        return MAPPER.convertValue(parse(text),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
    }
    public List<Map<String,Object>> shipmentPage(TenantContext tenant,UUID input,int offset,int limit){
        return ratings.shipmentPage(tenant.tenant(),input,limit,offset);
    }
    /**
     * Rating page: only the facts rating needs, ordered by shipment_id so the covering
     * index serves the offset without a sort or heap walk. Contract terms are loaded once
     * per chunk by {@link #ratingTariffs}.
     */
    public List<Map<String,Object>> ratingPage(TenantContext tenant,UUID input,int offset,int limit){
        return ratings.ratingPage(tenant.tenant(),input,limit,offset);
    }
    /** Published contract versions used by one input, as id + terms text. */
    public List<Map<String,Object>> ratingTariffs(TenantContext tenant,UUID input){
        return ratings.ratingTariffs(tenant.tenant(),input);
    }
    public List<Map<String,Object>> expectedFor(TenantContext tenant,UUID run,List<UUID> revisions){
        if(revisions.isEmpty())return List.of();
        return ratings.expectedFor(tenant.tenant(),run,revisions);
    }
    /**
     * Charges compared for this input: every line linked to the input plus the latest
     * original revision of each fee already on file for the same shipments. The second
     * part makes a cross-month supplement or duplicate visible without changing the
     * earlier input's own historical revision.
     */
    public List<Map<String,Object>> obligationCharges(TenantContext tenant,UUID input,List<UUID> shipments){
        if(shipments.isEmpty())return List.of();
        return ratings.obligationCharges(tenant.tenant(),input,shipments);
    }
    /**
     * Rating chunk variant: the 500 shipment ids stay in the database as a page subquery,
     * so the custom plan walks charge_revision_shipment instead of scanning the input.
     */
    public List<Map<String,Object>> obligationChargesPage(TenantContext tenant,UUID input,int offset,int limit){
        return ratings.obligationChargesPage(tenant.tenant(),input,limit,offset);
    }
    public List<Map<String,Object>> assessmentsFor(TenantContext tenant,UUID run,List<UUID> revisions,List<UUID> charges){
        var out=new LinkedHashMap<UUID,Map<String,Object>>();
        if(!revisions.isEmpty())
            for(var row:ratings.assessmentsByExpected(tenant.tenant(),run,revisions))
                out.put((UUID)row.get("id"),row);
        if(!charges.isEmpty())
            for(var row:ratings.assessmentsByCharges(tenant.tenant(),run,charges))
                out.put((UUID)row.get("id"),row);
        return out.values().stream().sorted(Comparator.comparing(row->(UUID)row.get("id"))).toList();
    }
    public List<Map<String,Object>> findingsFor(TenantContext tenant,List<UUID> assessments){
        if(assessments.isEmpty())return List.of();
        return ratings.findingsFor(tenant.tenant(),assessments);
    }
    public List<Map<String,Object>> assessmentsForCharges(TenantContext tenant,UUID run,List<UUID> charges){
        if(charges.isEmpty())return List.of();
        return ratings.assessmentsForCharges(tenant.tenant(),run,charges);
    }
    public List<Map<String,Object>> unmatchedCharges(TenantContext tenant,UUID input){
        return ratings.unmatchedCharges(tenant.tenant(),input);
    }
    /* ---------- D03 adjustments, duplicates and recalculation ---------- */

    /**
     * Confirmed and still-pending adjustments that touch the given shipments. A pending
     * adjustment may not have a shipment yet, so its referenced original line is resolved
     * through the statement number and external line number.
     */
    public List<Map<String,Object>> adjustmentsForShipments(TenantContext tenant,List<UUID> shipments){
        if(shipments.isEmpty())return List.of();
        var out=new LinkedHashMap<UUID,Map<String,Object>>();
        for(var row:facts.adjustmentsDirect(tenant.tenant(),shipments))
            out.put((UUID)row.get("id"),row);
        for(var row:facts.adjustmentsPending(tenant.tenant(),shipments))
            out.put((UUID)row.get("id"),row);
        return out.values().stream().sorted(Comparator.comparing(row->(UUID)row.get("id"))).toList();
    }

    public List<Map<String,Object>> duplicateReviews(TenantContext tenant,List<UUID> lines){
        if(lines.isEmpty())return List.of();
        return facts.duplicateReviews(tenant.tenant(),lines);
    }

    public Map<String,Object> adjustment(TenantContext tenant,UUID id){
        var row=facts.adjustment(tenant.tenant(),id);
        if(row==null)throw new org.springframework.dao.EmptyResultDataAccessException(1);
        return row;
    }

    public Map<String,Object> resolveOriginal(TenantContext tenant,String carrier,String statement,String line){
        var rows=facts.resolveOriginal(tenant.tenant(),carrier,statement,line);
        return rows.isEmpty()?null:rows.getFirst();
    }

    public Map<String,Object> revision(TenantContext tenant,UUID revision){
        var rows=facts.revision(tenant.tenant(),revision);
        return rows.isEmpty()?null:rows.getFirst();
    }

    public Map<String,Object> revisionRow(TenantContext tenant,UUID line){
        var rows=facts.revisionRow(tenant.tenant(),line);
        return rows.isEmpty()?null:rows.getFirst();
    }

    public Map<String,Object> lockAdjustment(TenantContext tenant,UUID id){
        var row=facts.lockAdjustment(tenant.tenant(),id);
        if(row==null)throw new org.springframework.dao.EmptyResultDataAccessException(1);
        return row;
    }

    public void lockChargeLine(TenantContext tenant,UUID line){
        facts.lockChargeLine(tenant.tenant(),line);
    }

    public BigDecimal confirmedNet(TenantContext tenant,UUID targetLine){
        return facts.confirmedNet(tenant.tenant(),targetLine);
    }

    public int confirmAdjustment(TenantContext tenant,UUID id,UUID targetRevision,UUID shipment,String reason,String actor){
        return facts.confirmAdjustment(targetRevision,shipment,reason,actor,tenant.tenant(),id);
    }

    public int rejectAdjustment(TenantContext tenant,UUID id,String reason,String actor){
        return facts.rejectAdjustment(reason,actor,tenant.tenant(),id);
    }

    /**
     * Appends a revision when a bill is corrected or when the shipment becomes known.
     * The earlier revision stays immutable; pending adjustments follow the new revision.
     */
    public UUID reviseRevision(TenantContext tenant,UUID oldRevision,UUID shipment,BigDecimal amount){
        var old=facts.revisionRaw(tenant.tenant(),oldRevision);
        if(old==null)throw new org.springframework.dao.EmptyResultDataAccessException(1);
        UUID id=UUID.randomUUID();
        facts.insertChargeRevision(id,tenant.tenant(),old.get("charge_line_id"),((Number)old.get("revision")).intValue()+1,shipment,
            old.get("original_tracking"),old.get("fee_code"),old.get("line_kind"),old.get("currency"),amount,
            old.get("reported_grams"),old.get("source_document_id"),old.get("source_anchor"),old.get("origin"),
            old.get("confirmed"));
        facts.movePendingAdjustments(id,tenant.tenant(),oldRevision);
        return id;
    }

    public List<UUID> inputsForShipment(TenantContext tenant,List<UUID> shipments){
        if(shipments.isEmpty())return List.of();
        return facts.inputsForShipment(tenant.tenant(),shipments).stream().map(UUID::fromString).toList();
    }

    public List<Map<String,Object>> duplicateCandidates(TenantContext tenant,UUID shipment,String fee){
        return facts.duplicateCandidates(tenant.tenant(),shipment,fee.toUpperCase(Locale.ROOT));
    }

    public Map<String,Object> duplicateReview(TenantContext tenant,UUID line){
        var rows=facts.duplicateReview(tenant.tenant(),line);
        return rows.isEmpty()?null:rows.getFirst();
    }

    public int insertDuplicateReview(TenantContext tenant,UUID line,UUID canonical,String state,String reason,String actor){
        return facts.insertDuplicateReview(UUID.randomUUID(),tenant.tenant(),line,canonical,state,reason,actor);
    }

    /* ---------- import writes ---------- */

    public UUID existingDataset(TenantContext tenant,String sha){
        String id=facts.existingDataset(tenant.tenant(),KIND,sha);
        return id==null?null:UUID.fromString(id);
    }
    public UUID dataset(TenantContext tenant,UUID id,String name,String sha,String body,String actor){
        UUID existing=existingDataset(tenant,sha);
        if(existing!=null)return existing;
        UUID dataset=UUID.randomUUID();
        facts.insertDataset(dataset,name,KIND,sha,body,actor,tenant.tenant());
        String stored=facts.datasetId(tenant.tenant(),KIND,sha);
        if(stored==null)throw new org.springframework.dao.EmptyResultDataAccessException(1);
        return UUID.fromString(stored);
    }
    public UUID inputForDataset(TenantContext tenant,UUID dataset){
        String id=facts.inputForDataset(tenant.tenant(),dataset);
        return id==null?null:UUID.fromString(id);
    }
    public UUID insertInput(TenantContext tenant,UUID dataset,String carrier,String contract,String actor){
        UUID id=UUID.randomUUID();
        facts.insertInput(id,tenant.tenant(),dataset,carrier,contract,actor);
        return id;
    }
    /** The most recent published input for the same carrier/contract supplies the shipment facts of a bill-only input. */
    public UUID latestInput(TenantContext tenant,String carrier,String contract){
        String id=facts.latestInput(tenant.tenant(),carrier,contract);
        return id==null?null:UUID.fromString(id);
    }
    /** Copies confirmed shipment facts to a new input revision; the source input is never modified. */
    public int copyShipmentRevisions(TenantContext tenant,UUID sourceInput,UUID targetInput){
        return facts.copyShipmentRevisions(targetInput,tenant.tenant(),sourceInput);
    }
    /* D：原件写入已移出 audit（document 的 /internal/documents/originals）；此处只保留受控引用 id。 */
    /** An unfinished run for this input: a second confirmation joins it instead of writing in parallel. */
    public UUID activeRun(TenantContext tenant,UUID input){
        return runs.activeRun(tenant.tenant(),input);
    }
    public UUID latestRun(TenantContext tenant,UUID input){
        return runs.latestRun(tenant.tenant(),input);
    }
    public int shipmentCount(TenantContext tenant,UUID input){
        return runs.shipmentCount(tenant.tenant(),input);
    }
    /**
     * Starts a QUEUED run that records the fixed input/contract/implementation digest.
     * The checkpoint starts at zero and only committed chunks advance it.
     */
    public UUID startRun(TenantContext tenant,UUID dataset,UUID input,String actor,LocalDate asOf,String inputDigest,
            String implementation,int totalUnits,String kind){
        lockInput(tenant,input);
        UUID id=UUID.randomUUID();
        var inserted=runs.insertRun(id,dataset,RULE_VERSION,asOf,actor,tenant.tenant(),input,inputDigest,implementation,
            totalUnits,tenant.actor(),tenant.organizationRole(),kind);
        if(!inserted.isEmpty())return inserted.getFirst();
        UUID existing=activeRun(tenant,input);
        if(existing==null)throw new ConcurrentModificationException("复算任务状态已变化，请刷新后重试");
        var current=run(tenant,existing);
        if(!inputDigest.equals(current.get("input_digest"))||!implementation.equals(current.get("implementation_id")))
            throw new ConcurrentModificationException("已有不同输入摘要或实现版本的复算任务，请完成或取消后重试");
        return existing;
    }
    /** Stable input row is locked before any run row (creation and manual resume). */
    public void lockInput(TenantContext tenant,UUID input){
        if(runs.lockInput(tenant.tenant(),input)==null)throw new org.springframework.dao.EmptyResultDataAccessException(1);
    }
    /** Called after the final source insert, within that same import transaction. */
    public void freezeRunInput(TenantContext tenant,UUID run){
        var current=run(tenant,run);
        if(current==null)throw new IllegalArgumentException("批次不存在");
        UUID input=(UUID)current.get("input_revision_id");
        lockInput(tenant,input);
        var candidate=manifest(tenant,input);
        lockManifest(tenant,candidate);
        if(!candidate.equals(manifest(tenant,input)))
            throw new ConcurrentModificationException("输入依赖正在变化，请重新提交复算");
        if(current.get("input_manifest")!=null){
            if(!parse(current.get("input_manifest").toString()).equals(candidate))
                throw new ConcurrentModificationException("当前已有不同输入依赖的复算任务，请完成或取消后重试");
            return;
        }
        if(runs.freezeManifest(tenant.tenant(),run,write(candidate))!=1)
            throw new ConcurrentModificationException("批次状态已变化，请刷新后重试");
    }
    private com.fasterxml.jackson.databind.JsonNode manifest(TenantContext tenant,UUID input){
        return parse(runs.manifest(tenant.tenant(),input));
    }
    private void lockManifest(TenantContext tenant,com.fasterxml.jackson.databind.JsonNode manifest){
        runs.lockManifest(tenant.tenant(),write(manifest.path("resources")));
    }
    public void verifyRunInput(TenantContext tenant,UUID run){
        var current=run(tenant,run);
        if(current==null||current.get("input_manifest")==null)
            throw new IllegalArgumentException("旧批次缺少完整输入清单，不能沿用旧检查点；请重新复算");
        var expected=parse(current.get("input_manifest").toString());
        if(expected.path("version").asInt()!=1)
            throw new IllegalArgumentException("输入清单版本不受支持，请重新复算");
        lockManifest(tenant,expected);
        if(!expected.equals(manifest(tenant,(UUID)current.get("input_revision_id"))))
            throw new IllegalArgumentException("计算依赖已变化，不能沿用旧检查点；请重新复算");
        // D2：04-B 允许同 run 多次评估快照，因此不建全局唯一索引；正式发布前在此拒绝重复计价。
        if(runs.duplicateChargeCount(tenant.tenant(),run)>0)
            throw new IllegalStateException("同一收费行在同次复算中被重复计价，已拒绝发布；请重新复算");
    }
    public Map<String,Object> run(TenantContext tenant,UUID run){
        var rows=runs.run(tenant.tenant(),run);
        return rows.isEmpty()?null:rows.getFirst();
    }
    /** Locks the run row for the chunk transaction; the caller verifies the fencing token. */
    public Map<String,Object> lockRun(TenantContext tenant,UUID run){
        var row=runs.lockRun(tenant.tenant(),run);
        if(row==null)throw new org.springframework.dao.EmptyResultDataAccessException(1);
        return row;
    }
    /**
     * Claims execution for one generation. A stale generation's lease cannot be renewed:
     * the token is bumped, so its later chunk commits match no row and roll back.
     */
    public Map<String,Object> claim(TenantContext tenant,UUID run,String owner,int leaseSeconds){
        return claim(tenant,run,owner,leaseSeconds,null);
    }
    public Map<String,Object> claim(TenantContext tenant,UUID run,String owner,int leaseSeconds,String requestedKind){
        return inWrite(tenant,()->{
        var current=run(tenant,run);
        if(current==null)return null;
        lockInput(tenant,(UUID)current.get("input_revision_id"));
        UUID active=activeRun(tenant,(UUID)current.get("input_revision_id"));
        if(active!=null&&!active.equals(run))
            throw new ConcurrentModificationException("该输入已有其他复算任务，请完成或取消后重试");
        if(Set.of("COMPLETED","CANCELLED").contains(current.get("status")))return null;
        verifyRunInput(tenant,run);
        var rows=runs.claim(tenant.tenant(),run,owner,leaseSeconds,tenant.actor(),tenant.organizationRole(),requestedKind);
        if(rows.isEmpty())return null;
        // Keep the dispatch claim horizon aligned with the configured run lease, not a fixed 600s.
        runs.alignDispatchClaim(run,leaseSeconds);
        var claimed=rows.getFirst();
        var values=new LinkedHashMap<String,Object>();
        values.put("token",((Number)claimed.get("fencing_token")).longValue());
        values.put("offset",((Number)claimed.get("chunk_offset")).intValue());
        values.put("total",((Number)claimed.get("total_units")).intValue());
        values.put("manifestDigest",claimed.get("manifest_digest"));
        values.put("requestKind",claimed.get("request_kind"));
        event(tenant,"PARCEL_RELATION_EXECUTION_CLAIMED",run.toString(),Map.of(
            "owner",owner,"token",values.get("token"),"kind",values.get("requestKind")));
        return values;
        });
    }
    public int commitChunk(TenantContext tenant,UUID run,long token,String owner,int offset,int completed,int leaseSeconds){
        return runs.commitChunk(tenant.tenant(),run,token,owner,offset,completed,leaseSeconds);
    }
    /** The current lease holder confirms a requested cancel after the open chunk is closed. */
    public int cancelConfirmed(TenantContext tenant,UUID run,long token,String owner,String message){
        return jdbc.update("""
            update audit_run set status='CANCELLED',cancel_requested=true,cancelled_at=now(),finished_at=now(),
             lease_owner=null,lease_expires_at=null,error=?
            where space=? and id=? and status='RUNNING' and fencing_token=? and lease_owner=?
             and lease_expires_at>clock_timestamp() and cancel_requested
            """,message,tenant.tenant(),run,token,owner);
    }
    public int failRun(TenantContext tenant,UUID run,long token,String owner,String reason){
        return jdbc.update("""
            update audit_run set status='FAILED',error=?,finished_at=now(),lease_owner=null,lease_expires_at=null
            where space=? and id=? and status='RUNNING' and fencing_token=? and lease_owner=?
             and lease_expires_at>clock_timestamp()
            """,reason,tenant.tenant(),run,token,owner);
    }
    /** Revoked users cannot open a user transaction. This system path only
     * closes their still-owned execution and appends its diagnostic audit event. */
    public int failRevokedRun(TenantContext tenant,UUID run,long token,String owner){
        return transactions.recovery(tenant.tenant(),()->{
            int changed=failRun(tenant,run,token,owner,"AUTHORIZATION_REVOKED：复算请求者权限已撤销，请授权用户重新提交");
            if(changed==1)eventOutside(tenant.tenant(),"system","PARCEL_RELATION_AUTHORIZATION_REVOKED",
                run.toString(),Map.of("reason","AUTHORIZATION_REVOKED"));
            return changed;
        });
    }
    public int rejectQueuedAuthorization(TenantContext tenant,UUID input,UUID run){
        return transactions.recovery(tenant.tenant(),()->{
            int changed=jdbc.update("""
                update audit_run set status='FAILED',finished_at=now(),
                 error='AUTHORIZATION_REVOKED：复算请求者权限已撤销，请授权用户重新提交'
                where space=? and id=? and input_revision_id=? and status='QUEUED'
                 and request_actor=? and lease_owner is null
                """,tenant.tenant(),run,input,tenant.actor());
            if(changed==1)eventOutside(tenant.tenant(),"system","PARCEL_RELATION_AUTHORIZATION_REVOKED",
                run.toString(),Map.of("reason","AUTHORIZATION_REVOKED"));
            return changed;
        });
    }
    /** Completes the run and publishes its input in the same transaction as the last chunk. */
    public int completeRun(TenantContext tenant,UUID run,long token,String owner,UUID input,int completed,Object statistics){
        int changed=jdbc.update("""
            update audit_run set status='COMPLETED',completed_count=?,statistics=?::jsonb,finished_at=now(),
             lease_owner=null,lease_expires_at=null,chunk_offset=total_units,error=null
            where space=? and id=? and status='RUNNING' and fencing_token=? and lease_owner=?
             and lease_expires_at>clock_timestamp() and not cancel_requested
             and input_revision_id=? and chunk_offset=total_units and total_units=?
             and total_units=(select count(*) from parcel_shipment_revision v where v.space=audit_run.space
                and v.input_revision_id=audit_run.input_revision_id)
            """,completed,write(statistics),tenant.tenant(),run,token,owner,input,completed);
        if(changed==1)jdbc.update("""
            update parcel_input_revision set status='PUBLISHED',published_at=coalesce(published_at,now()),published_run_id=?
            where space=? and id=?
            """,run,tenant.tenant(),input);
        return changed;
    }
    public Map<String,Object> cancelRun(TenantContext tenant,UUID run){
        var row=jdbc.queryForMap("select status,cancel_requested from audit_run where space=? and id=? for update",
            tenant.tenant(),run);
        String state=String.valueOf(row.get("status"));
        if("COMPLETED".equals(state)||"CANCELLED".equals(state))
            throw new IllegalArgumentException("该批次已结束，不能取消");
        if("RUNNING".equals(state)){
            jdbc.update("update audit_run set cancel_requested=true where space=? and id=?",tenant.tenant(),run);
            return Map.of("id",run,"state","CANCEL_REQUESTED");
        }
        jdbc.update("""
            update audit_run set status='CANCELLED',cancel_requested=true,cancelled_at=now(),finished_at=now(),
             error='用户取消，未发布任何结果'
            where space=? and id=?
            """,tenant.tenant(),run);
        return Map.of("id",run,"state","CANCELLED");
    }
    /** Digest of the published result rows; resume must reproduce exactly the same value. */
    public String resultDigest(TenantContext tenant,UUID run){
        return jdbc.queryForObject("""
            select md5(
              coalesce((select string_agg('E|'||shipment_revision_id||'|'||fee_code||'|'||amount,',' order by shipment_revision_id,fee_code)
                from expected_charge where space=? and run_id=?),'')||'#'||
              coalesce((select string_agg('A|'||coalesce(charge_revision_id::text,'-')||'|'||calculation_state||'|'||quality||'|'
                ||conclusion||'|'||eligibility||'|'||coalesce(net_billed::text,'-')||'|'||coalesce(difference::text,'-'),
                ',' order by coalesce(charge_revision_id::text,'-'),calculation_state,conclusion,quality) from charge_assessment where space=? and run_id=?),''))
            """,String.class,tenant.tenant(),run,tenant.tenant(),run);
    }
    /**
     * Startup recovery outside any request identity: the scheduler directory names the
     * tenant, then only lease/status fields of relation runs are updated.
     */
    public int recoverRuns(){
        var rows=jdbc.queryForList("select id,space from audit_open_runs()");
        int changed=0;
        for(var row:rows){
            UUID id=(UUID)row.get("id");
            String space=String.valueOf(row.get("space"));
            changed+=transactions.recovery(space,()->{
                var locked=jdbc.queryForList("""
                    select id from audit_run where space=? and id=? and input_revision_id is not null
                     and status='RUNNING' and (lease_expires_at is null or lease_expires_at<clock_timestamp())
                    for update skip locked
                    """,space,id);
                if(locked.isEmpty())return 0;
                int cancelled=jdbc.update("""
                    update audit_run set status='CANCELLED',cancelled_at=now(),finished_at=now(),
                     lease_owner=null,lease_expires_at=null,error='运行中收到取消请求，已停止且未发布半批结果'
                    where space=? and id=? and input_revision_id is not null and status='RUNNING' and cancel_requested
                    """,space,id);
                if(cancelled>0){
                    eventOutside(space,"system","RUN_RECOVERED",id.toString(),Map.of("status","CANCELLED"));
                    return cancelled;
                }
                int interrupted=jdbc.update("""
                    update audit_run set status='INTERRUPTED',error='进程中断，检查点已保留，可从上次提交继续复算',
                     lease_owner=null,lease_expires_at=null
                    where space=? and id=? and input_revision_id is not null and status='RUNNING'
                     and (lease_expires_at is null or lease_expires_at<clock_timestamp())
                    """,space,id);
                if(interrupted>0)eventOutside(space,"system","RUN_RECOVERED",id.toString(),Map.of("status","INTERRUPTED"));
                return interrupted;
            });
        }
        return changed;
    }
    private void eventOutside(String space,String actor,String action,String resource,Object detail){
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            actor,action,resource,write(detail),space);
    }
    public UUID findShipment(TenantContext tenant,String carrier,String normalized){
        String id=facts.findShipment(tenant.tenant(),carrier,normalized);
        return id==null?null:UUID.fromString(id);
    }
    public UUID shipment(TenantContext tenant,String carrier,String normalized){
        String existing=facts.findShipment(tenant.tenant(),carrier,normalized);
        if(existing!=null)return UUID.fromString(existing);
        UUID id=UUID.randomUUID();
        facts.insertShipment(id,tenant.tenant(),carrier,normalized);
        String stored=facts.shipmentId(tenant.tenant(),carrier,normalized);
        if(stored==null)throw new org.springframework.dao.EmptyResultDataAccessException(1);
        return UUID.fromString(stored);
    }
    public UUID statement(TenantContext tenant,String carrier,String number){
        String existing=facts.findStatement(tenant.tenant(),carrier,number);
        if(existing!=null)return UUID.fromString(existing);
        UUID id=UUID.randomUUID();
        facts.insertStatement(id,tenant.tenant(),carrier,number);
        String stored=facts.statementId(tenant.tenant(),carrier,number);
        if(stored==null)throw new org.springframework.dao.EmptyResultDataAccessException(1);
        return UUID.fromString(stored);
    }
    public UUID chargeLine(TenantContext tenant,UUID statement,String externalLine){
        String existing=facts.chargeLineId(tenant.tenant(),statement,externalLine);
        if(existing!=null)return UUID.fromString(existing);
        UUID id=UUID.randomUUID();
        facts.insertChargeLine(id,tenant.tenant(),statement,externalLine);
        return id;
    }
    public Map<String,Object> latestCharge(TenantContext tenant,UUID line){
        var rows=facts.latestCharge(tenant.tenant(),line);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public UUID chargeRevision(TenantContext tenant,UUID line,int revision,UUID shipment,String tracking,String fee,String kind,
            String currency,BigDecimal amount,UUID sourceDocument,String anchor){
        UUID id=UUID.randomUUID();
        facts.insertChargeRevisionFile(id,tenant.tenant(),line,revision,shipment,tracking,fee,kind,currency,amount,sourceDocument,anchor);
        return id;
    }
    public void inputCharge(TenantContext tenant,UUID input,UUID charge){
        facts.insertInputCharge(tenant.tenant(),input,charge);
    }
    public void pendingAdjustment(TenantContext tenant,UUID source,UUID shipment,String kind,String currency,
            String referenceStatement,String referenceLine,String reason){
        facts.insertPendingAdjustment(UUID.randomUUID(),tenant.tenant(),source,kind,shipment,currency,reason,
            referenceStatement,referenceLine,tenant.actor());
    }
    public void expected(TenantContext tenant,UUID id,UUID run,UUID revision,UUID tariff,String fee,BigDecimal amount,Object formula){
        results.expected(id,tenant.tenant(),run,revision,tariff,fee,amount,write(formula));
    }
    public UUID assessment(TenantContext tenant,UUID run,UUID expected,UUID charge,String calculation,String quality,
            String conclusion,String eligibility,String currency,BigDecimal net,BigDecimal difference){
        UUID id=UUID.randomUUID();
        results.assessment(id,tenant.tenant(),run,expected,charge,calculation,quality,conclusion,eligibility,currency,net,difference);
        return id;
    }
    public void finding(TenantContext tenant,UUID assessment,String code,String reason,String evidence){
        results.finding(UUID.randomUUID(),tenant.tenant(),assessment,code,reason,evidence);
    }
    public void event(TenantContext tenant,String action,String resource,Object detail){
        events.insert(tenant.tenant(),tenant.actor(),action,resource,write(detail));
    }

    /* ---------- batched writes (P1: remove per-row round trips) ---------- */

    /** Existing shipment ids for a tracking chunk, so the caller can upsert only the missing ones. */
    public Map<String,UUID> shipmentIds(TenantContext tenant,String carrier,Collection<String> normalized){
        var out=new HashMap<String,UUID>();
        if(normalized.isEmpty())return out;
        for(var row:facts.shipmentIds(tenant.tenant(),carrier,normalized))
            out.put(row.trackingNormalized(),row.id());
        return out;
    }
    public void insertShipments(TenantContext tenant,String carrier,Collection<String> normalized){
        if(normalized.isEmpty())return;
        var rows=new ArrayList<Map<String,Object>>(normalized.size());
        for(var value:normalized){
            var row=new HashMap<String,Object>(4);
            row.put("id",UUID.randomUUID());row.put("space",tenant.tenant());row.put("carrier",carrier);row.put("normalized",value);
            rows.add(row);
        }
        for(var batch:chunks(rows))facts.insertShipments(batch);
    }
    public void batchShipmentRevisions(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var row:rows){
            var map=new HashMap<String,Object>(20);
            map.put("id",row[0]);map.put("space",row[1]);map.put("input",row[2]);map.put("shipment",row[3]);
            map.put("normalized",row[4]);map.put("raw",row[5]);map.put("shipDate",row[6]);map.put("grams",row[7]);
            map.put("length",row[8]);map.put("width",row[9]);map.put("height",row[10]);map.put("remote",row[11]);
            map.put("status",row[12]);map.put("document",row[13]);map.put("anchor",row[14]);map.put("tariffVersionId",row[15]);
            mapped.add(map);
        }
        for(var batch:chunks(mapped))facts.batchShipmentRevisions(batch);
    }
    public Map<String,UUID> statementIds(TenantContext tenant,String carrier,Collection<String> numbers){
        var out=new HashMap<String,UUID>();
        if(numbers.isEmpty())return out;
        for(var row:facts.statementIds(tenant.tenant(),carrier,numbers))
            out.put(row.statementNumber(),row.id());
        return out;
    }
    public void insertStatements(TenantContext tenant,String carrier,Collection<String> numbers){
        if(numbers.isEmpty())return;
        var rows=new ArrayList<Map<String,Object>>(numbers.size());
        for(var number:numbers){
            var row=new HashMap<String,Object>(4);
            row.put("id",UUID.randomUUID());row.put("space",tenant.tenant());row.put("carrier",carrier);row.put("number",number);
            rows.add(row);
        }
        for(var batch:chunks(rows))facts.insertStatements(batch);
    }
    /** Existing charge line ids for (statement, external line) pairs; uuid[]/text[] 成对 unnest，不做交叉 IN。 */
    public Map<String,UUID> chargeLineIds(TenantContext tenant,List<Object[]> pairs){
        var out=new HashMap<String,UUID>();
        if(pairs.isEmpty())return out;
        var statements=new ArrayList<UUID>(pairs.size());
        var lines=new ArrayList<String>(pairs.size());
        for(var pair:pairs){statements.add((UUID)pair[0]);lines.add(String.valueOf(pair[1]));}
        for(var row:facts.chargeLineIds(tenant.tenant(),statements,lines))
            out.put(row.statementId()+"\u0000"+row.externalLineId(),row.id());
        return out;
    }
    public void insertChargeLines(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var row:rows){
            var map=new HashMap<String,Object>(4);
            map.put("id",row[0]);map.put("space",row[1]);map.put("statement",row[2]);map.put("externalLine",row[3]);
            mapped.add(map);
        }
        for(var batch:chunks(mapped))facts.insertChargeLines(batch);
    }
    public Map<UUID,Map<String,Object>> latestCharges(TenantContext tenant,Collection<UUID> lines){
        var out=new HashMap<UUID,Map<String,Object>>();
        if(lines.isEmpty())return out;
        for(var row:facts.latestCharges(tenant.tenant(),lines)){
            var map=new LinkedHashMap<String,Object>(8);
            map.put("id",row.id());map.put("charge_line_id",row.chargeLineId());map.put("revision",row.revision());
            map.put("fee_code",row.feeCode());map.put("line_kind",row.lineKind());
            map.put("original_amount",row.originalAmount());map.put("shipment_id",row.shipmentId());
            map.put("currency",row.currency());
            out.put(row.chargeLineId(),map);
        }
        return out;
    }
    public void batchChargeRevisions(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var row:rows){
            var map=new HashMap<String,Object>(14);
            map.put("id",row[0]);map.put("space",row[1]);map.put("line",row[2]);map.put("revision",row[3]);
            map.put("shipment",row[4]);map.put("raw",row[5]);map.put("fee",row[6]);map.put("kind",row[7]);
            map.put("currency",row[8]);map.put("amount",row[9]);map.put("document",row[10]);map.put("anchor",row[11]);
            mapped.add(map);
        }
        for(var batch:chunks(mapped))facts.batchChargeRevisions(batch);
    }
    public void batchInputCharges(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var row:rows){
            var map=new HashMap<String,Object>(4);
            map.put("space",row[0]);map.put("input",row[1]);map.put("charge",row[2]);
            mapped.add(map);
        }
        for(var batch:chunks(mapped))facts.batchInputCharges(batch);
    }
    public void batchPendingAdjustments(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var row:rows){
            var map=new HashMap<String,Object>(12);
            map.put("id",row[0]);map.put("space",row[1]);map.put("source",row[2]);map.put("kind",row[3]);
            map.put("shipment",row[4]);map.put("currency",row[5]);map.put("reason",row[6]);
            map.put("refStatement",row[7]);map.put("refLine",row[8]);map.put("actor",tenant.actor());
            mapped.add(map);
        }
        for(var batch:chunks(mapped))facts.batchPendingAdjustments(batch);
    }
    private static List<List<Map<String,Object>>> chunks(List<Map<String,Object>> rows){
        var out=new ArrayList<List<Map<String,Object>>>();
        for(int from=0;from<rows.size();from+=BATCH_ROWS)out.add(rows.subList(from,Math.min(rows.size(),from+BATCH_ROWS)));
        return out;
    }
    public void batchExpected(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var row:rows)mapped.add(row("id",row[0],"space",row[1],"run",row[2],"revision",row[3],"tariff",row[4],
            "fee",row[5],"amount",row[6],"formula",row[7]));
        results.batchExpected(mapped);
    }
    public void batchAssessments(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var row:rows)mapped.add(row("id",row[0],"space",row[1],"run",row[2],"expected",row[3],"charge",row[4],
            "state",row[5],"quality",row[6],"conclusion",row[7],"eligibility",row[8],"currency",row[9],"net",row[10],
            "difference",row[11]));
        results.batchAssessments(mapped);
    }
    public void batchFindings(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var row:rows)mapped.add(row("id",row[0],"space",row[1],"assessment",row[2],"code",row[3],
            "reason",row[4],"evidence",row[5]));
        results.batchFindings(mapped);
    }

    /** Positional row helper: keeps the original `Object[]` caller contract while feeding named XML. */
    private static Map<String,Object> row(Object... keyValues){
        var row=new LinkedHashMap<String,Object>(keyValues.length/2);
        for(int i=0;i<keyValues.length;i+=2)row.put((String)keyValues[i],keyValues[i+1]);
        return row;
    }
}
