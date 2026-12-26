package com.example.freightaudit.boundary;

import com.example.freightaudit.security.TenantContext;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 提取证据读取边界：候选页图/段落、原件字节只经该端口。
 * 当前本地适配直接读 document 表；拆分后由 document 服务按租户与下载授权返回。
 */
public interface ExtractionEvidence {
    record Original(UUID id,String mediaType,String filename,long byteSize) {}

    List<Map<String,Object>> pages(TenantContext tenant,UUID candidateId);
    List<Map<String,Object>> blocks(TenantContext tenant,UUID candidateId);
    void requirePage(TenantContext tenant,UUID candidateId,int page);
    void requireBlock(TenantContext tenant,UUID candidateId,int block);
    void pageImage(TenantContext tenant,UUID candidateId,int page,OutputStream output);
    void blockImage(TenantContext tenant,UUID candidateId,int block,OutputStream output);
    /** 候选对应的不可变原件；不存在时抛 EmptyResultDataAccessException。 */
    Original candidateOriginal(TenantContext tenant,UUID candidateId);
    void copySource(TenantContext tenant,UUID sourceDocumentId,OutputStream output);
    /** 旧小原件兼容读取（≤2 MiB 同步返回），超过上限由实现拒绝。 */
    byte[] smallOriginal(TenantContext tenant,Original original);
}
