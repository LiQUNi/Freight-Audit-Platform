package com.example.freightaudit.security;

import java.util.List;
import java.util.Map;

/**
 * 宿主唯一的身份入口（V3-03-C）：认证、空间复核与目录读写都经该端口转发 identity 服务，
 * 宿主不再直读/直写 app_user、membership、organization、invitation 或身份函数。
 * 端口不提供缓存授权：每次调用都返回 identity 的当前裁决；不可达抛 {@link IdentityUnavailableException}。
 */
public interface IdentityDirectory {
    /** space/resolve 的已验证结果；organizationRole 仅企业空间非空。 */
    record Resolved(String space,String organizationRole,String platformRole,long revocationEpoch) {}

    /** 浏览器登录委托；密码只在 identity 内做 BCrypt 校验。拒绝时抛 {@link IdentityDeniedException}。 */
    Resolved authenticate(String actor,String password);

    /** 每请求/每事务重验；kind 为 PERSONAL 时 spaceId 可为 null（返回个人空间）。 */
    Resolved resolve(String actor,String spaceKind,String spaceId,String organizationRole);

    /** 当前 actor 的企业列表；当前企业 MANAGER 时附带成员列表。 */
    Map<String,Object> spaces(String actor,String currentSpace);

    /** 平台管理员用户列表（username/role/enabled）。 */
    List<Map<String,Object>> users(String actor);

    /** 注册新账号（角色 OWNER + 个人空间 user:&lt;name&gt;）；重复用户名不覆盖。 */
    Map<String,Object> register(String actor,String username,String password,String idempotencyKey);

    /** 创建企业并成为 MANAGER。 */
    Map<String,Object> createOrganization(String actor,String name,String idempotencyKey);

    /** 邀请成员，返回一次性明文邀请码。 */
    Map<String,Object> invite(String actor,String space,String username,String role,String idempotencyKey);

    /** 接受邀请，返回加入的企业空间。 */
    Map<String,Object> acceptInvitation(String actor,String code,String idempotencyKey);

    /** 移除成员（不得移除 MANAGER）。 */
    Map<String,Object> removeMember(String actor,String space,String username,String idempotencyKey);

    /** 平台管理员启停/角色调整（不能跨空间授权）。 */
    Map<String,Object> updateUser(String actor,String username,boolean enabled,String role,String idempotencyKey);
}
