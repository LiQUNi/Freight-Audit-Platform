package com.example.freightaudit.boundary;

import com.example.freightaudit.contract.ContractRepository;
import com.example.freightaudit.contract.DocumentTaskRepository;
import com.example.freightaudit.ingestion.SourceDocuments;
import com.example.freightaudit.security.TenantContext;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** V3-01 同进程适配：候选证据与原件读取仍在同一库内完成，租户过滤由原仓库保证。 */
@Component
public class LocalExtractionEvidence implements ExtractionEvidence {
    private final ContractRepository contracts;
    private final SourceDocuments documents;
    private final DocumentTaskRepository tasks;
    public LocalExtractionEvidence(ContractRepository contracts,SourceDocuments documents,DocumentTaskRepository tasks){
        this.contracts=contracts;this.documents=documents;this.tasks=tasks;
    }

    @Override public List<Map<String,Object>> pages(TenantContext tenant,UUID candidateId){return contracts.pages(tenant,candidateId);}
    @Override public List<Map<String,Object>> blocks(TenantContext tenant,UUID candidateId){return contracts.blocks(tenant,candidateId);}
    @Override public void requirePage(TenantContext tenant,UUID candidateId,int page){contracts.requirePage(tenant,candidateId,page);}
    @Override public void requireBlock(TenantContext tenant,UUID candidateId,int block){contracts.requireBlock(tenant,candidateId,block);}
    @Override public void pageImage(TenantContext tenant,UUID candidateId,int page,OutputStream output){
        contracts.pageImage(tenant,candidateId,page,output);
    }
    @Override public void blockImage(TenantContext tenant,UUID candidateId,int block,OutputStream output){
        contracts.blockImage(tenant,candidateId,block,output);
    }
    @Override public Original candidateOriginal(TenantContext tenant,UUID candidateId){
        UUID source=null;
        try{source=documents.forCandidate(tenant,candidateId).id();}
        catch(org.springframework.dao.EmptyResultDataAccessException ignored){}
        if(source==null)source=tasks.sourceForCandidate(tenant,candidateId);
        if(source==null)throw new org.springframework.dao.EmptyResultDataAccessException(1);
        var document=documents.get(tenant,source);
        return new Original(document.id(),document.mediaType(),document.filename(),document.byteSize());
    }
    @Override public void copySource(TenantContext tenant,UUID sourceDocumentId,OutputStream output){
        documents.copyTo(tenant,sourceDocumentId,output);
    }
    @Override public byte[] smallOriginal(TenantContext tenant,Original original){
        return documents.legacyBytes(tenant,documents.get(tenant,original.id()));
    }
}
