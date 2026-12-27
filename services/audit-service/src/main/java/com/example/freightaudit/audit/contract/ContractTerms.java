package com.example.freightaudit.audit.contract;

import static com.example.freightaudit.audit.Json.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDate;
import java.util.*;

/**
 * Complete parcel contract parameters for one reviewed revision.
 * Values are stored explicitly; legacy published rows are mapped for reading only
 * and can never be published again without a corrected revision.
 */
public record ContractTerms(String carrier,String contract,String route,String service,String currency,
        LocalDate from,LocalDate through,int divisor,String dimensionUnit,String weightUnit,
        int firstGrams,int stepGrams,int firstCents,int stepCents,
        boolean remoteAuthorized,String remoteCondition,int remoteFeeCents,
        int peakBps,String peakBase,String peakBillingMode,String rounding,UUID candidateId){

    public static final List<String> FIELDS=List.of("carrier","contract","route","service","currency","from","through",
        "divisor","dimensionUnit","weightUnit","firstGrams","stepGrams","firstCents","stepCents",
        "remoteAuthorized","remoteCondition","remoteFeeCents","peakBps","peakBase","peakBillingMode","rounding");
    public static final String ROUTE="CN-US",SERVICE="STANDARD_PARCEL",CURRENCY="CNY";
    public static final String DIMENSION_UNIT="CM",WEIGHT_UNIT="G";
    public static final String PEAK_WEIGHT_SUBTOTAL="WEIGHT_SUBTOTAL",PEAK_WEIGHT_PLUS_REMOTE="WEIGHT_PLUS_AUTHORIZED_REMOTE";
    public static final String PEAK_BUNDLED="BUNDLED_IN_BASE",PEAK_SEPARATE="SEPARATE_LINE";
    public static final String ROUNDING="STEP_CEIL_HALF_UP";
    public static final Set<String> PEAK_BASES=Set.of(PEAK_WEIGHT_SUBTOTAL,PEAK_WEIGHT_PLUS_REMOTE);
    public static final Set<String> PEAK_MODES=Set.of(PEAK_BUNDLED,PEAK_SEPARATE);

    /** HTTP binding form: boxed values so a missing parameter is rejected instead of becoming zero. */
    public record Request(String carrier,String contract,String route,String service,String currency,
            LocalDate from,LocalDate through,Integer divisor,String dimensionUnit,String weightUnit,
            Integer firstGrams,Integer stepGrams,Integer firstCents,Integer stepCents,
            Boolean remoteAuthorized,String remoteCondition,Integer remoteFeeCents,
            Integer peakBps,String peakBase,String peakBillingMode,String rounding,UUID candidateId){
        public ContractTerms toTerms(){
            if(divisor==null||firstGrams==null||stepGrams==null||firstCents==null||stepCents==null
                ||remoteAuthorized==null||remoteFeeCents==null||peakBps==null)
                throw new IllegalArgumentException("请完整填写重量基础费、体积重、偏远费和旺季费参数");
            var terms=new ContractTerms(carrier,contract,route,service,currency,from,through,divisor,dimensionUnit,weightUnit,
                firstGrams,stepGrams,firstCents,stepCents,remoteAuthorized,Objects.toString(remoteCondition,""),remoteFeeCents,
                peakBps,peakBase,peakBillingMode,rounding,candidateId);
            terms.validate();
            return terms;
        }
    }

    public void validate(){
        if(carrier==null||!carrier.matches("[a-zA-Z0-9_-]{1,80}"))throw new IllegalArgumentException("请填写有效的承运商编号");
        if(contract==null||contract.isBlank()||contract.length()>80)throw new IllegalArgumentException("请填写合同业务号");
        if(!ROUTE.equals(route))throw new IllegalArgumentException("当前仅支持中国至美国（CN-US）合同");
        if(!SERVICE.equals(service))throw new IllegalArgumentException("当前仅支持标准小包（STANDARD_PARCEL）合同");
        if(!CURRENCY.equals(currency))throw new IllegalArgumentException("当前仅支持人民币（CNY）合同");
        if(from==null||through==null)throw new IllegalArgumentException("请填写含首尾的生效开始日与结束日");
        if(from.isAfter(through))throw new IllegalArgumentException("生效开始日不能晚于结束日");
        if(divisor<1)throw new IllegalArgumentException("体积除数必须为正整数");
        if(!DIMENSION_UNIT.equals(dimensionUnit))throw new IllegalArgumentException("当前仅支持厘米尺寸口径");
        if(!WEIGHT_UNIT.equals(weightUnit))throw new IllegalArgumentException("当前仅支持克重量口径");
        if(firstGrams<1||stepGrams<1)throw new IllegalArgumentException("首重与续重克数必须为正整数");
        if(firstCents<=0)throw new IllegalArgumentException("首重价格必须大于0");
        if(stepCents<0)throw new IllegalArgumentException("续重价格不能为负");
        String condition=Objects.toString(remoteCondition,"").strip();
        if(remoteAuthorized){
            if(remoteFeeCents<0)throw new IllegalArgumentException("偏远费金额不能为负");
            if(condition.length()<8||condition.length()>500)throw new IllegalArgumentException("请用8至500字写明合同允许收取偏远费的条件");
        }else{
            if(remoteFeeCents!=0)throw new IllegalArgumentException("未授权偏远费时金额必须为0，不能由账单反推授权");
            if(!condition.isEmpty())throw new IllegalArgumentException("未授权偏远费时不应填写收取条件");
        }
        if(peakBps<0||peakBps>10000)throw new IllegalArgumentException("旺季费率须在0至10000基点之间");
        if(!PEAK_BASES.contains(peakBase))throw new IllegalArgumentException("请选择旺季费的计算基数");
        if(!PEAK_MODES.contains(peakBillingMode))throw new IllegalArgumentException("请选择旺季费在账单中的呈现方式");
        if(!ROUNDING.equals(rounding))throw new IllegalArgumentException("当前规则不支持该舍入方式，请转人工确认");
    }

    public ContractTerms withCandidate(UUID id){
        return new ContractTerms(carrier,contract,route,service,currency,from,through,divisor,dimensionUnit,weightUnit,
            firstGrams,stepGrams,firstCents,stepCents,remoteAuthorized,remoteCondition,remoteFeeCents,peakBps,peakBase,
            peakBillingMode,rounding,id);
    }

    public ObjectNode toJson(){
        var node=MAPPER.createObjectNode();
        node.put("carrier",carrier).put("contract",contract).put("route",route).put("service",service).put("currency",currency);
        node.put("from",from.toString()).put("through",through.toString());
        node.put("divisor",divisor).put("dimensionUnit",dimensionUnit).put("weightUnit",weightUnit);
        node.put("firstGrams",firstGrams).put("stepGrams",stepGrams).put("firstCents",firstCents).put("stepCents",stepCents);
        node.put("remoteAuthorized",remoteAuthorized).put("remoteCondition",Objects.toString(remoteCondition,""))
            .put("remoteFeeCents",remoteFeeCents);
        node.put("peakBps",peakBps).put("peakBase",peakBase).put("peakBillingMode",peakBillingMode).put("rounding",rounding);
        if(candidateId!=null)node.put("candidateId",candidateId.toString());
        return node;
    }

    /** Tolerant read used for display of legacy rows; never sufficient to publish again. */
    public static ContractTerms parse(JsonNode node){
        int fee=node.path("remoteFeeCents").asInt(0);
        return new ContractTerms(s(node,"carrier"),s(node,"contract"),
            node.path("route").asText(ROUTE),node.path("service").asText(SERVICE),node.path("currency").asText(CURRENCY),
            LocalDate.parse(s(node,"from")),LocalDate.parse(s(node,"through")),node.path("divisor").asInt(),
            node.path("dimensionUnit").asText(DIMENSION_UNIT),node.path("weightUnit").asText(WEIGHT_UNIT),
            node.path("firstGrams").asInt(),node.path("stepGrams").asInt(),node.path("firstCents").asInt(),node.path("stepCents").asInt(),
            node.has("remoteAuthorized")?node.path("remoteAuthorized").asBoolean():fee>0,node.path("remoteCondition").asText(""),fee,
            node.path("peakBps").asInt(),node.path("peakBase").asText(PEAK_WEIGHT_SUBTOTAL),
            node.path("peakBillingMode").asText(PEAK_BUNDLED),node.path("rounding").asText(ROUNDING),
            node.has("candidateId")&&!node.path("candidateId").asText().isBlank()?UUID.fromString(node.path("candidateId").asText()):null);
    }

    /** Strict read for submit/publish of new revisions: every charge parameter must be explicit. */
    public static ContractTerms require(JsonNode node){
        for(String field:FIELDS)if(!node.has(field))
            throw new IllegalArgumentException("合同参数不完整，请通过更正修订补齐："+field);
        var terms=parse(node);
        terms.validate();
        return terms;
    }

    public String value(String field){
        return switch(field){
            case "carrier"->Objects.toString(carrier,"");
            case "contract"->Objects.toString(contract,"");
            case "route"->Objects.toString(route,"");
            case "service"->Objects.toString(service,"");
            case "currency"->Objects.toString(currency,"");
            case "from"->from==null?"":from.toString();
            case "through"->through==null?"":through.toString();
            case "divisor"->Integer.toString(divisor);
            case "dimensionUnit"->Objects.toString(dimensionUnit,"");
            case "weightUnit"->Objects.toString(weightUnit,"");
            case "firstGrams"->Integer.toString(firstGrams);
            case "stepGrams"->Integer.toString(stepGrams);
            case "firstCents"->Integer.toString(firstCents);
            case "stepCents"->Integer.toString(stepCents);
            case "remoteAuthorized"->Boolean.toString(remoteAuthorized);
            case "remoteCondition"->Objects.toString(remoteCondition,"");
            case "remoteFeeCents"->Integer.toString(remoteFeeCents);
            case "peakBps"->Integer.toString(peakBps);
            case "peakBase"->Objects.toString(peakBase,"");
            case "peakBillingMode"->Objects.toString(peakBillingMode,"");
            case "rounding"->Objects.toString(rounding,"");
            default->"";
        };
    }

    public List<Map<String,String>> differences(ContractTerms previous){
        var changes=new ArrayList<Map<String,String>>();
        for(String field:FIELDS){
            String before=previous.value(field),after=value(field);
            if(!before.equals(after))changes.add(Map.of("field",field,"from",before,"to",after));
        }
        return changes;
    }
}
