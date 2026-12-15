package com.example.freightaudit.contract;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.security.*;
import com.example.freightaudit.ingestion.document.DocumentParser;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Compatibility contract storage; every operation requires a verified tenant. */
@Repository
public class ContractRepository {
    private final JdbcTemplate jdbc;
    private final TenantTransactions transactions;
    public ContractRepository(JdbcTemplate jdbc,TenantTransactions transactions){this.jdbc=jdbc;this.transactions=transactions;}

    public List<Map<String,Object>> list(TenantContext tenant){
        return transactions.read(tenant,()->jdbc.queryForList("""
            select v.id,v.terms::text as terms,v.published_at,v.author,v.candidate_id,c.source_filename,c.parse_status,v.evidence_required,
             exists(select 1 from tariff_field_review r where r.space=v.space and r.version_id=v.id and r.terms_snapshot=v.terms) as evidence_reviewed
            from tariff_version v left join tariff_candidate c on c.space=v.space and c.id=v.candidate_id
            where v.space=? order by v.start_date desc
            """,tenant.tenant()));
    }
    public UUID draft(TenantContext tenant,UUID id,TariffApplicationService.Terms terms,String payload){
        return transactions.write(tenant,()->{
            if(terms.candidateId()!=null)jdbc.queryForObject("select id from tariff_candidate where space=? and id=? and parse_status<>'FAILED'",UUID.class,tenant.tenant(),terms.candidateId());
            jdbc.update("insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,candidate_id) values(?,?,?,?,?,?,?,?::jsonb,?,?)",
                id,tenant.tenant(),terms.carrier(),terms.contract(),terms.from(),terms.through(),terms.divisor(),payload,tenant.actor(),terms.candidateId());
            event(tenant,"TARIFF_DRAFT",id,Map.of());
            return id;
        });
    }
    public void publish(TenantContext tenant,UUID id){
        transactions.write(tenant,()->{
            jdbc.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))",tenant.tenant());
            var versions=jdbc.queryForList("select evidence_required,terms::text as terms from tariff_version where space=? and id=? for update",tenant.tenant(),id);
            if(versions.isEmpty())throw new IllegalArgumentException("发布失败，请核实生效区间、体积除数及当前版本状态");
            if(Boolean.TRUE.equals(versions.getFirst().get("evidence_required"))&&jdbc.queryForObject(
                "select count(*) from tariff_field_review where space=? and version_id=? and terms_snapshot=?::jsonb",Integer.class,
                tenant.tenant(),id,versions.getFirst().get("terms"))==0)throw new IllegalArgumentException("请先完成当前合同全部字段的证据复核");
            int changed=jdbc.update("""
                update tariff_version v set published_at=now(),published_by=? where id=? and space=? and published_at is null
                and not exists(select 1 from tariff_version p where p.space=v.space and p.contract=v.contract and p.carrier=v.carrier
                and p.published_at is not null and (p.divisor<>v.divisor or (p.start_date<=v.end_date and p.end_date>=v.start_date)))
                """,tenant.actor(),id,tenant.tenant());
            if(changed!=1)throw new IllegalArgumentException("发布失败，请核实生效区间、体积除数及当前版本状态");
            event(tenant,"TARIFF_PUBLISH",id,Map.of());
            return null;
        });
    }
    public Map<String,Object> reviewDetails(TenantContext tenant,UUID version){
        return transactions.readSnapshot(tenant,()->{
            var row=versionForReview(tenant,version,false);
            var result=new LinkedHashMap<String,Object>(row);
            result.put("termsHash",com.example.freightaudit.ingestion.AuditStore.hash(row.get("terms").toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            result.put("fields",ContractFieldEvidence.FIELDS);
            result.put("pages",pages(tenant,(UUID)row.get("candidate_id")));
            result.put("reviews",jdbc.queryForList("select id,reviewer,created_at,items::text as items from tariff_field_review where space=? and version_id=? order by created_at,id",tenant.tenant(),version));
            return result;
        });
    }
    public UUID review(TenantContext tenant,UUID version,ContractFieldEvidence.Review request){
        return transactions.write(tenant,()->{
            String role=tenant.organization()?tenant.organizationRole():jdbc.queryForObject("select role from audit_login(?) where enabled",String.class,tenant.actor());
            if(!Set.of("OWNER","MANAGER","ADMIN","REVIEWER").contains(role))throw new org.springframework.security.access.AccessDeniedException("当前成员无合同字段复核权限");
            var row=versionForReview(tenant,version,true);
            if(row.get("published_at")!=null)throw new IllegalArgumentException("已发布合同的复核记录不可改写");
            String hash=com.example.freightaudit.ingestion.AuditStore.hash(row.get("terms").toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if(request==null||!hash.equals(request.termsHash()))throw new ConcurrentModificationException("合同内容已变化，请刷新后重新复核");
            if(!request.confirmed())throw new IllegalArgumentException("请确认已对照原件逐项核对字段与人工补录依据");
            UUID candidate=(UUID)row.get("candidate_id");
            var items=ContractFieldEvidence.validate(parse(row.get("terms").toString()),request.items(),pages(tenant,candidate));
            UUID id=UUID.randomUUID();
            jdbc.update("insert into tariff_field_review(id,space,version_id,candidate_id,terms_snapshot,source_hash,items,reviewer) values(?,?,?,?,?::jsonb,?,?::jsonb,?)",
                id,tenant.tenant(),version,candidate,row.get("terms"),row.get("source_hash"),write(items),tenant.actor());
            event(tenant,"TARIFF_FIELD_REVIEW",version,Map.of("review",id,"fields",items.size(),"manual",items.stream().filter(i->i.get("mode").equals("MANUAL")).count()));
            return id;
        });
    }
    private Map<String,Object> versionForReview(TenantContext tenant,UUID version,boolean lock){
        var rows=jdbc.queryForList("""
            select v.terms::text as terms,v.candidate_id,v.published_at,v.evidence_required,c.source_hash,c.parse_status
            from tariff_version v join tariff_candidate c on c.space=v.space and c.id=v.candidate_id
            where v.space=? and v.id=?
            """+(lock?" for update of v":""),tenant.tenant(),version);
        if(rows.isEmpty())throw new org.springframework.dao.EmptyResultDataAccessException(1);
        var row=rows.getFirst();
        if(!Boolean.TRUE.equals(row.get("evidence_required"))||!row.get("parse_status").equals("READY"))
            throw new IllegalArgumentException("该合同为兼容版本，无逐页字段复核；请上传原件建立新草稿");
        return row;
    }
    public UUID candidate(TenantContext tenant,String hash,String source,Map<String,Map<String,String>> fields,String model,String prompt,byte[] bytes,String filename){
        return candidate(tenant,hash,source,fields,model,prompt,bytes,filename,null);
    }
    public UUID candidate(TenantContext tenant,String hash,String source,Map<String,Map<String,String>> fields,String model,String prompt,byte[] bytes,String filename,DocumentParser.Parsed parsed){
        return transactions.write(tenant,()->{
            UUID id=UUID.randomUUID();
            jdbc.update("""
                insert into tariff_candidate(id,space,actor,source_hash,masked_source,prediction,model,prompt_version,source_filename,source_bytes,parse_status,parse_diagnostic,parse_metrics)
                values(?,?,?,?,?,?::jsonb,?,?,?,?,?,?,?::jsonb)
                """,id,tenant.tenant(),tenant.actor(),hash,source,write(fields),model,prompt,filename,bytes,
                parsed==null?"LEGACY":parsed.status,parsed==null?"":parsed.reason,write(parsed==null?Map.of():parsed.metrics));
            if(parsed!=null)for(var page:parsed.pages){
                try(var image=Files.newInputStream(page.image())){
                    long size=Files.size(page.image());
                    jdbc.update(connection->{
                        var statement=connection.prepareStatement("insert into tariff_candidate_page(space,candidate_id,page_number,width,height,method,text_content,anchors,image) values(?,?,?,?,?,?,?,?::jsonb,?)");
                        statement.setString(1,tenant.tenant());statement.setObject(2,id);statement.setInt(3,page.number());
                        statement.setInt(4,page.width());statement.setInt(5,page.height());statement.setString(6,page.method());
                        statement.setString(7,page.text());statement.setString(8,page.anchors());statement.setBinaryStream(9,image,size);return statement;
                    });
                }catch(IOException e){throw new UncheckedIOException(e);}
            }
            event(tenant,"TARIFF_EXTRACT",id,Map.of("fields",fields.size(),"parseStatus",parsed==null?"LEGACY":parsed.status,"pages",parsed==null?0:parsed.pages.size()));
            return id;
        });
    }
    public List<Map<String,Object>> pages(TenantContext tenant,UUID candidate){
        return transactions.read(tenant,()->{
            jdbc.queryForObject("select id from tariff_candidate where space=? and id=?",UUID.class,tenant.tenant(),candidate);
            return jdbc.queryForList("select page_number,width,height,method,text_content,anchors::text as anchors from tariff_candidate_page where space=? and candidate_id=? order by page_number",tenant.tenant(),candidate);
        });
    }
    public void requirePage(TenantContext tenant,UUID candidate,int page){
        transactions.read(tenant,()->jdbc.queryForObject("select page_number from tariff_candidate_page where space=? and candidate_id=? and page_number=?",Integer.class,tenant.tenant(),candidate,page));
    }
    public void pageImage(TenantContext tenant,UUID candidate,int page,OutputStream output){
        transactions.read(tenant,()->jdbc.query("select image from tariff_candidate_page where space=? and candidate_id=? and page_number=?",rows->{
            if(!rows.next())throw new org.springframework.dao.EmptyResultDataAccessException(1);
            try(var stream=rows.getBinaryStream(1)){stream.transferTo(output);}catch(IOException e){throw new UncheckedIOException(e);}return null;
        },tenant.tenant(),candidate,page));
    }
    private void event(TenantContext tenant,String action,UUID id,Object detail){
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,id.toString(),write(detail),tenant.tenant());
    }
}

