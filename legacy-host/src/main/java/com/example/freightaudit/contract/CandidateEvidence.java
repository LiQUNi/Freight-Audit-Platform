package com.example.freightaudit.contract;

import com.example.freightaudit.contract.mapper.CandidateEvidenceMapper;
import com.example.freightaudit.document.RemoteDocumentClient;
import com.example.freightaudit.document.RemoteReplies;
import com.example.freightaudit.security.TenantContext;
import com.example.freightaudit.security.TenantTransactions;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Component;

/**
 * 候选证据读取（页面代理）：本地模式读本库候选页/块；远程模式由 document 提供同一结构，
 * 宿主不再假设候选内容在本库。人工复核与发布仍在本域事务内完成。
 */
@Component
public class CandidateEvidence {
    private final CandidateEvidenceMapper candidates;
    private final TenantTransactions transactions;
    private final RemoteDocumentClient remote;
    private final RemoteReplies replies;
    private final boolean enabled;
    public CandidateEvidence(CandidateEvidenceMapper candidates,TenantTransactions transactions,RemoteDocumentClient remote,
            RemoteReplies replies,@Value("${audit.document.remote-enabled:false}") boolean enabled){
        this.candidates=candidates;this.transactions=transactions;this.remote=remote;this.replies=replies;this.enabled=enabled;
    }
    public List<Map<String,Object>> pages(TenantContext tenant,UUID candidate){
        if(enabled&&remote.configured())
            return replies.list(remote.get(tenant,"/internal/documents/candidates/"+candidate+"/pages","CANDIDATE_REVIEW"));
        return transactions.read(tenant,()->{
            require(candidates.evidenceCandidateExists(tenant.tenant(),candidate));
            return candidates.evidencePages(tenant.tenant(),candidate);
        });
    }
    public List<Map<String,Object>> blocks(TenantContext tenant,UUID candidate){
        if(enabled&&remote.configured())
            return replies.list(remote.get(tenant,"/internal/documents/candidates/"+candidate+"/blocks","CANDIDATE_REVIEW"));
        return transactions.read(tenant,()->{
            require(candidates.evidenceDocxCandidateExists(tenant.tenant(),candidate));
            return candidates.evidenceBlocks(tenant.tenant(),candidate);
        });
    }
    static void require(List<UUID> rows){
        if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
    }
}
