package com.example.freightaudit.boundary;

import com.example.freightaudit.contract.ContractRepository;
import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.reconciliation.BillCandidateRepository;
import com.example.freightaudit.security.TenantContext;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** V3-01 同进程适配：候选与任务状态仍在同一本地事务；拆分时由本类改接 document 交接契约。 */
@Component
public class LocalCandidateHandoff implements CandidateHandoff {
    private final ContractRepository contracts;
    private final BillCandidateRepository bills;
    public LocalCandidateHandoff(ContractRepository contracts,BillCandidateRepository bills){this.contracts=contracts;this.bills=bills;}

    @Override public UUID contractFromPdf(TenantContext tenant,String sha256,String filename,DocumentParser.Parsed parsed){
        return contracts.candidatePdfTask(tenant,sha256,"",filename,parsed);
    }
    @Override public UUID contractFromImage(TenantContext tenant,String sha256,String filename,DocumentParser.Parsed parsed){
        return contracts.candidateImageTask(tenant,sha256,"",filename,parsed);
    }
    @Override public UUID contractFromDocx(TenantContext tenant,String sha256,String filename,DocumentParser.ParsedDocx parsed){
        return contracts.candidateDocxTask(tenant,sha256,"",filename,parsed);
    }
    @Override public UUID billFromPdf(TenantContext tenant,UUID taskId,UUID sourceDocumentId,String sha256,String filename,
            String carrier,String contract,String statement,List<DocumentParser.ParsedPage> pages){
        return bills.candidateTask(tenant,taskId,sourceDocumentId,sha256,filename,"PDF",carrier,contract,statement,pages).candidateId();
    }
    @Override public UUID billFromImage(TenantContext tenant,UUID taskId,UUID sourceDocumentId,String sha256,String filename,
            String carrier,String contract,String statement,List<DocumentParser.ParsedPage> pages){
        return bills.candidateTask(tenant,taskId,sourceDocumentId,sha256,filename,"IMAGE",carrier,contract,statement,pages).candidateId();
    }
}
