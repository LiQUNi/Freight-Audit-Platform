package com.example.freightaudit.boundary;

import com.example.freightaudit.contract.ContractTerms;
import com.example.freightaudit.security.TenantContext;
import java.util.Map;
import java.util.UUID;

/**
 * 人工确认边界：提取结果只有经用户对照证据确认后才产生正式事实。
 * 确认在当前事务内完成，MQ/任务完成不等于人工确认。
 */
public interface CandidateConfirmation {
    /** 账单候选确认：写收费事实、正式输入与复算意图。 */
    Map<String,Object> confirmBill(UUID billId);
    /** 合同候选确认：以候选/证据建立正式合同草稿（不发布）。 */
    UUID confirmContractCandidate(TenantContext tenant,UUID id,ContractTerms terms,String payload);
}
