package com.example.freightaudit.boundary;

import com.example.freightaudit.contract.ContractRepository;
import com.example.freightaudit.contract.ContractTerms;
import com.example.freightaudit.ingestion.BillCandidateImportService;
import com.example.freightaudit.security.TenantContext;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** V3-01 同进程适配：人工确认仍由现有应用服务在本地事务内完成。 */
@Component
public class LocalCandidateConfirmation implements CandidateConfirmation {
    private final BillCandidateImportService bills;
    private final ContractRepository contracts;
    public LocalCandidateConfirmation(BillCandidateImportService bills,ContractRepository contracts){
        this.bills=bills;this.contracts=contracts;
    }

    @Override public Map<String,Object> confirmBill(UUID billId){return bills.confirm(billId);}
    @Override public UUID confirmContractCandidate(TenantContext tenant,UUID id,ContractTerms terms,String payload){
        return contracts.draft(tenant,id,terms,payload);
    }
}
