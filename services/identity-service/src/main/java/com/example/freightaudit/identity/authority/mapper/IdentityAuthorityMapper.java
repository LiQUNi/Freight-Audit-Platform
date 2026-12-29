package com.example.freightaudit.identity.authority.mapper;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;

/** 动作复核只读目录函数与撤权序号单语句 upsert-returning；权限政策仍在 IdentityAuthority。 */
public interface IdentityAuthorityMapper {
    Map<String,Object> login(@Param("actor") String actor);

    List<String> identitySpaces(@Param("actor") String actor,@Param("space") String space,@Param("role") String role);

    String memberRole(@Param("actor") String actor,@Param("space") String space);

    Long epoch(@Param("actor") String actor,@Param("fingerprint") String fingerprint);
}
