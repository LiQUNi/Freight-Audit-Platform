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
             d.name,d.sha256,r.id as run_id,r.status as run_status,r.completed_count,
             (select count(*) from parcel_shipment_revision v where v.space=i.space and v.input_revision_id=i.id) as shipments,
             (select count(*) from input_charge c where c.space=i.space and c.input_revision_id=i.id) as charges,
             (select count(*) from charge_assessment a where a.space=i.space and a.run_id=r.id) as assessments
            from parcel_input_revision i
            join dataset d on d.space=i.space and d.id=i.dataset_id
            left join audit_run r on r.space=i.space and r.input_revision_id=i.id
            where i.space=? order by i.created_at desc
            """,tenant.tenant());
    }
    public Map<String,Object> input(TenantContext tenant,UUID input){
        return jdbc.queryForMap("""
            select i.id,i.dataset_id,i.carrier,i.contract_number,i.status,i.created_at,i.published_at,
             i.version,d.name,d.sha256,d.created_by,r.id as run_id,r.status as run_status,r.rule_version,
             r.completed_count,r.created_at as run_created_at
            from parcel_input_revision i
            join dataset d on d.space=i.space and d.id=i.dataset_id
            left join audit_run r on r.space=i.space and r.input_revision_id=i.id
            where i.space=? and i.id=?
            """,tenant.tenant(),input);
    }
    public List<Map<String,Object>> usedContracts(TenantContext tenant,UUID input){
        return jdbc.queryForList("""
            select distinct t.id,t.start_date,t.end_date,t.terms::text as terms
            from parcel_shipment_revision v join tariff_version t on t.space=v.space and t.id=v.tariff_version_id
            where v.space=? and v.input_revision_id=? order by t.start_date
            """,tenant.tenant(),input);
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
             (select coalesce(sum(original_amount),0) from input_charge c join charge_revision r
               on r.space=c.space and r.id=c.charge_revision_id
              where c.space=? and c.input_revision_id=? and r.line_kind='ORIGINAL' and r.currency='CNY') as billed_total,
             (select coalesce(sum(difference),0) from charge_assessment where space=? and run_id=? and difference>0) as over_total
            """,tenant.tenant(),input,tenant.tenant(),input,tenant.tenant(),run,tenant.tenant(),run,tenant.tenant(),run,
            tenant.tenant(),run,tenant.tenant(),run,tenant.tenant(),run,tenant.tenant(),input,tenant.tenant(),run);
        row.put("run",run);
        return row;
    }
    public List<Map<String,Object>> shipmentPage(TenantContext tenant,UUID input,int offset,int limit){
        return jdbc.queryForList("""
            select v.id as revision_id,v.shipment_id,s.tracking_normalized,v.original_tracking,v.ship_date,v.status,
             v.remote_authorized,v.scale_grams,v.length_cm,v.width_cm,v.height_cm,v.tariff_version_id,
             t.start_date,t.end_date,t.terms::text as terms
            from parcel_shipment_revision v join parcel_shipment s on s.space=v.space and s.id=v.shipment_id
            left join tariff_version t on t.space=v.space and t.id=v.tariff_version_id
            where v.space=? and v.input_revision_id=?
            order by s.tracking_normalized limit ? offset ?
            """,tenant.tenant(),input,limit,offset);
    }
    public List<Map<String,Object>> expectedFor(TenantContext tenant,UUID run,List<UUID> revisions){
        if(revisions.isEmpty())return List.of();
        return jdbc.queryForList("""
            select id,shipment_revision_id,fee_code,amount,formula::text as formula
            from expected_charge where space=? and run_id=? and shipment_revision_id in (%s)
            order by shipment_revision_id,fee_code
            """.formatted(marks(revisions.size())),args(tenant,run,revisions));
    }
    public List<Map<String,Object>> chargesFor(TenantContext tenant,UUID input,List<UUID> shipments){
        if(shipments.isEmpty())return List.of();
        var args=new ArrayList<Object>();
        args.add(tenant.tenant());args.add(input);args.addAll(shipments);
        return jdbc.queryForList("""
            select c.shipment_id,c.id as charge_revision_id,c.fee_code,c.line_kind,c.original_amount,c.currency,
             l.external_line_id,l.identity_status,st.statement_number,st.period_from,st.period_through
            from input_charge ic join charge_revision c on c.space=ic.space and c.id=ic.charge_revision_id
            join charge_line l on l.space=c.space and l.id=c.charge_line_id
            join carrier_statement st on st.space=l.space and st.id=l.statement_id
            where ic.space=? and ic.input_revision_id=? and c.shipment_id in (%s)
            order by st.statement_number,l.external_line_id,c.revision
            """.formatted(marks(shipments.size())),args.toArray());
    }
    public List<Map<String,Object>> assessmentsFor(TenantContext tenant,UUID run,List<UUID> revisions,List<UUID> charges){
        var clauses=new ArrayList<String>();var args=new ArrayList<Object>();
        args.add(tenant.tenant());args.add(run);
        if(!revisions.isEmpty()){clauses.add("e.shipment_revision_id in ("+marks(revisions.size())+")");args.addAll(revisions);}
        if(!charges.isEmpty()){clauses.add("c.shipment_id in ("+marks(charges.size())+")");args.addAll(charges);}
        if(clauses.isEmpty())return List.of();
        return jdbc.queryForList("""
            select a.id,a.charge_revision_id,a.expected_charge_id,a.calculation_state,a.quality,a.conclusion,
             a.eligibility,a.currency,a.net_billed,a.difference,e.fee_code as expected_fee,
             c.shipment_id as charge_shipment,c.fee_code as charge_fee
            from charge_assessment a
            left join expected_charge e on e.space=a.space and e.id=a.expected_charge_id
            left join charge_revision c on c.space=a.space and c.id=a.charge_revision_id
            where a.space=? and a.run_id=? and (%s)
            order by a.id
            """.formatted(String.join(" or ",clauses)),args.toArray());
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
            from input_charge ic join charge_revision c on c.space=ic.space and c.id=ic.charge_revision_id
            join charge_line l on l.space=c.space and l.id=c.charge_line_id
            join carrier_statement st on st.space=l.space and st.id=l.statement_id
            where ic.space=? and ic.input_revision_id=? and c.shipment_id is null
            order by st.statement_number,l.external_line_id
            """,tenant.tenant(),input);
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
    public UUID run(TenantContext tenant,UUID dataset,UUID input,String actor,LocalDate asOf){
        UUID id=UUID.randomUUID();
        jdbc.update("""
            insert into audit_run(id,dataset_id,status,rule_version,as_of_date,initiated_by,space,input_revision_id)
            values(?,?,'STARTING',?,?,?,?,?)
            """,id,dataset,RULE_VERSION,asOf,actor,tenant.tenant(),input);
        return id;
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
    public void shipmentRevision(TenantContext tenant,UUID id,UUID input,UUID shipment,String originalTracking,LocalDate shipDate,
            BigDecimal grams,BigDecimal length,BigDecimal width,BigDecimal height,boolean remoteAuthorized,boolean cancelled,
            UUID tariffVersion,UUID sourceDocument,String anchor){
        jdbc.update("""
            insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,original_tracking,ship_date,
             scale_grams,length_cm,width_cm,height_cm,mass_unit,dimension_unit,remote_authorized,status,
             source_document_id,source_anchor,origin,tariff_version_id)
            values(?,?,?,?,?,?,?,?,?,?,'g','cm',?,?,?,?,'FILE',?)
            """,id,tenant.tenant(),input,shipment,originalTracking,shipDate,grams,length,width,height,
            remoteAuthorized,cancelled?"LABEL_CANCELLED_BEFORE_HANDOVER":"HANDED_OVER",sourceDocument,anchor,tariffVersion);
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
    public void pendingAdjustment(TenantContext tenant,UUID source,UUID shipment,String kind,String currency,String reason){
        jdbc.update("""
            insert into charge_adjustment(id,space,source_revision_id,target_revision_id,kind,target_kind,shipment_id,currency,state,reason)
            values(?,?,?,null,?,'ORIGINAL',?,?,'PENDING',?)
            """,UUID.randomUUID(),tenant.tenant(),source,kind,shipment,currency,reason);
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
    public void publishInput(TenantContext tenant,UUID input){
        int changed=jdbc.update("update parcel_input_revision set status='PUBLISHED',published_at=now() where space=? and id=? and status='DRAFT'",
            tenant.tenant(),input);
        if(changed!=1)throw new IllegalStateException("输入修订发布失败，请刷新后重试");
    }
    public void completeRun(TenantContext tenant,UUID run,int shipments,Object statistics){
        jdbc.update("update audit_run set status='COMPLETED',completed_count=?,statistics=?::jsonb,finished_at=now() where space=? and id=?",
            shipments,write(statistics),tenant.tenant(),run);
    }
    public void event(TenantContext tenant,String action,String resource,Object detail){
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,resource,write(detail),tenant.tenant());
    }

    private static String marks(int count){return String.join(",",Collections.nCopies(count,"?"));}
    private static Object[] args(TenantContext tenant,UUID run,List<UUID> ids){
        var args=new ArrayList<Object>();args.add(tenant.tenant());args.add(run);args.addAll(ids);return args.toArray();
    }
}
