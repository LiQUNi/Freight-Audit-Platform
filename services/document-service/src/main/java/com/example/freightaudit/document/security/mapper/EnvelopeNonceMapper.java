package com.example.freightaudit.document.security.mapper;

import org.apache.ibatis.annotations.Param;

/** 服务信封 nonce 防重放：唯一主键冲突返回 0 行，由调用方拒绝重复请求。 */
public interface EnvelopeNonceMapper {
    int insert(@Param("nonce") String nonce,@Param("callerService") String callerService);
}
