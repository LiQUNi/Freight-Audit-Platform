package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.dispute.CaseRepository;
import com.example.freightaudit.security.*;
import com.zaxxer.hikari.*;
import java.math.BigDecimal;
import java.util.*;
import org.apache.ibatis.mapping.SqlCommandType;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * MB-07..MB-11: the MyBatis read model must reproduce the previous JDBC rows exactly
 * (fields, key order, types, null handling and decorations) on the same fixed data.
 */
class CaseReadModelParityTest {
    private static final String SPACE = "user:parity";
    private static final String OTHER = "user:other";

    @Test
    void mapperRowsMatchLegacyJdbcOracleForLegacyAndRelationCases() throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("s01_case_parity")) {
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword()).load().migrate();
            try (var owner = pool(pg, pg.getUsername(), pg.getPassword())) {
                var admin = new JdbcTemplate(owner);
                String password = UUID.randomUUID().toString();
                admin.execute("create role s01_case_runtime login password '" + password + "' nosuperuser nobypassrls");
                admin.execute("grant usage on schema public to s01_case_runtime");
                admin.execute("grant select,insert,update,delete on all tables in schema public to s01_case_runtime");
                admin.execute("grant usage,select on all sequences in schema public to s01_case_runtime");
                admin.execute("grant execute on all functions in schema public to s01_case_runtime");
                seed(admin);
                try (var runtime = pool(pg, "s01_case_runtime", password); var scoped = new TenantDataSource(runtime)) {
                    var jdbc = new JdbcTemplate(scoped);
                    var access = new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    var transactions = new TenantTransactions(new DataSourceTransactionManager(scoped), TestMappers.tenants(scoped), access);
                    var mapper = new org.mybatis.spring.SqlSessionTemplate(
                            MyBatisPersistenceConfiguration.sessionFactory(scoped))
                            .getMapper(com.example.freightaudit.dispute.mapper.CaseQueryMapper.class);
                    var repository = new CaseRepository(transactions, mapper, TestMappers.p6c(scoped).caseWrites());
                    login("parity");
                    var tenant = access.current();

                    /* MB-07 list oracle: same rows, same key order, same values */
                    var expectedList = jdbc.queryForList(LEGACY_LIST_SQL, SPACE);
                    expectedList.forEach(CaseReadModelParityTest::decorate);
                    var actual = repository.cases(tenant);
                    assertEquals(expectedList.size(), actual.size());
                    var expectedById = byId(expectedList);
                    var actualById = byId(actual);
                    assertEquals(expectedById.keySet(), actualById.keySet());
                    for (String id : expectedById.keySet()) {
                        var want = expectedById.get(id);
                        var got = actualById.get(id);
                        assertEquals(new ArrayList<>(want.keySet()), new ArrayList<>(got.keySet()), "key order of " + id);
                        for (String key : want.keySet())
                            assertEquals(want.get(key), got.get(key), "case " + id + " field " + key);
                    }

                    /* MB-08 detail oracle: record, allocations (latest revision), entries (reversal flag) */
                    String relation = caseId(admin, "REL-A");
                    var expectedDetail = decorate(new LinkedHashMap<>(
                            jdbc.queryForMap(LEGACY_DETAIL_SQL, SPACE, UUID.fromString(relation))));
                    expectedDetail.put("allocations", jdbc.queryForList(LEGACY_ALLOCATION_SQL, SPACE, UUID.fromString(relation)));
                    expectedDetail.put("entries", jdbc.queryForList(LEGACY_ENTRY_SQL, SPACE, UUID.fromString(relation)));
                    var gotDetail = repository.detail(tenant, UUID.fromString(relation));
                    assertEquals(expectedDetail.keySet(), gotDetail.keySet());
                    for (String key : expectedDetail.keySet())
                        assertEquals(expectedDetail.get(key), gotDetail.get(key), "detail field " + key);
                    assertEquals(2, ((List<?>) gotDetail.get("allocations")).size(), "active and released allocations are listed");
                    assertEquals(3, ((List<?>) gotDetail.get("entries")).size(), "reversal entry keeps its origin");

                    /* MB-09 accepted null/0/positive, negative remaining, DISPUTE_SENT label */
                    var received = actualById.get(caseId(admin, "REL-A"));
                    assertEquals(new BigDecimal("8.00"), received.get("accepted"));
                    assertEquals(new BigDecimal("5.00"), received.get("paid"));
                    assertEquals(new BigDecimal("3.00"), received.get("remaining"));
                    assertEquals(Boolean.FALSE, received.get("pendingReceipt"));
                    var rejectedAll = actualById.get(caseId(admin, "REL-B"));
                    assertEquals(0, new BigDecimal("-2.00").compareTo((BigDecimal) rejectedAll.get("remaining")),
                            "accepted 0 with paid 2 keeps the historical negative remaining");
                    var sent = actualById.get(caseId(admin, "LEGACY-SENT"));
                    assertEquals("REGISTERED", sent.get("statusLabel"));
                    assertEquals("CN003", sent.get("tracking"));
                    assertEquals(0, new BigDecimal("12.34").compareTo((BigDecimal) sent.get("claim")));
                    assertEquals(Boolean.FALSE, sent.get("pendingReceipt"));
                    var registered = actualById.get(caseId(admin, "LEGACY-REGISTERED"));
                    assertEquals(Boolean.TRUE, registered.get("pendingReceipt"));
                    assertEquals("CN004", registered.get("tracking"));
                    var missingJoin = actualById.get(caseId(admin, "LEGACY-NOJ"));
                    assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) missingJoin.get("claim")));
                    assertEquals("CN006", missingJoin.get("tracking"));

                    /* MB-10 unknown id and cross-tenant id behave like the single-row JDBC query */
                    assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,
                            () -> repository.detail(tenant, UUID.randomUUID()));
                    login("other");
                    assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,
                            () -> repository.detail(access.current(), UUID.fromString(relation)));
                    assertEquals(0, repository.cases(access.current()).size());

                    /* MB-11 read-only mapper and no second-level cache */
                    var configuration = MyBatisPersistenceConfiguration.sessionFactory(scoped).getConfiguration();
                    var disputeStatements = configuration.getMappedStatements().stream()
                            .filter(ms -> ms.getId().startsWith("com.example.freightaudit.dispute.mapper.CaseQueryMapper"))
                            .collect(java.util.stream.Collectors.toMap(ms -> ms.getId(), ms -> ms, (first, second) -> first))
                            .values();
                    assertEquals(6, disputeStatements.size());
                    assertTrue(disputeStatements.stream().allMatch(ms -> ms.getSqlCommandType() == SqlCommandType.SELECT));
                    assertTrue(configuration.getCacheNames().isEmpty());
                } finally {
                    SecurityContextHolder.clearContext();
                }
            }
        }
    }

    private static Map<String, Map<String, Object>> byId(List<Map<String, Object>> rows) {
        var out = new LinkedHashMap<String, Map<String, Object>>();
        rows.forEach(row -> out.put(String.valueOf(row.get("id")), row));
        return out;
    }

    private static String caseId(JdbcTemplate admin, String title) {
        return admin.queryForObject("select id::text from dispute_case where space=? and title=?", String.class, SPACE, title);
    }

    /** The decoration the removed JDBC read path applied after queryForList / queryForMap. */
    private static Map<String, Object> decorate(Map<String, Object> row) {
        BigDecimal claim = row.get("claim") == null ? BigDecimal.ZERO.setScale(2) : new BigDecimal(row.get("claim").toString());
        BigDecimal paid = row.get("paid") == null ? BigDecimal.ZERO.setScale(2) : new BigDecimal(row.get("paid").toString());
        row.put("claim", claim);
        row.put("paid", paid);
        row.put("remaining", (row.get("accepted") == null ? claim : new BigDecimal(row.get("accepted").toString())).subtract(paid));
        row.put("pendingReceipt", row.get("accepted") == null && "REGISTERED".equals(row.get("status")));
        row.put("tracking", row.get("tracking_snapshot") != null ? row.get("tracking_snapshot") : row.get("tracking_id"));
        if ("DISPUTE_SENT".equals(row.get("status"))) row.put("statusLabel", "REGISTERED");
        return row;
    }

    private static void seed(JdbcTemplate admin) {
        UUID dataset = UUID.randomUUID(), run = UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space,scheduled)"
                + " values(?,'parity','PARCEL',repeat('b',64),'{}','fixture',?,false)", dataset, SPACE);
        admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date) values(?,?,'COMPLETED','test',current_date)", run, dataset);
        admin.update("insert into app_user(username,password_hash,role,space) values('parity','unused','OWNER',?),('other','unused','OWNER',?)",
                SPACE, OTHER);

        for (var row : List.of(new String[]{"CN003", "12.34"}, new String[]{"CN004", "5.00"}))
            admin.update("insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body)"
                    + " values(?,'" + row[0] + "','USD','ANOMALY_DETECTED'," + row[1] + ",'{}')", run);
        for (var row : List.of(new String[]{"LEGACY-SENT", "CN003", "DISPUTE_SENT"},
                new String[]{"LEGACY-REGISTERED", "CN004", "REGISTERED"}, new String[]{"LEGACY-NOJ", "CN006", "PENDING_REVIEW"}))
            admin.update("insert into dispute_case(id,space,case_source,title,created_by,status"
                    + (row[0].equals("LEGACY-NOJ") ? "" : ",run_id") + ",tracking_id) values(?,?,'LEGACY',?,'parity','"
                    + row[2] + "'" + (row[0].equals("LEGACY-NOJ") ? "" : ",?") + ",?)",
                    row[0].equals("LEGACY-NOJ") ? new Object[]{UUID.randomUUID(), SPACE, row[0], row[1]}
                            : new Object[]{UUID.randomUUID(), SPACE, row[0], run, row[1]});

        UUID relation = relationCase(admin, "REL-A", "REGISTERED", "9.12");
        UUID closed = relationCase(admin, "REL-B", "CLOSED", "9.12");
        admin.update("insert into carrier_decision(case_id,space,reference,accepted,rejected,reason,actor)"
                + " values(?,?,'ACK-1',8.00,1.12,'fixture','parity')", relation, SPACE);
        admin.update("insert into carrier_decision(case_id,space,reference,accepted,rejected,reason,actor)"
                + " values(?,?,'ACK-2',0.00,9.12,'fixture','parity')", closed, SPACE);
        admin.update("insert into refund_entry(id,space,case_id,reference,amount,actor,note)"
                + " values(?,?,?,'PAY-5',5.00,'parity','p'),(?,?,?,'PAY-3',3.00,'parity','p')",
                UUID.randomUUID(), SPACE, relation, UUID.randomUUID(), SPACE, relation);
        UUID original = admin.queryForObject("select id from refund_entry where space=? and reference='PAY-3'", UUID.class, SPACE);
        admin.update("insert into refund_entry(id,space,case_id,reference,amount,reversal_of,actor,note)"
                + " values(?,?,?,'REV-3',-3.00,?,'parity','reversal')", UUID.randomUUID(), SPACE, relation, original);
        admin.update("insert into refund_entry(id,space,case_id,reference,amount,actor,note)"
                + " values(?,?,?,'PAY-2',2.00,'parity','over accepted')", UUID.randomUUID(), SPACE, closed);

        UUID shipment = UUID.randomUUID(), statement = UUID.randomUUID(), line = UUID.randomUUID();
        admin.update("insert into parcel_shipment(id,space,carrier,tracking_normalized) values(?,?,'CN','CN003')", shipment, SPACE);
        admin.update("insert into carrier_statement(id,space,carrier,statement_number) values(?,?,'CN','S-PARITY')", statement, SPACE);
        admin.update("insert into charge_line(id,space,statement_id,external_line_id,identity_status) values(?,?,?,'L1','CONFIRMED')",
                line, SPACE, statement);
        for (int revision = 1; revision <= 2; revision++)
            admin.update("insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,"
                    + "line_kind,currency,original_amount,origin) values(?,?,?,?,?,'CN003','BASE','ORIGINAL','CNY',"
                    + (revision == 1 ? "69.60" : "70.00") + ",'LEGACY')", UUID.randomUUID(), SPACE, line, revision, shipment);
        UUID difference = UUID.randomUUID();
        admin.update("insert into confirmed_difference(id,space,charge_line_id,obligation_key,currency,confirmed_amount,version,reason)"
                + " values(?,?,?,'key-1','CNY',9.12,0,'fixture')", difference, SPACE, line);
        admin.update("insert into case_allocation(id,space,case_id,difference_id,amount,state) values(?,?,?,?,9.12,'RESERVED')",
                UUID.randomUUID(), SPACE, relation, difference);
        admin.update("insert into case_allocation(id,space,case_id,difference_id,amount,state) values(?,?,?,?,1.00,'RELEASED')",
                UUID.randomUUID(), SPACE, relation, difference);
    }

    private static UUID relationCase(JdbcTemplate admin, String title, String status, String claim) {
        UUID id = UUID.randomUUID();
        admin.update("insert into dispute_case(id,space,case_source,title,created_by,status,currency,claim_amount)"
                + " values(?,?,'RELATION',?,'parity','" + status + "','CNY'," + claim + ")", id, SPACE, title);
        return id;
    }

    private static void login(String username) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(username, null, List.of()));
        // V3-03-C：连接期不再查身份表，测试直读时显式绑定已解析租户。
        com.example.freightaudit.security.IdentityContext.clear();
        com.example.freightaudit.security.IdentityContext.open("user:"+username, username, null);
    }

    private static HikariDataSource pool(PostgreSQLContainer<?> pg, String username, String password) {
        var config = new HikariConfig();
        config.setJdbcUrl(pg.getJdbcUrl());
        config.setUsername(username);
        config.setPassword(password);
        config.setMaximumPoolSize(2);
        config.setMinimumIdle(0);
        return new HikariDataSource(config);
    }

    /** Verbatim copy of the previous production JDBC query, kept as a test-only oracle. */
    private static final String LEGACY_LIST_SQL = """
        select c.id,c.status,c.case_source,c.version,c.updated_at,c.title,c.created_by,c.submitted_by,
         c.tracking_snapshot,c.tracking_id,c.run_id,
         coalesce(c.claim_amount,s.recoverable,0) as claim,
         coalesce(c.currency,s.currency) as currency,
         d.accepted,d.rejected,d.reference as decision_reference,
         coalesce(p.paid,0) as paid,
         (select count(*) from case_allocation a where a.space=c.space and a.case_id=c.id and a.state<>'RELEASED') as allocations
        from dispute_case c
        left join shipment_result s on s.space=c.space and s.run_id=c.run_id and s.tracking_id=c.tracking_id
        left join carrier_decision d on d.space=c.space and d.case_id=c.id
        left join lateral (select sum(e.amount) as paid from refund_entry e
           where e.space=c.space and e.case_id=c.id) p on true
        where c.space=? order by c.updated_at desc
        """;

    private static final String LEGACY_DETAIL_SQL = """
        select c.id,c.status,c.case_source,c.version,c.updated_at,c.title,c.created_by,c.submitted_by,
         c.returned_reason,c.approved_by,c.approved_at,c.registered_at,c.registered_reference,
         c.closed_at,c.close_reason,c.reopened_at,c.reopen_reason,c.tracking_snapshot,c.tracking_id,c.run_id,
         coalesce(c.claim_amount,s.recoverable,0) as claim,
         coalesce(c.currency,s.currency) as currency,
         d.accepted,d.rejected,d.reference as decision_reference,
         coalesce(p.paid,0) as paid
        from dispute_case c
        left join shipment_result s on s.space=c.space and s.run_id=c.run_id and s.tracking_id=c.tracking_id
        left join carrier_decision d on d.space=c.space and d.case_id=c.id
        left join lateral (select sum(e.amount) as paid from refund_entry e
           where e.space=c.space and e.case_id=c.id) p on true
        where c.space=? and c.id=?
        """;

    private static final String LEGACY_ALLOCATION_SQL = """
        select a.id,a.amount,a.state,d.id as difference_id,d.obligation_key,d.confirmed_amount,d.reason,
         cl.id as charge_line_id,cl.external_line_id,st.statement_number,
         cr.fee_code,cr.original_amount,cr.revision,ps.tracking_normalized
        from case_allocation a
        join confirmed_difference d on d.space=a.space and d.id=a.difference_id
        join charge_line cl on cl.space=d.space and cl.id=d.charge_line_id
        join carrier_statement st on st.space=cl.space and st.id=cl.statement_id
        left join lateral (select r.fee_code,r.original_amount,r.revision,r.shipment_id
           from charge_revision r where r.space=d.space and r.charge_line_id=d.charge_line_id
           order by r.revision desc limit 1) cr on true
        left join parcel_shipment ps on ps.space=cl.space and ps.id=cr.shipment_id
        where a.space=? and a.case_id=? order by a.created_at
        """;

    private static final String LEGACY_ENTRY_SQL = """
        select e.id,e.reference,e.amount,e.reversal_of,e.actor,e.note,e.created_at,
         exists(select 1 from refund_entry b where b.space=e.space and b.reversal_of=e.id) as reversed
        from refund_entry e where e.space=? and e.case_id=? order by e.created_at,e.id
        """;

    @org.junit.jupiter.api.AfterEach void clearIdentityBinding(){com.example.freightaudit.security.IdentityContext.clear();SecurityContextHolder.clearContext();}
}
