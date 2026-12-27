package com.example.freightaudit.audit.analytics;

import com.example.freightaudit.audit.reconciliation.AuditResult;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class CarrierStatistics {
    public Map<String,Object> analyze(List<AuditResult> results) {
        Map<String,List<AuditResult>> carriers=results.stream().filter(r->r.variance()!=null)
            .collect(Collectors.groupingBy(r->r.carrier()+":"+r.currency()));
        Map<String,Double> zScores=new LinkedHashMap<>();
        Set<String> flagged=new LinkedHashSet<>();
        for(var group:carriers.values()) {
            double mean=group.stream().mapToDouble(r->r.variance().doubleValue()).average().orElse(0);
            double std=Math.sqrt(group.stream().mapToDouble(r->Math.pow(r.variance().doubleValue()-mean,2)).average().orElse(0));
            for(var result:group) {
                double z=std==0?0:BigDecimal.valueOf((result.variance().doubleValue()-mean)/std).setScale(2,RoundingMode.HALF_EVEN).doubleValue();
                zScores.put(result.trackingId(),z);
                if(z>2||result.recoverable().signum()>0) flagged.add(result.trackingId());
            }
        }
        Map<String,Object> channels=new LinkedHashMap<>();
        var grouped=results.stream().filter(r->r.variance()!=null).collect(Collectors.groupingBy(r->r.channel()+":"+r.currency()));
        for(var entry:grouped.entrySet()) {
            var group=entry.getValue();
            double mean=group.stream().mapToDouble(r->r.variance().doubleValue()).average().orElse(0);
            double max=group.stream().mapToDouble(r->r.variance().doubleValue()).max().orElse(0);
            long outliers=group.stream().filter(r->zScores.getOrDefault(r.trackingId(),0d)>2).count();
            double std=group.size()<2?0:Math.sqrt(group.stream().mapToDouble(r->Math.pow(r.variance().doubleValue()-mean,2)).sum()/(group.size()-1));
            String diagnosis="Standard ingestion profile";
            if(entry.getKey().startsWith("UPS_EDI:")) diagnosis=outliers>0&&mean>5?"Systemic contract tariff / base rate misconfiguration in automated feed":"Nominal automated EDI billing stream with standard variance";
            else if(entry.getKey().contains("PORTAL")||entry.getKey().contains("PDF")) diagnosis=max>25?"Sporadic high-impact manual hub adjustment / optical scale calibration error":"Low-variance regional portal adjustments";
            channels.put(entry.getKey(),Map.of("count",group.size(),"mean",rounded(mean),"standardDeviation",rounded(std),"outliers",outliers,
                "outlierRatePct",rounded(100.0*outliers/group.size()),"maxOvercharge",rounded(max),"diagnosis",diagnosis));
        }
        return Map.of("zScores",zScores,"flagged",flagged,"channels",channels);
    }
    private double rounded(double value) {return BigDecimal.valueOf(value).setScale(2,RoundingMode.HALF_UP).doubleValue();}
}
