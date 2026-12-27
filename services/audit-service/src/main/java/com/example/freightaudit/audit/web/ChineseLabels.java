package com.example.freightaudit.audit.web;

import java.util.Map;
import org.springframework.stereotype.Component;
import static com.example.freightaudit.audit.Json.*;

/** Translates display values only. Form values and stored records retain their original identifiers. */
@Component("zh")
public class ChineseLabels {
    public static final Map<String,String> LABELS = Map.ofEntries(
        Map.entry("CLEAN","核验正常"),
        Map.entry("ANOMALY_DETECTED","发现异常"),
        Map.entry("AWAITING_INVOICE","等待账单"),
        Map.entry("UNRATEABLE_NO_TARIFF_MATCH","未匹配到费率"),
        Map.entry("UNMATCHED_SHIPMENT","未匹配到运单"),
        Map.entry("PENDING_REVIEW","待复核"),
        Map.entry("DISPUTE_SENT","已登记提交"),
        Map.entry("STARTING","启动中"),
        Map.entry("RUNNING","处理中"),
        Map.entry("COMPLETED","已完成"),
        Map.entry("FAILED","处理失败"),
        Map.entry("EXTRACTING","提取中"),
        Map.entry("VALIDATED","校验通过"),
        Map.entry("QUARANTINED","已隔离"),
        Map.entry("PARCEL","中美小包"),
        Map.entry("USD","美元"),
        Map.entry("CNY","人民币"),
        Map.entry("WEIGHT_INFLATION","账单计费重量偏高"),
        Map.entry("BASE_RATE_OVERCHARGE","基础运费或燃油费多收"),
        Map.entry("WITHIN_TOLERANCE_ADJUSTMENT","容差范围内的金额调整"),
        Map.entry("UNAUTHORIZED_RESIDENTIAL_FEE","未授权的住宅派送费"),
        Map.entry("UNAUTHORIZED_ADDRESS_CORRECTION_FEE","未授权的地址更正费"),
        Map.entry("UNAUTHORIZED_ACCESSORIAL_OTHER","其他未授权附加费"),
        Map.entry("DUPLICATE_BILLING_COLLISION","疑似重复计费"),
        Map.entry("SLA_DELIVERY_FAILURE_REFUND","超时送达可申请退款"),
        Map.entry("UNKNOWN_SHIPMENT","未找到交运记录"),
        Map.entry("DUPLICATE_CHARGE","重复收费"),
        Map.entry("SUSPECTED_DUPLICATE","疑似重复，待核对原始凭证"),
        Map.entry("CHARGE_ON_CANCELLED_LABEL","取消面单后仍收费"),
        Map.entry("UNAUTHORIZED_SURCHARGE","未授权的附加费"),
        Map.entry("WEIGHT_MISMATCH","计费重量不符"),
        Map.entry("BASE_VARIANCE","基础费用差异"),
        Map.entry("REMOTE_VARIANCE","偏远费金额不符"),
        Map.entry("WRONG_RATE_VERSION","费率版本不符"),
        Map.entry("MISSING_BASE_CHARGE","缺少基础运费"),
        Map.entry("raw_wms_package_scans","仓库包裹扫描记录"),
        Map.entry("raw_edi_ups_invoices","UPS 电子账单"),
        Map.entry("raw_portal_extracted_invoices","门户提取账单"),
        Map.entry("raw_carrier_accessorial_charges","承运商附加费"),
        Map.entry("carrier_contract_terms","合同条款"),
        Map.entry("carrier_zone_matrix","运输分区"),
        Map.entry("carrier_service_levels","服务时效"),
        Map.entry("carrier_rate_card","合同费率"),
        Map.entry("carrier_fuel_surcharge_index","燃油附加费指数"),
        Map.entry("carrier_accessorial_tariff","附加费标准"),
        Map.entry("UPS_EDI","UPS 电子账单"),
        Map.entry("PORTAL_PDF_AI","门户 PDF 提取"),
        Map.entry("CARRIER_STATEMENT","承运商对账单"),
        Map.entry("RESIDENTIAL","住宅派送"),
        Map.entry("ADDRESS_CORRECTION","地址更正")
    );
    public String label(String code) {return code==null?"":LABELS.getOrDefault(code,code);}
    public String description(String value) {
        return value.replace("Synthetic crash acceptance ","中断恢复测试 ")
            .replace(" lb"," 磅").replace("RESIDENTIAL","住宅派送").replace("ADDRESS_CORRECTION","地址更正");
    }
    public String extractionSummary(String json) {
        if(json==null || !json.stripLeading().startsWith("{")) return "未取得有效提取结果，请核对原始账单后重试。";
        var record=parse(json);
        if(record.has("validation_error"))return "提取结果未通过必填项校验："+s(record,"validation_error")+"\n候选结果已保留，修正后仍需通过算术校验才能入库。";
        var invoice=record.path("extracted_data");
        var report=record.path("math_verification");
        var out=new StringBuilder(b(report,"is_passed")?"算术校验通过":"算术校验未通过");
        out.append("\n发票号 ").append(s(invoice,"invoice_number")).append("　承运商 ").append(s(invoice,"carrier_name"))
            .append("　开票日期 ").append(s(invoice,"invoice_date")).append("\n已校验 ").append(s(report,"total_items_checked"))
            .append(" 项　异常 ").append(s(report,"failed_items_count")).append(" 项\n");
        for(var line:report.path("item_results")) out.append("\n运单 ").append(s(line,"tracking_id"))
            .append("　票面总额 ").append(s(line,"extracted_total")).append("　分项合计 ").append(s(line,"calculated_total"))
            .append("　差额 ").append(s(line,"variance")).append(b(line,"is_valid")?"　通过":"　待核实");
        return out.toString();
    }
    public String statistics(String json) {
        if(json==null || json.isBlank()) return "暂无统计结果";
        var data=parse(json);
        var out=new StringBuilder();
        data.path("channels").fields().forEachRemaining(entry->{
            String[] keys=entry.getKey().split(":",2);
            var c=entry.getValue();
            out.append(label(keys[0])).append("（").append(keys.length>1?label(keys[1]):"").append("）\n")
                .append("运单数 ").append(s(c,"count")).append("　统计异常数 ").append(s(c,"outliers"))
                .append("　平均差额 ").append(s(c,"mean")).append("　标准差 ").append(s(c,"standardDeviation"));
            if(c.has("outlierRatePct")) out.append("　异常率 ").append(s(c,"outlierRatePct")).append("%　最大差额 ").append(s(c,"maxOvercharge"));
            out.append("\n").append(switch(s(c,"diagnosis")){
                case "Systemic contract tariff / base rate misconfiguration in automated feed" -> "电子账单可能存在系统性费率配置错误";
                case "Nominal automated EDI billing stream with standard variance" -> "电子账单差额波动正常";
                case "Sporadic high-impact manual hub adjustment / optical scale calibration error" -> "存在个别大额差异，请核查人工调价或称重设备校准情况";
                case "Low-variance regional portal adjustments" -> "门户账单调整幅度较小";
                default -> "常规账单渠道";
            }).append("\n\n");
        });
        out.append("待审运单（").append(data.path("flagged").size()).append(" 票）\n");
        data.path("flagged").forEach(id->out.append(id.asText()).append("  "));
        out.append("\n\n各运单标准分（Z-score）\n");
        data.path("zScores").fields().forEachRemaining(e->out.append(e.getKey()).append("　").append(e.getValue()).append("\n"));
        return out.toString();
    }
}
