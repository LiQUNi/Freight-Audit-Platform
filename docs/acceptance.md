# 本地验收报告

> 2026-12-13 第二阶段更新见[工作空间与验收记录](../reports/v2/验收.md)。下文为历史基线。现自助账号可在个人空间独立导入、核验、复核、导出及登记。平台管理仅供管理员使用。

2026-12-12。Java项目位于`D:\project\java-freight-audit`，与两个参考仓库分开。运行进程不依赖Python/dbt/Airflow。已实现原版业务链路的Java迁移及中美小包扩展；完整原版行为的等价程度以feature-parity.md逐项状态为准，不能把固定样本通过理解为所有输入都完全等价。

## 实际证据

| 范围 | 结果 | 文件 |
| --- | --- | --- |
| 原版数据基线 | 50票，19条原版异常明细；164个dbt检查161通过3失败 | reports/baseline、fixtures/upstream |
| Java逐票金额 | 50票expected/billed/recoverable与原版一致；1票状态修正 | reports/parity/upstream.json |
| 原版统计 | 50个Z-score、待审集合、渠道均值/标准差/异常数/异常率/最大差额/诊断逐字段比较 | reports/parity/statistics.json |
| 小包规则 | 312收费行及30个缺基础费检查，与合成标准答案逐行一致；按类计算precision/recall | reports/eval/parcel.json |
| 自动化回归 | PostgreSQL16 Testcontainers及确定性规则，常规12项，覆盖HTTP提取/生成的文本PDF/入库/对账、统计、权限、隔离、并发、重跑及恢复；实际结果见verification.json | target/surefire-reports、reports/security、reports/recovery |
| 浏览器 | 登录、导入、50票对账、编辑、登记、刷新保留、演示页 | reports/browser/result.json及截图 |
| 事务失败恢复 | 第125次写入故障，100条已提交；恢复同run后252条，无重复 | reports/recovery/chunk-restart.json |
| 实际进程中断 | 1800票批处理中SIGKILL app容器，重启后未完成批次不发布；恢复至1800条且无重复 | reports/recovery/process-crash.json |
| 部署与恢复 | 本机JVM8086、Compose8087；专用PostgreSQL；重启数据保留、备份恢复记录数一致 | reports/deploy/result.json |
| 观测 | Jaeger收到真实HTTP/Batch/计算等追踪，Prometheus目标UP；结果落库与统计有显式span | reports/deploy、Jaeger本机16686 |
| 模型 | Spring AI集成和离线编排通过；真实模型未调用 | reports/live/status.json |

进程中断报告区分“发出kill前观察到的completed_count”和“重启后实际持久化completed_count”。Docker命令有执行延迟，两者可以不同。恢复包含容器启动时间，不能当作单纯数据库恢复耗时。实际测试的JAR摘要在对应报告中保留。

## 性能口径

Windows11、Java21.0.11、JVM可用16逻辑处理器、单线程，堆上限约4.1GB。以原小包合成场景家族扩展关联运单/费用行，先对原小样本预热3次，再分别测1k/10k/100k整批各3次。报告每次耗时及中位吞吐，未用3个批次样本推算P95。

本轮文件记录：1k票约0.025—0.030秒，10k票约0.124—0.194秒，100k票约0.706—1.081秒；金额归因不变量检查错误数为0。该实验只测内存内确定性规则，排除HTTP、上传、数据库、模型和人工审核。不能写为生产QPS、10万票端到端结算耗时或AI性能。

## 四要素的实际范围

- Eval：原版逐票金额、合成逐行原因、金额守恒、编排失败隔离与工程恢复。没有独立人工业务留出集，也没有真实模型准确率与人工工时对照结论。
- Trace：HTTP、Spring Batch、规则计算、结果数据库写入、统计与模型调用入口有观测；模型span与Token仅在真实调用时产生。本次没有验证真实模型span，不宣称全SQL自动追踪或异步跨服务链路。
- Deploy：空数据库迁移、JVM启动、Docker运行镜像、持久化重启、备份恢复已执行。最终Docker镜像使用测试后的JAR构建；源码多阶段构建本次因首次依赖下载耗时中止，不能列为最终完整通过。IDEA主类运行配置已给出，未操作IDEA图形界面。CI配置已写，未推送远端执行。
- Security：角色、CSRF、BCrypt、输入大小/格式、PII英文NER与正则、页面转义、CSV公式转义、指标权限、人工登记事务。未进行全面渗透测试；英文NER样例通过不代表全部PII脱敏；单企业、单实例，不提供跨企业授权保证。

## 保留的限制

模型提取需要密钥与本地英文姓名模型；无密钥时不伪造成功。扫描PDF、负数冲销、真实承运商接入与退款未实现。当前申诉窗口为样例30天，过期会警示，系统不模拟承运商受理。日批配置了重试与审计失败事件，未接邮件/短信，也未实跑完整2分钟等待的自动重试场景。

结果全量内存计算，100条事务只控制写入与检查点，并非数据库流式计算10万票。上传上限2MB，10万票纯规则压测不代表上传接口允许同规模JSON。不可变数据集JSONB替代原计划多张来源/合同表；没有合同配置后台和多企业来源文件身份体系。

实际效果仅能表述为识别测试差异并提供可追溯复核流程。188.65美元是原版样例规则试算金额，含需要补凭证的记录；不是企业真实收益。真实上线、追回金额、业务转化和人工节省时间均须另外试点测量。
