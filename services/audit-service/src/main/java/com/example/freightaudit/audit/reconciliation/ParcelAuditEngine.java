package com.example.freightaudit.audit.reconciliation;

import static com.example.freightaudit.audit.Json.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.example.freightaudit.audit.reconciliation.AuditResult.Finding;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
public class ParcelAuditEngine {
    public List<AuditResult> audit(JsonNode dataset) {
        JsonNode contract=dataset.path("contract");
        List<JsonNode> lines=new ArrayList<>();
        dataset.path("statements").forEach(statement->statement.path("lines").forEach(lines::add));
        Map<String,JsonNode> shipments=new LinkedHashMap<>();
        dataset.path("shipments").forEach(row->{
            if(shipments.putIfAbsent(TrackingId.normalize(s(row,"trackingId")),row)!=null)
                throw new IllegalArgumentException("规范化后运单号重复，请更正仓库记录");
        });
        Map<String,List<JsonNode>> grouped=new LinkedHashMap<>();
        lines.forEach(line->grouped.computeIfAbsent(TrackingId.normalize(s(line,"trackingId")),key->new ArrayList<>()).add(line));
        shipments.keySet().forEach(id->grouped.computeIfAbsent(id,key->new ArrayList<>()));
        List<AuditResult> results=new ArrayList<>();
        for(var entry:grouped.entrySet()) {
            String tracking=entry.getKey();
            JsonNode shipment=shipments.get(tracking);
            BigDecimal billed=Money.cny(entry.getValue().stream().map(row->n(row,"amountCents")).reduce(BigDecimal.ZERO,BigDecimal::add).movePointLeft(2)).amount();
            if(shipment==null) {
                results.add(new AuditResult(tracking,s(contract,"carrierId"),"CARRIER_STATEMENT","CNY","", "UNMATCHED_SHIPMENT","REVIEW",
                    null,billed,null,null,List.of(new Finding("UNKNOWN_SHIPMENT",null,"找不到仓库交运记录，金额待核实")),Map.of("billedLines",entry.getValue()),List.of("缺交运记录")));
                continue;
            }
            String date=s(shipment,"shipDate");
            var matches=rows(contract.path("rates")).stream().filter(rate->s(rate,"from").compareTo(date)<=0&&s(rate,"through").compareTo(date)>=0).toList();
            if(matches.size()!=1){
                results.add(new AuditResult(tracking,s(contract,"carrierId"),"CARRIER_STATEMENT","CNY",date,
                    "UNRATEABLE_NO_TARIFF_MATCH","REVIEW",null,billed,null,null,
                    List.of(new Finding("RATE_MATCH",null,"交运日期 "+date+" 对应 "+matches.size()+" 个费率，需要补充或修正合同")),
                    Map.of("warehouseRecord",shipment,"billedLines",entry.getValue()),List.of("费率缺失或生效区间重叠")));
                continue;
            }
            JsonNode rate=matches.getFirst();
            new ParcelMeasures.Grams(n(shipment,"scaleGrams"));
            for(String dimension:List.of("lengthCm","widthCm","heightCm"))new ParcelMeasures.Centimeters(n(shipment,dimension));
            BigDecimal dimensional=n(shipment,"lengthCm").multiply(n(shipment,"widthCm")).multiply(n(shipment,"heightCm"))
                .multiply(new BigDecimal("1000")).divide(n(contract,"volumetricDivisorCm3PerKg"),8,RoundingMode.HALF_UP);
            boolean flexible=rate.has("firstGrams");
            BigDecimal first=flexible?n(rate,"firstGrams"):n(contract,"billingIncrementGrams");
            BigDecimal increment=flexible?n(rate,"stepGrams"):first;
            BigDecimal firstPrice=n(rate,flexible?"firstCents":"first500gCents");
            BigDecimal stepPrice=n(rate,flexible?"stepCents":"eachExtra500gCents");
            BigDecimal peak=flexible?n(rate,"peakBps"):BigDecimal.ZERO;
            if(first.signum()<=0||increment.signum()<=0||firstPrice.signum()<0||stepPrice.signum()<0||
                    peak.signum()<0||peak.compareTo(BigDecimal.valueOf(10000))>0)throw new IllegalArgumentException("非法计费参数");
            BigDecimal steps=n(shipment,"scaleGrams").max(dimensional).subtract(first).max(BigDecimal.ZERO)
                .divide(increment,0,RoundingMode.CEILING);
            BigDecimal weight=first.add(steps.multiply(increment));
            BigDecimal subtotal=firstPrice.add(steps.multiply(stepPrice));
            BigDecimal season=subtotal.multiply(peak).movePointLeft(4).setScale(0,RoundingMode.HALF_UP);
            BigDecimal base=subtotal.add(season);
            boolean cancelled=s(shipment,"status").equals("LABEL_CANCELLED_BEFORE_HANDOVER");
            List<Finding> findings=new ArrayList<>();
            List<Map<String,Object>> lineChecks=new ArrayList<>();
            Set<String> seen=new HashSet<>();
            List<String> quality=new ArrayList<>();
            Map<String,BigDecimal> adjusted=new HashMap<>();
            for(var line:entry.getValue()) {
                String code=s(line,"chargeCode");
                if(!code.startsWith("CREDIT:")&&!code.startsWith("SUPPLEMENT:"))adjusted.put(s(line,"lineId"),n(line,"amountCents"));
            }
            for(var line:entry.getValue()) {
                String code=s(line,"chargeCode");
                if(!code.startsWith("CREDIT:")&&!code.startsWith("SUPPLEMENT:"))continue;
                String ref=code.substring(code.indexOf(':')+1);
                if(!adjusted.containsKey(ref))quality.add("无法关联原始收费行 "+ref);
                else adjusted.merge(ref,n(line,"amountCents"),BigDecimal::add);
            }
            if(adjusted.values().stream().anyMatch(v->v.signum()<0))quality.add("冲销金额超过原始收费，请核对");
            BigDecimal expectedCents=cancelled?BigDecimal.ZERO:base;
            boolean baseSeen=false;
            for(JsonNode line:entry.getValue()) {
                String code=s(line,"chargeCode"), identity=s(line,"statementId")+":"+code;
                if(code.startsWith("CREDIT:")||code.startsWith("SUPPLEMENT:"))continue;
                var net=adjusted.get(s(line,"lineId"));
                BigDecimal expected=BigDecimal.ZERO;
                String issue="PASS";
                boolean extraBase=code.equals("BASE")&&baseSeen&&!seen.contains(identity);
                if(code.equals("BASE")){
                    if(baseSeen&&!seen.contains(identity))quality.add("跨账单基础费疑似重复，核对原始凭证后确认是否为补收；未确认前不可申诉");
                    baseSeen=true;
                }
                if(!seen.add(identity)) issue="DUPLICATE_CHARGE";
                else if(cancelled) issue="CHARGE_ON_CANCELLED_LABEL";
                else if(code.equals("REMOTE")) {
                    if(b(shipment,"remoteAreaAuthorized")) {
                        expected=n(rate,"remoteFeeCents");
                        if(net.compareTo(expected)!=0)issue="REMOTE_VARIANCE";
                    }
                    else issue="UNAUTHORIZED_SURCHARGE";
                } else if(code.equals("BASE")) {
                    expected=extraBase?BigDecimal.ZERO:base;
                    if(extraBase)issue="SUSPECTED_DUPLICATE";
                    else if(n(line,"reportedGrams").compareTo(weight)!=0) issue="WEIGHT_MISMATCH";
                    else if(net.compareTo(expected)!=0) issue=flexible?"BASE_VARIANCE":"WRONG_RATE_VERSION";
                } else issue="UNAUTHORIZED_SURCHARGE";
                if(!code.equals("BASE"))expectedCents=expectedCents.add(expected);
                BigDecimal delta=net.subtract(expected).movePointLeft(2);
                lineChecks.add(Map.of("lineId",s(line,"lineId"),"issueCode",issue,"expectedCents",expected,"deltaCents",delta.movePointRight(2),"rateId",s(rate,"rateId")));
                if(!issue.equals("PASS")) findings.add(new Finding(issue,issue.equals("SUSPECTED_DUPLICATE")?BigDecimal.ZERO:delta.max(BigDecimal.ZERO),
                    "费用行="+s(line,"lineId")+"，合同="+s(rate,"rateId")+"，调整后账单="+net.movePointLeft(2)+"，应收="+expected.movePointLeft(2)));
            }
            if(!baseSeen&&!cancelled) {
                findings.add(new Finding("MISSING_BASE_CHARGE",BigDecimal.ZERO,"已交运，账单缺基础费，预期="+base.movePointLeft(2)));
            }
            BigDecimal recoverable=quality.isEmpty()?findings.stream().map(Finding::amount).reduce(BigDecimal.ZERO,BigDecimal::add):BigDecimal.ZERO;
            BigDecimal expected=expectedCents.movePointLeft(2);
            Map<String,Object> evidence=new LinkedHashMap<>();
            evidence.put("formula","首重 "+first+" 克 "+firstPrice.movePointLeft(2)+" 元 + 续重 "+steps+" × "+stepPrice.movePointLeft(2)+" 元（每 "+increment+" 克）+ 旺季费 "+season.movePointLeft(2)+" 元（"+peak.movePointLeft(2)+"%）");
            evidence.put("dimensionalGrams",dimensional);
            evidence.put("warehouseRecord",shipment);evidence.put("rateRecord",rate);evidence.put("ratingWeightGrams",weight);
            evidence.put("billedLines",entry.getValue());evidence.put("lineChecks",lineChecks);
            results.add(new AuditResult(tracking,s(contract,"carrierId"),"CARRIER_STATEMENT","CNY",date,
                findings.isEmpty()&&quality.isEmpty()?"CLEAN":"ANOMALY_DETECTED",!quality.isEmpty()||recoverable.signum()>0?"REVIEW":"NONE",expected,billed,billed.subtract(expected),recoverable,findings,evidence,quality));
        }
        return results;
    }
}
