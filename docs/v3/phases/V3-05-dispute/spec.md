# V3-05 Spec：争议、占用与核销独立

前置04 PASSED + 授权；FIN/身份协议已冻结且可复用。目标四业务服务及统一入口，剩余单体不得继续拥有可写业务事实。

## 数据与行为

confirmed_difference/case_allocation/dispute_case/批准修订/carrier_decision/refund_entry/LEGACY映射及审计归dispute。确认金额/占用/案件写入本地事务，核销/流水/冲正/案件重开与审计同事务。已登记占用不随结案或结果换run自动释放；旧案余额/回执/币种精度不变。

保持原DRAFT/PENDING_REVIEW/RETURNED/APPROVED/REGISTERED/IN_PROGRESS/CLOSED/CANCELLED迁移、version、角色和禁止自审；新关系CNY限制保持，LEGACY按旧合法路径核销，不借服务化扩展币种。

来源证据使用固定publishedRun/assessment/stable charge/obligation/输入合同版本。事实owner是audit；本地快照只读，资格确认/源变更仍受FIN协议。来源或身份不可确认时明确拒绝/待处理，不能先建成成功案件再异步发现超额。

## 验收

| ID | 可验收断言 |
|---|---|
| V3-05-01 | dispute独立构建/DB/迁移，金额账本整体迁入且runtime不访问audit/identity/document库，旧宿主不再写案件 |
| V3-05-02 | 同收费跨run/类别/两请求竞争，confirmed_difference及allocation只按稳定身份占用，create/update/cancel/register本地原子，已登记不自动释放 |
| V3-05-03 | 复用04准入/来源保护，create/submit与补收冲销/重算/版本变化竞争正确，过期许可/旧协调者/断网不放大额度 |
| V3-05-04 | timeout后原key重试/查询状态、重复/乱序通知和进程退出收敛；补偿不撤销已登记/已认可/已到账事实，不自动TTL释放有效占用 |
| V3-05-05 | 状态机/乐观version/角色/禁止自审、批准后更正需重审、REGISTERED非真实发送语义保持；普通多角色正反例通过 |
| V3-05-06 | 最终回执幂等、净到账≤认可、唯一流水、并发到账/冲正/结案守恒、冲正至多一次，已结案冲正按原规则重开并审计 |
| V3-05-07 | LEGACY与RELATION历史案件、旧占用、币种、审计/原件引用迁移一致，旧案继续核销，无法映射收费身份不凭新ID重复给额度 |
| V3-05-08 | 争议页面/筛选分页/函件/导出/证据/回款批量导入兼容；模型无密钥人工路径与共享配额有效，文档故障不阻塞独立核销 |
| V3-05-09 | 隔离复制/单写切换/新建案件与回款后的回退恢复通过，过渡写者和跨库凭据关闭，契约/事件N/N-1验证通过 |
| V3-05-10 | 同源完整离线、真实PG/MQ/所需Redis、多进程金额竞争与普通账号全链浏览器通过，证据精确对应构建；四服务单写数据权限可反证 |

金额跨服务不能靠mock证明；外部真实提交/退款不在此阶段。若需改变重算后的案件金额政策，先回到ADR和spec明确决策，不在实现中默默修订。
