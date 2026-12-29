package com.example.freightaudit.reconciliation;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.reconciliation.mapper.BillCandidateMapper;
import com.example.freightaudit.security.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;

/**
 * D07: a bill candidate keeps the OCR pages of the received original and the
 * lines a human typed from it. Confirmation turns the lines into the same
 * charge facts the CSV/XLSX import writes.
 */
@Repository
public class BillCandidateRepository {
    private final BillCandidateMapper bills;
    private final TenantTransactions transactions;
    public BillCandidateRepository(BillCandidateMapper bills,TenantTransactions transactions){this.bills=bills;this.transactions=transactions;}

    public record Created(UUID candidateId,UUID billId) {}
    public record Line(int number,String externalLineId,String trackingRaw,String trackingNormalized,String fee,
            String kind,String reference,int grams,int amountCents,Integer page,String anchors,String note) {}

    public Created candidateTask(TenantContext tenant,UUID taskId,UUID sourceDocument,String groupSha,String filename,
            String sourceKind,String carrier,String contract,String statement,List<DocumentParser.ParsedPage> pages){
        UUID candidate=UUID.randomUUID();
        bills.billInsertCandidate(candidate,tenant.tenant(),tenant.actor(),groupSha,
            sourceKind.equals("PDF")?"账单原件":"账单图片原件",filename,sourceKind);
        for(var page:pages){
            try{
                byte[] image=Files.readAllBytes(page.image());
                bills.billInsertPage(tenant.tenant(),candidate,page.number(),page.width(),page.height(),page.method(),
                    page.text(),page.anchors(),image);
            }catch(IOException e){throw new UncheckedIOException(e);}
        }
        UUID bill=UUID.randomUUID();
        bills.billInsertBill(bill,tenant.tenant(),taskId,candidate,sourceDocument,carrier,contract,statement,sourceKind,tenant.actor());
        event(tenant,"BILL_CANDIDATE_READY",bill,Map.of("task",taskId.toString(),"pages",pages.size(),"sourceKind",sourceKind));
        return new Created(candidate,bill);
    }

    public List<Map<String,Object>> list(TenantContext tenant){
        return transactions.read(tenant,()->bills.billList(tenant.tenant()));
    }

    public Map<String,Object> byTask(TenantContext tenant,UUID task){
        return transactions.read(tenant,()->{
            var rows=bills.billByTask(tenant.tenant(),task);
            return rows.isEmpty()?null:rows.getFirst();
        });
    }

    /** A statement file is received once per space and source document, regardless of name. */
    public Map<String,Object> bySource(TenantContext tenant,UUID sourceDocument){
        return transactions.read(tenant,()->{
            var rows=bills.billBySource(tenant.tenant(),sourceDocument);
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
            bills.billInsertStatementCandidate(id,tenant.tenant(),sourceDocument,carrier,contract,statement,sourceKind,tenant.actor());
            insertLines(tenant,id,lines);
            event(tenant,"BILL_STATEMENT_READY",id,Map.of("carrier",carrier,"contract",contract,
                "statement",statement,"lines",lines.size(),"sourceKind",sourceKind));
            return id;
        });
    }

    public Map<String,Object> header(TenantContext tenant,UUID id){
        var rows=bills.billHeaderLock(tenant.tenant(),id);
        if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
        return rows.getFirst();
    }
    public Map<String,Object> header(TenantContext tenant,UUID id,boolean lock){
        return lock?header(tenant,id):transactions.read(tenant,()->{
            var rows=bills.billHeaderRead(tenant.tenant(),id);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            return rows.getFirst();
        });
    }
    public Map<String,Object> detail(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->{
            var header=header(tenant,id,false);
            var out=new LinkedHashMap<String,Object>(header);
            out.put("lines",bills.billDetailLines(tenant.tenant(),id));
            out.put("pages",bills.billDetailPages(tenant.tenant(),(UUID)header.get("candidate_id")));
            return out;
        });
    }
    public String pageAnchors(TenantContext tenant,UUID candidate,int page){
        return transactions.read(tenant,()->{
            var rows=bills.billPageAnchors(tenant.tenant(),candidate,page);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            return rows.getFirst();
        });
    }
    public List<Line> lines(TenantContext tenant,UUID id){
        header(tenant,id,false);
        return bills.billLines(tenant.tenant(),id).stream().map(BillCandidateRepository::line).toList();
    }
    private static Line line(Map<String,Object> row){
        Object page=row.get("source_page");
        return new Line(((Number)row.get("line_number")).intValue(),(String)row.get("external_line_id"),
            (String)row.get("tracking_raw"),(String)row.get("tracking_normalized"),(String)row.get("fee_code"),
            (String)row.get("line_kind"),(String)row.get("reference_line"),((Number)row.get("billed_grams")).intValue(),
            ((Number)row.get("amount_cents")).intValue(),page==null?null:((Number)page).intValue(),
            (String)row.get("anchors"),(String)row.get("note"));
    }

    public void replaceLines(TenantContext tenant,UUID id,List<Line> lines){
        transactions.write(tenant,()->{
            var header=header(tenant,id,true);
            if(!"READY".equals(header.get("status")))throw new IllegalArgumentException("账单候选已确认，明细不可改写");
            bills.billDeleteLines(tenant.tenant(),id);
            insertLines(tenant,id,lines);
            event(tenant,"BILL_CANDIDATE_LINES",id,Map.of("lines",lines.size()));
            return null;
        });
    }
    private void insertLines(TenantContext tenant,UUID id,List<Line> lines){
        for(var line:lines){
            bills.billInsertLine(tenant.tenant(),id,line.number(),line.externalLineId(),line.trackingRaw(),
                line.trackingNormalized(),line.fee(),line.kind(),line.reference(),line.grams(),line.amountCents(),
                line.page(),line.anchors(),line.note());
        }
    }
    public void confirmed(TenantContext tenant,UUID id,UUID input){
        int changed=bills.billConfirmed(tenant.actor(),input,tenant.tenant(),id);
        if(changed!=1)throw new ConcurrentModificationException("账单候选已被确认，请刷新后查看");
    }
    public UUID sourceDocument(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->{
            var rows=bills.billSourceDocument(tenant.tenant(),id);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            return rows.getFirst();
        });
    }
    private void event(TenantContext tenant,String action,UUID id,Object detail){
        bills.billEvent(tenant.actor(),action,id.toString(),write(detail),tenant.tenant());
    }
}
