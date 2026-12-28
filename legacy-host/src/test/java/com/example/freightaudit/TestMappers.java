package com.example.freightaudit;

import com.example.freightaudit.contract.mapper.ContractVersionQueryMapper;
import com.example.freightaudit.dispute.mapper.CaseQueryMapper;
import com.example.freightaudit.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.security.mapper.TenantContextMapper;
import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionTemplate;

/** Builds the real MyBatis mappers on the tenant-scoped DataSource for integration tests. */
public final class TestMappers {
    private TestMappers() {
    }

    public static ContractVersionQueryMapper contracts(DataSource scoped) throws Exception {
        return new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped))
                .getMapper(ContractVersionQueryMapper.class);
    }

    public static CaseQueryMapper cases(DataSource scoped) throws Exception {
        return new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped))
                .getMapper(CaseQueryMapper.class);
    }

    /** 事务内 RLS 上下文绑定 Mapper（与被测 TenantTransactions 使用同一工厂）。 */
    public static TenantContextMapper tenants(DataSource scoped) throws Exception {
        return new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped))
                .getMapper(TenantContextMapper.class);
    }
}
