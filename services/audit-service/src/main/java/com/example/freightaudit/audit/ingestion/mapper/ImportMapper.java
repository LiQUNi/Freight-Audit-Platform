package com.example.freightaudit.audit.ingestion.mapper;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** 数据集导入与上传费率查询（P3-B，J0505–J0506、J0516）。 */
public interface ImportMapper {
    int insertDataset(@Param("id") UUID id,@Param("name") String name,@Param("kind") String kind,
            @Param("sha") String sha,@Param("body") String body,@Param("actor") String actor,
            @Param("space") String space);

    String datasetId(@Param("kind") String kind,@Param("sha") String sha,@Param("space") String space);

    List<String> publishedTerms(@Param("space") String space,@Param("carrier") String carrier,
            @Param("contract") String contract,@Param("divisor") int divisor);
}
