package com.example.freightaudit.document.security.mapper;

import java.util.Map;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * P1-A 同连接/同事务验证专用 Mapper：仅存在于测试源码树，不进入生产构建。
 * 与被扫描的 TenantContextMapper 同包，走同一 SqlSessionTemplate 与 SpringManagedTransaction。
 */
public interface WiringProbeMapper {
    @Select("select pg_backend_pid() as pid,txid_current() as txid,current_setting('audit.tenant',true) as tenant")
    Map<String,Object> connection();

    @Insert("insert into mybatis_wiring_probe(space,label) values(#{space},#{label})")
    int insert(@Param("space") String space,@Param("label") String label);

    @Select("select count(*) from mybatis_wiring_probe where space=#{space}")
    int count(@Param("space") String space);
}
