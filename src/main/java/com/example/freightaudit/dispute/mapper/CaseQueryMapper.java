package com.example.freightaudit.dispute.mapper;

import com.example.freightaudit.dispute.CaseAllocationRow;
import com.example.freightaudit.dispute.CaseDetailRow;
import com.example.freightaudit.dispute.CaseListRow;
import com.example.freightaudit.dispute.CaseSearchQuery;
import com.example.freightaudit.dispute.RefundEntryRow;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * Read-only case queries. Every statement runs inside TenantTransactions, so the
 * space parameter is an extra filter on top of PostgreSQL RLS, never the authorization source.
 */
public interface CaseQueryMapper {
    List<CaseListRow> cases(@Param("space") String space);

    List<CaseListRow> searchCases(@Param("space") String space, @Param("filter") CaseSearchQuery filter);

    long countCases(@Param("space") String space, @Param("filter") CaseSearchQuery filter);

    CaseDetailRow detail(@Param("space") String space, @Param("id") UUID id);

    List<CaseAllocationRow> allocations(@Param("space") String space, @Param("caseId") UUID caseId);

    List<RefundEntryRow> entries(@Param("space") String space, @Param("caseId") UUID caseId);
}
