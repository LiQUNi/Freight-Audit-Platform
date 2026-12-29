package com.example.freightaudit.audit.reconciliation.mapper;

import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 复算 Outbox 账本（P4-B 起，J0666–J0673 分属 B/E 两批）。
 * 本批只含消息消费前的调度领取（J0670）：函数内互斥、skip locked 与租约不变。
 */
public interface OutboxMapper {
    Map<String,Object> claimDispatch(@Param("owner") String owner,@Param("dispatch") UUID dispatch);
}
