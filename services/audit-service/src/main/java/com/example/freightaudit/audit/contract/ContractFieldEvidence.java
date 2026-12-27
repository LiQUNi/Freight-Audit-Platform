package com.example.freightaudit.audit.contract;

import static com.example.freightaudit.audit.Json.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** Deterministic literal checks, followed by an explicit human review.
 * This does not infer a rate from a number appearing elsewhere in a contract. */
public final class ContractFieldEvidence {
    private ContractFieldEvidence(){}
    public static final List<String> FIELDS=ContractTerms.FIELDS;
    public record Item(String field,String mode,int page,List<String> anchors,String reason,Integer block){
        public Item(String field,String mode,int page,List<String> anchors,String reason){this(field,mode,page,anchors,reason,null);}
    }
    public record Review(String termsHash,List<Item> items,boolean confirmed){}

    public static List<Map<String,Object>> validate(JsonNode terms,List<Item> items,List<Map<String,Object>> pages){
        return validateUnits(terms,items,pages,"page_number",false,"PDF");
    }

    /** Image receipts use the same page/word anchors as PDF pages. */
    public static List<Map<String,Object>> validateImages(JsonNode terms,List<Item> items,List<Map<String,Object>> pages){
        return validateUnits(terms,items,pages,"page_number",false,"IMAGE");
    }

    /** DOCX evidence uses paragraph/cell/image blocks; a fabricated page number is not accepted. */
    public static List<Map<String,Object>> validateBlocks(JsonNode terms,List<Item> items,List<Map<String,Object>> blocks){
        return validateUnits(terms,items,blocks,"block_number",true,"DOCX");
    }

    private static List<Map<String,Object>> validateUnits(JsonNode terms,List<Item> items,List<Map<String,Object>> units,String numberKey,boolean blocks,String source){
        if(items==null||items.size()!=FIELDS.size())throw new IllegalArgumentException("请逐项复核全部"+FIELDS.size()+"个合同参数");
        var seen=new HashSet<String>();var checked=new ArrayList<Map<String,Object>>();
        for(var item:items){
            if(item==null||item.field()==null||!FIELDS.contains(item.field())||!seen.add(item.field()))throw new IllegalArgumentException("证据字段缺失、重复或无效");
            int number=blocks?(item.block()==null?0:item.block()):item.page();
            var unit=units.stream().filter(p->((Number)p.get(numberKey)).intValue()==number).findFirst()
                .orElseThrow(()->new IllegalArgumentException(blocks?"请选择当前原件中的有效段落或单元格":"请选择当前原件中的有效页码"));
            var references=new ArrayList<JsonNode>();var ids=item.anchors()==null?List.<String>of():item.anchors();
            if(ids.size()>20||new HashSet<>(ids).size()!=ids.size())throw new IllegalArgumentException("每个字段最多选择20个不同文字位置");
            var available=parse(unit.get("anchors").toString());
            for(String id:ids){
                JsonNode anchor=null;
                for(var a:available)if(s(a,"id").equals(id)){anchor=a;break;}
                if(anchor==null)throw new IllegalArgumentException(blocks?"引用位置不属于所选原件段落":"引用位置不属于所选原件页面");
                references.add(anchor);
            }
            String quote=String.join(" ",references.stream().map(a->s(a,"text")).toList());
            if(quote.length()>2000)throw new IllegalArgumentException("字段引用过长，请选择对应条款");
            String value=s(terms,item.field());
            if(value.isBlank()&&!item.field().equals("remoteCondition"))throw new IllegalArgumentException("当前草稿缺少字段："+item.field());
            String reason=Objects.toString(item.reason(),"").strip();
            if(reason.length()>500)throw new IllegalArgumentException("补录依据最多500字");
            if("SOURCE".equals(item.mode())){
                if(references.isEmpty()||!supports(item.field(),value,quote))
                    throw new IllegalArgumentException("字段 "+item.field()+" 的引用不支持当前值，请重新选择或记录人工补录依据");
            }else if("MANUAL".equals(item.mode())){
                if(reason.length()<8||reason.length()>500)throw new IllegalArgumentException("人工补录请填写8至500字的依据或更正原因");
            }else throw new IllegalArgumentException("请选择原文支持或人工补录");
            var entry=new LinkedHashMap<String,Object>();
            entry.put("field",item.field());entry.put("value",value);entry.put("mode",item.mode());
            entry.put("page",blocks?0:item.page());
            if(blocks)entry.put("block",number);
            entry.put("quote",quote);entry.put("anchors",List.copyOf(references));entry.put("reason",reason);
            entry.put("normalization","literal-units-1");entry.put("source",source);
            checked.add(Map.copyOf(entry));
        }
        return List.copyOf(checked);
    }
    static boolean supports(String field,String value,String quote){
        String text=quote.replace('\u00a0',' ').strip(),lower=text.toLowerCase(Locale.ROOT);
        if(field.equals("carrier")||field.equals("contract"))
            return Pattern.compile("(?<![\\p{L}\\p{N}_-])"+Pattern.quote(value)+"(?![\\p{L}\\p{N}_-])").matcher(text).find();
        if(field.equals("from")||field.equals("through")){
            String[] date=value.split("-");if(date.length!=3)return false;
            return Pattern.compile("(?<![0-9])"+date[0]+"(?:-|/|年)0?"+Integer.parseInt(date[1])+"(?:-|/|月)0?"+Integer.parseInt(date[2])+"日?(?![0-9])").matcher(text).find();
        }
        if(field.equals("route"))return text.contains(ContractTerms.ROUTE)||text.contains("中国至美国");
        if(field.equals("service"))return text.contains(ContractTerms.SERVICE)||text.contains("标准小包");
        if(field.equals("currency"))return text.contains(ContractTerms.CURRENCY)||text.contains("人民币");
        if(field.equals("dimensionUnit"))return lower.contains("cm")||text.contains("厘米");
        if(field.equals("weightUnit"))return text.contains("克")||Pattern.compile("(?<![a-z])g(?![a-z])").matcher(lower).find();
        if(field.equals("peakBase"))
            return value.equals(ContractTerms.PEAK_WEIGHT_SUBTOTAL)?(text.contains("基础运费")||text.contains("重量基础费"))
                :(text.contains("含已授权偏远费")||text.contains("基础运费加偏远费"));
        if(field.equals("peakBillingMode"))
            return value.equals(ContractTerms.PEAK_BUNDLED)?(text.contains("并入基础费")||text.contains("合并")):text.contains("单列");
        if(field.equals("rounding"))return text.contains("向上取整");
        if(field.equals("remoteAuthorized")||field.equals("remoteCondition"))return false;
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
