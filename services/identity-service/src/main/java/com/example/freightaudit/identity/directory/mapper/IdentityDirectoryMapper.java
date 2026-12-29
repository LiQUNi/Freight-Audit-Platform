package com.example.freightaudit.identity.directory.mapper;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;

/**
 * 身份目录 SQL：查询/写入/邀请消费/成员与账号变更/本地事件。
 * 事务、audit.actor/audit.tenant 绑定与权限判断仍在 IdentityDirectory。
 */
public interface IdentityDirectoryMapper {
    Map<String,Object> login(@Param("actor") String actor);

    List<String> identitySpaces(@Param("actor") String actor,@Param("space") String space,@Param("role") String role);

    List<Map<String,Object>> memberships(@Param("actor") String actor);

    List<Map<String,Object>> members(@Param("space") String space);

    Integer registerAccount(@Param("account") String account,@Param("digest") String digest);

    int insertOrganization(@Param("space") String space,@Param("name") String name,@Param("actor") String actor);

    int insertOrganizationManager(@Param("space") String space,@Param("username") String username);

    Boolean accountInvitable(@Param("username") String username,@Param("space") String space);

    int insertInvitation(@Param("digest") String digest,@Param("space") String space,
            @Param("recipient") String recipient,@Param("role") String role);

    List<Map<String,Object>> consumeInvitation(@Param("digest") String digest,@Param("actor") String actor);

    int insertMembershipIfAbsent(@Param("space") String space,@Param("username") String username,@Param("role") String role);

    int expireInvitations(@Param("space") String space,@Param("username") String username);

    int deleteMember(@Param("space") String space,@Param("username") String username);

    List<Map<String,Object>> appUsers();

    List<String> userSpaces(@Param("username") String username);

    int updateUser(@Param("username") String username,@Param("enabled") boolean enabled,@Param("role") String role);

    Boolean platformAdmin(@Param("actor") String actor);

    int insertEvent(@Param("actor") String actor,@Param("action") String action,@Param("resource") String resource,
            @Param("detail") String detail,@Param("space") String space);
}
