# V3-06-A 工作卡：版本锁定、可复现构建与普通账号全链

## 1. 授权与范围

- 用户授权原文：“完整授权06阶段，完整完成06所有后才能停止”。按根 AGENTS §6，完整阶段授权含 A→B→C→D 全部批次与门禁后的**本地提交**；不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用/真实退款。
- 前置：V3-05 PASSED（提交 `8058e97`），分支 `v3/microservices`，开工工作区干净，HEAD `8058e97`。
- 本批目标（06-01/06-02/06-03 的 A 批份额）：锁定源码/构建/契约/迁移版本；Maven Wrapper 完整离线回归 0 失败/错误并列跳过；新机器按文档生成合成数据并运行 Compose 与 IDEA 配置（不依赖 ignored 本机 fixtures/凭据）；四域独立 migrator/runtime、路由、健康、数据权限；普通账号两业务路径 + 历史 LEGACY + 多企业多角色浏览器全链，1366/390 页面可用。
- 允许路径：`compose.v3.yml`、`Dockerfile.v3`、`deploy/v3/**`、`scripts/v3/**`、`.run/V3-*.run.xml`、`docs/v3/delivery/**`、`docs/v3/evidence/V3-06-*`、`docs/v3/ledger.md`、必要的服务 bootstrap-only 最小改动与测试；不改 V1～V51 历史迁移、不改产品金额/权限/状态机语义、不触碰 8086/8087 与 `local-runtime/pg-password.txt`。

## 2. 输入输出与错误语义

- 输入：当前 HEAD 源码与构建产物；`docs/v3/evidence/V3-00-performance-profile.md` 冻结口径；`work/v3-microservices/05/` 既有隔离脚本（仅作方法参考，不作为交付物）。
- 输出：`reports/v3-microservices/V3-06/A/<UTC>/`（verify 日志、版本锁、Compose/IDEA 启动与权限核对、浏览器证据、源码树 hash）；`docs/v3/evidence/V3-06-A-report.md`。
- 错误语义：任何必选断言失败即停并定位；Compose/IDEA 启动失败、运行账号越权、跨库权限为真、浏览器步骤失败均不得记 PASS。

## 3. 不变量与验收映射

- V3-06-01：`mvnw -B clean verify -Daudit.testcontainers=true`（DOCKER_HOST relay）0 失败/错误，逐项列跳过；版本锁 JSON 覆盖 git/依赖/迁移/契约/JAR SHA。
- V3-06-02：`compose.v3.yml` 在隔离项目/端口从零构建启动：五库独立 migrator（owner）与 runtime（非 owner/super/BYPASSRLS）；gateway 路由与健康分区；模型关闭；合成数据生成脚本不读 ignored fixtures/凭据。
- V3-06-03（A 批份额）：Playwright 真实 Chromium 普通账号全链（注册→合同上传/提取/映射/复核/发布→关系导入/复算→建案→送审→复核→登记→回执→到账→冲正→再结案；旧数据集样例路径；历史 LEGACY 案件；多企业多角色；1366/390 无横向溢出）。
- V3-INV-01/02/06/09/10/11/13/18：权限/租户/状态机/金额守恒/页面兼容由上述链路与 DB 断言覆盖。

## 4. 环境与隔离

- 隔离容器/项目：`v3-06-a` Compose project（PG/RabbitMQ/Redis 与全部服务容器，独立端口，结束即 `down` 不删卷前先记录）；浏览器与脚本不触碰用户 8086/8087 实例。
- 模型关闭：`DEEPSEEK_API_KEY=''`、`DOCUMENT_MODEL_KEY=''`；不产生真实外发/付费调用。
- 共享密钥：由 `scripts/v3/New-V3Env.ps1` 生成随机值写入 ignored `work/v3/`，不打印、不入库。

## 5. 退出条件

- [x] 版本锁、verify 日志、源码树 hash 归档（`version-lock.json`、`verify.log`、`verify.exit=0`；源码树 `5e7cc7de…`）。
- [x] Compose/IDEA 配置文档化并在隔离环境实跑通过；migrator 一次性退出、runtime 账号检查通过、跨库无权限（`compose-verify.json` 9/9、`idea-verify.json` 6/6）。
- [x] 合成数据生成器（UPS/PARCEL 数据集 + 仓库/账单 CSV + 费率 XLSX）不依赖 ignored 资产（`synthetic-verify.json` 5/5 可复现；`ocr-assets.log`）。
- [x] 浏览器全链与 1366/390 证据通过；失败修复按“断言→调用链→最小修复→补测”登记（`browser/evidence.json` 11/11、13 截图；修复表见报告 §2.3）。
- [x] A 报告、ledger §13、逐文件 stage 后本地提交并核实 SHA（实现提交 `1ca523e`；文档提交 SHA 由下一批补录）。
