package com.example.freightaudit.contract;

import static com.example.freightaudit.Json.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** Deterministic literal checks, followed by an explicit human review.
 * This does not infer a rate from a number appearing elsewhere in a contract. */
public final class ContractFieldEvidence {
    private ContractFieldEvidence(){}
    public static final List<String> FIELDS=List.of("carrier","contract","from","through","divisor",
        "firstGrams","stepGrams","firstCents","stepCents","remoteFeeCents","peakBps");
    public record Item(String field,String mode,int page,List<String> anchors,String reason){}
    public record Review(String termsHash,List<Item> items,boolean confirmed){}

    public static List<Map<String,Object>> validate(JsonNode terms,List<Item> items,List<Map<String,Object>> pages){
        if(items==null||items.size()!=FIELDS.size())throw new IllegalArgumentException("请逐项复核全部11个费率字段");
        var seen=new HashSet<String>();var checked=new ArrayList<Map<String,Object>>();
        for(var item:items){
            if(item==null||item.field()==null||!FIELDS.contains(item.field())||!seen.add(item.field()))throw new IllegalArgumentException("证据字段缺失、重复或无效");
            var page=pages.stream().filter(p->((Number)p.get("page_number")).intValue()==item.page()).findFirst()
                .orElseThrow(()->new IllegalArgumentException("请选择当前原件中的有效页码"));
            var references=new ArrayList<JsonNode>();var ids=item.anchors()==null?List.<String>of():item.anchors();
            if(ids.size()>20||new HashSet<>(ids).size()!=ids.size())throw new IllegalArgumentException("每个字段最多选择20个不同文字位置");
            var available=parse(page.get("anchors").toString());
            for(String id:ids){
                JsonNode anchor=null;
                for(var a:available)if(s(a,"id").equals(id)){anchor=a;break;}
                if(anchor==null)throw new IllegalArgumentException("引用位置不属于所选原件页面");
                references.add(anchor);
            }
            String quote=String.join(" ",references.stream().map(a->s(a,"text")).toList());
            if(quote.length()>2000)throw new IllegalArgumentException("字段引用过长，请选择对应条款");
            String value=s(terms,item.field());
            if(value.isBlank())throw new IllegalArgumentException("当前草稿缺少字段："+item.field());
            String reason=Objects.toString(item.reason(),"").strip();
            if(reason.length()>500)throw new IllegalArgumentException("补录依据最多500字");
            if("SOURCE".equals(item.mode())){
                if(references.isEmpty()||!supports(item.field(),value,quote))
                    throw new IllegalArgumentException("字段 "+item.field()+" 的引用不支持当前值，请重新选择或记录人工补录依据");
            }else if("MANUAL".equals(item.mode())){
                if(reason.length()<8||reason.length()>500)throw new IllegalArgumentException("人工补录请填写8至500字的依据或更正原因");
            }else throw new IllegalArgumentException("请选择原文支持或人工补录");
            checked.add(Map.of("field",item.field(),"value",value,"mode",item.mode(),"page",item.page(),
                "quote",quote,"anchors",List.copyOf(references),"reason",reason,"normalization","literal-units-1"));
        }
        return List.copyOf(checked);
    }
    static boolean supports(String field,String value,String quote){
        String text=quote.replace('\u00a0',' ').strip();
        if(field.equals("carrier")||field.equals("contract"))
            return Pattern.compile("(?<![\\p{L}\\p{N}_-])"+Pattern.quote(value)+"(?![\\p{L}\\p{N}_-])").matcher(text).find();
        if(field.equals("from")||field.equals("through")){
            String[] date=value.split("-");if(date.length!=3)return false;
            return Pattern.compile("(?<![0-9])"+date[0]+"(?:-|/|年)0?"+Integer.parseInt(date[1])+"(?:-|/|月)0?"+Integer.parseInt(date[2])+"日?(?![0-9])").matcher(text).find();
        }
        var numbers=Pattern.compile("(?<![a-zA-Z0-9_.,+−－\\-])([0-9]+(?:\\.[0-9]+)?)\\s*(基点|bps|%|％|人民币分|分|元|CNY|RMB|克|千克|公斤|kg|g)?(?![a-zA-Z0-9_.,])",Pattern.CASE_INSENSITIVE).matcher(text);
        while(numbers.find()){
            if(text.substring(0,numbers.start()).matches("(?s).*[-−－+]\\s*$"))continue;
            BigDecimal number=new BigDecimal(numbers.group(1));String unit=Objects.toString(numbers.group(2),"").toLowerCase(Locale.ROOT);
            if(field.endsWith("Cents")){
                if(Set.of("元","cny","rmb").contains(unit))number=number.multiply(BigDecimal.valueOf(100));
                else if(!Set.of("分","人民币分").contains(unit))continue;
            }else if(field.endsWith("Grams")){
                if(Set.of("kg","千克","公斤").contains(unit))number=number.multiply(BigDecimal.valueOf(1000));
                else if(!Set.of("g","克").contains(unit))continue;
            }else if(field.equals("peakBps")){
                if(unit.equals("%")||unit.equals("％"))number=number.multiply(BigDecimal.valueOf(100));
                else if(!unit.equals("bps")&&!unit.equals("基点"))continue;
            }else if(!unit.isEmpty())continue;
            if(number.compareTo(new BigDecimal(value))==0)return true;
        }
        return false;
    }
}
