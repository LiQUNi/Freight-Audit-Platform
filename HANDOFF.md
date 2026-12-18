# Java 运费审核系统交接入口

技术栈升级入口：[V2 启动说明](docs/v2_plan/START-HERE.md)、[唯一执行台账](docs/v2_plan/docs/tech-upgrade/08-ledger.md)、[S04 最终报告](docs/v2_plan/docs/tech-upgrade/handoff/S04-report.md)、[S04 阶段交接](docs/v2_plan/docs/tech-upgrade/handoff/S04.md)。升级授权、当前批次和实际证据只在该台账维护；以下 R4 内容保留为历史业务基线，不作为升级调度指令。

本次交接索引：[S04 最终报告](docs/v2_plan/docs/tech-upgrade/handoff/S04-report.md)、[S04 阶段交接](docs/v2_plan/docs/tech-upgrade/handoff/S04.md)、[S03 阶段交接](docs/v2_plan/docs/tech-upgrade/handoff/S03.md)、[S02 阶段交接](docs/v2_plan/docs/tech-upgrade/handoff/S02.md)、[S02-D 验收报告](docs/v2_plan/docs/tech-upgrade/handoff/S02-D-report.md)、[S02 A～C 分段历史交接](docs/v2_plan/docs/tech-upgrade/handoff/S02-A-C-handoff.md)。S00～S04 全部完成并 PASSED（S03-B 缓存按 ADR-S03-01 NOT_NEEDED）；S04 证据 `reports/tech-upgrade/S04/20261218124837/`，IDEA GUI 无桌面自动化按规格 BLOCKED，LIVE 未执行，未自动 push/merge。

2026-12-16更新。**D01～D12与P1～P6已完成；29项验收28通过，仅R4-06-04“含库单批≤60秒”未达（10万票/10万收费单负载113.8秒），如实保留。** 最终构建JAR SHA `272ECE986BAC452E99480EB3ABFAD1A8E366B2AEA9B243FB854300DCD626AD45`，迁移V34；全量离线93项0失败0错误7跳过，11组普通账号浏览器主流程通过。

| 要知道什么 | 去哪里看 |
|---|---|
| 现在有什么、缺什么、下一批做什么 | [14第2～3节](docs/14-R4停止开发与后继Agent交接.md) |
| 批次边界、允许改动、排除项、退出条件 | [11第10节](docs/11-领域模型与单据能力整改开发计划.md) |
| 当前批次工作卡、29项验收状态 | [13第12节](docs/13-整改验收与执行台账.md)（29项为28通过/1进行中/0待做，进行中仅R4-06-04；以该节为准） |
| 对应源码 | 源码基线 commit `1f3370d`，D01 `8568817`，D02 `63a76c9`，D03 `e3434f0`，D04 `8e52343`，D05/D06 `b3c6196`，D07 `f3a5d49`，D08 `4af00a7`，D09/D10 `f819002`（见13第12节），D11 `551c624`，D12 `bf8388d`之后见13，P3 `c50ffba`，P4 `31ce172`，P5 `0c22110`，P6 见13第12节；每批必须先完成验证（含测试与浏览器）并更新13证据，再本地提交，规则见[14第7.3节](docs/14-R4停止开发与后继Agent交接.md) |
| 最近一次产品验证 | `reports/r4/R4-06-06/20261216-164500/summary.json`（最终构建全量离线93项0失败0错误7跳过与11组浏览器主流程）、`reports/r4/R4-03-04/20261216-163000/summary.json`（攻击/预算矩阵）、`reports/r4/R4-02-02/20261216-161500/`（租户矩阵）、`reports/r4/R4-06-04/20261216-160000/`（批后与混合并发）、`reports/r4/R4-06-03/20261216-083356/holdout.json`（冻结留出）；最终JAR SHA `272ECE986BAC452E99480EB3ABFAD1A8E366B2AEA9B243FB854300DCD626AD45`，迁移V34 |
| 不能碰什么 | 用户8086/8087及其数据库；冻结样本`fixtures/r4`；未授权的模型调用、真实外发；push（默认只本地提交，推送需逐次授权） |

历次接续的产品细节、构建SHA和证据保存在[14历史归档](docs/14-R4历史交接记录-20261215.md)、05和13，本文件不再重复。D09/D10提交`f819002`，D11 `551c624`，P3 `c50ffba`，P4 `31ce172`，P5 `0c22110`，P6收口见13第12节；最终构建`272ECE98…AD45`/迁移V34。冻结留出的3份OCR整份全字段失败来自0→O身份串，按固定归一化如实保留；LIVE 30份无授权未执行；IDEA图形按钮仍未点击，按外部阻塞记录；R4-06-04含库单批≤60秒未达。
