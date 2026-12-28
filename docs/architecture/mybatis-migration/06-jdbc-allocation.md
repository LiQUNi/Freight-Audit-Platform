# 06 JDBC 调用条目与实施批次归属

基线 main / 96f9e712549281a960b35e5a1d3af5ff040568db；使用 [01](01-jdbc-inventory.md) 的 J 编号。此表为规划分工，不是已迁移或运行时调用证明。P0 应逐项修订静态上游/动态可达性并核对源文件及行号。共享 helper、锁、审计、触发器可能跨入口调用，按一次归属、同事务验证全部消费者的原则迁移。P1 基础设施条目可能经批准保留，不计作应删除的业务 JDBC；P6 legacy 范围仍待决策。

| 阶段 | 基线 J 条目数 |
|---|---:|
| P0 | 0 |
| P1 | 29 |
| P2 | 164 |
| P3 | 109 |
| P4 | 103 |
| P5 | 106 |
| P6 | 412 |
| 合计 | 923 |

| 模块 | 源类 | J ID | 方法区间（首末） | 规划批次 |
|---|---|---|---|---|
| legacy-host | DocumentEventInbox | J0001–J0005 | receive … sourceCandidate | P6-A |
| legacy-host | AuditBatch | J0006–J0017 | freightJob … dailyTask | P6-B |
| legacy-host | CandidateEvidence | J0018–J0021 | pages … blocks | P6-A |
| legacy-host | ContractRepository | J0022–J0053 | lock … event | P6-A |
| legacy-host | DocumentTaskRepository | J0054–J0086 | receive … event | P6-A |
| legacy-host | DocumentTaskWorker | J0087–J0089 | processOneInBackground … recordAlert | P6-A |
| legacy-host | RateAttachmentGate | J0090–J0091 | requireConsistent | P6-A |
| legacy-host | TariffRateAttachmentRepository | J0092–J0119 | requireEditable … event | P6-A |
| legacy-host | CaseRepository | J0120–J0165 | eligible … event | P6-C |
| legacy-host | DisputeService | J0166–J0174 | open … submit | P6-C |
| legacy-host | RecoveryRepository | J0175–J0185 | balances … event | P6-C |
| legacy-host | AuditApplicationService | J0186–J0197 | databaseReachable … isPublished | P6-B |
| legacy-host | AuditStore | J0198–J0210 | requireRun … event | P6-B |
| legacy-host | InvoiceExtractionService | J0211–J0216 | extract … ingestReport | P6-A |
| legacy-host | ParcelImportApplicationService | J0217 | upload | P6-B |
| legacy-host | QueueComposer | J0218 | cases | P6-B |
| legacy-host | QueueRepository | J0219–J0229 | query … legacy | P6-B |
| legacy-host | SourceDocuments | J0230–J0234 | list … copyTo | P6-A |
| legacy-host | WorkspaceRepository | J0235–J0245 | datasets … event | P6-B |
| legacy-host | BillCandidateRepository | J0246–J0263 | candidateTask … event | P6-A |
| legacy-host | ParcelRelationRepository | J0264–J0369 | contracts … batchFindings | P6-B |
| legacy-host | ReconciliationDispatchRepository | J0370–J0389 | request … finish | P6-B |
| legacy-host | ReconciliationOutboxRepository | J0390–J0397 | claim … refreshMetrics | P6-B |
| legacy-host | AlertRepository | J0398–J0410 | raise … event | P6-B |
| legacy-host | RuntimeDatabaseGuard | J0411 | requireRuntimeRole | P1-B |
| legacy-host | RuntimeDatabaseProvisioner | J0412–J0422 | grantRuntime | P1-B |
| legacy-host | SharedModelQuota | J0423–J0424 | acquire | P6-C |
| legacy-host | TenantDataSource | J0425 | initialize | P1-B |
| legacy-host | TenantTransactions | J0426–J0427 | execute | P1-B |
| audit-service | AuditBatch | J0428–J0439 | freightJob … dailyTask | P4-D |
| audit-service | ContractRepository | J0440–J0456 | lock … event | P3-A |
| audit-service | TariffAttachmentRules | J0457–J0458 | requireConsistent | P3-A |
| audit-service | TariffAttachmentStore | J0459–J0468 | attachments … event | P3-A |
| audit-service | DatabaseRoleCheck | J0469 | run | P1-B |
| audit-service | DocumentEventInbox | J0470–J0476 | receive … sourceCandidate | P3-A |
| audit-service | ClaimGuardRepository | J0477–J0493 | acquire … event | P5-A |
| audit-service | SourceMutationRepository | J0494–J0503 | addAdjustment … event | P5-A |
| audit-service | AuditStore | J0504 | requireRun | P4-A |
| audit-service | AuditStore | J0505–J0506 | importDataset | P3-B |
| audit-service | AuditStore | J0507–J0508 | dataset … datasets | P2-A |
| audit-service | AuditStore | J0509–J0510 | saveResult … saveResults | P4-C |
| audit-service | AuditStore | J0511–J0513 | results … runs | P2-A |
| audit-service | AuditStore | J0514 | recoveryEvent | P4-D |
| audit-service | AuditStore | J0515 | event | P4-C |
| audit-service | ParcelImportApplicationService | J0516 | upload | P3-B |
| audit-service | QueueRepository | J0517–J0527 | query … legacy | P2-A |
| audit-service | BillCandidateRepository | J0528–J0540 | list … event | P3-A |
| audit-service | ParcelRelationRepository | J0541–J0547 | contracts … usedContractIds | P3-A |
| audit-service | ParcelRelationRepository | J0548–J0560 | totals … unmatchedCharges | P4-C |
| audit-service | ParcelRelationRepository | J0561–J0586 | adjustmentsForShipments … copyShipmentRevisions | P3-B |
| audit-service | ParcelRelationRepository | J0587–J0596 | activeRun … run | P4-A |
| audit-service | ParcelRelationRepository | J0597–J0599 | lockRun … claim | P4-B |
| audit-service | ParcelRelationRepository | J0600 | commitChunk | P4-C |
| audit-service | ParcelRelationRepository | J0601–J0614 | cancelConfirmed … eventOutside | P4-D |
| audit-service | ParcelRelationRepository | J0615–J0627 | findShipment … pendingAdjustment | P3-B |
| audit-service | ParcelRelationRepository | J0628–J0631 | expected … event | P4-C |
| audit-service | ParcelRelationRepository | J0632–J0642 | shipmentIds … batchPendingAdjustments | P3-C |
| audit-service | ParcelRelationRepository | J0643–J0645 | batchExpected … batchFindings | P4-C |
| audit-service | ReconciliationDispatchRepository | J0646–J0653 | request | P4-A |
| audit-service | ReconciliationDispatchRepository | J0654–J0655 | claim … claimed | P4-B |
| audit-service | ReconciliationDispatchRepository | J0656–J0665 | finish | P4-E |
| audit-service | ReconciliationOutboxRepository | J0666–J0669 | claim … space | P4-E |
| audit-service | ReconciliationOutboxRepository | J0670 | claimDispatch | P4-B |
| audit-service | ReconciliationOutboxRepository | J0671–J0673 | deferIfReady … refreshMetrics | P4-E |
| audit-service | AlertRepository | J0674–J0680 | raise … resolve | P4-E |
| audit-service | AlertRepository | J0681–J0684 | list … trace | P2-A |
| audit-service | AlertRepository | J0685–J0686 | businessOf … event | P4-E |
| audit-service | TenantDataSource | J0687 | initialize | P1-B |
| audit-service | TenantScope | J0688 | execute | P1-B |
| audit-service | TenantTransactions | J0689–J0691 | recovery … execute | P1-B |
| audit-service | InternalAuditQueryController | J0692–J0695 | resultsPage … requirePublished | P2-A |
| audit-service | InternalAuditRunController | J0696 | restartDatasetRun | P4-D |
| dispute-service | DatabaseRoleCheck | J0697 | run | P1-B |
| dispute-service | BindingRetryWorker | J0698–J0699 | retry … retrySpace | P5-B |
| dispute-service | CaseRepository | J0700–J0710 | cases … listItem | P2-A |
| dispute-service | CaseRepository | J0711–J0714 | create … compensateBindFailure | P5-B |
| dispute-service | CaseRepository | J0715–J0720 | update … submit | P5-C |
| dispute-service | CaseRepository | J0721 | requireAdmission | P5-B |
| dispute-service | CaseRepository | J0722–J0730 | returnCase … cancel | P5-C |
| dispute-service | CaseRepository | J0731–J0741 | decision … reverse | P5-D |
| dispute-service | CaseRepository | J0742–J0743 | close | P5-C |
| dispute-service | CaseRepository | J0744–J0746 | caseRecord … runCases | P2-A |
| dispute-service | CaseRepository | J0747–J0758 | lockCase … event | P5-D |
| dispute-service | ClaimBindingRepository | J0759–J0771 | byAttempt … spacesWithPending | P5-B |
| dispute-service | LegacyCaseRepository | J0772–J0779 | open … event | P5-C |
| dispute-service | RecoveryRepository | J0780–J0790 | balances … event | P5-D |
| dispute-service | TenantDataSource | J0791 | initialize | P1-B |
| dispute-service | TenantScope | J0792 | execute | P1-B |
| dispute-service | TenantTransactions | J0793 | setContext | P1-B |
| document-service | DatabaseRoleCheck | J0794 | run | P1-B |
| document-service | BillExtractionService | J0795–J0802 | extract … event | P2-C |
| document-service | CandidateWriter | J0803–J0813 | pages … event | P2-C |
| document-service | DocumentEventPublisher | J0814–J0821 | publishNow … flush | P2-D |
| document-service | DocumentRepository | J0822–J0870 | receive … event | P2-C |
| document-service | DocumentTaskWorker | J0871 | processOne | P2-D |
| document-service | RateAttachmentService | J0872–J0885 | upload … event | P2-C |
| document-service | EnvelopeVerifier | J0886 | verify | P2-D |
| document-service | TenantScope | J0887–J0888 | system … execute | P1-B |
| identity-service | IdentityAuthority | J0889–J0892 | verify … epoch | P2-B |
| identity-service | DatabaseRoleCheck | J0893 | run | P1-B |
| identity-service | IdentityDirectory | J0894–J0920 | authenticate … inTx | P2-B |
| identity-service | InternalIdentityController | J0921–J0923 | idempotent | P2-B |

**复核要求**：P0 对源代码/调用链确认后，工作卡列出实际 statementId、受影响入口、验证 IDs、基础设施例外和未迁项；不得机械按序号改代码。尤其 J0646–0665 dispatch 与 J0666–0673 outbox、J0747–0758 资金共享 helper 等必须追踪实际调用者；若本批 SQL 与后续子批不可拆，保持旧实现混用或调整批次并补全验收，不拆事务。
