package com.example.freightaudit.audit.security.mapper;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * P1-C 映射/缓存契约验证专用 Mapper：仅存在于测试源码树。
 * 与被扫描的 TenantContextMapper 同包，走生产同款 SqlSessionFactory 配置。
 */
public interface MappingProbeMapper {
    MappingProbeRow find(@Param("id") UUID id);
    List<MappingProbeRow> list(@Param("space") String space);
    Integer slow();

    record MappingProbeRow(UUID id,String space,BigDecimal amount,String payload,Timestamp createdAt,String note) {}
}
