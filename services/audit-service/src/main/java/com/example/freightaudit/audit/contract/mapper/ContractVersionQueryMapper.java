package com.example.freightaudit.audit.contract.mapper;

import com.example.freightaudit.audit.contract.ContractSearchQuery;
import com.example.freightaudit.audit.contract.ContractVersionRow;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** Read-only contract version queries; writes, publishing and attachments stay on Spring JDBC. */
public interface ContractVersionQueryMapper {
    List<ContractVersionRow> versions(@Param("space") String space);

    List<ContractVersionRow> search(@Param("space") String space, @Param("filter") ContractSearchQuery filter);

    long count(@Param("space") String space, @Param("filter") ContractSearchQuery filter);
}
