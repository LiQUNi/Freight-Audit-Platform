package com.example.freightaudit.boundary;

import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.security.TenantContext;
import java.util.List;
import java.util.UUID;

/**
 * 解析完成后的候选交接边界：候选创建必须与 document 任务完成处于同一本地事务。
 * 拆分后由 document 产生不可变 extraction 事实、audit 幂等接收；本接口不承载远程原子性假设。
 */
public interface CandidateHandoff {
    UUID contractFromPdf(TenantContext tenant,String sha256,String filename,DocumentParser.Parsed parsed);
    UUID contractFromImage(TenantContext tenant,String sha256,String filename,DocumentParser.Parsed parsed);
    UUID contractFromDocx(TenantContext tenant,String sha256,String filename,DocumentParser.ParsedDocx parsed);
    UUID billFromPdf(TenantContext tenant,UUID taskId,UUID sourceDocumentId,String sha256,String filename,
            String carrier,String contract,String statement,List<DocumentParser.ParsedPage> pages);
    UUID billFromImage(TenantContext tenant,UUID taskId,UUID sourceDocumentId,String sha256,String filename,
            String carrier,String contract,String statement,List<DocumentParser.ParsedPage> pages);
}
