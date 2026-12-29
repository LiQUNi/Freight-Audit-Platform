package com.example.freightaudit.reconciliation;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.reconciliation.mapper.ParcelRelationMapper;
import com.example.freightaudit.security.*;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;

/**
 * Relation-based parcel input and recalculation storage. Every method requires a
 * verified tenant; the import runs in one transaction owned by the application service.
 */
@Repository
public class ParcelRelationRepository {
    public static final String KIND="PARCEL_RELATIONS", RULE_VERSION="parcel-relations-1";
    private static final int INSERT_CHUNK=500;
    private final ParcelRelationMapper mapper;
    private final TenantTransactions transactions;
    public ParcelRelationRepository(ParcelRelationMapper mapper,TenantTransactions transactions){this.mapper=mapper;this.transactions=transactions;}

    public <T> T inRead(TenantContext tenant,Supplier<T> action){return transactions.read(tenant,action);}
    public <T> T inWrite(TenantContext tenant,Supplier<T> action){return transactions.write(tenant,action);}
    public <T> T inExecution(TenantContext tenant,int seconds,Supplier<T> action){return transactions.execution(tenant,seconds,action);}

    private static <T> T required(List<T> rows){
        if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
        return rows.getFirst();
    }
    private static Map<String,Object> map(Object... kv){
        var row=new LinkedHashMap<String,Object>();
        for(int i=0;i<kv.length;i+=2)row.put((String)kv[i],kv[i+1]);
        return row;
    }
    private static void chunked(List<Map<String,Object>> rows,Consumer<List<Map<String,Object>>> writer){
        for(int from=0;from<rows.size();from+=INSERT_CHUNK)
            writer.accept(rows.subList(from,Math.min(from+INSERT_CHUNK,rows.size())));
    }
    private static long longValue(Object value){return value==null?0L:((Number)value).longValue();}
    private static int intValue(Object value){return value==null?0:((Number)value).intValue();}

    /* ---------- published contracts ---------- */

    public List<Map<String,Object>> contracts(TenantContext tenant){
        return mapper.relationContracts(tenant.tenant());
    }
    public List<Map<String,Object>> published(TenantContext tenant,String carrier,String contract){
        return mapper.relationPublished(tenant.tenant(),carrier,contract);
    }

    /* ---------- input list and detail ---------- */

    public List<Map<String,Object>> inputs(TenantContext tenant){
        return mapper.relationInputs(tenant.tenant());
    }
    public Map<String,Object> input(TenantContext tenant,UUID input){
        return required(mapper.relationInput(tenant.tenant(),input));
    }
    public List<Map<String,Object>> usedContracts(TenantContext tenant,UUID input,List<String> contractIds){
        if(contractIds!=null&&!contractIds.isEmpty())
            return mapper.relationUsedContractsByIds(tenant.tenant(),contractIds);
        return mapper.relationUsedContractsByInput(tenant.tenant(),input);
    }
    /** Contract versions stamped on this input; frozen into the run statistics at completion. */
    public List<String> usedContractIds(TenantContext tenant,UUID input){
        return mapper.relationUsedContractIds(tenant.tenant(),input);
    }
    public Map<String,Object> totals(TenantContext tenant,UUID input,UUID run){
        var row=required(mapper.relationTotals(tenant.tenant(),input,run));
        BigDecimal billed=(BigDecimal)row.get("billed_total"),net=(BigDecimal)row.get("net_billed_total");
        row.put("adjustment_total",net.subtract(billed));
        row.put("run",run);
        return row;
    }
    /** The finished run's frozen totals; null for runs that never completed. */
    public Map<String,Object> storedTotals(TenantContext tenant,UUID run){
        var row=required(mapper.relationStoredTotals(tenant.tenant(),run));
        Object text=row.get("statistics");
        if(text==null)return null;
        return MAPPER.convertValue(parse(text.toString()),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
    }
    public List<Map<String,Object>> shipmentPage(TenantContext tenant,UUID input,int offset,int limit){
        return mapper.relationShipmentPage(tenant.tenant(),input,limit,offset);
    }
    /**
     * Rating page: only the facts rating needs, ordered by shipment_id so the covering
     * index serves the offset without a sort or heap walk. Contract terms are loaded once
     * per chunk by {@link #ratingTariffs}.
     */
    public List<Map<String,Object>> ratingPage(TenantContext tenant,UUID input,int offset,int limit){
        return mapper.relationRatingPage(tenant.tenant(),input,limit,offset);
    }
    /** Published contract versions used by one input, as id + terms text. */
    public List<Map<String,Object>> ratingTariffs(TenantContext tenant,UUID input){
        return mapper.relationRatingTariffs(tenant.tenant(),input);
    }
    public List<Map<String,Object>> expectedFor(TenantContext tenant,UUID run,List<UUID> revisions){
        if(revisions.isEmpty())return List.of();
        return mapper.relationExpectedFor(tenant.tenant(),run,revisions);
    }
    /**
     * Charges compared for this input: every line linked to the input plus the latest
     * original revision of each fee already on file for the same shipments. The second
     * part makes a cross-month supplement or duplicate visible without changing the
     * earlier input's own historical revision.
     */
    public List<Map<String,Object>> obligationCharges(TenantContext tenant,UUID input,List<UUID> shipments){
        if(shipments.isEmpty())return List.of();
        return mapper.relationObligationCharges(tenant.tenant(),input,shipments);
    }
    /**
     * Rating chunk variant: the 500 shipment ids stay in the database as a page subquery,
     * so the custom plan walks charge_revision_shipment instead of scanning the input.
     */
    public List<Map<String,Object>> obligationChargesPage(TenantContext tenant,UUID input,int offset,int limit){
        return mapper.relationObligationChargesPage(tenant.tenant(),input,limit,offset);
    }
    public List<Map<String,Object>> assessmentsFor(TenantContext tenant,UUID run,List<UUID> revisions,List<UUID> charges){
        var out=new LinkedHashMap<UUID,Map<String,Object>>();
        if(!revisions.isEmpty())
            for(var row:mapper.relationAssessmentsByExpected(tenant.tenant(),run,revisions))
                out.put((UUID)row.get("id"),row);
        if(!charges.isEmpty())
            for(var row:mapper.relationAssessmentsByCharge(tenant.tenant(),run,charges))
                out.put((UUID)row.get("id"),row);
        return out.values().stream().sorted(Comparator.comparing(row->(UUID)row.get("id"))).toList();
    }
    public List<Map<String,Object>> findingsFor(TenantContext tenant,List<UUID> assessments){
        if(assessments.isEmpty())return List.of();
        return mapper.relationFindingsFor(tenant.tenant(),assessments);
    }
    public List<Map<String,Object>> assessmentsForCharges(TenantContext tenant,UUID run,List<UUID> charges){
        if(charges.isEmpty())return List.of();
        return mapper.relationAssessmentsForCharges(tenant.tenant(),run,charges);
    }
    public List<Map<String,Object>> unmatchedCharges(TenantContext tenant,UUID input){
        return mapper.relationUnmatchedCharges(tenant.tenant(),input);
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
        for(var row:mapper.relationAdjustmentsDirect(tenant.tenant(),shipments))
            out.put((UUID)row.get("id"),row);
        for(var row:mapper.relationAdjustmentsPending(tenant.tenant(),shipments))
            out.put((UUID)row.get("id"),row);
        return out.values().stream().sorted(Comparator.comparing(row->(UUID)row.get("id"))).toList();
    }

    public List<Map<String,Object>> duplicateReviews(TenantContext tenant,List<UUID> lines){
        if(lines.isEmpty())return List.of();
        return mapper.relationDuplicateReviews(tenant.tenant(),lines);
    }

    public Map<String,Object> adjustment(TenantContext tenant,UUID id){
        return required(mapper.relationAdjustment(tenant.tenant(),id));
    }

    public Map<String,Object> resolveOriginal(TenantContext tenant,String carrier,String statement,String line){
        var rows=mapper.relationResolveOriginal(tenant.tenant(),carrier,statement,line);
        return rows.isEmpty()?null:rows.getFirst();
    }

    public Map<String,Object> revision(TenantContext tenant,UUID revision){
        var rows=mapper.relationRevision(tenant.tenant(),revision);
        return rows.isEmpty()?null:rows.getFirst();
    }

    public Map<String,Object> revisionRow(TenantContext tenant,UUID line){
        var rows=mapper.relationRevisionRow(tenant.tenant(),line);
        return rows.isEmpty()?null:rows.getFirst();
    }

    public Map<String,Object> lockAdjustment(TenantContext tenant,UUID id){
        return required(mapper.relationLockAdjustment(tenant.tenant(),id));
    }

    public void lockChargeLine(TenantContext tenant,UUID line){
        mapper.relationLockChargeLine(tenant.tenant(),line);
    }

    public BigDecimal confirmedNet(TenantContext tenant,UUID targetLine){
        return required(mapper.relationConfirmedNet(tenant.tenant(),targetLine));
    }

    public int confirmAdjustment(TenantContext tenant,UUID id,UUID targetRevision,UUID shipment,String reason,String actor){
        return mapper.relationConfirmAdjustment(targetRevision,shipment,reason,actor,tenant.tenant(),id);
    }

    public int rejectAdjustment(TenantContext tenant,UUID id,String reason,String actor){
        return mapper.relationRejectAdjustment(reason,actor,tenant.tenant(),id);
    }

    /**
     * Appends a revision when a bill is corrected or when the shipment becomes known.
     * The earlier revision stays immutable; pending adjustments follow the new revision.
     */
    public UUID reviseRevision(TenantContext tenant,UUID oldRevision,UUID shipment,BigDecimal amount){
        var old=required(mapper.relationOldRevision(tenant.tenant(),oldRevision));
        UUID id=UUID.randomUUID();
        mapper.relationInsertRevision(id,tenant.tenant(),(UUID)old.get("charge_line_id"),
            ((Number)old.get("revision")).intValue()+1,shipment,(String)old.get("original_tracking"),
            (String)old.get("fee_code"),(String)old.get("line_kind"),(String)old.get("currency"),amount,
            (BigDecimal)old.get("reported_grams"),(UUID)old.get("source_document_id"),(String)old.get("source_anchor"),
            (String)old.get("origin"),(Boolean)old.get("confirmed"));
        mapper.relationMovePendingAdjustments(id,tenant.tenant(),oldRevision);
        return id;
    }

    public List<UUID> inputsForShipment(TenantContext tenant,List<UUID> shipments){
        if(shipments.isEmpty())return List.of();
        return mapper.relationInputsForShipment(tenant.tenant(),shipments);
    }

    public List<Map<String,Object>> duplicateCandidates(TenantContext tenant,UUID shipment,String fee){
        return mapper.relationDuplicateCandidates(tenant.tenant(),shipment,fee.toUpperCase(Locale.ROOT));
    }

    public Map<String,Object> duplicateReview(TenantContext tenant,UUID line){
        var rows=mapper.relationDuplicateReview(tenant.tenant(),line);
        return rows.isEmpty()?null:rows.getFirst();
    }

    public int insertDuplicateReview(TenantContext tenant,UUID line,UUID canonical,String state,String reason,String actor){
        return mapper.relationInsertDuplicateReview(UUID.randomUUID(),tenant.tenant(),line,canonical,state,reason,actor);
    }

    /* ---------- import writes ---------- */

    public UUID existingDataset(TenantContext tenant,String sha){
        var rows=mapper.relationDatasetId(tenant.tenant(),KIND,sha);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public UUID dataset(TenantContext tenant,UUID id,String name,String sha,String body,String actor){
        UUID existing=existingDataset(tenant,sha);
        if(existing!=null)return existing;
        UUID dataset=UUID.randomUUID();
        mapper.relationInsertDataset(dataset,name,KIND,sha,body,actor,tenant.tenant());
        return required(mapper.relationDatasetId(tenant.tenant(),KIND,sha));
    }
    public UUID inputForDataset(TenantContext tenant,UUID dataset){
        var rows=mapper.relationInputForDataset(tenant.tenant(),dataset);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public UUID insertInput(TenantContext tenant,UUID dataset,String carrier,String contract,String actor){
        UUID id=UUID.randomUUID();
        mapper.relationInsertInput(id,tenant.tenant(),dataset,carrier,contract,actor);
        return id;
    }
    /** The most recent published input for the same carrier/contract supplies the shipment facts of a bill-only input. */
    public UUID latestInput(TenantContext tenant,String carrier,String contract){
        var rows=mapper.relationLatestInput(tenant.tenant(),carrier,contract);
        return rows.isEmpty()?null:rows.getFirst();
    }
    /** Copies confirmed shipment facts to a new input revision; the source input is never modified. */
    public int copyShipmentRevisions(TenantContext tenant,UUID sourceInput,UUID targetInput){
        return mapper.relationCopyShipmentRevisions(tenant.tenant(),sourceInput,targetInput);
    }
    public UUID sourceDocument(TenantContext tenant,String kind,String sha,String media,String filename,long size,String actor,InputStream content){
        var rows=mapper.relationSourceDocument(tenant.tenant(),kind,sha);
        if(!rows.isEmpty())return rows.getFirst();
        UUID id=UUID.randomUUID();
        byte[] bytes;
        try{bytes=content.readAllBytes();}catch(IOException failure){throw new UncheckedIOException(failure);}
        mapper.relationInsertSourceDocument(id,tenant.tenant(),kind,sha,media,filename,size,actor,bytes);
        return id;
    }
    /** An unfinished run for this input: a second confirmation joins it instead of writing in parallel. */
    public UUID activeRun(TenantContext tenant,UUID input){
        var rows=mapper.relationActiveRun(tenant.tenant(),input);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public UUID latestRun(TenantContext tenant,UUID input){
        var rows=mapper.relationLatestRun(tenant.tenant(),input);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public int shipmentCount(TenantContext tenant,UUID input){
        return mapper.relationShipmentCount(tenant.tenant(),input);
    }
    /**
     * Starts a QUEUED run that records the fixed input/contract/implementation digest.
     * The checkpoint starts at zero and only committed chunks advance it.
     */
    public UUID startRun(TenantContext tenant,UUID dataset,UUID input,String actor,LocalDate asOf,String inputDigest,
            String implementation,int totalUnits,String kind){
        lockInput(tenant,input);
        UUID id=UUID.randomUUID();
        var inserted=mapper.relationStartRun(id,dataset,RULE_VERSION,asOf,actor,tenant.tenant(),input,inputDigest,
            implementation,totalUnits,tenant.actor(),tenant.organizationRole(),kind);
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
        required(mapper.relationLockInput(tenant.tenant(),input));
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
        if(mapper.relationSetInputManifest(write(candidate),tenant.tenant(),run)!=1)
            throw new ConcurrentModificationException("批次状态已变化，请刷新后重试");
    }
    private com.fasterxml.jackson.databind.JsonNode manifest(TenantContext tenant,UUID input){
        return parse(required(mapper.relationManifest(tenant.tenant(),input)));
    }
    private void lockManifest(TenantContext tenant,com.fasterxml.jackson.databind.JsonNode manifest){
        mapper.relationLockResources(tenant.tenant(),write(manifest.path("resources")));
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
    }
    public Map<String,Object> run(TenantContext tenant,UUID run){
        var rows=mapper.relationRun(tenant.tenant(),run);
        return rows.isEmpty()?null:rows.getFirst();
    }
    /** Locks the run row for the chunk transaction; the caller verifies the fencing token. */
    public Map<String,Object> lockRun(TenantContext tenant,UUID run){
        return required(mapper.relationLockRun(tenant.tenant(),run));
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
        var rows=mapper.relationClaim(owner,leaseSeconds,tenant.actor(),tenant.organizationRole(),requestedKind,tenant.tenant(),run);
        if(rows.isEmpty())return null;
        var row=rows.getFirst();
        var claimed=new LinkedHashMap<String,Object>();
        claimed.put("token",longValue(row.get("fencing_token")));
        claimed.put("offset",intValue(row.get("chunk_offset")));
        claimed.put("total",intValue(row.get("total_units")));
        claimed.put("manifestDigest",row.get("manifest_digest"));
        claimed.put("requestKind",row.get("request_kind"));
        // Keep the dispatch claim horizon aligned with the configured run lease, not a fixed 600s.
        mapper.relationAlignDispatchClaim(run,leaseSeconds);
        event(tenant,"PARCEL_RELATION_EXECUTION_CLAIMED",run.toString(),Map.of(
            "owner",owner,"token",claimed.get("token"),"kind",claimed.get("requestKind")));
        return claimed;
        });
    }
    public int commitChunk(TenantContext tenant,UUID run,long token,String owner,int offset,int completed,int leaseSeconds){
        return mapper.relationCommitChunk(offset,completed,leaseSeconds,tenant.tenant(),run,token,owner);
    }
    /** The current lease holder confirms a requested cancel after the open chunk is closed. */
    public int cancelConfirmed(TenantContext tenant,UUID run,long token,String owner,String message){
        return mapper.relationCancelConfirmed(message,tenant.tenant(),run,token,owner);
    }
    public int failRun(TenantContext tenant,UUID run,long token,String owner,String reason){
        return mapper.relationFailRun(reason,tenant.tenant(),run,token,owner);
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
            int changed=mapper.relationRejectQueued(tenant.tenant(),run,input,tenant.actor());
            if(changed==1)eventOutside(tenant.tenant(),"system","PARCEL_RELATION_AUTHORIZATION_REVOKED",
                run.toString(),Map.of("reason","AUTHORIZATION_REVOKED"));
            return changed;
        });
    }
    /** Completes the run and publishes its input in the same transaction as the last chunk. */
    public int completeRun(TenantContext tenant,UUID run,long token,String owner,UUID input,int completed,Object statistics){
        int changed=mapper.relationCompleteRun(completed,write(statistics),tenant.tenant(),run,token,owner,input);
        if(changed==1)mapper.relationPublishInput(run,tenant.tenant(),input);
        return changed;
    }
    public Map<String,Object> cancelRun(TenantContext tenant,UUID run){
        var row=required(mapper.relationCancelRunLock(tenant.tenant(),run));
        String state=String.valueOf(row.get("status"));
        if("COMPLETED".equals(state)||"CANCELLED".equals(state))
            throw new IllegalArgumentException("该批次已结束，不能取消");
        if("RUNNING".equals(state)){
            mapper.relationRequestCancel(tenant.tenant(),run);
            return Map.of("id",run,"state","CANCEL_REQUESTED");
        }
        mapper.relationCancelRun(tenant.tenant(),run);
        return Map.of("id",run,"state","CANCELLED");
    }
    /** Digest of the published result rows; resume must reproduce exactly the same value. */
    public String resultDigest(TenantContext tenant,UUID run){
        return required(mapper.relationResultDigest(tenant.tenant(),run));
    }
    /**
     * Startup recovery outside any request identity: the scheduler directory names the
     * tenant, then only lease/status fields of relation runs are updated.
     */
    public int recoverRuns(){
        var rows=mapper.relationOpenRuns();
        int changed=0;
        for(var row:rows){
            UUID id=(UUID)row.get("id");
            String space=String.valueOf(row.get("space"));
            changed+=transactions.recovery(space,()->{
                var locked=mapper.relationLockExpiredRun(space,id);
                if(locked.isEmpty())return 0;
                int cancelled=mapper.relationRecoverCancel(space,id);
                if(cancelled>0){
                    eventOutside(space,"system","RUN_RECOVERED",id.toString(),Map.of("status","CANCELLED"));
                    return cancelled;
                }
                int interrupted=mapper.relationRecoverInterrupted(space,id);
                if(interrupted>0)eventOutside(space,"system","RUN_RECOVERED",id.toString(),Map.of("status","INTERRUPTED"));
                return interrupted;
            });
        }
        return changed;
    }
    private void eventOutside(String space,String actor,String action,String resource,Object detail){
        mapper.relationEvent(actor,action,resource,write(detail),space);
    }
    public UUID findShipment(TenantContext tenant,String carrier,String normalized){
        var rows=mapper.relationFindShipment(tenant.tenant(),carrier,normalized);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public UUID shipment(TenantContext tenant,String carrier,String normalized){
        var rows=mapper.relationFindShipment(tenant.tenant(),carrier,normalized);
        if(!rows.isEmpty())return rows.getFirst();
        UUID id=UUID.randomUUID();
        mapper.relationInsertShipment(id,tenant.tenant(),carrier,normalized);
        return required(mapper.relationFindShipment(tenant.tenant(),carrier,normalized));
    }
    public UUID statement(TenantContext tenant,String carrier,String number){
        var rows=mapper.relationFindStatement(tenant.tenant(),carrier,number);
        if(!rows.isEmpty())return rows.getFirst();
        UUID id=UUID.randomUUID();
        mapper.relationInsertStatement(id,tenant.tenant(),carrier,number);
        return required(mapper.relationFindStatement(tenant.tenant(),carrier,number));
    }
    public UUID chargeLine(TenantContext tenant,UUID statement,String externalLine){
        var rows=mapper.relationFindChargeLine(tenant.tenant(),statement,externalLine);
        if(!rows.isEmpty())return rows.getFirst();
        UUID id=UUID.randomUUID();
        mapper.relationInsertChargeLine(id,tenant.tenant(),statement,externalLine);
        return id;
    }
    public Map<String,Object> latestCharge(TenantContext tenant,UUID line){
        var rows=mapper.relationLatestCharge(tenant.tenant(),line);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public UUID chargeRevision(TenantContext tenant,UUID line,int revision,UUID shipment,String tracking,String fee,String kind,
            String currency,BigDecimal amount,UUID sourceDocument,String anchor){
        UUID id=UUID.randomUUID();
        mapper.relationInsertChargeRevision(id,tenant.tenant(),line,revision,shipment,tracking,fee,kind,currency,amount,sourceDocument,anchor);
        return id;
    }
    public void inputCharge(TenantContext tenant,UUID input,UUID charge){
        mapper.relationInsertInputCharge(tenant.tenant(),input,charge);
    }
    public void pendingAdjustment(TenantContext tenant,UUID source,UUID shipment,String kind,String currency,
            String referenceStatement,String referenceLine,String reason){
        mapper.relationInsertPendingAdjustment(UUID.randomUUID(),tenant.tenant(),source,kind,shipment,currency,reason,
            referenceStatement,referenceLine);
    }
    public void expected(TenantContext tenant,UUID id,UUID run,UUID revision,UUID tariff,String fee,BigDecimal amount,Object formula){
        mapper.relationInsertExpected(id,tenant.tenant(),run,revision,tariff,fee,amount,write(formula));
    }
    public UUID assessment(TenantContext tenant,UUID run,UUID expected,UUID charge,String calculation,String quality,
            String conclusion,String eligibility,String currency,BigDecimal net,BigDecimal difference){
        UUID id=UUID.randomUUID();
        mapper.relationInsertAssessment(id,tenant.tenant(),run,expected,charge,calculation,quality,conclusion,eligibility,currency,net,difference);
        return id;
    }
    public void finding(TenantContext tenant,UUID assessment,String code,String reason,String evidence){
        mapper.relationInsertFinding(UUID.randomUUID(),tenant.tenant(),assessment,code,reason,evidence);
    }
    public void event(TenantContext tenant,String action,String resource,Object detail){
        mapper.relationEvent(tenant.actor(),action,resource,write(detail),tenant.tenant());
    }

    /* ---------- batched writes (P1: remove per-row round trips) ---------- */

    /** Existing shipment ids for a tracking chunk, so the caller can upsert only the missing ones. */
    public Map<String,UUID> shipmentIds(TenantContext tenant,String carrier,Collection<String> normalized){
        var out=new HashMap<String,UUID>();
        if(normalized.isEmpty())return out;
        var values=new ArrayList<>(normalized);
        for(var row:mapper.relationShipmentIds(tenant.tenant(),carrier,values))
            out.put(String.valueOf(row.get("tracking_normalized")),(UUID)row.get("id"));
        return out;
    }
    public void insertShipments(TenantContext tenant,String carrier,Collection<String> normalized){
        if(normalized.isEmpty())return;
        var rows=new ArrayList<Map<String,Object>>(normalized.size());
        for(var value:normalized)rows.add(map("id",UUID.randomUUID(),"space",tenant.tenant(),"carrier",carrier,"normalized",value));
        chunked(rows,mapper::relationInsertShipments);
    }
    public void batchShipmentRevisions(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var r:rows)mapped.add(map("id",r[0],"space",r[1],"input",r[2],"shipment",r[3],"trackingNormalized",r[4],
            "originalTracking",r[5],"shipDate",r[6],"scaleGrams",r[7],"lengthCm",r[8],"widthCm",r[9],"heightCm",r[10],
            "remoteAuthorized",r[11],"status",r[12],"sourceDocument",r[13],"anchor",r[14],"tariffVersionId",r[15]));
        chunked(mapped,mapper::relationInsertShipmentRevisions);
    }
    public Map<String,UUID> statementIds(TenantContext tenant,String carrier,Collection<String> numbers){
        var out=new HashMap<String,UUID>();
        if(numbers.isEmpty())return out;
        var values=new ArrayList<>(numbers);
        for(var row:mapper.relationStatementIds(tenant.tenant(),carrier,values))
            out.put(String.valueOf(row.get("statement_number")),(UUID)row.get("id"));
        return out;
    }
    public void insertStatements(TenantContext tenant,String carrier,Collection<String> numbers){
        if(numbers.isEmpty())return;
        var rows=new ArrayList<Map<String,Object>>(numbers.size());
        for(var number:numbers)rows.add(map("id",UUID.randomUUID(),"space",tenant.tenant(),"carrier",carrier,"number",number));
        chunked(rows,mapper::relationInsertStatements);
    }
    /** Existing charge line ids for (statement, external line) pairs. */
    public Map<String,UUID> chargeLineIds(TenantContext tenant,List<Object[]> pairs){
        var out=new HashMap<String,UUID>();
        if(pairs.isEmpty())return out;
        var mapped=new ArrayList<Map<String,Object>>(pairs.size());
        for(var pair:pairs)mapped.add(map("statementId",pair[0],"externalLineId",String.valueOf(pair[1])));
        for(var row:mapper.relationChargeLineIds(tenant.tenant(),mapped))
            out.put(row.get("statement_id")+"\u0000"+row.get("external_line_id"),(UUID)row.get("id"));
        return out;
    }
    public void insertChargeLines(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var r:rows)mapped.add(map("id",r[0],"space",r[1],"statement",r[2],"externalLine",r[3]));
        chunked(mapped,mapper::relationInsertChargeLines);
    }
    public Map<UUID,Map<String,Object>> latestCharges(TenantContext tenant,Collection<UUID> lines){
        var out=new HashMap<UUID,Map<String,Object>>();
        if(lines.isEmpty())return out;
        var values=new ArrayList<>(lines);
        for(var row:mapper.relationLatestCharges(tenant.tenant(),values))
            out.put((UUID)row.get("charge_line_id"),row);
        return out;
    }
    public void batchChargeRevisions(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var r:rows)mapped.add(map("id",r[0],"space",r[1],"line",r[2],"revision",r[3],"shipment",r[4],
            "tracking",r[5],"fee",r[6],"kind",r[7],"currency",r[8],"amount",r[9],"document",r[10],"anchor",r[11]));
        chunked(mapped,mapper::relationInsertChargeRevisions);
    }
    public void batchInputCharges(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var r:rows)mapped.add(map("space",r[0],"input",r[1],"charge",r[2]));
        chunked(mapped,mapper::relationInsertInputCharges);
    }
    public void batchPendingAdjustments(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var r:rows)mapped.add(map("id",r[0],"space",r[1],"source",r[2],"kind",r[3],"shipment",r[4],
            "currency",r[5],"reason",r[6],"referenceStatement",r[7],"referenceLine",r[8]));
        chunked(mapped,mapper::relationInsertPendingAdjustments);
    }
    public void batchExpected(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var r:rows)mapped.add(map("id",r[0],"space",r[1],"run",r[2],"revision",r[3],"tariff",r[4],"fee",r[5],
            "amount",r[6],"formula",r[7]));
        chunked(mapped,mapper::relationInsertExpectedBatch);
    }
    public void batchAssessments(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var r:rows)mapped.add(map("id",r[0],"space",r[1],"run",r[2],"expected",r[3],"charge",r[4],
            "calculation",r[5],"quality",r[6],"conclusion",r[7],"eligibility",r[8],"currency",r[9],"net",r[10],"difference",r[11]));
        chunked(mapped,mapper::relationInsertAssessments);
    }
    public void batchFindings(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        var mapped=new ArrayList<Map<String,Object>>(rows.size());
        for(var r:rows)mapped.add(map("id",r[0],"space",r[1],"assessment",r[2],"code",r[3],"reason",r[4],"evidence",r[5]));
        chunked(mapped,mapper::relationInsertFindings);
    }
}
