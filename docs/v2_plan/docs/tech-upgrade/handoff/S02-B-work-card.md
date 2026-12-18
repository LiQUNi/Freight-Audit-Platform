# S02-B 工作卡（PASSED）

实际提交：551a8dca335d5c6d0f2b82a5f94f86f7a32345b9；最终证据见S02-B-report.md及台账。以下为开工卡原始范围。

- 授权：用户完整S02授权及“继续执行”；A→B→C→D顺序，无需再次审批。
- Base/main：07b99cd2303d4cded6f8aa05332cd851f8f61477；A已通过121项0F/0E/8S与9组浏览器，报告S02-A/20261217-100610。用户AGENTS及计划迁移保留，不暂存。
- 当前调用链：ParcelRelations/BillCandidates→ParcelRelationImportService/BillCandidateImportService→prepareRun/executeRun→ParcelRelationRepository。当前HTTP同步执行；调整/重复复核事实事务结束后逐输入复算，多输入调度意图尚非原子。UI static/js/workspace.js依赖立即完成及reload。
- 目标：源/任务/dispatch同事务，持久generation与真实身份；默认DB轮询、有界线程与数据库全局2/租户1执行额度，短claim后执行；有限重试、取消/恢复/诊断；提交202，旧结果保留，页面有限轮询。导入仍同步解析/验证/保存原件。
- 白名单：新增V38起迁移、reconciliation/持久调度Repository及ingestion/worker（只复算）；上述两Service全部prepareRun调用与多输入写事务；TenantTransactions/Access仅复用身份及事务边界；RuntimeDatabaseProvisioner/Guard仅新表函数授权；ParcelRelations、BillCandidates的202契约；static/js/workspace.js相关动作/轮询；相关真实PG/API/浏览器测试及既有脚本终态等待。禁止无关重构、旧迁移改写、MQ/Redis、原文档任务迁移和用户实例改动。
- INV-01～14：tenant/actor从已验证身份与DB恢复，RLS FORCE和复合FK；金额/规则/500票检查点/执行token与租约/发布边界沿用A；不预先ACK、不依赖JVM锁声称跨实例额度。
- 首个反例：真实PG验证dispatch generation唯一、跨租户复合FK/运行角色RLS、业务+dispatch回滚。随后覆盖MQ-09～17，实际kill/重启、两租户积压、确定/暂时/耗尽失败、取消竞争、旧案与旧发布结果。
- 环境：隔离Testcontainers PG16及8096/55441非owner runtime，A的V37/JAR作为基线，B独立归档reports/tech-upgrade/S02-B；无broker/Redis/模型调用。
- 退出：MQ-09～17、定向+完整离线+普通账号相关全流程、DB调度baseline证据、Git门禁与本地commit后才进入C；未验/失败不计PASS。
- 产品决策：源互斥已批准，无新增未定产品决策。技术参数须实际测试记录，尚未声称异步或调度完成。
