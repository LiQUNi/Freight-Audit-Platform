package com.example.freightaudit.audit.reconciliation.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** 关系输入的已发布合同、输入列表/明细与使用合同查询（P3-A，J0541–J0547）。 */
public interface RelationQueryMapper {
    List<Map<String,Object>> contracts(@Param("space") String space);

    List<Map<String,Object>> published(@Param("space") String space,@Param("carrier") String carrier,
            @Param("contract") String contract);

    List<Map<String,Object>> inputs(@Param("space") String space);

    Map<String,Object> input(@Param("space") String space,@Param("input") UUID input);

    List<Map<String,Object>> usedContractsByIds(@Param("space") String space,@Param("ids") List<String> ids);

    List<Map<String,Object>> usedContractsByInput(@Param("space") String space,@Param("input") UUID input);

    List<String> usedContractIds(@Param("space") String space,@Param("input") UUID input);
}
