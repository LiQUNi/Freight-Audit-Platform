package com.example.freightaudit.dispute.domain;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 案件读模型适配：键顺序、BigDecimal 归一、tracking 回退与 LEGACY 的 DISPUTE_SENT 展示标签
 * 与宿主原 {@code CaseRows} 完全一致，页面契约不因拆库改变。
 */
public final class CaseRows {
    private CaseRows(){}

    public static Map<String,Object> listItem(Map<String,Object> row){
        var out=new LinkedHashMap<String,Object>();
        out.put("id",row.get("id"));
        out.put("status",row.get("status"));
        out.put("case_source",row.get("case_source"));
        out.put("version",row.get("version"));
        out.put("updated_at",row.get("updated_at"));
        out.put("title",row.get("title"));
        out.put("created_by",row.get("created_by"));
        out.put("submitted_by",row.get("submitted_by"));
        out.put("tracking_snapshot",row.get("tracking_snapshot"));
        out.put("tracking_id",row.get("tracking_id"));
        out.put("run_id",row.get("run_id"));
        out.put("claim",row.get("claim"));
        out.put("currency",row.get("currency"));
        out.put("accepted",row.get("accepted"));
        out.put("rejected",row.get("rejected"));
        out.put("decision_reference",row.get("decision_reference"));
        out.put("paid",row.get("paid"));
        out.put("allocations",row.get("allocations"));
        out.put("drafted",row.get("drafted"));
        decorate(out);
        return out;
    }

    public static Map<String,Object> detail(Map<String,Object> row,List<Map<String,Object>> allocations,
            List<Map<String,Object>> entries){
        var out=new LinkedHashMap<String,Object>();
        out.put("id",row.get("id"));
        out.put("status",row.get("status"));
        out.put("case_source",row.get("case_source"));
        out.put("version",row.get("version"));
        out.put("updated_at",row.get("updated_at"));
        out.put("title",row.get("title"));
        out.put("created_by",row.get("created_by"));
        out.put("submitted_by",row.get("submitted_by"));
        out.put("returned_reason",row.get("returned_reason"));
        out.put("approved_by",row.get("approved_by"));
        out.put("approved_at",row.get("approved_at"));
        out.put("registered_at",row.get("registered_at"));
        out.put("registered_reference",row.get("registered_reference"));
        out.put("closed_at",row.get("closed_at"));
        out.put("close_reason",row.get("close_reason"));
        out.put("reopened_at",row.get("reopened_at"));
        out.put("reopen_reason",row.get("reopen_reason"));
        out.put("tracking_snapshot",row.get("tracking_snapshot"));
        out.put("tracking_id",row.get("tracking_id"));
        out.put("run_id",row.get("run_id"));
        out.put("claim",row.get("claim"));
        out.put("currency",row.get("currency"));
        out.put("accepted",row.get("accepted"));
        out.put("rejected",row.get("rejected"));
        out.put("decision_reference",row.get("decision_reference"));
        out.put("paid",row.get("paid"));
        decorate(out);
        out.put("allocations",allocations.stream().map(CaseRows::allocation).toList());
        out.put("entries",entries.stream().map(CaseRows::entry).toList());
        return out;
    }

    static Map<String,Object> allocation(Map<String,Object> row){
        var out=new LinkedHashMap<String,Object>();
        out.put("id",row.get("id"));
        out.put("amount",row.get("amount"));
        out.put("state",row.get("state"));
        out.put("difference_id",row.get("difference_id"));
        out.put("obligation_key",row.get("obligation_key"));
        out.put("confirmed_amount",row.get("confirmed_amount"));
        out.put("reason",row.get("reason"));
        out.put("charge_line_id",row.get("charge_line_id"));
        out.put("external_line_id",row.get("external_line_id"));
        out.put("statement_number",row.get("statement_number"));
        out.put("fee_code",row.get("fee_code"));
        out.put("original_amount",row.get("original_amount"));
        out.put("revision",row.get("revision"));
        out.put("tracking_normalized",row.get("tracking_normalized"));
        return out;
    }

    static Map<String,Object> entry(Map<String,Object> row){
        var out=new LinkedHashMap<String,Object>();
        out.put("id",row.get("id"));
        out.put("reference",row.get("reference"));
        out.put("amount",row.get("amount"));
        out.put("reversal_of",row.get("reversal_of"));
        out.put("actor",row.get("actor"));
        out.put("note",row.get("note"));
        out.put("created_at",row.get("created_at"));
        out.put("reversed",row.get("reversed"));
        return out;
    }

    private static void decorate(Map<String,Object> row){
        BigDecimal claim=bd(row.get("claim"));
        BigDecimal paid=bd(row.get("paid"));
        row.put("claim",claim);
        row.put("paid",paid);
        BigDecimal target=row.get("accepted")==null?claim:bd(row.get("accepted"));
        row.put("remaining",target.subtract(paid));
        row.put("pendingReceipt",row.get("accepted")==null&&"REGISTERED".equals(row.get("status")));
        Object tracking=row.get("tracking_snapshot");
        row.put("tracking",tracking!=null?tracking:row.get("tracking_id"));
        if("DISPUTE_SENT".equals(row.get("status")))row.put("statusLabel","REGISTERED");
    }

    public static BigDecimal bd(Object value){
        if(value==null)return BigDecimal.ZERO.setScale(2);
        return value instanceof BigDecimal decimal?decimal:new BigDecimal(value.toString());
    }
}
