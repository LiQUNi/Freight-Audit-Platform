package com.example.freightaudit.audit.reconciliation;

import static com.example.freightaudit.audit.Json.*;
import com.example.freightaudit.audit.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 账单复核候选：原件页图与解析行归 document；audit 保存“账单—行”复核事实，
 * 人工确认后由复算输入写入收费事实。candidate_id/source_document_id 为受控引用（G4）。
 */
@Repository
public class BillCandidateRepository {
    private final JdbcTemplate jdbc;
    private final TenantTransactions transactions;
    public BillCandidateRepository(JdbcTemplate jdbc,TenantTransactions transactions){this.jdbc=jdbc;this.transactions=transactions;}

    public record Created(UUID candidateId,UUID billId) {}
    public record Line(int number,String externalLineId,String trackingRaw,String trackingNormalized,String fee,
            String kind,String reference,int grams,int amountCents,Integer page,String anchors,String note) {}


    public List<Map<String,Object>> list(TenantContext tenant){
        return transactions.read(tenant,()->jdbc.queryForList("""
            select b.id,b.carrier,b.contract_number,b.statement_number,b.source_kind,b.status,b.candidate_id,
             b.filled_by,b.filled_at,b.confirmed_at,b.input_revision_id,
             (select count(*) from bill_review_line l where l.space=b.space and l.bill_id=b.id) as line_count
            from bill_review b where b.space=? order by b.filled_at desc,b.id
            """,tenant.tenant()));
    }

    public Map<String,Object> byTask(TenantContext tenant,UUID task){
        return transactions.read(tenant,()->{
            var rows=jdbc.queryForList("""
                select id,status,carrier,contract_number,statement_number,candidate_id from bill_review
                where space=? and task_id=?
                """,tenant.tenant(),task);
            return rows.isEmpty()?null:rows.getFirst();
        });
    }

    /** A statement file is received once per space and source document, regardless of name. */
    public Map<String,Object> bySource(TenantContext tenant,UUID sourceDocument){
        return transactions.read(tenant,()->{
            var rows=jdbc.queryForList("""
                select id,status,carrier,contract_number,statement_number,source_kind from bill_review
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
                insert into bill_review(id,space,task_id,candidate_id,source_document_id,carrier,contract_number,
                 statement_number,source_kind,status,filled_by)
                values(?,?,null,null,?,?,?,?,?, 'READY',?)
                """,id,tenant.tenant(),sourceDocument,carrier,contract,statement,sourceKind,tenant.actor());
            insertLines(tenant,id,lines);
            event(tenant,"BILL_STATEMENT_READY",id,Map.of("carrier",carrier,"contract",contract,
                "statement",statement,"lines",lines.size(),"sourceKind",sourceKind));
            return id;
        });
    }

    public Map<String,Object> header(TenantContext tenant,UUID id){        var rows=jdbc.queryForList("select * from bill_review where space=? and id=? for update",tenant.tenant(),id);
        if(rows.isEmpty())throw new org.springframework.dao.EmptyResultDataAccessException(1);
        return rows.getFirst();
    }
    public Map<String,Object> header(TenantContext tenant,UUID id,boolean lock){
        return lock?header(tenant,id):transactions.read(tenant,()->{
            var rows=jdbc.queryForList("select * from bill_review where space=? and id=?",tenant.tenant(),id);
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
                from bill_review_line where space=? and bill_id=? order by line_number
                """,tenant.tenant(),header.get("id")));
            return out;
        });
    }
    public List<Line> lines(TenantContext tenant,UUID id){
        var header=header(tenant,id,false);
        return jdbc.query("""
            select line_number,external_line_id,tracking_raw,tracking_normalized,fee_code,line_kind,reference_line,
             billed_grams,amount_cents,source_page,anchors::text as anchors,note
            from bill_review_line where space=? and bill_id=? order by line_number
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
            jdbc.update("delete from bill_review_line where space=? and bill_id=?",tenant.tenant(),id);
            insertLines(tenant,id,lines);
            event(tenant,"BILL_CANDIDATE_LINES",id,Map.of("lines",lines.size()));
            return null;
        });
    }
    private void insertLines(TenantContext tenant,UUID id,List<Line> lines){
        for(var line:lines){
            jdbc.update("""
                insert into bill_review_line(space,bill_id,line_number,external_line_id,tracking_raw,
                 tracking_normalized,fee_code,line_kind,reference_line,billed_grams,amount_cents,source_page,anchors,note)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?)
                """,tenant.tenant(),id,line.number(),line.externalLineId(),line.trackingRaw(),
                line.trackingNormalized(),line.fee(),line.kind(),line.reference(),line.grams(),line.amountCents(),
                line.page(),line.anchors(),line.note());
        }
    }
    public void confirmed(TenantContext tenant,UUID id,UUID input){
        int changed=jdbc.update("""
            update bill_review set status='CONFIRMED',confirmed_by=?,confirmed_at=now(),input_revision_id=?
            where space=? and id=? and status='READY'
            """,tenant.actor(),input,tenant.tenant(),id);
        if(changed!=1)throw new ConcurrentModificationException("账单候选已被确认，请刷新后查看");
    }
    public UUID sourceDocument(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->jdbc.queryForObject("select source_document_id from bill_review where space=? and id=?",
            (rows,index)->rows.getObject(1,UUID.class),tenant.tenant(),id));
    }
    private void event(TenantContext tenant,String action,UUID id,Object detail){
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,id.toString(),write(detail),tenant.tenant());
    }
}