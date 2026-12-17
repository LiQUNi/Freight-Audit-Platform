package com.example.freightaudit;

import com.example.freightaudit.contract.mapper.ContractVersionQueryMapper;
import com.example.freightaudit.dispute.mapper.CaseQueryMapper;
import com.example.freightaudit.security.MyBatisPersistenceConfiguration;
import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionTemplate;

/** Builds the real MyBatis mappers on the tenant-scoped DataSource for integration tests. */
final class TestMappers {
    private TestMappers() {
    }

    static ContractVersionQueryMapper contracts(DataSource scoped) throws Exception {
        return new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped))
                .getMapper(ContractVersionQueryMapper.class);
    }

    static CaseQueryMapper cases(DataSource scoped) throws Exception {
        return new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped))
                .getMapper(CaseQueryMapper.class);
    }
}
