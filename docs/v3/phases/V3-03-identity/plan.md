# V3-03 Plan：身份权威迁移

A→B→C→D。02服务保持运行，过渡身份适配器在切换前继续按原权威工作。

| 批次 | 动作及范围 | 出口 |
|---|---|---|
| V3-03-A | 重核AUTH ADR、官方兼容/现有password_hash、actor/space和邀请模型；冻结会话/Basic兼容、撤权顺序及迁移窗口 | 03-01/02/03设计与决策；产品变化未批不继续 |
| V3-03-B | 创建真实identity模块/迁移/独立目录与组织入口，隔离迁移旧身份；实现Session或已确定协议，复用现角色/个人空间语义 | 03-01/02/04，注册/旧登录/成员/邀请/错误及runtime权限测试 |
| V3-03-C | 接document和剩余宿主的authority客户端与入口路由，保留每域授权/RLS；实现撤权协议并注入在途竞争/失联/轮换故障 | 03-03/04/05/06，多进程非mock，普通多角色浏览器 |
| V3-03-D | 按批准窗口切身份单写者，停旧seed/目录写旁路和过渡authority；验证新增身份数据回退、全回归、证据与交接 | 03-07/08/09，旧任务/资源引用完整 |

原路径重点：SecurityConfiguration、TenantAccess/TenantContext/TenantTransactions、Registration/OrganizationApplicationService及Controller、身份目录函数、RuntimeDatabaseGuard/Provisioner、所有依赖旧角色查询的写入入口。调用方范围必须00/01盘点，不只替换登录Controller。

禁止复制密码库供各服务查询、只在网关校验、通过关闭CSRF解决登录问题、token过期前继续信任已撤销角色、让后台伪造用户会话。受影响独立API仍保留兼容适配；阶段出口记录哪些旧身份适配已删除。
