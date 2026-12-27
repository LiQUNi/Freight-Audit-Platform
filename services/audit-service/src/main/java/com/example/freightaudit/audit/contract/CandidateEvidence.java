package com.example.freightaudit.audit.contract;

import com.example.freightaudit.audit.Json;
import com.example.freightaudit.audit.document.RemoteDocumentClient;
import com.example.freightaudit.audit.security.AuditApiException;
import com.example.freightaudit.audit.security.TenantContext;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 候选证据读取：原件页图/段落归 document（V3-02），audit 不再持有候选正文。
 * 复核与发布仍在 audit 本域事务内完成；document 不可达时以 503 关闭入口。
 */
@Component
public class CandidateEvidence {
    private final RemoteDocumentClient remote;
    public CandidateEvidence(RemoteDocumentClient remote){this.remote=remote;}

    public List<Map<String,Object>> pages(TenantContext tenant,UUID candidate){
        return list(remote.get(tenant,"/internal/documents/candidates/"+candidate+"/pages","CANDIDATE_REVIEW"));
    }
    public List<Map<String,Object>> blocks(TenantContext tenant,UUID candidate){
        return list(remote.get(tenant,"/internal/documents/candidates/"+candidate+"/blocks","CANDIDATE_REVIEW"));
    }
    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> list(RemoteDocumentClient.Reply reply){
        if(reply.status()==503)throw AuditApiException.unavailable("document 不可达，已关闭当前动作");
        if(reply.status()<200||reply.status()>=300)
            throw new AuditApiException(reply.status(),"CANDIDATE_EVIDENCE_FAILED","无法读取候选证据");
        return Json.MAPPER.convertValue(Json.parse(new String(reply.body(),java.nio.charset.StandardCharsets.UTF_8)),List.class);
    }
}
