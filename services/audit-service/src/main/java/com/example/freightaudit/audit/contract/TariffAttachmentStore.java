package com.example.freightaudit.audit.contract;

import com.example.freightaudit.audit.contract.mapper.TariffAttachmentMapper;
import com.example.freightaudit.audit.security.AccessDeniedException;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.TenantTransactions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;

/**
 * 合同—附件归属与人工映射快照（audit 拥有）。原件、解析行与诊断归 document，
 * 这里只保存版本归属、内容摘要与“字段=某单元格”的确认结果，供复核/发布守卫使用。
 */
@Repository
public class TariffAttachmentStore {
    private static final Set<String> EDITABLE=Set.of(ContractRepository.DRAFT,ContractRepository.RETURNED,ContractRepository.IN_REVIEW);
    private final TenantTransactions transactions;
    private final TariffAttachmentMapper mapper;
    public TariffAttachmentStore(TenantTransactions transactions,TariffAttachmentMapper mapper){
        this.transactions=transactions;this.mapper=mapper;
    }

    public List<Map<String,Object>> attachments(TenantContext tenant,UUID version){
        return transactions.read(tenant,()->mapper.attachments(tenant.tenant(),version));
    }
    public UUID attachmentForContent(TenantContext tenant,UUID version,String sha256){
        return transactions.read(tenant,()->{
            var ids=mapper.attachmentIdsByContent(tenant.tenant(),version,sha256);
            return ids.isEmpty()?null:UUID.fromString(ids.getFirst());
        });
    }
    public UUID attach(TenantContext tenant,UUID version,UUID attachment,String sha256){
        if(sha256==null||sha256.length()!=64)throw new IllegalArgumentException("附件摘要无效，请重新上传");
        return transactions.write(tenant,()->{
            requireEditable(tenant,version);
            UUID existing=attachmentForContent(tenant,version,sha256);
            if(existing!=null)return existing;
            mapper.attach(tenant.tenant(),version,attachment,sha256);
            event(tenant,"TARIFF_ATTACHMENT",version,Map.of("attachment",attachment.toString(),"sha256",sha256));
            return attachment;
        });
    }
    /** 按附件标识反查版本与状态：映射前必须仍是可编辑合同。 */
    public Map<String,Object> version(TenantContext tenant,UUID attachment){
        return transactions.read(tenant,()->{
            var rows=mapper.versionByAttachment(tenant.tenant(),attachment);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            return rows.getFirst();
        });
    }
    /** 合同状态只读视图：调用方在上传附件前确认仍可编辑。 */
    public Map<String,Object> status(TenantContext tenant,UUID version){
        return transactions.read(tenant,()->{
            var rows=mapper.status(tenant.tenant(),version);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            return rows.getFirst();
        });
    }
    public List<Map<String,Object>> mappings(TenantContext tenant,UUID attachment){
        return transactions.read(tenant,()->mapper.mappings(tenant.tenant(),attachment));
    }
    public Map<String,Object> recordMapping(TenantContext tenant,UUID attachment,String field,int sheet,int row,int column,
            String raw,int value){
        if(!TariffAttachmentRules.CONFIRMABLE.contains(field))throw new IllegalArgumentException("不支持的费率字段");
        if(sheet<1||sheet>10||row<1||row>1_000_000||column<1||column>32)throw new IllegalArgumentException("所选单元格位置无效");
        String text=raw==null?"":raw;
        return transactions.write(tenant,()->{
            var version=version(tenant,attachment);
            requireEditableStatus(Objects.toString(version.get("status"),""));
            mapper.upsertMapping(tenant.tenant(),attachment,field,sheet,row,column,
                text.length()>500?text.substring(0,500):text,Integer.toString(value),tenant.actor());
            var out=new LinkedHashMap<String,Object>();
            out.put("field",field);out.put("label",TariffAttachmentRules.label(field));out.put("raw",text);out.put("value",value);
            event(tenant,"TARIFF_RATE_MAPPING",(UUID)version.get("version_id"),
                Map.of("attachment",attachment.toString(),"field",field,"value",value,"row",row,"column",column));
            return out;
        });
    }
    public void clear(TenantContext tenant,UUID attachment,String field){
        transactions.write(tenant,()->{
            var version=version(tenant,attachment);
            requireEditableStatus(Objects.toString(version.get("status"),""));
            mapper.clearMapping(tenant.tenant(),attachment,field);
            return null;
        });
    }
    private void requireEditable(TenantContext tenant,UUID version){
        var rows=mapper.lockEditable(tenant.tenant(),version);
        if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
        requireEditableStatus(Objects.toString(rows.getFirst().get("status"),""));
    }
    private void requireEditableStatus(String status){
        if(!EDITABLE.contains(status))throw new AccessDeniedException("合同已发布或撤回，费率映射不可改写");
    }
    private void event(TenantContext tenant,String action,UUID id,Object detail){
        mapper.event(tenant.actor(),action,id.toString(),com.example.freightaudit.audit.Json.write(detail),tenant.tenant());
    }
}
