package com.example.freightaudit;

import com.example.freightaudit.authority.mapper.DocumentInboxMapper;
import com.example.freightaudit.contract.mapper.CandidateEvidenceMapper;
import com.example.freightaudit.contract.mapper.ContractVersionQueryMapper;
import com.example.freightaudit.contract.mapper.ContractWriteMapper;
import com.example.freightaudit.contract.mapper.DocumentTaskMapper;
import com.example.freightaudit.contract.mapper.RateAttachmentMapper;
import com.example.freightaudit.dispute.mapper.CaseQueryMapper;
import com.example.freightaudit.dispute.mapper.CaseWriteMapper;
import com.example.freightaudit.dispute.mapper.DisputeLegacyMapper;
import com.example.freightaudit.dispute.mapper.RecoveryMapper;
import com.example.freightaudit.ingestion.mapper.AuditStoreMapper;
import com.example.freightaudit.ingestion.mapper.ExtractionMapper;
import com.example.freightaudit.ingestion.mapper.QueueMapper;
import com.example.freightaudit.ingestion.mapper.SourceDocumentMapper;
import com.example.freightaudit.ingestion.mapper.WorkspaceMapper;
import com.example.freightaudit.reconciliation.mapper.BillCandidateMapper;
import com.example.freightaudit.reconciliation.mapper.ParcelRelationMapper;
import com.example.freightaudit.reconciliation.mapper.ReconciliationDispatchMapper;
import com.example.freightaudit.reconciliation.mapper.ReconciliationOutboxMapper;
import com.example.freightaudit.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.security.mapper.AlertMapper;
import com.example.freightaudit.security.mapper.QuotaMapper;
import com.example.freightaudit.security.mapper.TenantContextMapper;
import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionTemplate;

/** Builds the real MyBatis mappers on the tenant-scoped DataSource for integration tests. */
public final class TestMappers {
    private TestMappers() {
    }

    public static ContractVersionQueryMapper contracts(DataSource scoped) throws Exception {
        return new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped))
                .getMapper(ContractVersionQueryMapper.class);
    }

    public static CaseQueryMapper cases(DataSource scoped) throws Exception {
        return new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped))
                .getMapper(CaseQueryMapper.class);
    }

    /** 事务内 RLS 上下文绑定 Mapper（与被测 TenantTransactions 使用同一工厂）。 */
    public static TenantContextMapper tenants(DataSource scoped) throws Exception {
        return new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped))
                .getMapper(TenantContextMapper.class);
    }

    /** P6-A：legacy 兼容迁移的 Mapper 集合，与 Spring 运行时同一工厂配置。 */
    public record LegacyMappers(DocumentInboxMapper inbox,ContractWriteMapper contractWrites,
            CandidateEvidenceMapper candidateEvidence,DocumentTaskMapper documentTasks,
            RateAttachmentMapper rateAttachments,SourceDocumentMapper sourceDocuments,
            ExtractionMapper extractions,BillCandidateMapper billCandidates) {
    }

    public static LegacyMappers legacy(DataSource scoped) throws Exception {
        var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
        return new LegacyMappers(template.getMapper(DocumentInboxMapper.class),template.getMapper(ContractWriteMapper.class),
            template.getMapper(CandidateEvidenceMapper.class),template.getMapper(DocumentTaskMapper.class),
            template.getMapper(RateAttachmentMapper.class),template.getMapper(SourceDocumentMapper.class),
            template.getMapper(ExtractionMapper.class),template.getMapper(BillCandidateMapper.class));
    }

    /** P6-B：legacy 读模型、复算生命周期、调度/消息账本与告警的 Mapper 集合。 */
    public record P6BMappers(AuditStoreMapper auditStore,QueueMapper queue,WorkspaceMapper workspace,
            ParcelRelationMapper relations,ReconciliationDispatchMapper dispatch,
            ReconciliationOutboxMapper outbox,AlertMapper alerts) {
    }

    public static P6BMappers p6b(DataSource scoped) throws Exception {
        var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
        return new P6BMappers(template.getMapper(AuditStoreMapper.class),template.getMapper(QueueMapper.class),
            template.getMapper(WorkspaceMapper.class),template.getMapper(ParcelRelationMapper.class),
            template.getMapper(ReconciliationDispatchMapper.class),template.getMapper(ReconciliationOutboxMapper.class),
            template.getMapper(AlertMapper.class));
    }

    /** P6-C：legacy 索赔、回款与配额的 Mapper 集合。 */
    public record P6CMappers(CaseQueryMapper cases,CaseWriteMapper caseWrites,RecoveryMapper recovery,
            DisputeLegacyMapper disputeLegacy,QuotaMapper quota) {
    }

    public static P6CMappers p6c(DataSource scoped) throws Exception {
        var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
        return new P6CMappers(template.getMapper(CaseQueryMapper.class),template.getMapper(CaseWriteMapper.class),
            template.getMapper(RecoveryMapper.class),template.getMapper(DisputeLegacyMapper.class),
            template.getMapper(QuotaMapper.class));
    }
}
