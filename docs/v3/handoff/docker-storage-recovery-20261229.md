# Docker 存储迁移后恢复核查交接（2026-12-29）

- 授权：仅恢复本项目误删容器至用户指定 Docker Desktop 存储位置；未经核实不重建空数据卷，不覆盖旧数据，不执行真实模型调用或 MyBatis 阶段。
- 分支/HEAD：v3/mybatis-migration / 06fc417f6a5313646efe517f80ec56673c64bb80。开工时 ledger 有未暂存改动，mybatis-migration-audit.md 未跟踪，均保留；无暂存区改动。此交接和 ledger 追加仅记录恢复阻塞。
- 确认文件：D:\appdata\Docker\DockerDesktopWSL\disk\docker_data.vhdx（1656750080 字节）、main\ext4.vhdx（134217728 字节）。存在不表示数据卷可恢复或新位置已被引擎采用。
- 拓扑：V3 Compose 项目 freight-audit-v3，默认网关 18099；声明数据卷 v3-pg-data、v3-rabbit-data、v3-redis-data。历史 compose.yml 项目 freight-audit-platform，默认 8087，外部 PostgreSQL 卷 java-freight-audit_java-audit-db；不要将 V3 隔离拓扑误认成历史实例。
- 已确认 work/v3/compose.env、work/v3/synthetic/fixtures 以及六个模块 JAR 存在，未输出凭据；未验证产物与当前 HEAD 一致。
- 命令：docker context show 返回 desktop-linux；docker version 客户端可用，但服务端连接失败；docker info、docker ps -a、docker volume ls、docker compose ls -a 均返回 Docker Desktop Linux Engine named pipe permission denied，未获取服务端资源。未运行应用测试、服务、迁移、造数、恢复或删除。无测试通过结论，无 Git 提交。
- 下一动作：在用户可访问引擎的终端执行 docker context show、docker info --format '{{.DockerRootDir}}'、docker ps -a、docker volume ls、docker image ls、docker compose ls -a；核实 Desktop 磁盘映像路径、历史使用拓扑、卷实际数据与归属；旧卷不存在时先确认备份而不启动空库，重建前确定是否恢复原数据及使用何种范围。


### 用户终端补充核查

用户已授权重建容器并提供其 PowerShell 执行结果：docker ps -a、docker volume ls、docker image ls 均没有资源行；docker compose ls -a 未提供结果。当前引擎没有可直接复用的已登记容器、卷或镜像，但不证明其他旧磁盘或备份不可恢复。Agent 再试 docker version/volume ls/compose ls/info 仍为 named pipe permission denied；本地 Compose 静态 config --services/--volumes 通过，声明 15 服务、3 卷。用户指定新磁盘路径尚需 Docker Desktop UI 确认实际设置。容器重建尚未执行；下一步在具备 Docker 权限的用户终端按 V3 Compose 重建（仅在接受新空库且不覆盖旧数据时），再回传状态；若需要旧业务数据，先确认磁盘/备份并单独恢复。未改业务代码、配置、数据库或 Git 提交。


### 用户完成 V3 容器重建

用户回传 `docker compose -f compose.v3.yml --env-file work/v3/compose.env ps -a` 的完整清单：15/15 声明服务均存在；9/9 常驻服务 Up (healthy)（postgres、rabbitmq、redis、identity、document、audit、dispute、legacy-host、gateway），6/6 初始化服务 Exited (0)（identity/document/audit/dispute/host-migrate、roles-migrate）。端口 18099、55506、56806、56406 与配置相符。用户已完成新环境容器重建，未证明历史业务数据恢复。Agent 复查 Docker API 仍权限拒绝；尝试 GET http://127.0.0.1:18099/login 在 6 秒时超时，未获 HTTP 响应，不将其认定为应用故障或页面验证通过。目标路径 docker_data.vhdx 已增长至 9461301248 字节，支持磁盘被使用的判断，但 Docker Desktop 实际位置仍以用户设置为准。未执行应用回归或真实写入、模型调用、数据迁移/恢复、Git 提交。下一步用户从其浏览器访问登录页，并可查询三个卷；如果旧数据仍需要恢复，应另行核实备份。V3 与 MyBatis 阶段验收状态不变。
