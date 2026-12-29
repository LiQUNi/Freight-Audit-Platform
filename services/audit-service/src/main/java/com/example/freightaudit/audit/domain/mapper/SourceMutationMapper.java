package com.example.freightaudit.audit.domain.mapper;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** 源事实变更（P5-A，J0498–J0503）：补收/冲销调整的建立与确认；行锁与版本递增语义不变。 */
public interface SourceMutationMapper {
    Long lockLine(@Param("space") String space,@Param("line") UUID line);

    int ownedRevision(@Param("space") String space,@Param("revision") UUID revision,@Param("line") UUID line);

    int expireActiveGuards(@Param("space") String space,@Param("line") UUID line);

    int activeGuardCount(@Param("space") String space,@Param("line") UUID line);

    int insertAdjustment(@Param("id") UUID id,@Param("space") String space,@Param("sourceRevision") UUID sourceRevision,
            @Param("targetRevision") UUID targetRevision,@Param("amount") BigDecimal amount,
            @Param("reference") String reference,@Param("actor") String actor);

    Long bumpVersion(@Param("space") String space,@Param("line") UUID line);

    Map<String,Object> adjustmentLine(@Param("space") String space,@Param("id") UUID id);

    String lockAdjustmentState(@Param("space") String space,@Param("id") UUID id);

    int resolve(@Param("space") String space,@Param("id") UUID id,@Param("state") String state);
}
