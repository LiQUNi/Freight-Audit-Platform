package com.example.freightaudit.security.mapper;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;

/** P6-C：共享模型配额的 UTC 日 epoch 控制标记（J0423–J0424），Redis Lua 仍由 SharedQuotaStore 承担。 */
public interface QuotaMapper {
    int quotaInsertDay(@Param("day") LocalDate day,@Param("epoch") String epoch);

    List<Map<String,Object>> quotaSelectEpoch(@Param("day") LocalDate day);
}
