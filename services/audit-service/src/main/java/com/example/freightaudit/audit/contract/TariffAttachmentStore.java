package com.example.freightaudit.audit.contract;

import com.example.freightaudit.audit.security.AccessDeniedException;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.TenantTransactions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 合同—附件归属与人工映射快照（audit 拥有）。原件、解析行与诊断归 document，
 * 这里只保存版本归属、内容摘要与“字段=某单元格”的确认结果，供复核/发布守卫使用。
 */
@Repository
public class TariffAttachmentStore {
    private static final Set<String> EDITABLE=Set.of(ContractRepository.DRAFT,ContractRepository.RETURNED,ContractRepository.IN_REVIEW);
    private final JdbcTemplate jdbc;
    private final TenantTransactions transactions;
    public TariffAttachmentStore(JdbcTemplate jdbc,TenantTransactions transactions){this.jdbc=jdbc;this.transactions=transactions;}

    public List<Map<String,Object>> attachments(TenantContext tenant,UUID version){
        return transactions.read(tenant,()->jdbc.queryForList("""
            select attachment_id,content_sha256,created_at from tariff_version_attachment
            where space=? and version_id=? order by created_at,attachment_id
            """,tenant.tenant(),version));
    }
    public UUID attachmentForContent(TenantContext tenant,UUID version,String sha256){
        return transactions.read(tenant,()->{
            var ids=jdbc.query("select attachment_id from tariff_version_attachment where space=? and version_id=? and content_sha256=?",
                (rows,index)->rows.getObject(1,UUID.class),tenant.tenant(),version,sha256);
            return ids.stream().findFirst().orElse(null);
        });
    }
    public UUID attach(TenantContext tenant,UUID version,UUID attachment,String sha256){
        if(sha256==null||sha256.length()!=64)throw new IllegalArgumentException("附件摘要无效，请重新上传");
        return transactions.write(tenant,()->{
            requireEditable(tenant,version);
            UUID existing=attachmentForContent(tenant,version,sha256);
            if(existing!=null)return existing;
            jdbc.update("""
                insert into tariff_version_attachment(space,version_id,attachment_id,content_sha256)
                values(?,?,?,?) on conflict(space,version_id,attachment_id) do nothing
                """,tenant.tenant(),version,attachment,sha256);
            event(tenant,"TARIFF_ATTACHMENT",version,Map.of("attachment",attachment.toString(),"sha256",sha256));
            return attachment;
        });
    }
    /** 按附件标识反查版本与状态：映射前必须仍是可编辑合同。 */
    public Map<String,Object> version(TenantContext tenant,UUID attachment){
        return transactions.read(tenant,()->{
            var rows=jdbc.queryForList("""
                select l.version_id,l.content_sha256,v.status,v.terms::text as terms
                from tariff_version_attachment l join tariff_version v on v.space=l.space and v.id=l.version_id
                where l.space=? and l.attachment_id=?
                """,tenant.tenant(),attachment);
            if(rows.isEmpty())throw new org.springframework.dao.EmptyResultDataAccessException(1);
            return rows.getFirst();
        });
    }
    /** 合同状态只读视图：调用方在上传附件前确认仍可编辑。 */
    public Map<String,Object> status(TenantContext tenant,UUID version){
        return transactions.read(tenant,()->{
            var rows=jdbc.queryForList("select id,status from tariff_version where space=? and id=?",tenant.tenant(),version);
            if(rows.isEmpty())throw new org.springframework.dao.EmptyResultDataAccessException(1);
            return rows.getFirst();
        });
    }
    public List<Map<String,Object>> mappings(TenantContext tenant,UUID attachment){
        return transactions.read(tenant,()->jdbc.queryForList("""
            select field,sheet_index,row_no,col_no,raw_text,value_text,confirmed_by,created_at
            from tariff_rate_mapping where space=? and attachment_id=? order by field
            """,tenant.tenant(),attachment));
    }
    public Map<String,Object> recordMapping(TenantContext tenant,UUID attachment,String field,int sheet,int row,int column,
            String raw,int value){
        if(!TariffAttachmentRules.CONFIRMABLE.contains(field))throw new IllegalArgumentException("不支持的费率字段");
        if(sheet<1||sheet>10||row<1||row>1_000_000||column<1||column>32)throw new IllegalArgumentException("所选单元格位置无效");
        String text=raw==null?"":raw;
        return transactions.write(tenant,()->{
            var version=version(tenant,attachment);
            requireEditableStatus(Objects.toString(version.get("status"),""));
            jdbc.update("""
                insert into tariff_rate_mapping(space,attachment_id,field,sheet_index,row_no,col_no,raw_text,value_text,confirmed_by)
                values(?,?,?,?,?,?,?,?,?)
                on conflict(space,attachment_id,field) do update set sheet_index=excluded.sheet_index,row_no=excluded.row_no,
                 col_no=excluded.col_no,raw_text=excluded.raw_text,value_text=excluded.value_text,
                 confirmed_by=excluded.confirmed_by,created_at=now()
                """,tenant.tenant(),attachment,field,sheet,row,column,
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
            jdbc.update("delete from tariff_rate_mapping where space=? and attachment_id=? and field=?",tenant.tenant(),attachment,field);
            return null;
        });
    }
    private void requireEditable(TenantContext tenant,UUID version){
        var rows=jdbc.queryForList("select status from tariff_version where space=? and id=? for update",tenant.tenant(),version);
        if(rows.isEmpty())throw new org.springframework.dao.EmptyResultDataAccessException(1);
        requireEditableStatus(Objects.toString(rows.getFirst().get("status"),""));
    }
    private void requireEditableStatus(String status){
        if(!EDITABLE.contains(status))throw new AccessDeniedException("合同已发布或撤回，费率映射不可改写");
    }
    private void event(TenantContext tenant,String action,UUID id,Object detail){
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,id.toString(),com.example.freightaudit.audit.Json.write(detail),tenant.tenant());
    }
}
