package com.example.freightaudit.identity.web.mapper;

import java.util.Map;
import org.apache.ibatis.annotations.Param;

/** 写操作幂等键记录：与业务写同事务；主键冲突由 MyBatis-Spring 翻译为 DuplicateKeyException。 */
public interface IdentityIdempotencyMapper {
    Map<String,Object> find(@Param("key") String key);

    int insert(@Param("key") String key,@Param("digest") String digest,@Param("response") String response);
}
