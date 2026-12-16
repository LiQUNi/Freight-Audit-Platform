package com.example.freightaudit.reconciliation;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.security.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * D07: a bill candidate keeps the OCR pages of the received original and the
 * lines a human typed from it. Confirmation turns the lines into the same
 * charge facts the CSV/XLSX import writes.
 */
@Repository
public class BillCandidateRepository {
    private final JdbcTemplate jdbc;
    private final TenantTransactions transactions;
    public BillCandidateRepository(JdbcTemplate jdbc,TenantTransactions transactions){this.jdbc=jdbc;this.transactions=transactions;}

    public record Created(UUID candidateId,UUID billId) {}
    public record Line(int number,String externalLineId,String trackingRaw,String trackingNormalized,String fee,
            String kind,String reference,int grams,int amountCents,Integer page,String anchors,String note) {}

    public Created candidateTask(TenantContext tenant,UUID taskId,UUID sourceDocument,String groupSha,String filename,
            String sourceKind,String carrier,String contract,String statement,List<DocumentParser.ParsedPage> pages){
        UUID candidate=UUID.randomUUID();
        jdbc.update("""
            insert into tariff_candidate(id,space,actor,source_hash,masked_source,prediction,model,prompt_version,source_filename,
             source_bytes,parse_status,parse_diagnostic,parse_metrics,source_kind,purpose)
            values(?,?,?,?,?,'{}'::jsonb,'manual','source-1',?,null,'READY','','{}'::jsonb,?,'BILL')
            """,candidate,tenant.tenant(),tenant.actor(),groupSha,sourceKind.equals("PDF")?"账单原件":"账单图片原件",filename,sourceKind);
        for(var page:pages){
            try(var image=Files.newInputStream(page.image())){
                long size=Files.size(page.image());
                jdbc.update(connection->{
                    var insert=connection.prepareStatement("""
                        insert into tariff_candidate_page(space,candidate_id,page_number,width,height,method,text_content,anchors,image)
                        values(?,?,?,?,?,?,?,?::jsonb,?)
                        """);
                    insert.setString(1,tenant.tenant());insert.setObject(2,candidate);insert.setInt(3,page.number());
                    insert.setInt(4,page.width());insert.setInt(5,page.height());insert.setString(6,page.method());
                    insert.setString(7,page.text());insert.setString(8,page.anchors());insert.setBinaryStream(9,image,size);
                    return insert;
                });
            }catch(IOException e){throw new UncheckedIOException(e);}
        }
        UUID bill=UUID.randomUUID();
        jdbc.update("""
            insert into bill_candidate(id,space,task_id,candidate_id,source_document_id,carrier,contract_number,
             statement_number,source_kind,filled_by)
            values(?,?,?,?,?,?,?,?,?,?)
            """,bill,tenant.tenant(),taskId,candidate,sourceDocument,carrier,contract,statement,sourceKind,tenant.actor());
        event(tenant,"BILL_CANDIDATE_READY",bill,Map.of("task",taskId.toString(),"pages",pages.size(),"sourceKind",sourceKind));
        return new Created(candidate,bill);
    }

    public List<Map<String,Object>> list(TenantContext tenant){
        return transactions.read(tenant,()->jdbc.queryForList("""
            select b.id,b.carrier,b.contract_number,b.statement_number,b.source_kind,b.status,b.candidate_id,
             b.filled_by,b.filled_at,b.confirmed_at,b.input_revision_id,
             (select count(*) from bill_candidate_line l where l.space=b.space and l.bill_id=b.id) as line_count,
             (select count(*) from tariff_candidate_page p where p.space=b.space and p.candidate_id=b.candidate_id) as page_count
            from bill_candidate b where b.space=? order by b.filled_at desc,b.id
            """,tenant.tenant()));
    }

    public Map<String,Object> byTask(TenantContext tenant,UUID task){
        return transactions.read(tenant,()->{
            var rows=jdbc.queryForList("""
                select id,status,carrier,contract_number,statement_number,candidate_id from bill_candidate
                where space=? and task_id=?
                """,tenant.tenant(),task);
            return rows.isEmpty()?null:rows.getFirst();
        });
    }

    /** A statement file is received once per space and source document, regardless of name. */
    public Map<String,Object> bySource(TenantContext tenant,UUID sourceDocument){
        return transactions.read(tenant,()->{
            var rows=jdbc.queryForList("""
                select id,status,carrier,contract_number,statement_number,source_kind from bill_candidate
                where space=? and source_document_id=? order by filled_at limit 1
                """,tenant.tenant(),sourceDocument);
            return rows.isEmpty()?null:rows.getFirst();
        });
    }

    /**
     * A CSV/XLSX statement has no OCR task or page set, so only the immutable source
     * document is bound. The lines are the structured mapping awaiting human review.
     */
    public UUID statementCandidate(TenantContext tenant,UUID sourceDocument,String carrier,String contract,
            String statement,String sourceKind,List<Line> lines){
        return transactions.write(tenant,()->{
            UUID id=UUID.randomUUID();
            jdbc.update("""
                insert into bill_candidate(id,space,task_id,candidate_id,source_document_id,carrier,contract_number,
                 statement_number,source_kind,status,filled_by)
                values(?,?,null,null,?,?,?,?,?, 'READY',?)
                """,id,tenant.tenant(),sourceDocument,carrier,contract,statement,sourceKind,tenant.actor());
            insertLines(tenant,id,lines);
            event(tenant,"BILL_STATEMENT_READY",id,Map.of("carrier",carrier,"contract",contract,
                "statement",statement,"lines",lines.size(),"sourceKind",sourceKind));
            return id;
        });
    }

    public Map<String,Object> header(TenantContext tenant,UUID id){        var rows=jdbc.queryForList("select * from bill_candidate where space=? and id=? for update",tenant.tenant(),id);
        if(rows.isEmpty())throw new org.springframework.dao.EmptyResultDataAccessException(1);
        return rows.getFirst();
    }
    public Map<String,Object> header(TenantContext tenant,UUID id,boolean lock){
        return lock?header(tenant,id):transactions.read(tenant,()->{
            var rows=jdbc.queryForList("select * from bill_candidate where space=? and id=?",tenant.tenant(),id);
            if(rows.isEmpty())throw new org.springframework.dao.EmptyResultDataAccessException(1);
            return rows.getFirst();
        });
    }
    public Map<String,Object> detail(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->{
            var header=header(tenant,id,false);
            var out=new LinkedHashMap<String,Object>(header);
            out.put("lines",jdbc.queryForList("""
                select line_number,external_line_id,tracking_raw,tracking_normalized,fee_code,line_kind,reference_line,
                 billed_grams,amount_cents,source_page,anchors::text as anchors,note
                from bill_candidate_line where space=? and bill_id=? order by line_number
                """,tenant.tenant(),header.get("id")));
            out.put("pages",jdbc.queryForList("""
                select page_number,width,height,method,text_content,anchors::text as anchors
                from tariff_candidate_page where space=? and candidate_id=? order by page_number
                """,tenant.tenant(),header.get("candidate_id")));
            return out;
        });
    }
    public String pageAnchors(TenantContext tenant,UUID candidate,int page){
        return transactions.read(tenant,()->jdbc.queryForObject("""
            select anchors::text from tariff_candidate_page where space=? and candidate_id=? and page_number=?
            """,(rows,index)->rows.getString(1),tenant.tenant(),candidate,page));
    }
    public List<Line> lines(TenantContext tenant,UUID id){
        var header=header(tenant,id,false);
        return jdbc.query("""
            select line_number,external_line_id,tracking_raw,tracking_normalized,fee_code,line_kind,reference_line,
             billed_grams,amount_cents,source_page,anchors::text as anchors,note
            from bill_candidate_line where space=? and bill_id=? order by line_number
            """,(rows,index)->new Line(rows.getInt("line_number"),rows.getString("external_line_id"),
            rows.getString("tracking_raw"),rows.getString("tracking_normalized"),rows.getString("fee_code"),
            rows.getString("line_kind"),rows.getString("reference_line"),rows.getInt("billed_grams"),
            rows.getInt("amount_cents"),rows.getObject("source_page",Integer.class),rows.getString("anchors"),
            rows.getString("note")),tenant.tenant(),id);
    }

    public void replaceLines(TenantContext tenant,UUID id,List<Line> lines){
        transactions.write(tenant,()->{
            var header=header(tenant,id,true);
            if(!"READY".equals(header.get("status")))throw new IllegalArgumentException("账单候选已确认，明细不可改写");
            jdbc.update("delete from bill_candidate_line where space=? and bill_id=?",tenant.tenant(),id);
            insertLines(tenant,id,lines);
            event(tenant,"BILL_CANDIDATE_LINES",id,Map.of("lines",lines.size()));
            return null;
        });
    }
    private void insertLines(TenantContext tenant,UUID id,List<Line> lines){
        for(var line:lines){
            jdbc.update("""
                insert into bill_candidate_line(space,bill_id,line_number,external_line_id,tracking_raw,
                 tracking_normalized,fee_code,line_kind,reference_line,billed_grams,amount_cents,source_page,anchors,note)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?)
                """,tenant.tenant(),id,line.number(),line.externalLineId(),line.trackingRaw(),
                line.trackingNormalized(),line.fee(),line.kind(),line.reference(),line.grams(),line.amountCents(),
                line.page(),line.anchors(),line.note());
        }
    }
    public void confirmed(TenantContext tenant,UUID id,UUID input){
        int changed=jdbc.update("""
            update bill_candidate set status='CONFIRMED',confirmed_by=?,confirmed_at=now(),input_revision_id=?
            where space=? and id=? and status='READY'
            """,tenant.actor(),input,tenant.tenant(),id);
        if(changed!=1)throw new ConcurrentModificationException("账单候选已被确认，请刷新后查看");
    }
    public UUID sourceDocument(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->jdbc.queryForObject("select source_document_id from bill_candidate where space=? and id=?",
            (rows,index)->rows.getObject(1,UUID.class),tenant.tenant(),id));
    }
    private void event(TenantContext tenant,String action,UUID id,Object detail){
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,id.toString(),write(detail),tenant.tenant());
    }
}
