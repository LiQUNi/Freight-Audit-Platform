package com.example.freightaudit.audit.reconciliation;

import static com.example.freightaudit.audit.Json.*;
import com.example.freightaudit.audit.reconciliation.mapper.BillCandidateMapper;
import com.example.freightaudit.audit.security.*;
import java.util.*;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;

/**
 * 账单复核候选：原件页图与解析行归 document；audit 保存“账单—行”复核事实，
 * 人工确认后由复算输入写入收费事实。candidate_id/source_document_id 为受控引用（G4）。
 */
@Repository
public class BillCandidateRepository {
    private final TenantTransactions transactions;
    private final BillCandidateMapper mapper;
    public BillCandidateRepository(TenantTransactions transactions,BillCandidateMapper mapper){
        this.transactions=transactions;this.mapper=mapper;
    }

    public record Created(UUID candidateId,UUID billId) {}
    public record Line(int number,String externalLineId,String trackingRaw,String trackingNormalized,String fee,
            String kind,String reference,int grams,int amountCents,Integer page,String anchors,String note) {}


    public List<Map<String,Object>> list(TenantContext tenant){
        return transactions.read(tenant,()->mapper.list(tenant.tenant()));
    }

    public Map<String,Object> byTask(TenantContext tenant,UUID task){
        return transactions.read(tenant,()->{
            var rows=mapper.byTask(tenant.tenant(),task);
            return rows.isEmpty()?null:rows.getFirst();
        });
    }

    /** A statement file is received once per space and source document, regardless of name. */
    public Map<String,Object> bySource(TenantContext tenant,UUID sourceDocument){
        return transactions.read(tenant,()->{
            var rows=mapper.bySource(tenant.tenant(),sourceDocument);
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
            mapper.insertStatementCandidate(id,tenant.tenant(),sourceDocument,carrier,contract,statement,
                sourceKind,tenant.actor());
            insertLines(tenant,id,lines);
            event(tenant,"BILL_STATEMENT_READY",id,Map.of("carrier",carrier,"contract",contract,
                "statement",statement,"lines",lines.size(),"sourceKind",sourceKind));
            return id;
        });
    }

    public Map<String,Object> header(TenantContext tenant,UUID id){
        var rows=mapper.headerLock(tenant.tenant(),id);
        if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
        return rows.getFirst();
    }
    public Map<String,Object> header(TenantContext tenant,UUID id,boolean lock){
        return lock?header(tenant,id):transactions.read(tenant,()->{
            var rows=mapper.headerRead(tenant.tenant(),id);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            return rows.getFirst();
        });
    }
    public Map<String,Object> detail(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->{
            var header=header(tenant,id,false);
            var out=new LinkedHashMap<String,Object>(header);
            out.put("lines",mapper.detailLines(tenant.tenant(),(UUID)header.get("id")));
            return out;
        });
    }
    public List<Line> lines(TenantContext tenant,UUID id){
        header(tenant,id,false);
        return mapper.detailLines(tenant.tenant(),id).stream().map(row->new Line(
            ((Number)row.get("line_number")).intValue(),(String)row.get("external_line_id"),
            (String)row.get("tracking_raw"),(String)row.get("tracking_normalized"),(String)row.get("fee_code"),
            (String)row.get("line_kind"),(String)row.get("reference_line"),
            ((Number)row.get("billed_grams")).intValue(),((Number)row.get("amount_cents")).intValue(),
            row.get("source_page")==null?null:((Number)row.get("source_page")).intValue(),
            (String)row.get("anchors"),(String)row.get("note"))).toList();
    }

    public void replaceLines(TenantContext tenant,UUID id,List<Line> lines){
        transactions.write(tenant,()->{
            var header=header(tenant,id,true);
            if(!"READY".equals(header.get("status")))throw new IllegalArgumentException("账单候选已确认，明细不可改写");
            mapper.deleteLines(tenant.tenant(),id);
            insertLines(tenant,id,lines);
            event(tenant,"BILL_CANDIDATE_LINES",id,Map.of("lines",lines.size()));
            return null;
        });
    }
    private void insertLines(TenantContext tenant,UUID id,List<Line> lines){
        for(var line:lines){
            mapper.insertLine(tenant.tenant(),id,line.number(),line.externalLineId(),line.trackingRaw(),
                line.trackingNormalized(),line.fee(),line.kind(),line.reference(),line.grams(),line.amountCents(),
                line.page(),line.anchors(),line.note());
        }
    }
    public void confirmed(TenantContext tenant,UUID id,UUID input){
        int changed=mapper.confirmed(tenant.actor(),input,tenant.tenant(),id);
        if(changed!=1)throw new ConcurrentModificationException("账单候选已被确认，请刷新后查看");
    }
    public UUID sourceDocument(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->{
            var rows=mapper.sourceDocument(tenant.tenant(),id);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            String value=(String)rows.getFirst().get("source_document_id");
            return value==null||value.isEmpty()?null:UUID.fromString(value);
        });
    }
    private void event(TenantContext tenant,String action,UUID id,Object detail){
        mapper.event(tenant.actor(),action,id.toString(),write(detail),tenant.tenant());
    }
}
