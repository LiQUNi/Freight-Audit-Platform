package com.example.freightaudit.boundary;

import com.example.freightaudit.security.TenantContext;

/**
 * 身份边界：业务入口只通过该端口取得已验证的 actor/space，后台任务按记录发起人重建上下文。
 * 不接受请求头、消息字段或自签对象作为身份依据；撤权语义仍由 authority（当前在单体）保证。
 */
public interface IdentityAccess {
    TenantContext current();
    TenantContext backgroundActor(String space,String actor,String organizationRole);
}
