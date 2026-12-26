package com.example.freightaudit.contract;

import com.example.freightaudit.document.RemoteDocumentClient;
import com.example.freightaudit.document.RemoteReplies;
import com.example.freightaudit.security.TenantContext;
import com.example.freightaudit.security.TenantTransactions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * V3-02-D / 02-09：合同复核与发布前的费率门槛。归属关系在宿主（audit），
 * 附件解析诊断与行在 document；远程模式只读取摘要，映射快照仍写宿主。
 */
@Component
public class RateAttachmentGate {
    private final JdbcTemplate jdbc;
    private final TenantTransactions transactions;
    private final RemoteDocumentClient remote;
    private final RemoteReplies replies;
    private final boolean remoteEnabled;
    public RateAttachmentGate(JdbcTemplate jdbc,TenantTransactions transactions,RemoteDocumentClient remote,
            RemoteReplies replies,@Value("${audit.document.remote-enabled:false}") boolean remoteEnabled){
        this.jdbc=jdbc;this.transactions=transactions;this.remote=remote;this.replies=replies;this.remoteEnabled=remoteEnabled;
    }
    public boolean remoteEnabled(){return remoteEnabled;}
    public void requireConsistent(TenantContext tenant,UUID version,ContractTerms terms){
        if(!remoteEnabled){
            TariffRateAttachmentRepository.requireConsistent(jdbc,tenant,version,terms);
            return;
        }
        var rows=transactions.read(tenant,()->jdbc.queryForList(
            "select attachment_id from tariff_version_attachment where space=? and version_id=?",
            tenant.tenant(),version));
        if(rows.isEmpty())return;
        var ids=rows.stream().map(row->(UUID)row.get("attachment_id")).toList();
        var summaries=replies.list(remote.rateAttachmentSummaries(tenant,ids));
        boolean usable=summaries.stream().anyMatch(summary->Objects.toString(summary.get("diagnostic"),"").isEmpty());
        var mappings=new ArrayList<>(transactions.read(tenant,()->jdbc.queryForList("""
            select m.field,m.value_text,m.raw_text from tariff_rate_mapping m
            join tariff_version_attachment l on l.space=m.space and l.attachment_id=m.attachment_id
            where m.space=? and l.version_id=? order by m.field,m.attachment_id
            """,tenant.tenant(),version)));
        TariffRateAttachmentRepository.requireConsistent(usable,List.copyOf(mappings),terms);
    }
}
