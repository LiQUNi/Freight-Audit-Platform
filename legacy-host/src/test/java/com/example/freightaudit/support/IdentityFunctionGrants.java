package com.example.freightaudit.support;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 仅测试：V3-03-D 起生产运行账号不再获得身份函数 EXECUTE（身份唯一写者是 identity 服务）。
 * 单进程测试仍用 {@link EmbeddedIdentityDirectory} 读宿主测试库的同一套 SECURITY DEFINER 函数，
 * 因此这些测试要为自建的运行角色显式补授权；生产代码不包含此路径。
 */
public final class IdentityFunctionGrants {
    private static final List<String> FUNCTIONS=List.of(
        "audit_login(text)",
        "audit_identity_space(text,text,text)",
        "audit_register_account(text,text)",
        "audit_member_role(text,text)",
        "audit_account_invitable(text,text)",
        "audit_platform_admin(text)");
    private IdentityFunctionGrants(){}
    public static void grant(JdbcTemplate owner,String role){
        for(String function:FUNCTIONS)owner.execute("grant execute on function "+function+" to "+role);
    }
}
