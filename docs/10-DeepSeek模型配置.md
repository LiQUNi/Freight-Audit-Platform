# DeepSeek 模型配置

当前已执行一次三场景 LIVE 烟测，结果见 reports/v3/deepseek/live/实测说明.md。后文默认跳过规则仍适用于未明确授权的测试运行。

IDEA 本机已准备 config/application-local.yaml，密钥留空，数据库与登录账号已按本机配置填入。直接选择 Java Freight Audit Local 运行配置，它会以项目根目录为工作目录并启用 local。在 YAML 的 audit.model-key 中填入密钥后重启即可。使用 8088 端口，避免已运行的 8086。此文件位于资源目录之外，已排除 Git 和 Docker 构建。无需同时加载 work/idea.env。此启动项使用现有本机数据库，首次运行新版会执行待应用的 Flyway 迁移。

应用默认请求 deepseek-v4-flash，地址 https://api.deepseek.com。官方当前说明该名称仍受支持，会路由到更新的 Flash 模型。不能把名称当作冻结的实际模型版本，LIVE 报告应结合供应商响应核实。

环境变量为 DEEPSEEK_API_KEY、DEEPSEEK_BASE_URL、DEEPSEEK_MODEL。密钥只从环境读取，默认空值，不写入 Java、网页或报告。旧 OPENAI 环境变量不再用于本应用模型调用，Spring AI 使用 OpenAI 兼容协议连接 DeepSeek。

~~~dotenv
DEEPSEEK_API_KEY=在本机私密配置中填写
DEEPSEEK_BASE_URL=https://api.deepseek.com
DEEPSEEK_MODEL=deepseek-v4-flash
~~~

Docker 使用项目根目录 .env。IDEA 主类使用运行配置中的 Environment variables，或先运行 scripts/Prepare-Idea.ps1，将 .env 中 DeepSeek 三项复制到 work/idea.env 后加载。work/idea.env 同时包含数据库凭据，应留在本机。本机启动脚本继承进程环境，.env 文件不会被 Spring Boot 主类自动加载。

账单、合同和争议函均要求 JSON 对象。请求显式设置 thinking.type=disabled、response_format.type=json_object、max_tokens=8192，温度 0，单次超时 45 秒，供应商自动重试关闭。现有账单结构校验保留有限次数的修复重试。合同候选与函件错误会提示人工处理，禁止自动发布和登记。空响应、非对象及截断响应被拒绝。输出 JSON 格式不能证明字段准确，原文回查、金额验证及人工确认仍需保留。

隔离预览启动脚本显式清空 DEEPSEEK_API_KEY，保证自动化验收不产生收费。真实调用须在有密钥和授权的环境执行 LiveModelTest，AUDIT_LIVE_AUTHORIZED=true 才允许该测试运行。DeepSeekGatewayTest 仅连接本机模拟 HTTP 服务，验证实际请求格式及异常响应，无外部调用。

官方参考

- [模型及兼容地址](https://api-docs.deepseek.com/)
- [JSON 输出及空结果处理](https://api-docs.deepseek.com/guides/json_mode/)
- [思考模式参数](https://api-docs.deepseek.com/guides/thinking_mode/)
