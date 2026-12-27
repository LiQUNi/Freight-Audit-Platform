package com.example.freightaudit.audit.contract;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import com.example.freightaudit.audit.security.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 发布/复核的附件费率一致性守卫。附件原件与解析行归 document；audit 只保留
 * “版本—附件”归属（tariff_version_attachment）与人工确认映射（tariff_rate_mapping）快照。
 * 因此本地只校验已登记附件与映射的一致性；document 侧可用性由请求内的摘要读取（C3）保证。
 */
public final class TariffAttachmentRules {
    public static final List<String> FIELDS=List.of("divisor","firstGrams","firstCents","stepGrams","stepCents","remoteFeeCents","peakBps");
    private TariffAttachmentRules(){}

    public static String label(String field){
        return switch(field){
            case "divisor"->"体积除数";
            case "firstGrams"->"首重克数";
            case "firstCents"->"首重价格（分）";
            case "stepGrams"->"续重克数";
            case "stepCents"->"续重价格（分）";
            case "remoteFeeCents"->"偏远费（分）";
            case "peakBps"->"旺季费率（基点）";
            default->field;
        };
    }
    /** 该合同复核/发布前必须从附件确认的字段。 */
    public static List<String> required(ContractTerms terms){
        return terms.remoteAuthorized()?FIELDS:FIELDS.stream().filter(field->!field.equals("remoteFeeCents")).toList();
    }
    public static Integer expected(ContractTerms terms,String field){
        return switch(field){
            case "divisor"->terms.divisor();
            case "firstGrams"->terms.firstGrams();
            case "firstCents"->terms.firstCents();
            case "stepGrams"->terms.stepGrams();
            case "stepCents"->terms.stepCents();
            case "remoteFeeCents"->terms.remoteFeeCents();
            case "peakBps"->terms.peakBps();
            default->null;
        };
    }
    public static String display(String field,int value){
        return switch(field){
            case "firstCents","stepCents","remoteFeeCents"->String.format(Locale.ROOT,"%.2f 元",value/100.0);
            case "firstGrams","stepGrams"->value+" 克";
            case "peakBps"->(value/100.0)+"%";
            default->Integer.toString(value);
        };
    }

    /** 已登记附件存在时，逐字段要求映射唯一且与合同参数一致。 */
    public static void requireConsistent(JdbcTemplate jdbc,TenantContext tenant,java.util.UUID version,ContractTerms terms){
        int attachments=jdbc.queryForObject("""
            select count(*) from tariff_version_attachment l
            where l.space=? and l.version_id=?
            """,Integer.class,tenant.tenant(),version);
        if(attachments==0)return;
        var mappings=jdbc.queryForList("""
            select m.field,m.value_text,m.raw_text from tariff_rate_mapping m
            join tariff_version_attachment l on l.space=m.space and l.attachment_id=m.attachment_id
            where m.space=? and l.version_id=? order by m.field,m.attachment_id
            """,tenant.tenant(),version);
        requireConsistent(true,mappings,terms);
    }

    /** 对已加载事实的守卫：document 已确认存在可用附件，映射为本地快照。 */
    public static void requireConsistent(boolean usableAttachment,List<Map<String,Object>> mappings,ContractTerms terms){
        if(!usableAttachment)return;
        var byField=new LinkedHashMap<String,List<Map<String,Object>>>();
        for(var mapping:mappings)byField.computeIfAbsent((String)mapping.get("field"),key->new ArrayList<>()).add(mapping);
        var required=required(terms);
        for(String field:FIELDS){
            var confirmed=byField.get(field);
            if(confirmed==null||confirmed.isEmpty()){
                if(required.contains(field))throw new IllegalArgumentException("请先在费率附件中确认栏目："+label(field)+"，再复核或发布合同");
                continue;
            }
            int value;
            try{value=Integer.parseInt(Objects.toString(confirmed.getFirst().get("value_text"),""));}
            catch(NumberFormatException e){throw new IllegalArgumentException("附件费率无法解释："+label(field)+"，请重新确认该栏目");}
            for(var other:confirmed){
                if(Integer.parseInt(Objects.toString(other.get("value_text"),""))!=value)
                    throw new IllegalArgumentException("不同附件对"+label(field)+"的确认值不一致，请先确认唯一费率来源");
            }
            Integer expected=expected(terms,field);
            if(expected!=null&&expected!=value)
                throw new IllegalArgumentException("附件费率与合同参数冲突："+label(field)+" 附件为 "+Objects.toString(confirmed.getFirst().get("raw_text"),"")+
                    "，合同为 "+display(field,expected)+"，请更正后重新确认");
        }
    }
    /** 供映射写入校验：字段必须属于已冻结集合。 */
    public static final Set<String> CONFIRMABLE=Set.copyOf(FIELDS);
}
