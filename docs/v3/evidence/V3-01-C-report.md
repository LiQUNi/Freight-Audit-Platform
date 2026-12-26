# V3-01-C 报告：契约、决策与迁移/构建冻结

执行：2026-12-26。base `e2fd3830`。本批只改文档并新增一个示例校验测试，无远程实现、无迁移、无部署。

## 1. 交付

| 交付 | 位置 | 覆盖断言 |
|---|---|---|
| 契约目录与通用规则（信封/幂等/错误/兼容/N/N-1/测试计划） | [contracts/README](../contracts/README.md) | 01-06 |
| Identity/ActionVerification（两方案比较、schema、动作、校验时点、撤权/失联、反例） | [identity](../contracts/identity-action-verification.md) + [ADR-002 补充](../decisions/ADR-002-identity-transition.md) | 01-04 |
| DocumentReceipt/EvidenceRead（操作、预算、错误、下载授权、本地映射、缺口） | [document-intake-and-evidence](../contracts/document-intake-and-evidence.md) | 01-06/07 |
| ExtractionResult/ReviewImport（事件/命令 schema、幂等、旧 ID 映射、交接状态机） | [extraction-review-import](../contracts/extraction-review-import.md) | 01-06 |
| ClaimAdmission/SourceMutationGuard（依赖事实、候选协议、线性化点、硬门、OPEN 项） | [claim-admission](../contracts/claim-admission.md) + [ADR-003 补充](../decisions/ADR-003-financial-boundary.md) | 01-05 |
| 分域迁移/切换/在途/回退、PG 原件、身份/配额归属 | [migration §6](../migration.md) | 01-07 |
| 构建目录与依赖方向冻结 | [architecture §5](../architecture.md) | 01-03/07 |
| 示例可解析校验 | `ContractSamplesTest` | 01-06 |

## 2. 决策状态

- ADR-002：**OPEN（产品语义未变）**；技术协议冻结（方案 A：facade 动作信封 + authority 每次复核；≤30 s、HMAC、nonce 防重放、`revocationEpoch`、失联关闭）。02-B 未通过反例前不得连接首个远程业务服务。
- ADR-003：**OPEN（跨库硬门）**；依赖事实与候选协议冻结，04-B 双进程闭合前 audit 不跨库；金额政策未改。
- 用户决定项保持 OPEN：撤权即时性/强制重登/OIDC 组件、重算减少后的更正策略、结案后新证据、LEGACY 多币种、维护窗口。本阶段没有向用户伪装批准，也没有实施这些变化。

## 3. 契约测试

| 检查 | 结果 |
|---|---|
| `ContractSamplesTest`（4 份契约内 JSON 示例可解析、每份含 schema 示例） | PASS（完整回归内 1/1；共 8 个 JSON 示例） |
| 本地适配正反例 | B 批已执行（`BoundaryPortsTest`、`DocumentTaskTest`），本批不重复 |

## 4. 限制

- 契约是设计冻结，不是已上线 API；远程端点/服务身份/部署与 N/N-1 实测从 02 起。
- 迁移方案未执行；窗口、在线/停机选择仍需用户批准。
- 未新增依赖、未改迁移、未触碰用户实例。
