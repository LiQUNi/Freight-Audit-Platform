# V3 数据迁移、单写切换与回退规则

## 1. 通用流程

每次拆库执行：只读依赖盘点 → 冻结源/目标版本及归属 → 隔离备份恢复 → 目标初始化 → 幂等复制/转换 → 业务对账 → 在途任务收口 → 切换单一权威写者 → 验证 → 明确回退窗口。当前只规划，不运行这些动作。

迁移清单必须覆盖表、列、view、函数/SECURITY DEFINER、触发器、RLS、FK/索引、序列/唯一性、Batch 元数据、审计、原件及工作队列；不能只按 Java package 分表。各业务库独立 runtime/migrator 账号与迁移历史。

旧 V1～V49 不改 checksum；源库新增迁移从实际下一未用版本起，目标新库有自己的版本序列。不要在每个新服务应用整套旧迁移，以免重建全业务库和过大权限。目标迁移与运行权限都需 Fresh DB、旧库升级/复制验证。

## 2. 分域迁移要求

| 域 | 必须核对 | 特殊保护 |
|---|---|---|
| document | source_document 与 extraction.raw_bytes/tariff_candidate.source_bytes 回落；页图/段落、图片顺序、附件、候选原响应、task/attempt/引用SHA | 暂保留 PG 二进制，避免同时引入对象存储双写；待跑任务只由一侧领取，老ID与原URL可追溯 |
| identity | password_hash、enabled、用户名/actor、个人space、企业/membership、邀请、平台与业务角色 | 不重置密码或复制可写身份权威；会话转换/重登必须明确，不得强行重分租户 |
| audit | dataset/旧结果、正式合同/审核、费率映射、输入/收费修订/调整、expected/assessment/finding、run/manifest/checkpoint/资源闭包、dispatch/outbox、统计 | 已发布/已确认内容不变，活动租约与in-flight消息单归属；不让新实现续写不兼容老checkpoint |
| dispute | LEGACY/RELATION案件、映射/批准修订、confirmed_difference、allocation、decision/refund/reversal、余额视图、审计 | 保留已登记占用、历史流水/币种、净到账和未决；迁移不能释放旧占用或自动结案 |

audit_event/告警按业务owner拆出可追溯历史，保留原事件ID和actor。聚合页面需要的其他域信息通过契约/投影，不迁成第二份可写真相。配额 audit_quota_day、Redis计数及调用点需协调切换，不因迁移初始化新epoch而重新放额度。

## 3. 对账与跨库约束

每表记录总行数、分租户行数、稳定主键映射、关系孤儿数、规范化行摘要；金额按币种与业务状态分组，不跨币种求和；原件逐件字节数/SHA。同一事实的单写归属和迁移转换规则可重放。

每条被移除的跨域 FK/触发器必须登记：原断言、替代 owner API/本地引用验证/删除保护、竞态策略、验收ID。尤其 source_document→candidate、confirmed_difference→assessment/charge_line、源调整与案件占用之间的约束，不接受仅保留 UUID 字段。

## 4. 切换和写后回退

默认先采用经评估的受控维护窗口：拒绝/暂停受影响新写入，等待或明确中断在途任务，导出一致快照/补齐增量，核对后停旧写者，启动新写者与路由。窗口长度和影响范围需用户批准；如果要求在线迁移，必须另行设计 CDC/增量顺序及验证，不默认双写。

切换前失败：保持原权威写者，清理仅限隔离目标，保留诊断；不得删原数据。切换后尚无新写入：验证兼容后切回原版本。**切换后已有新写入：旧备份不能直接覆盖回去**；先停相关写入，保存新库事实与事件水位，验证反向导入/前向修复及完整性，才能恢复旧运行路径；无法安全反向时采用前向修复并报告，而非承诺“换镜像即可回滚”。

阶段报告必须说明：回退窗口、未投递事件/inbox、原件和新记录、租约及旧执行者如何处理，哪个写者何时被禁用/重新启用；新写入之后的回退/恢复必须有隔离演练。

## 5. 资源与备份

固定 V3 独立 project/库/账号/卷/模型关闭标记，使用前记录资源归属。8086/8087 及其库禁止测试；既有 preview/S03 资源也不因名称含 isolated 自动可清理。备份包含各业务库、原件、schema/版本、事件水位、Redis AOF/控制标记和配置引用；敏感备份只留本地受控目录，Git 内仅脱敏摘要/哈希/复现说明。

## 6. 分域迁移方案（V3-01 冻结）

对象 owner 与逐列拆分以 [data-ownership](data-ownership.md) 为准；本节只冻结每个域的执行顺序、在途处理、单写切换与回退义务。V3-01 不执行任何迁移。

### 6.1 document（02）

- 范围：`source_document`、`extraction`、`document_task(_image/_directory)`、`tariff_candidate(_page/_block)`、`tariff_rate_attachment`、`tariff_rate_row`、账单候选信封字段；`audit_quota_day` 与模型调用点。
- 复制顺序：迁移历史 → 元数据 → 原件字节（`source_document.content`、`extraction.raw_bytes`、`tariff_candidate.source_bytes`、页图/块图）→ 任务/候选关系 → 配额控制标记。
- 对账：逐件字节数/SHA-256、页数/块数/页序、任务状态分布、候选与任务引用完整、同内容去重键、配额 epoch 未重置。
- 在途任务：切换前停止领取；未完成 RUNNING 任务回 `QUEUED`（现有恢复函数）或明确取消；禁止两侧同时领取。
- 单写切换：document 成为唯一受理/解析写者；单体只保留 facade 与只读历史读取；旧 `/api/documents|tariffs/uploads|candidates` URL 经 facade 转发。
- 写后回退：切换后已有新写入时，先停新写者、导出新库事实与事件水位，再决定前向修复或反向导入；不得用旧备份直接覆盖。
- 停用判据：上传/任务/候选/证据路径全部经契约、旧写者零调用、SHA 对账 0 差异。

### 6.2 identity（03）

- 范围：`app_user`、`organization`、`membership`、`invitation`、`identity_revocation_epoch` 与身份函数（`audit_login`、`audit_identity_space`、`audit_member_role`、`audit_register_account`、`audit_account_invitable`、`audit_initial_manager`、`audit_platform_admin`、`audit_invitation_consumed`）及身份表 RLS 策略；本地 `audit_event`。
- 复制：保留 `password_hash`（BCrypt 原串）、`enabled`、既有角色、个人 space、企业、成员角色、邀请摘要/过期/使用时间、`revocationEpoch` 水位；不重置密码、不重分租户、不改角色政策。
- 对账（逐项 0 差异）：账号/成员/邀请行数、`enabled` 分布、`role` 分布、个人空间 `user:<name>` 唯一、密码哈希格式与非空计数、邀请未使用/已使用/过期分组、成员孤儿 0、企业创建者孤儿 0。
- 在途：旧会话按契约转换或要求重登（需用户批准具体语义）；本阶段**不强制重登**——宿主进程与 Session 存储不变，切换后首次请求即经 identity 复核，失败按现有 403/重登语义处理。撤权 `revocationEpoch` 迁移后从迁移水位单调延续，不回退为 0。
- 隔离切换窗口（演练，不部署用户实例）：①停旧身份写（宿主 seed、注册、组织/成员/邀请入口进入维护提示）；②只读复制并核对；③identity 获得单写；④宿主与 document 切换到 identity `verify`/目录 API；⑤验证注册/登录/退登/切企业/邀请/禁用/移出/改角色；⑥观察后关闭旧写路径。窗口内不允许两侧同时写身份。
- 回退：切换后若 identity 已有新写入（注册/邀请/成员/角色），不得用旧备份覆盖；先停写、导出新事实与 epoch 水位，验证反向导入或前向修复后再恢复旧路径；旧身份表在窗口内只读保留、不授予写权限。
- 停用判据：宿主/业务服务对 `app_user/membership/organization/invitation` 的直读写为 0；旧 seed 与 `audit_register_account` 写入口停用；`/internal/identity/verify` 只由 identity 提供；身份目录行数与哈希对账 0 差异。

### 6.3 audit（04）

- 范围：合同/费率、数据集、输入/收费/调整/重复复核、expected/assessment/finding、run/manifest/checkpoint/租约、dispatch/outbox、统计、旧 UPS Batch 元数据、`audit_event`/`audit_alert` 本地表。
- 前置硬门：[FIN 协议](contracts/claim-admission.md) 在 04-B 双进程闭合；`candidate_usable` 触发器等跨域校验改为契约 + 本地快照。
- 在途：活动租约、未完成 run、dispatch/outbox 单归属；旧 checkpoint 不被新实现续写；切换前暂停提交与调度。
- 对账：run 终态分布、块偏移/checkpoint、assessment 金额按币种分组、manifest 摘要、outbox 水位、旧结果可见。
- 回退：保留旧发布结果只读可见；新写入后回退需事件水位与前向修复证据；不得复活旧执行者令牌。

### 6.4 dispute（05）

- 范围：`dispute_case`、`case_allocation`、`confirmed_difference`、`claim_registration`、`carrier_decision`、`refund_entry`、`legacy_case_mapping`、`recovery_balance`。
- 在途：RESERVED/REGISTERED 占用不得释放；未结案案件版本/状态原样；LEGACY 映射与权限不变。
- 对账：案件/占用/差额行数与金额（按币种/状态）、净到账、回执唯一、冲正链、余额视图、指纹唯一。
- 切换：dispute 本地事务完成确认差额/占用/案件与核销；结束过渡单体业务写入。
- 回退：已登记占用/到账属于不可逆事实，回退只能前向修复；需要反向时必须先停写、保存新事实与事件水位并演练。

### 6.5 原件与身份/配额归属结论

- 原件默认继续 PostgreSQL（document 库），不引入对象存储；页图/块图为 PG 二进制。
- `audit_quota_day` 与 Redis 共享计数归 document 的模型调用点唯一权威；迁移不得初始化新 epoch 或双写。
- 身份数据只归 identity；业务库不得保留密码副本或可写身份实体。
- 跨库 FK 逐条替代见 [data-ownership](data-ownership.md) §5；移除 FK 必须同时登记替代校验、竞态策略与验收 ID。
