package com.example.freightaudit.reconciliation;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.security.*;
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
    private final JdbcTemplate jdbc;
    private final TenantTransactions transactions;
    public ParcelRelationRepository(JdbcTemplate jdbc,TenantTransactions transactions){this.jdbc=jdbc;this.transactions=transactions;}

    public <T> T inRead(TenantContext tenant,Supplier<T> action){return transactions.read(tenant,action);}
    public <T> T inWrite(TenantContext tenant,Supplier<T> action){return transactions.write(tenant,action);}
    public <T> T inExecution(TenantContext tenant,int seconds,Supplier<T> action){return transactions.execution(tenant,seconds,action);}

    /* ---------- published contracts ---------- */

    public List<Map<String,Object>> contracts(TenantContext tenant){
        return jdbc.queryForList("""
            select carrier,contract,count(*) as versions,min(start_date) as from_date,max(end_date) as through_date
            from tariff_version where space=? and status='PUBLISHED'
            group by carrier,contract order by carrier,contract
            """,tenant.tenant());
    }
    public List<Map<String,Object>> published(TenantContext tenant,String carrier,String contract){
        return jdbc.queryForList("""
            select id,start_date,end_date,terms::text as terms
            from tariff_version where space=? and carrier=? and contract=? and status='PUBLISHED'
            order by start_date,id
            """,tenant.tenant(),carrier,contract);
    }

    /* ---------- input list and detail ---------- */

    public List<Map<String,Object>> inputs(TenantContext tenant){
        return jdbc.queryForList("""
            select i.id,i.dataset_id,i.carrier,i.contract_number,i.status,i.created_at,i.published_at,
             i.published_run_id,d.name,d.sha256,r.id as run_id,r.status as run_status,r.completed_count,
             r.chunk_offset,r.total_units,r.error as run_error,r.cancel_requested,
             (select count(*) from parcel_shipment_revision v where v.space=i.space and v.input_revision_id=i.id) as shipments,
             (select count(*) from input_charge c where c.space=i.space and c.input_revision_id=i.id) as charges,
             (select count(*) from charge_assessment a where a.space=i.space and a.run_id=i.published_run_id) as assessments
            from parcel_input_revision i
            join dataset d on d.space=i.space and d.id=i.dataset_id
            left join lateral (
             select r.id,r.status,r.completed_count,r.chunk_offset,r.total_units,r.error,r.cancel_requested
             from audit_run r where r.space=i.space and r.input_revision_id=i.id
             order by r.created_at desc,r.id desc limit 1
            ) r on true
            where i.space=? order by i.created_at desc
            """,tenant.tenant());
    }
    public Map<String,Object> input(TenantContext tenant,UUID input){
        return jdbc.queryForMap("""
            select i.id,i.dataset_id,i.carrier,i.contract_number,i.status,i.created_at,i.published_at,
             i.version,i.published_run_id,d.name,d.sha256,d.created_by,
             r.id as run_id,r.status as run_status,r.rule_version,r.completed_count,r.created_at as run_created_at,
             r.chunk_offset as run_offset,r.total_units as run_total,r.error as run_error,
             r.cancel_requested as run_cancel_requested,r.fencing_token as run_generation,
             r.lease_owner as run_lease_owner,r.lease_expires_at as run_lease_expires_at,
             r.started_at as run_started_at,r.finished_at as run_finished_at,
             r.input_digest as run_input_digest,r.implementation_id as run_implementation,
             p.completed_count as published_count
            from parcel_input_revision i
            join dataset d on d.space=i.space and d.id=i.dataset_id
            left join audit_run p on p.space=i.space and p.id=i.published_run_id
            left join lateral (
             select r.id,r.status,r.rule_version,r.completed_count,r.created_at,r.chunk_offset,r.total_units,
              r.error,r.cancel_requested,r.fencing_token,r.lease_owner,r.lease_expires_at,r.started_at,
              r.finished_at,r.input_digest,r.implementation_id
             from audit_run r where r.space=i.space and r.input_revision_id=i.id
             order by r.created_at desc,r.id desc limit 1
            ) r on true
            where i.space=? and i.id=?
            """,tenant.tenant(),input);
    }
    public List<Map<String,Object>> usedContracts(TenantContext tenant,UUID input,List<String> contractIds){
        if(contractIds!=null&&!contractIds.isEmpty()){
            var args=new ArrayList<Object>();
            args.add(tenant.tenant());
            var in=new StringBuilder();
            for(String id:contractIds){in.append(in.isEmpty()?"":",").append("?::uuid");args.add(id);}
            return jdbc.queryForList("select t.id,t.start_date,t.end_date,t.terms::text as terms from tariff_version t"
                +" where t.space=? and t.id in ("+in+") order by t.start_date",args.toArray());
        }
        return jdbc.queryForList("""
            select t.id,t.start_date,t.end_date,t.terms::text as terms
            from tariff_version t
            where t.space=? and t.id in (
             select distinct v.tariff_version_id from parcel_shipment_revision v
             where v.space=? and v.input_revision_id=? and v.tariff_version_id is not null)
            order by t.start_date
            """,tenant.tenant(),tenant.tenant(),input);
    }
    /** Contract versions stamped on this input; frozen into the run statistics at completion. */
    public List<String> usedContractIds(TenantContext tenant,UUID input){
        return jdbc.queryForList("select distinct tariff_version_id::text as id from parcel_shipment_revision"
            +" where space=? and input_revision_id=? and tariff_version_id is not null order by 1",
            String.class,tenant.tenant(),input);
    }
    public Map<String,Object> totals(TenantContext tenant,UUID input,UUID run){
        var row=jdbc.queryForMap("""
            select
             (select count(*) from parcel_shipment_revision where space=? and input_revision_id=?) as shipments,
             (select count(*) from input_charge where space=? and input_revision_id=?) as charges,
             (select count(*) from charge_assessment where space=? and run_id=?) as assessments,
             (select count(*) from charge_assessment where space=? and run_id=? and calculation_state='UNRATEABLE') as unrateable,
             (select count(*) from charge_assessment where space=? and run_id=? and quality='NEEDS_EVIDENCE') as needs_evidence,
             (select count(*) from charge_assessment where space=? and run_id=? and eligibility='ELIGIBLE') as eligible_count,
             (select coalesce(sum(amount),0) from expected_charge where space=? and run_id=?) as expected_total,
             (select coalesce(sum(difference),0) from charge_assessment where space=? and run_id=? and eligibility='ELIGIBLE') as eligible_total,
             (select coalesce(sum(c.original_amount),0) from charge_assessment a
               join charge_revision c on c.space=a.space and c.id=a.charge_revision_id
               join parcel_shipment_revision v on v.space=c.space and v.shipment_id=c.shipment_id and v.input_revision_id=?
              where a.space=? and a.run_id=? and c.line_kind='ORIGINAL') as billed_total,
             (select coalesce(sum(a.net_billed),0) from charge_assessment a
               join charge_revision c on c.space=a.space and c.id=a.charge_revision_id
               join parcel_shipment_revision v on v.space=c.space and v.shipment_id=c.shipment_id and v.input_revision_id=?
              where a.space=? and a.run_id=? and c.line_kind='ORIGINAL') as net_billed_total,
             (select coalesce(sum(difference),0) from charge_assessment where space=? and run_id=? and difference>0) as over_total,
             (select count(*) from charge_adjustment where space=? and state='CONFIRMED' and shipment_id in
               (select shipment_id from parcel_shipment_revision where space=? and input_revision_id=?)) as confirmed_adjustments
            """,tenant.tenant(),input,tenant.tenant(),input,tenant.tenant(),run,tenant.tenant(),run,tenant.tenant(),run,
            tenant.tenant(),run,tenant.tenant(),run,tenant.tenant(),run,input,tenant.tenant(),run,input,tenant.tenant(),run,
            tenant.tenant(),run,tenant.tenant(),tenant.tenant(),input);
        BigDecimal billed=(BigDecimal)row.get("billed_total"),net=(BigDecimal)row.get("net_billed_total");
        row.put("adjustment_total",net.subtract(billed));
        row.put("run",run);
        return row;
    }
    /** The finished run's frozen totals; null for runs that never completed. */
    public Map<String,Object> storedTotals(TenantContext tenant,UUID run){
        var text=jdbc.queryForObject("select statistics::text from audit_run where space=? and id=?",
            String.class,tenant.tenant(),run);
        if(text==null)return null;
        return MAPPER.convertValue(parse(text),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
    }
    public List<Map<String,Object>> shipmentPage(TenantContext tenant,UUID input,int offset,int limit){
        return jdbc.queryForList("""
            select v.id as revision_id,v.shipment_id,s.tracking_normalized,v.original_tracking,v.ship_date,v.status,
             v.remote_authorized,v.scale_grams,v.length_cm,v.width_cm,v.height_cm,v.tariff_version_id,
             t.start_date,t.end_date,t.terms::text as terms
            from (
             select id from parcel_shipment_revision
             where space=? and input_revision_id=?
             order by tracking_normalized limit ? offset ?
            ) page
            join parcel_shipment_revision v on v.space=? and v.id=page.id
            join parcel_shipment s on s.space=v.space and s.id=v.shipment_id
            left join tariff_version t on t.space=v.space and t.id=v.tariff_version_id
            order by s.tracking_normalized
            """,tenant.tenant(),input,limit,offset,tenant.tenant());
    }
    /**
     * Rating page: only the facts rating needs, ordered by shipment_id so the covering
     * index serves the offset without a sort or heap walk. Contract terms are loaded once
     * per chunk by {@link #ratingTariffs}.
     */
    public List<Map<String,Object>> ratingPage(TenantContext tenant,UUID input,int offset,int limit){
        return jdbc.queryForList("""
            select v.id as revision_id,v.shipment_id,v.status,v.remote_authorized,
             v.scale_grams,v.length_cm,v.width_cm,v.height_cm,v.tariff_version_id
            from parcel_shipment_revision v
            where v.space=? and v.input_revision_id=?
            order by v.shipment_id limit ? offset ?
            """,tenant.tenant(),input,limit,offset);
    }
    /** Published contract versions used by one input, as id + terms text. */
    public List<Map<String,Object>> ratingTariffs(TenantContext tenant,UUID input){
        return jdbc.queryForList("""
            select t.id,t.terms::text as terms
            from tariff_version t
            where t.space=? and t.id in (
              select distinct v.tariff_version_id from parcel_shipment_revision v
              where v.space=? and v.input_revision_id=? and v.tariff_version_id is not null)
            """,tenant.tenant(),tenant.tenant(),input);
    }
    public List<Map<String,Object>> expectedFor(TenantContext tenant,UUID run,List<UUID> revisions){
        if(revisions.isEmpty())return List.of();
        return jdbc.queryForList("""
            select id,shipment_revision_id,fee_code,amount,formula::text as formula
            from expected_charge where space=? and run_id=? and shipment_revision_id in (%s)
            order by shipment_revision_id,fee_code
            """.formatted(marks(revisions.size())),args(tenant,run,revisions));
    }
    /**
     * Charges compared for this input: every line linked to the input plus the latest
     * original revision of each fee already on file for the same shipments. The second
     * part makes a cross-month supplement or duplicate visible without changing the
     * earlier input's own historical revision.
     */
    public List<Map<String,Object>> obligationCharges(TenantContext tenant,UUID input,List<UUID> shipments){
        if(shipments.isEmpty())return List.of();
        var args=new ArrayList<Object>();
        args.add(tenant.tenant());args.addAll(shipments);args.add(input);
        args.add(tenant.tenant());args.addAll(shipments);
        return jdbc.queryForList("with "+obligationSql("in ("+marks(shipments.size())+")"),args.toArray());
    }
    /**
     * Rating chunk variant: the 500 shipment ids stay in the database as a page subquery,
     * so the custom plan walks charge_revision_shipment instead of scanning the input.
     */
    public List<Map<String,Object>> obligationChargesPage(TenantContext tenant,UUID input,int offset,int limit){
        var args=new ArrayList<Object>();
        args.add(tenant.tenant());args.add(input);args.add(limit);args.add(offset);
        args.add(tenant.tenant());args.add(input);args.add(tenant.tenant());
        return jdbc.queryForList("with page as materialized (select shipment_id from parcel_shipment_revision"
            +" where space=? and input_revision_id=? order by shipment_id limit ? offset ?), "
            +obligationSql("in (select shipment_id from page)"),args.toArray());
    }
    private static String obligationSql(String filter){
        return """
            input_lines as (
             select c.charge_line_id,c.id as charge_revision_id,c.shipment_id,c.fee_code,c.line_kind,
              c.original_amount,c.currency,c.original_tracking,c.revision,
              l.external_line_id,st.statement_number,st.carrier,c.created_at as charge_created_at
             from charge_revision c
             join charge_line l on l.space=c.space and l.id=c.charge_line_id
             join carrier_statement st on st.space=l.space and st.id=l.statement_id
             where c.space=? and c.shipment_id %s
              and exists(select 1 from input_charge ic where ic.space=c.space
               and ic.charge_revision_id=c.id and ic.input_revision_id=?)
            ), history as (
             select distinct on (c.charge_line_id)
              c.charge_line_id,c.id as charge_revision_id,c.shipment_id,c.fee_code,c.line_kind,
              c.original_amount,c.currency,c.original_tracking,c.revision,
              l.external_line_id,st.statement_number,st.carrier,c.created_at as charge_created_at
             from charge_revision c
             join charge_line l on l.space=c.space and l.id=c.charge_line_id
             join carrier_statement st on st.space=l.space and st.id=l.statement_id
             where c.space=? and c.shipment_id %s and c.line_kind='ORIGINAL'
             order by c.charge_line_id,c.revision desc
            )
            select * from input_lines
            union all
            select h.* from history h
            where not exists(select 1 from input_lines i where i.charge_line_id=h.charge_line_id)
            order by statement_number,external_line_id
            """.formatted(filter,filter);
    }
    public List<Map<String,Object>> assessmentsFor(TenantContext tenant,UUID run,List<UUID> revisions,List<UUID> charges){
        var out=new LinkedHashMap<UUID,Map<String,Object>>();
        if(!revisions.isEmpty()){
            var args=new ArrayList<Object>();
            args.add(tenant.tenant());args.add(run);args.addAll(revisions);args.add(tenant.tenant());args.add(run);
            for(var row:jdbc.queryForList(assessmentByExpectedSql("e.shipment_revision_id in ("
                    +marks(revisions.size())+")"),args.toArray()))
                out.put((UUID)row.get("id"),row);
        }
        if(!charges.isEmpty()){
            var args=new ArrayList<Object>();
            args.add(tenant.tenant());args.addAll(charges);args.add(tenant.tenant());args.add(run);
            for(var row:jdbc.queryForList(assessmentSql("c.shipment_id in ("+marks(charges.size())+")"),args.toArray()))
                out.put((UUID)row.get("id"),row);
        }
        return out.values().stream().sorted(Comparator.comparing(row->(UUID)row.get("id"))).toList();
    }
    /** One index-friendly branch per filter; an OR across two outer joins made the planner scan the run. */
    private static String assessmentSql(String filter){
        return """
            with targets as materialized (
             select c.id from charge_revision c where c.space=? and (%s)
            )
            select a.id,a.charge_revision_id,a.expected_charge_id,a.calculation_state,a.quality,a.conclusion,
             a.eligibility,a.currency,a.net_billed,a.difference,e.fee_code as expected_fee,
             c.shipment_id as charge_shipment,c.fee_code as charge_fee
            from targets t
            cross join lateral (
             select x.* from charge_assessment x
             where x.space=? and x.run_id=? and x.charge_revision_id=t.id offset 0
            ) a
            left join expected_charge e on e.space=a.space and e.id=a.expected_charge_id
            left join charge_revision c on c.space=a.space and c.id=a.charge_revision_id
            order by a.id
            """.formatted(filter);
    }
    /** Drive the expected-charge assessment branch from the 50 revisions instead of the run. */
    private static String assessmentByExpectedSql(String filter){
        return """
            with targets as materialized (
             select e.id from expected_charge e where e.space=? and e.run_id=? and (%s)
            )
            select a.id,a.charge_revision_id,a.expected_charge_id,a.calculation_state,a.quality,a.conclusion,
             a.eligibility,a.currency,a.net_billed,a.difference,e.fee_code as expected_fee,
             c.shipment_id as charge_shipment,c.fee_code as charge_fee
            from targets t
            cross join lateral (
             select x.* from charge_assessment x
             where x.space=? and x.run_id=? and x.expected_charge_id=t.id offset 0
            ) a
            left join expected_charge e on e.space=a.space and e.id=a.expected_charge_id
            left join charge_revision c on c.space=a.space and c.id=a.charge_revision_id
            order by a.id
            """.formatted(filter);
    }
    public List<Map<String,Object>> findingsFor(TenantContext tenant,List<UUID> assessments){
        if(assessments.isEmpty())return List.of();
        var args=new ArrayList<Object>();args.add(tenant.tenant());args.addAll(assessments);
        return jdbc.queryForList("""
            select assessment_id,code,reason,evidence_status from charge_finding
            where space=? and assessment_id in (%s) order by code
            """.formatted(marks(assessments.size())),args.toArray());
    }
    public List<Map<String,Object>> assessmentsForCharges(TenantContext tenant,UUID run,List<UUID> charges){
        if(charges.isEmpty())return List.of();
        var args=new ArrayList<Object>();args.add(tenant.tenant());args.add(run);args.addAll(charges);
        return jdbc.queryForList("""
            select a.id,a.charge_revision_id,a.expected_charge_id,a.calculation_state,a.quality,a.conclusion,
             a.eligibility,a.currency,a.net_billed,a.difference,e.fee_code as expected_fee,
             c.shipment_id as charge_shipment,c.fee_code as charge_fee
            from charge_assessment a
            left join expected_charge e on e.space=a.space and e.id=a.expected_charge_id
            left join charge_revision c on c.space=a.space and c.id=a.charge_revision_id
            where a.space=? and a.run_id=? and a.charge_revision_id in (%s)
            order by a.id
            """.formatted(marks(charges.size())),args.toArray());
    }
    public List<Map<String,Object>> unmatchedCharges(TenantContext tenant,UUID input){
        return jdbc.queryForList("""
            select c.id as charge_revision_id,c.fee_code,c.line_kind,c.original_amount,c.currency,
             l.external_line_id,st.statement_number
            from charge_revision c
            join input_charge ic on ic.space=c.space and ic.charge_revision_id=c.id and ic.input_revision_id=?
            join charge_line l on l.space=c.space and l.id=c.charge_line_id
            join carrier_statement st on st.space=l.space and st.id=l.statement_id
            where c.space=? and c.shipment_id is null
            order by st.statement_number,l.external_line_id
            """,input,tenant.tenant());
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
        var direct=new ArrayList<Object>();
        direct.add(tenant.tenant());direct.addAll(shipments);
        for(var row:jdbc.queryForList(adjustmentSql("a.shipment_id in ("+marks(shipments.size())+")"),direct.toArray()))
            out.put((UUID)row.get("id"),row);
        var pending=new ArrayList<Object>();
        pending.add(tenant.tenant());pending.addAll(shipments);
        for(var row:jdbc.queryForList(adjustmentSql("a.shipment_id is null and p.shipment_id in ("
                +marks(shipments.size())+")"),pending.toArray()))
            out.put((UUID)row.get("id"),row);
        return out.values().stream().sorted(Comparator.comparing(row->(UUID)row.get("id"))).toList();
    }
    /** Direct rows are found by shipment_id; only unassigned rows need the reference lookup. */
    private static String adjustmentSql(String filter){
        return """
            select a.id,a.state,a.kind,a.shipment_id,a.currency,a.reference_statement,a.reference_line,
             a.reason,a.target_revision_id,a.source_revision_id,a.resolved_by,a.resolved_at,
             s.charge_line_id as source_line_id,s.shipment_id as source_shipment,s.original_amount as source_amount,
             s.fee_code as source_fee,s.original_tracking,sl.external_line_id as source_line,
             sst.statement_number as source_statement,
             t.charge_line_id as target_line_id,t.original_amount as target_amount,t.fee_code as target_fee,
             tl.external_line_id as target_line,tst.statement_number as target_statement,
             p.id as proposed_revision_id,p.charge_line_id as proposed_line_id,p.original_amount as proposed_amount,
             p.fee_code as proposed_fee,pl.external_line_id as proposed_line,pst.statement_number as proposed_statement
            from charge_adjustment a
            join charge_revision s on s.space=a.space and s.id=a.source_revision_id
            join charge_line sl on sl.space=s.space and sl.id=s.charge_line_id
            join carrier_statement sst on sst.space=sl.space and sst.id=sl.statement_id
            left join charge_revision t on t.space=a.space and t.id=a.target_revision_id
            left join charge_line tl on tl.space=t.space and tl.id=t.charge_line_id
            left join carrier_statement tst on tst.space=tl.space and tst.id=tl.statement_id
            left join lateral (
             select rc.id,rc.charge_line_id,rc.original_amount,rc.fee_code,rc.shipment_id
             from charge_line rl
             join carrier_statement rst on rst.space=rl.space and rst.id=rl.statement_id
             join charge_revision rc on rc.space=rl.space and rc.charge_line_id=rl.id and rc.line_kind='ORIGINAL'
             where rl.space=a.space and rst.carrier=sst.carrier
              and rl.external_line_id=a.reference_line
              and rst.statement_number=coalesce(a.reference_statement,sst.statement_number)
              and rc.shipment_id is not null
             order by rc.revision desc limit 1
            ) p on true
            left join charge_line pl on pl.space=a.space and pl.id=p.charge_line_id
            left join carrier_statement pst on pst.space=pl.space and pst.id=pl.statement_id
            where a.space=? and a.state in ('PENDING','CONFIRMED','REJECTED') and (%s)
            order by sst.statement_number,sl.external_line_id
            """.formatted(filter);
    }

    public List<Map<String,Object>> duplicateReviews(TenantContext tenant,List<UUID> lines){
        if(lines.isEmpty())return List.of();
        var args=new ArrayList<Object>();args.add(tenant.tenant());args.addAll(lines);
        return jdbc.queryForList("""
            select charge_line_id,canonical_line_id,state,reason,reviewed_by,created_at
            from charge_duplicate_review where space=? and charge_line_id in (%s)
            """.formatted(marks(lines.size())),args.toArray());
    }

    public Map<String,Object> adjustment(TenantContext tenant,UUID id){
        return jdbc.queryForMap("""
            select a.id,a.state,a.kind,a.currency,a.shipment_id,a.reference_statement,a.reference_line,a.reason,
             a.source_revision_id,a.target_revision_id,a.resolved_by,a.resolved_at,
             s.charge_line_id as source_line_id,s.shipment_id as source_shipment,s.original_amount as source_amount,
             s.fee_code as source_fee,s.original_tracking,s.line_kind as source_kind,
             sl.external_line_id as source_line,sst.statement_number as source_statement,sst.carrier
            from charge_adjustment a
            join charge_revision s on s.space=a.space and s.id=a.source_revision_id
            join charge_line sl on sl.space=s.space and sl.id=s.charge_line_id
            join carrier_statement sst on sst.space=sl.space and sst.id=sl.statement_id
            where a.space=? and a.id=?
            """,tenant.tenant(),id);
    }

    public Map<String,Object> resolveOriginal(TenantContext tenant,String carrier,String statement,String line){
        var rows=jdbc.queryForList("""
            select rc.id,rc.charge_line_id,rc.revision,rc.shipment_id,rc.currency,rc.fee_code,rc.original_amount,rc.line_kind
            from carrier_statement rst
            join charge_line rl on rl.space=rst.space and rl.statement_id=rst.id
            join charge_revision rc on rc.space=rl.space and rc.charge_line_id=rl.id and rc.line_kind='ORIGINAL'
            where rst.space=? and rst.carrier=? and rst.statement_number=? and rl.external_line_id=?
            order by rc.revision desc limit 1
            """,tenant.tenant(),carrier,statement,line);
        return rows.isEmpty()?null:rows.getFirst();
    }

    public Map<String,Object> revision(TenantContext tenant,UUID revision){
        var rows=jdbc.queryForList("""
            select id,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency,
             original_amount,reported_grams,source_document_id,source_anchor,origin,confirmed
            from charge_revision where space=? and id=?
            """,tenant.tenant(),revision);
        return rows.isEmpty()?null:rows.getFirst();
    }

    public Map<String,Object> revisionRow(TenantContext tenant,UUID line){
        var rows=jdbc.queryForList("""
            select id,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency,
             original_amount,reported_grams,source_document_id,source_anchor,origin,confirmed
            from charge_revision where space=? and charge_line_id=? order by revision desc limit 1
            """,tenant.tenant(),line);
        return rows.isEmpty()?null:rows.getFirst();
    }

    public Map<String,Object> lockAdjustment(TenantContext tenant,UUID id){
        return jdbc.queryForMap("select id,state,target_revision_id,source_revision_id,shipment_id,currency,kind "
            +"from charge_adjustment where space=? and id=? for update",tenant.tenant(),id);
    }

    public void lockChargeLine(TenantContext tenant,UUID line){
        jdbc.queryForList("select id from charge_line where space=? and id=? for update",tenant.tenant(),line);
    }

    public BigDecimal confirmedNet(TenantContext tenant,UUID targetLine){
        return jdbc.queryForObject("""
            select coalesce(sum(s.original_amount),0) from charge_adjustment a
            join charge_revision s on s.space=a.space and s.id=a.source_revision_id
            where a.space=? and a.state='CONFIRMED' and a.target_revision_id in
             (select id from charge_revision where space=? and charge_line_id=?)
            """,BigDecimal.class,tenant.tenant(),tenant.tenant(),targetLine);
    }

    public int confirmAdjustment(TenantContext tenant,UUID id,UUID targetRevision,UUID shipment,String reason,String actor){
        return jdbc.update("""
            update charge_adjustment set target_revision_id=?,shipment_id=?,state='CONFIRMED',
             reason=case when ?='' then reason else reason||E'\\n处理：'||? end,
             resolved_by=?,resolved_at=now(),version=version+1
            where space=? and id=? and state='PENDING'
            """,targetRevision,shipment,reason,reason,actor,tenant.tenant(),id);
    }

    public int rejectAdjustment(TenantContext tenant,UUID id,String reason,String actor){
        return jdbc.update("""
            update charge_adjustment set state='REJECTED',
             reason=reason||E'\\n处理：'||?,resolved_by=?,resolved_at=now(),version=version+1
            where space=? and id=? and state='PENDING'
            """,reason,actor,tenant.tenant(),id);
    }

    /**
     * Appends a revision when a bill is corrected or when the shipment becomes known.
     * The earlier revision stays immutable; pending adjustments follow the new revision.
     */
    public UUID reviseRevision(TenantContext tenant,UUID oldRevision,UUID shipment,BigDecimal amount){
        var old=jdbc.queryForMap("select * from charge_revision where space=? and id=?",tenant.tenant(),oldRevision);
        UUID id=UUID.randomUUID();
        jdbc.update("""
            insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,
             line_kind,currency,original_amount,reported_grams,source_document_id,source_anchor,origin,confirmed)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,id,tenant.tenant(),old.get("charge_line_id"),((Number)old.get("revision")).intValue()+1,shipment,
            old.get("original_tracking"),old.get("fee_code"),old.get("line_kind"),old.get("currency"),amount,
            old.get("reported_grams"),old.get("source_document_id"),old.get("source_anchor"),old.get("origin"),
            old.get("confirmed"));
        jdbc.update("update charge_adjustment set source_revision_id=? where space=? and source_revision_id=? and state='PENDING'",
            id,tenant.tenant(),oldRevision);
        return id;
    }

    public List<UUID> inputsForShipment(TenantContext tenant,List<UUID> shipments){
        if(shipments.isEmpty())return List.of();
        var args=new ArrayList<Object>();args.add(tenant.tenant());args.addAll(shipments);
        return jdbc.queryForList("""
            select distinct input_revision_id from parcel_shipment_revision
            where space=? and shipment_id in (%s)
            """.formatted(marks(shipments.size())),UUID.class,args.toArray());
    }

    public List<Map<String,Object>> duplicateCandidates(TenantContext tenant,UUID shipment,String fee){
        return jdbc.queryForList("""
            select * from (
             select distinct on (c.charge_line_id)
              c.charge_line_id,c.id as charge_revision_id,c.original_amount,c.currency,c.revision,
              l.external_line_id,st.statement_number,c.created_at as charge_created_at
             from charge_revision c
             join charge_line l on l.space=c.space and l.id=c.charge_line_id
             join carrier_statement st on st.space=l.space and st.id=l.statement_id
             where c.space=? and c.shipment_id=? and c.line_kind='ORIGINAL' and upper(c.fee_code)=?
             order by c.charge_line_id,c.revision desc
            ) t order by charge_created_at,statement_number,external_line_id,charge_line_id
            """,tenant.tenant(),shipment,fee.toUpperCase(Locale.ROOT));
    }

    public Map<String,Object> duplicateReview(TenantContext tenant,UUID line){
        var rows=jdbc.queryForList("""
            select charge_line_id,canonical_line_id,state,reason,reviewed_by,created_at
            from charge_duplicate_review where space=? and charge_line_id=?
            """,tenant.tenant(),line);
        return rows.isEmpty()?null:rows.getFirst();
    }

    public int insertDuplicateReview(TenantContext tenant,UUID line,UUID canonical,String state,String reason,String actor){
        return jdbc.update("""
            insert into charge_duplicate_review(id,space,charge_line_id,canonical_line_id,state,reason,reviewed_by)
            values(?,?,?,?,?,?,?) on conflict(space,charge_line_id) do nothing
            """,UUID.randomUUID(),tenant.tenant(),line,canonical,state,reason,actor);
    }

    /* ---------- import writes ---------- */

    public UUID existingDataset(TenantContext tenant,String sha){
        var rows=jdbc.queryForList("select id from dataset where space=? and kind=? and sha256=?",UUID.class,tenant.tenant(),KIND,sha);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public UUID dataset(TenantContext tenant,UUID id,String name,String sha,String body,String actor){
        UUID existing=existingDataset(tenant,sha);
        if(existing!=null)return existing;
        UUID dataset=UUID.randomUUID();
        jdbc.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?) on conflict(space,kind,sha256) do nothing",
            dataset,name,KIND,sha,body,actor,tenant.tenant());
        return jdbc.queryForObject("select id from dataset where space=? and kind=? and sha256=?",UUID.class,tenant.tenant(),KIND,sha);
    }
    public UUID inputForDataset(TenantContext tenant,UUID dataset){
        var rows=jdbc.queryForList("select id from parcel_input_revision where space=? and dataset_id=?",UUID.class,tenant.tenant(),dataset);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public UUID insertInput(TenantContext tenant,UUID dataset,String carrier,String contract,String actor){
        UUID id=UUID.randomUUID();
        jdbc.update("""
            insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,created_by)
            values(?,?,?,?,?,'CN-US','STANDARD_PARCEL','CNY','FILE',?)
            """,id,tenant.tenant(),dataset,carrier,contract,actor);
        return id;
    }
    /** The most recent published input for the same carrier/contract supplies the shipment facts of a bill-only input. */
    public UUID latestInput(TenantContext tenant,String carrier,String contract){
        var rows=jdbc.queryForList("""
            select id from parcel_input_revision where space=? and carrier=? and contract_number=? and status='PUBLISHED'
            order by published_at desc,id desc limit 1
            """,UUID.class,tenant.tenant(),carrier,contract);
        return rows.isEmpty()?null:rows.getFirst();
    }
    /** Copies confirmed shipment facts to a new input revision; the source input is never modified. */
    public int copyShipmentRevisions(TenantContext tenant,UUID sourceInput,UUID targetInput){
        return jdbc.update("""
            insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,tracking_normalized,
             original_tracking,ship_date,scale_grams,length_cm,width_cm,height_cm,mass_unit,dimension_unit,
             remote_authorized,status,source_document_id,source_anchor,origin,tariff_version_id)
            select gen_random_uuid(),space,?,shipment_id,tracking_normalized,original_tracking,ship_date,scale_grams,
             length_cm,width_cm,height_cm,mass_unit,dimension_unit,remote_authorized,status,source_document_id,
             source_anchor,origin,tariff_version_id
            from parcel_shipment_revision where space=? and input_revision_id=?
            """,targetInput,tenant.tenant(),sourceInput);
    }
    public UUID sourceDocument(TenantContext tenant,String kind,String sha,String media,String filename,long size,String actor,InputStream content){
        var rows=jdbc.queryForList("select id from source_document where space=? and kind=? and sha256=? and content is not null",
            UUID.class,tenant.tenant(),kind,sha);
        if(!rows.isEmpty())return rows.getFirst();
        UUID id=UUID.randomUUID();
        jdbc.update(connection->{
            var statement=connection.prepareStatement("""
                insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content)
                values(?,?,?,?,?,?,?,?,?)
                """);
            statement.setObject(1,id);statement.setString(2,tenant.tenant());statement.setString(3,kind);
            statement.setString(4,sha);statement.setString(5,media);statement.setString(6,filename);
            statement.setLong(7,size);statement.setString(8,actor);statement.setBinaryStream(9,content,size);
            return statement;
        });
        return id;
    }
    /** An unfinished run for this input: a second confirmation joins it instead of writing in parallel. */
    public UUID activeRun(TenantContext tenant,UUID input){
        var rows=jdbc.queryForList("""
            select id from audit_run where space=? and input_revision_id=? and status in ('QUEUED','RUNNING')
            order by created_at desc limit 1
            """,UUID.class,tenant.tenant(),input);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public UUID latestRun(TenantContext tenant,UUID input){
        var rows=jdbc.queryForList("""
            select id from audit_run where space=? and input_revision_id=? order by created_at desc,id desc limit 1
            """,UUID.class,tenant.tenant(),input);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public int shipmentCount(TenantContext tenant,UUID input){
        return jdbc.queryForObject("select count(*) from parcel_shipment_revision where space=? and input_revision_id=?",
            Integer.class,tenant.tenant(),input);
    }
    /**
     * Starts a QUEUED run that records the fixed input/contract/implementation digest.
     * The checkpoint starts at zero and only committed chunks advance it.
     */
    public UUID startRun(TenantContext tenant,UUID dataset,UUID input,String actor,LocalDate asOf,String inputDigest,
            String implementation,int totalUnits,String kind){
        lockInput(tenant,input);
        UUID id=UUID.randomUUID();
        var inserted=jdbc.queryForList("""
                insert into audit_run(id,dataset_id,status,rule_version,as_of_date,initiated_by,space,input_revision_id,
                 input_digest,implementation_id,total_units,request_actor,request_organization_role,request_kind)
                values(?,?,'QUEUED',?,?,?,?,?,?,?,?,?,?,?)
                on conflict(space,input_revision_id) where input_revision_id is not null
                 and status in ('QUEUED','RUNNING') do nothing returning id
                """,UUID.class,id,dataset,RULE_VERSION,asOf,actor,tenant.tenant(),input,inputDigest,implementation,totalUnits,
                tenant.actor(),tenant.organizationRole(),kind);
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
        jdbc.queryForObject("select id from parcel_input_revision where space=? and id=? for update",
            UUID.class,tenant.tenant(),input);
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
        if(jdbc.update("update audit_run set input_manifest=?::jsonb where space=? and id=? and status='QUEUED' and input_manifest is null",
                write(candidate),tenant.tenant(),run)!=1)
            throw new ConcurrentModificationException("批次状态已变化，请刷新后重试");
    }
    private com.fasterxml.jackson.databind.JsonNode manifest(TenantContext tenant,UUID input){
        return parse(jdbc.queryForObject("select audit_reconciliation_manifest(?,?)::text",String.class,tenant.tenant(),input));
    }
    private void lockManifest(TenantContext tenant,com.fasterxml.jackson.databind.JsonNode manifest){
        jdbc.queryForObject("select audit_lock_reconciliation_resources(?,?::jsonb)",Object.class,
            tenant.tenant(),write(manifest.path("resources")));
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
        var rows=jdbc.queryForList("""
            select r.id,r.input_revision_id,r.status,r.chunk_offset,r.total_units,r.fencing_token,r.lease_owner,
             r.lease_expires_at,r.cancel_requested,r.error,r.input_digest,r.implementation_id,r.input_manifest::text,
             r.request_actor,r.request_organization_role,r.request_kind,r.created_at,
             r.started_at,r.finished_at,i.dataset_id,i.carrier,i.contract_number,d.sha256 as dataset_sha
            from audit_run r join parcel_input_revision i on i.space=r.space and i.id=r.input_revision_id
            join dataset d on d.space=i.space and d.id=i.dataset_id
            where r.space=? and r.id=?
            """,tenant.tenant(),run);
        return rows.isEmpty()?null:rows.getFirst();
    }
    /** Locks the run row for the chunk transaction; the caller verifies the fencing token. */
    public Map<String,Object> lockRun(TenantContext tenant,UUID run){
        return jdbc.queryForMap("""
            select id,status,cancel_requested,fencing_token,chunk_offset,total_units,input_digest,
             lease_owner,lease_expires_at,lease_expires_at>clock_timestamp() as lease_valid,
             input_manifest->>'digest' as manifest_digest
            from audit_run where space=? and id=? for update
            """,tenant.tenant(),run);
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
        var rows=jdbc.query("""
            update audit_run set status='RUNNING',fencing_token=fencing_token+1,lease_owner=?,
             lease_expires_at=clock_timestamp()+(?*interval '1 second'),started_at=coalesce(started_at,now()),error=null,
             request_actor=?,request_organization_role=?,request_kind=coalesce(?,request_kind),finished_at=null
            where space=? and id=? and input_revision_id is not null
             and (status in ('QUEUED','INTERRUPTED','FAILED')
               or (status='RUNNING' and (lease_expires_at is null or lease_expires_at<clock_timestamp())))
            returning fencing_token,chunk_offset,total_units,input_manifest->>'digest' as manifest_digest,request_kind
            """,(rows2,index)->{
                var values=new LinkedHashMap<String,Object>();
                values.put("token",rows2.getLong("fencing_token"));
                values.put("offset",rows2.getInt("chunk_offset"));
                values.put("total",rows2.getInt("total_units"));
                values.put("manifestDigest",rows2.getString("manifest_digest"));
                values.put("requestKind",rows2.getString("request_kind"));
                return values;
            },owner,leaseSeconds,tenant.actor(),tenant.organizationRole(),requestedKind,tenant.tenant(),run);
        if(rows.isEmpty())return null;
        // Keep the dispatch claim horizon aligned with the configured run lease, not a fixed 600s.
        jdbc.queryForObject("select audit_align_reconciliation_dispatch_claim(?,?)",Boolean.class,run,leaseSeconds);
        var claimed=rows.getFirst();
        event(tenant,"PARCEL_RELATION_EXECUTION_CLAIMED",run.toString(),Map.of(
            "owner",owner,"token",claimed.get("token"),"kind",claimed.get("requestKind")));
        return claimed;
        });
    }
    public int commitChunk(TenantContext tenant,UUID run,long token,String owner,int offset,int completed,int leaseSeconds){
        return jdbc.update("""
            update audit_run set chunk_offset=?,completed_count=?,lease_expires_at=clock_timestamp()+(?*interval '1 second')
            where space=? and id=? and status='RUNNING' and fencing_token=? and lease_owner=?
             and lease_expires_at>clock_timestamp() and chunk_offset<=? and ?>=0 and ?<=total_units
            """,offset,completed,leaseSeconds,tenant.tenant(),run,token,owner,offset,offset,offset);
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
        var rows=jdbc.queryForList("select id from parcel_shipment where space=? and carrier=? and tracking_normalized=?",
            UUID.class,tenant.tenant(),carrier,normalized);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public UUID shipment(TenantContext tenant,String carrier,String normalized){
        var rows=jdbc.queryForList("select id from parcel_shipment where space=? and carrier=? and tracking_normalized=?",
            UUID.class,tenant.tenant(),carrier,normalized);
        if(!rows.isEmpty())return rows.getFirst();
        UUID id=UUID.randomUUID();
        jdbc.update("insert into parcel_shipment(id,space,carrier,tracking_normalized) values(?,?,?,?) on conflict(space,carrier,tracking_normalized) do nothing",
            id,tenant.tenant(),carrier,normalized);
        return jdbc.queryForObject("select id from parcel_shipment where space=? and carrier=? and tracking_normalized=?",
            UUID.class,tenant.tenant(),carrier,normalized);
    }
    public UUID statement(TenantContext tenant,String carrier,String number){
        var rows=jdbc.queryForList("select id from carrier_statement where space=? and carrier=? and statement_number=?",
            UUID.class,tenant.tenant(),carrier,number);
        if(!rows.isEmpty())return rows.getFirst();
        UUID id=UUID.randomUUID();
        jdbc.update("insert into carrier_statement(id,space,carrier,statement_number) values(?,?,?,?) on conflict(space,carrier,statement_number) do nothing",
            id,tenant.tenant(),carrier,number);
        return jdbc.queryForObject("select id from carrier_statement where space=? and carrier=? and statement_number=?",
            UUID.class,tenant.tenant(),carrier,number);
    }
    public UUID chargeLine(TenantContext tenant,UUID statement,String externalLine){
        var rows=jdbc.queryForList("""
            select id from charge_line where space=? and statement_id=? and external_line_id=?
            """,UUID.class,tenant.tenant(),statement,externalLine);
        if(!rows.isEmpty())return rows.getFirst();
        UUID id=UUID.randomUUID();
        jdbc.update("insert into charge_line(id,space,statement_id,external_line_id,identity_status) values(?,?,?,?,'CONFIRMED')",
            id,tenant.tenant(),statement,externalLine);
        return id;
    }
    public Map<String,Object> latestCharge(TenantContext tenant,UUID line){
        var rows=jdbc.queryForList("""
            select id,fee_code,line_kind,original_amount,currency,shipment_id
            from charge_revision where space=? and charge_line_id=? order by revision desc limit 1
            """,tenant.tenant(),line);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public UUID chargeRevision(TenantContext tenant,UUID line,int revision,UUID shipment,String tracking,String fee,String kind,
            String currency,BigDecimal amount,UUID sourceDocument,String anchor){
        UUID id=UUID.randomUUID();
        jdbc.update("""
            insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,
             currency,original_amount,source_document_id,source_anchor,origin,confirmed)
            values(?,?,?,?,?,?,?,?,?,?,?,?,'FILE',true)
            """,id,tenant.tenant(),line,revision,shipment,tracking,fee,kind,currency,amount,sourceDocument,anchor);
        return id;
    }
    public void inputCharge(TenantContext tenant,UUID input,UUID charge){
        jdbc.update("insert into input_charge(space,input_revision_id,charge_revision_id) values(?,?,?) on conflict do nothing",
            tenant.tenant(),input,charge);
    }
    public void pendingAdjustment(TenantContext tenant,UUID source,UUID shipment,String kind,String currency,
            String referenceStatement,String referenceLine,String reason){
        jdbc.update("""
            insert into charge_adjustment(id,space,source_revision_id,target_revision_id,kind,target_kind,shipment_id,
             currency,state,reason,reference_statement,reference_line)
            values(?,?,?,null,?,'ORIGINAL',?,?,'PENDING',?,?,?)
            on conflict(space,source_revision_id) do nothing
            """,UUID.randomUUID(),tenant.tenant(),source,kind,shipment,currency,reason,referenceStatement,referenceLine);
    }
    public void expected(TenantContext tenant,UUID id,UUID run,UUID revision,UUID tariff,String fee,BigDecimal amount,Object formula){
        jdbc.update("""
            insert into expected_charge(id,space,run_id,shipment_revision_id,tariff_version_id,fee_code,currency,amount,formula)
            values(?,?,?,?,?,?,'CNY',?,?::jsonb)
            """,id,tenant.tenant(),run,revision,tariff,fee,amount,write(formula));
    }
    public UUID assessment(TenantContext tenant,UUID run,UUID expected,UUID charge,String calculation,String quality,
            String conclusion,String eligibility,String currency,BigDecimal net,BigDecimal difference){
        UUID id=UUID.randomUUID();
        jdbc.update("""
            insert into charge_assessment(id,space,run_id,expected_charge_id,charge_revision_id,calculation_state,quality,
             conclusion,eligibility,currency,net_billed,difference)
            values(?,?,?,?,?,?,?,?,?,?,?,?)
            """,id,tenant.tenant(),run,expected,charge,calculation,quality,conclusion,eligibility,currency,net,difference);
        return id;
    }
    public void finding(TenantContext tenant,UUID assessment,String code,String reason,String evidence){
        jdbc.update("insert into charge_finding(id,space,assessment_id,code,reason,evidence_status) values(?,?,?,?,?,?)",
            UUID.randomUUID(),tenant.tenant(),assessment,code,reason,evidence);
    }
    public void event(TenantContext tenant,String action,String resource,Object detail){
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,resource,write(detail),tenant.tenant());
    }

    /* ---------- batched writes (P1: remove per-row round trips) ---------- */

    /** Existing shipment ids for a tracking chunk, so the caller can upsert only the missing ones. */
    public Map<String,UUID> shipmentIds(TenantContext tenant,String carrier,Collection<String> normalized){
        var out=new HashMap<String,UUID>();
        if(normalized.isEmpty())return out;
        var values=new ArrayList<>(normalized);
        var args=new ArrayList<Object>();args.add(tenant.tenant());args.add(carrier);args.addAll(values);
        for(var row:jdbc.queryForList("select id,tracking_normalized from parcel_shipment where space=? and carrier=?"
            +" and tracking_normalized in ("+marks(values.size())+")",args.toArray()))
            out.put(String.valueOf(row.get("tracking_normalized")),(UUID)row.get("id"));
        return out;
    }
    public void insertShipments(TenantContext tenant,String carrier,Collection<String> normalized){
        if(normalized.isEmpty())return;
        var rows=new ArrayList<Object[]>(normalized.size());
        for(var value:normalized)rows.add(new Object[]{UUID.randomUUID(),tenant.tenant(),carrier,value});
        jdbc.batchUpdate("""
            insert into parcel_shipment(id,space,carrier,tracking_normalized) values(?,?,?,?)
            on conflict(space,carrier,tracking_normalized) do nothing
            """,rows);
    }
    public void batchShipmentRevisions(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        jdbc.batchUpdate("""
            insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,tracking_normalized,
             original_tracking,ship_date,scale_grams,length_cm,width_cm,height_cm,mass_unit,dimension_unit,
             remote_authorized,status,source_document_id,source_anchor,origin,tariff_version_id)
            values(?,?,?,?,?,?,?,?,?,?,?,'g','cm',?,?,?,?,'FILE',?)
            """,rows);
    }
    public Map<String,UUID> statementIds(TenantContext tenant,String carrier,Collection<String> numbers){
        var out=new HashMap<String,UUID>();
        if(numbers.isEmpty())return out;
        var values=new ArrayList<>(numbers);
        var args=new ArrayList<Object>();args.add(tenant.tenant());args.add(carrier);args.addAll(values);
        for(var row:jdbc.queryForList("select id,statement_number from carrier_statement where space=? and carrier=?"
            +" and statement_number in ("+marks(values.size())+")",args.toArray()))
            out.put(String.valueOf(row.get("statement_number")),(UUID)row.get("id"));
        return out;
    }
    public void insertStatements(TenantContext tenant,String carrier,Collection<String> numbers){
        if(numbers.isEmpty())return;
        var rows=new ArrayList<Object[]>(numbers.size());
        for(var number:numbers)rows.add(new Object[]{UUID.randomUUID(),tenant.tenant(),carrier,number});
        jdbc.batchUpdate("""
            insert into carrier_statement(id,space,carrier,statement_number) values(?,?,?,?)
            on conflict(space,carrier,statement_number) do nothing
            """,rows);
    }
    /** Existing charge line ids for (statement, external line) pairs. */
    public Map<String,UUID> chargeLineIds(TenantContext tenant,List<Object[]> pairs){
        var out=new HashMap<String,UUID>();
        if(pairs.isEmpty())return out;
        return jdbc.execute((java.sql.Connection connection)->{
            var statements=new Object[pairs.size()];
            var lines=new String[pairs.size()];
            for(int index=0;index<pairs.size();index++){
                statements[index]=pairs.get(index)[0];
                lines[index]=String.valueOf(pairs.get(index)[1]);
            }
            try(var statement=connection.prepareStatement("""
                select c.id,c.statement_id,c.external_line_id
                from charge_line c
                join unnest(?::uuid[],?::text[]) as p(statement_id,external_line_id)
                  on c.statement_id=p.statement_id and c.external_line_id=p.external_line_id
                where c.space=?
                """)){
                statement.setArray(1,connection.createArrayOf("uuid",statements));
                statement.setArray(2,connection.createArrayOf("text",lines));
                statement.setString(3,tenant.tenant());
                try(var result=statement.executeQuery()){
                    while(result.next())
                        out.put(result.getObject("statement_id",UUID.class)+"\u0000"+result.getString("external_line_id"),
                            result.getObject("id",UUID.class));
                }
            }
            return out;
        });
    }
    public void insertChargeLines(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        jdbc.batchUpdate("""
            insert into charge_line(id,space,statement_id,external_line_id,identity_status) values(?,?,?,?,'CONFIRMED')
            on conflict do nothing
            """,rows);
    }
    public Map<UUID,Map<String,Object>> latestCharges(TenantContext tenant,Collection<UUID> lines){
        var out=new HashMap<UUID,Map<String,Object>>();
        if(lines.isEmpty())return out;
        var values=new ArrayList<>(lines);
        var args=new ArrayList<Object>();args.add(tenant.tenant());args.addAll(values);
        for(var row:jdbc.queryForList("""
            select distinct on (charge_line_id)
             id,charge_line_id,revision,fee_code,line_kind,original_amount,shipment_id,currency
            from charge_revision where space=? and charge_line_id in (%s)
            order by charge_line_id,revision desc
            """.formatted(marks(values.size())),args.toArray()))
            out.put((UUID)row.get("charge_line_id"),row);
        return out;
    }
    public void batchChargeRevisions(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        jdbc.batchUpdate("""
            insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,
             currency,original_amount,source_document_id,source_anchor,origin,confirmed)
            values(?,?,?,?,?,?,?,?,?,?,?,?,'FILE',true)
            """,rows);
    }
    public void batchInputCharges(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        jdbc.batchUpdate("insert into input_charge(space,input_revision_id,charge_revision_id) values(?,?,?) on conflict do nothing",rows);
    }
    public void batchPendingAdjustments(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        jdbc.batchUpdate("""
            insert into charge_adjustment(id,space,source_revision_id,target_revision_id,kind,target_kind,shipment_id,
             currency,state,reason,reference_statement,reference_line)
            values(?,?,?,null,?,'ORIGINAL',?,?,'PENDING',?,?,?)
            on conflict(space,source_revision_id) do nothing
            """,rows);
    }
    public void batchExpected(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        jdbc.batchUpdate("""
            insert into expected_charge(id,space,run_id,shipment_revision_id,tariff_version_id,fee_code,currency,amount,formula)
            values(?,?,?,?,?,?,'CNY',?,?::jsonb)
            """,rows);
    }
    public void batchAssessments(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        jdbc.batchUpdate("""
            insert into charge_assessment(id,space,run_id,expected_charge_id,charge_revision_id,calculation_state,quality,
             conclusion,eligibility,currency,net_billed,difference)
            values(?,?,?,?,?,?,?,?,?,?,?,?)
            """,rows);
    }
    public void batchFindings(TenantContext tenant,List<Object[]> rows){
        if(rows.isEmpty())return;
        jdbc.batchUpdate("insert into charge_finding(id,space,assessment_id,code,reason,evidence_status) values(?,?,?,?,?,?)",rows);
    }

    private static String marks(int count){return String.join(",",Collections.nCopies(count,"?"));}
    private static Object[] args(TenantContext tenant,UUID run,List<UUID> ids){
        var args=new ArrayList<Object>();args.add(tenant.tenant());args.add(run);args.addAll(ids);return args.toArray();
    }
}
