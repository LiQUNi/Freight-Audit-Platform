package com.example.freightaudit.audit.reconciliation;

import static com.example.freightaudit.audit.Json.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.stereotype.Component;
import com.example.freightaudit.audit.reconciliation.AuditResult.Finding;

@Component
public class UpsAuditEngine {
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private static BigDecimal money(BigDecimal number) { return number.setScale(2,RoundingMode.HALF_UP); }
    private static BigDecimal positive(BigDecimal number) { return money(number.max(ZERO)); }
    private static boolean over(BigDecimal value, String limit) { return value.compareTo(new BigDecimal(limit)) > 0; }
    private static boolean within(JsonNode row, String date, String from, String until) {
        return s(row,from).compareTo(date) <= 0 && s(row,until).compareTo(date) >= 0;
    }
    private static JsonNode one(List<JsonNode> matches, String what, List<String> quality) {
        if (matches.size() == 1) return matches.getFirst();
        quality.add(what + (matches.isEmpty() ? " 缺失" : " 匹配不唯一"));
        return MAPPER.createObjectNode();
    }
    public List<AuditResult> audit(JsonNode dataset) {
        JsonNode tables = dataset.path("tables"), seeds = dataset.path("seeds");
        List<JsonNode> invoices = new ArrayList<>();
        for (JsonNode row : tables.path("raw_edi_ups_invoices")) {
            var value = object(row);
            value.put("invoice",s(row,"carrier_invoice_id")).put("channel","UPS_EDI")
                .put("base",s(row,"base_rate")).put("total",s(row,"total_billed_amount"))
                .put("received",s(row,"received_at"));
            invoices.add(value);
        }
        for (JsonNode row : tables.path("raw_portal_extracted_invoices")) {
            var value=object(row);
            value.put("invoice",s(row,"invoice_number")).put("channel","PORTAL_PDF_AI")
                .put("base",s(row,"base_charge")).put("total",s(row,"grand_total"))
                .put("received",s(row,"extraction_timestamp"));
            invoices.add(value);
        }
        List<AuditResult> result=new ArrayList<>();
        for (JsonNode shipment:tables.path("raw_wms_package_scans")) {
            result.add(auditShipment(shipment,invoices,tables,seeds));
        }
        Set<String> known=new HashSet<>();
        result.forEach(r->known.add(r.trackingId()));
        Map<String,List<JsonNode>> unmatched=new LinkedHashMap<>();
        for(var row:invoices){
            String id=TrackingId.normalize(s(row,"tracking_id"));
            if(!id.matches("[A-Z0-9_-]{1,120}"))throw new IllegalArgumentException("无效账单运单号");
            if(!known.contains(id))unmatched.computeIfAbsent(id,k->new ArrayList<>()).add(row);
        }
        unmatched.forEach((id,lines)->result.add(new AuditResult(id,"UPS",s(lines.getFirst(),"channel"),"USD","","UNMATCHED_SHIPMENT","REVIEW",null,
            lines.stream().map(l->n(l,"total")).reduce(ZERO,BigDecimal::add),null,null,List.of(new Finding("UNKNOWN_SHIPMENT",null,"请补充交运记录")),
            Map.of("billedLines",lines,"primaryInvoice",s(lines.getFirst(),"invoice")),List.of("缺少仓库运单"))));
        return result;
    }
    private AuditResult auditShipment(JsonNode shipment,List<JsonNode> all,JsonNode tables,JsonNode seeds) {
        String tracking=TrackingId.normalize(s(shipment,"tracking_id"));
        String carrier=s(shipment,"carrier_code").toUpperCase(Locale.ROOT), service=s(shipment,"service_level");
        String date=s(shipment,"scan_timestamp").substring(0,10);
        List<String> quality=new ArrayList<>();
        JsonNode contract=one(rows(seeds.path("carrier_contract_terms")).stream()
            .filter(r->s(r,"carrier_code").equals(carrier)&&within(r,date,"effective_date","expiration_date")).toList(),"合同",quality);
        JsonNode zone=one(rows(seeds.path("carrier_zone_matrix")).stream().filter(r->s(r,"carrier_code").equals(carrier)
            &&s(r,"origin_zip3").equals(s(shipment,"origin_zip").substring(0,3))
            &&s(r,"dest_zip3").equals(s(shipment,"dest_zip").substring(0,3))).toList(),"邮编分区",quality);
        BigDecimal divisor=n(contract,"dim_divisor");
        BigDecimal dim=divisor.signum()>0 ? n(shipment,"package_length_in").multiply(n(shipment,"package_width_in"))
            .multiply(n(shipment,"package_height_in")).divide(divisor,2,RoundingMode.HALF_UP):ZERO;
        BigDecimal weight=n(shipment,"actual_scale_weight").max(dim);
        BigDecimal rating=weight.setScale(0,RoundingMode.CEILING);
        JsonNode rate=one(rows(seeds.path("carrier_rate_card")).stream().filter(r->s(r,"carrier_code").equals(carrier)
            &&s(r,"service_level").equals(service)&&s(r,"zone").equals(s(zone,"zone"))
            &&n(r,"weight_tier_min_lbs").compareTo(rating)<=0&&n(r,"weight_tier_max_lbs").compareTo(rating)>=0
            &&within(r,date,"effective_date","expiration_date")).toList(),"费率",quality);
        JsonNode fuel=one(rows(seeds.path("carrier_fuel_surcharge_index")).stream().filter(r->s(r,"carrier_code").equals(carrier)
            &&within(r,date,"week_start_date","week_end_date")).toList(),"燃油周",quality);
        BigDecimal expectedBase=n(rate,"contract_base_rate_usd");
        BigDecimal expectedFuel=money(expectedBase.multiply(n(fuel,"fuel_surcharge_pct")));
        List<JsonNode> billed=all.stream().filter(r->TrackingId.normalize(s(r,"tracking_id")).equals(tracking))
            .sorted(Comparator.comparing((JsonNode r)->s(r,"received")).thenComparing(r->s(r,"invoice_date"))
                .thenComparing(r->s(r,"channel")).thenComparing(r->s(r,"invoice"))
                .thenComparing(r->s(r,"edi_record_id")+s(r,"portal_record_id"))).toList();
        JsonNode primary=billed.isEmpty()?MAPPER.createObjectNode():billed.getFirst();
        BigDecimal total=billed.stream().map(r->n(r,"total")).reduce(ZERO,BigDecimal::add);
        BigDecimal authorized=ZERO;
        Map<String,BigDecimal> unauthorized=new LinkedHashMap<>();
        List<JsonNode> fees=rows(tables.path("raw_carrier_accessorial_charges")).stream()
            .filter(r->TrackingId.normalize(s(r,"tracking_id")).equals(tracking)&&s(r,"invoice_number").equals(s(primary,"invoice"))).toList();
        for(JsonNode fee:fees) {
            JsonNode tariff=rows(seeds.path("carrier_accessorial_tariff")).stream()
                .filter(r->s(r,"accessorial_code").equals(s(fee,"accessorial_code"))).findFirst().orElse(MAPPER.createObjectNode());
            boolean allowed=switch(s(tariff,"authorization_rule")) {
                case "ALWAYS"->true;
                case "DEST_ADDRESS_TYPE_RESIDENTIAL"->s(shipment,"dest_address_type").equals("RESIDENTIAL");
                case "DEST_ADDRESS_NOT_CASS_VALIDATED"->!b(shipment,"dest_address_cass_validated");
                default->false;
            };
            BigDecimal amount=n(fee,"accessorial_amount");
            if(allowed) authorized=authorized.add(amount);
            else unauthorized.merge(s(fee,"accessorial_code"),amount,BigDecimal::add);
        }
        BigDecimal expected=money(expectedBase.add(expectedFuel).add(authorized));
        BigDecimal baseVariance=money(n(primary,"base").subtract(expectedBase));
        BigDecimal fuelVariance=money(n(primary,"fuel_surcharge").subtract(expectedFuel));
        BigDecimal weightVariance=money(n(primary,"billed_weight").subtract(weight));
        boolean rateAvailable=!rate.isEmpty()&&!contract.isEmpty()&&!fuel.isEmpty()&&!zone.isEmpty();
        JsonNode commitment=rows(seeds.path("carrier_service_levels")).stream()
            .filter(r->s(r,"carrier_code").equals(carrier)&&s(r,"service_level").equals(service)).findFirst().orElse(MAPPER.createObjectNode());
        Optional<LocalDateTime> delivered=billed.stream().map(r->s(r,"delivery_timestamp")).filter(t->!t.isBlank())
            .map(t->LocalDateTime.parse(t.replace(' ','T'))).min(Comparator.naturalOrder());
        boolean late=false;
        if(!s(shipment,"dock_departure_timestamp").isBlank()&&delivered.isPresent()&&b(commitment,"is_gsr_eligible")) {
            LocalDateTime deadline=LocalDateTime.parse(s(shipment,"dock_departure_timestamp").replace(' ','T'))
                .plusHours(n(commitment,"guaranteed_transit_hours").longValue()).plusMinutes(15);
            late=delivered.get().isAfter(deadline);
        }
        List<Finding> findings=new ArrayList<>();
        if(!billed.isEmpty()&&rateAvailable) {
            if(over(n(primary,"billed_weight").subtract(weight),"1.0"))
                findings.add(new Finding("WEIGHT_INFLATION",ZERO,"账单重量="+s(primary,"billed_weight")+" lb，合同重量="+weight+" lb"));
            BigDecimal baseRecovery=late?ZERO:positive(baseVariance);
            BigDecimal fuelRecovery=late?ZERO:positive(fuelVariance);
            if(over(baseVariance,"0.05")||over(fuelVariance,"0.25"))
                findings.add(new Finding("BASE_RATE_OVERCHARGE",baseRecovery.add(fuelRecovery),"合同基础运费="+expectedBase+"，燃油="+expectedFuel));
            else if(baseRecovery.add(fuelRecovery).signum()>0)
                findings.add(new Finding("WITHIN_TOLERANCE_ADJUSTMENT",baseRecovery.add(fuelRecovery),"容忍内正差额单列，保持金额归因完整"));
            for(var entry:unauthorized.entrySet()) {
                String code=switch(entry.getKey()) {
                    case "RESIDENTIAL"->"UNAUTHORIZED_RESIDENTIAL_FEE";
                    case "ADDRESS_CORRECTION"->"UNAUTHORIZED_ADDRESS_CORRECTION_FEE";
                    default->"UNAUTHORIZED_ACCESSORIAL_OTHER";
                };
                findings.add(new Finding(code,entry.getValue(),"附加费="+entry.getKey()+"，金额="+entry.getValue()+"，授权条件未满足"));
            }
            BigDecimal duplicate=money(total.subtract(n(primary,"total")));
            if(billed.size()>1) findings.add(new Finding("DUPLICATE_BILLING_COLLISION",duplicate,"共 "+billed.size()+" 条账单；主票="+s(primary,"invoice")));
            if(late) findings.add(new Finding("SLA_DELIVERY_FAILURE_REFUND",money(n(primary,"base").add(n(primary,"fuel_surcharge"))),"超过合同交付承诺及15分钟宽限"));
        }
        BigDecimal feeTotal=fees.stream().map(r->n(r,"accessorial_amount")).reduce(ZERO,BigDecimal::add);
        if(!billed.isEmpty()&&over(n(primary,"total").subtract(n(primary,"base")).subtract(n(primary,"fuel_surcharge")).subtract(feeTotal).abs(),"0.01"))
            quality.add("票面金额与基础费、燃油、附加费不守恒，需人工核实");
        BigDecimal recoverable=findings.stream().map(Finding::amount).reduce(ZERO,BigDecimal::add);
        String status=billed.isEmpty()?"AWAITING_INVOICE":!rateAvailable?"UNRATEABLE_NO_TARIFF_MATCH":findings.isEmpty()?"CLEAN":"ANOMALY_DETECTED";
        String priority=(!rateAvailable||billed.isEmpty())?"REVIEW":findings.isEmpty()?"NONE":recoverable.signum()<=0?"P4_NO_COST_VARIANCE":
            recoverable.compareTo(new BigDecimal("25"))>=0?"P1_FILE_IMMEDIATELY":recoverable.compareTo(BigDecimal.TEN)>=0?"P2_FILE_WEEKLY_BATCH":"P3_AGGREGATE_FOR_QBR";
        Map<String,Object> evidence=new LinkedHashMap<>();
        evidence.put("primaryInvoice",s(primary,"invoice")); evidence.put("contractId",s(contract,"contract_id"));
        evidence.put("contractualWeight",weight); evidence.put("ratingWeight",rating); evidence.put("weightVariance",weightVariance);
        evidence.put("baseRate",expectedBase); evidence.put("fuel",expectedFuel); evidence.put("authorizedFees",authorized);
        evidence.put("zone",s(zone,"zone")); evidence.put("billedLines",billed); evidence.put("warehouseRecord",shipment);
        evidence.put("rateRecord",rate); evidence.put("fuelRecord",fuel);
        return new AuditResult(tracking,carrier,s(primary,"channel"),"USD",date,status,priority,expected,total,
            money(total.subtract(expected)),money(recoverable),findings,evidence,quality);
    }
}
