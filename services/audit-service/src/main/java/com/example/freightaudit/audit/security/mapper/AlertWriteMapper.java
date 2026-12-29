package com.example.freightaudit.audit.security.mapper;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 业务告警写入（P4-E，J0674–J0686）：按业务号幂等累计、确认/解决状态机。
 * `on conflict ... where state<>'RESOLVED'` 与状态前置条件保持原 JDBC 语义。
 */
public interface AlertWriteMapper {
    int raise(@Param("id") UUID id,@Param("space") String space,@Param("type") String type,
            @Param("business") String business,@Param("code") String code,@Param("severity") String severity,
            @Param("message") String message,@Param("detail") String detail);

    UUID openId(@Param("space") String space,@Param("type") String type,@Param("business") String business,
            @Param("code") String code);

    List<UUID> openIdsByPrefix(@Param("space") String space,@Param("business") String business,
            @Param("prefix") String prefix);

    int resolveOne(@Param("space") String space,@Param("id") UUID id,@Param("actor") String actor);

    int acknowledge(@Param("space") String space,@Param("id") UUID id,@Param("actor") String actor);

    int resolve(@Param("space") String space,@Param("id") UUID id,@Param("actor") String actor,
            @Param("note") String note);

    String businessId(@Param("space") String space,@Param("id") UUID id);
}
