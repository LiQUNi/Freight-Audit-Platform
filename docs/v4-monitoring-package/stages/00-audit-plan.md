# Stage 00 — Audit Plan

1. 检查仓库目录、Maven/Gradle 多模块结构。
2. 检查根 POM、模块 POM、Spring Boot BOM 和 Java toolchain。
3. 检查所有 Compose 文件、Dockerfile、环境变量文件和网络。
4. 检查 Spring Security 与 Actuator 现有配置。
5. 搜索 Outbox 发布器、状态更新、Publisher Confirm、重试和消费监听器。
6. 检查任务创建、任务认领、Lease/Fencing Token、批次提交、检查点和取消逻辑。
7. 检查 PostgreSQL DDL、索引、RLS policy。
8. 检查 RabbitMQ 版本、插件启用方式和管理配置。
9. 检查已有测试、故障注入测试和测试数据准备方式。
10. 输出《Monitoring Baseline Audit》，含文件路径、类名、表字段和事实证据。

不得在本阶段修改业务代码。仅允许在审计报告中提出依赖和配置方案。
