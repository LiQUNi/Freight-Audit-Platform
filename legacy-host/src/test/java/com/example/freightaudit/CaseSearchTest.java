package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.dispute.CaseRepository;
import com.example.freightaudit.dispute.CaseSearchQuery;
import com.example.freightaudit.security.*;
import com.zaxxer.hikari.*;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * MB-12..MB-15: filters, validation, stable pagination and legacy endpoint compatibility
 * for GET /api/cases/search on a real PostgreSQL snapshot.
 */
class CaseSearchTest {
    private static final String SPACE = "user:finder";

    @Test
    void filtersPaginateAndValidateAgainstRealPostgres() throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("s01_case_search")) {
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword()).load().migrate();
            try (var owner = pool(pg, pg.getUsername(), pg.getPassword())) {
                var admin = new JdbcTemplate(owner);
                String password = UUID.randomUUID().toString();
                admin.execute("create role s01_search_runtime login password '" + password + "' nosuperuser nobypassrls");
                admin.execute("grant usage on schema public to s01_search_runtime");
                admin.execute("grant select,insert,update,delete on all tables in schema public to s01_search_runtime");
                admin.execute("grant usage,select on all sequences in schema public to s01_search_runtime");
                admin.execute("grant execute on all functions in schema public to s01_search_runtime");
                seed(admin);
                try (var runtime = pool(pg, "s01_search_runtime", password); var scoped = new TenantDataSource(runtime)) {
                    var jdbc = new JdbcTemplate(scoped);
                    var access = new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    var transactions = new TenantTransactions(new DataSourceTransactionManager(scoped), TestMappers.tenants(scoped), access);
                    var mapper = new org.mybatis.spring.SqlSessionTemplate(
                            MyBatisPersistenceConfiguration.sessionFactory(scoped))
                            .getMapper(com.example.freightaudit.dispute.mapper.CaseQueryMapper.class);
                    var repository = new CaseRepository(transactions, mapper, TestMappers.p6c(scoped).caseWrites());
                    login("finder");
                    var tenant = access.current();

                    /* MB-12 each filter alone and combined */
                    assertEquals(Set.of("ALPHA 100%", "ALPHA 100% (2)", "WILDCARD", "UNDERSCORE"),
                            titles(repository.search(tenant, q("status=REGISTERED"))));
                    assertEquals(Set.of("BETA", "BOUNDARY-LEGACY"), titles(repository.search(tenant, q("source=LEGACY"))));
                    assertEquals(1L, total(repository.search(tenant, q("tracking=CN%X"))), "literal % is not a wildcard");
                    assertEquals(1L, total(repository.search(tenant, q("tracking=CN_Y"))), "literal _ does not match CNQY");
                    assertEquals(0L, total(repository.search(tenant, q("q=%A%"))), "escaped pattern cannot match everything");
                    assertEquals(Set.of("中文案件"), titles(repository.search(tenant, q("q=中文"))));
                    assertEquals(Set.of("ALPHA 100%", "ALPHA 100% (2)"), titles(repository.search(tenant, q("q=100%"))));
                    var oneDay = repository.search(tenant, q("updatedFrom=2026-01-01&updatedTo=2026-01-01"));
                    assertTrue(titles(oneDay).containsAll(Set.of("ALPHA 100%", "TIE-A", "TIE-B", "中文案件", "PLAIN")));
                    assertFalse(titles(oneDay).contains("BETA"), "00:00Z of the next day is outside the inclusive day");
                    assertEquals(Set.of("BETA"), titles(repository.search(tenant, q("updatedFrom=2026-01-02"))));
                    assertEquals(Set.of("TIE-A"), titles(repository.search(tenant,
                            q("status=DRAFT&source=RELATION&updatedFrom=2026-01-01&updatedTo=2026-01-01"))));

                    /* MB-13 invalid values are rejected before touching SQL */
                    assertEquals(400, bad("status=UNKNOWN"), "unknown status");
                    assertEquals(400, bad("source=OTHER"), "unknown source");
                    assertEquals(400, bad("limit=0"), "limit lower bound");
                    assertEquals(400, bad("limit=201"), "limit upper bound");
                    assertEquals(400, bad("offset=-1"), "negative offset");
                    assertEquals(400, bad("offset=999999999999"), "offset overflow");
                    assertEquals(400, bad("limit=999999999999"), "limit overflow");
                    assertEquals(400, bad("updatedFrom=2026-01-05&updatedTo=2026-01-01"), "reversed range");
                    assertEquals(400, bad("updatedFrom=2026-13-01"), "invalid date");
                    assertEquals(400, bad("tracking=" + "A".repeat(121)), "tracking too long");
                    assertEquals(400, bad("q=" + "字".repeat(121)), "title too long");
                    assertEquals(400, bad("status=REGISTERED' or 1=1 --"), "status injection");
                    assertEquals(0L, total(repository.search(tenant, q("tracking=' or 1=1 --"))),
                            "injection text is a literal contains");
                    assertEquals(11, admin.queryForObject("select count(*) from dispute_case", Integer.class),
                            "no filter changed data");
                    assertEquals(10, size(repository.search(tenant, q("space=user:outsider&limit=200"))),
                            "space parameter is ignored; RLS keeps the tenant");

                    /* MB-14 stable ordering, page boundaries and over-range offsets */
                    var all = repository.search(tenant, q("limit=200"));
                    var ids = ids(all);
                    assertEquals(10, ids.size());
                    var paged = new ArrayList<String>();
                    for (int offset = 0; offset < 10; offset += 3) {
                        var page = repository.search(tenant, q("limit=3&offset=" + offset));
                        assertEquals(10L, total(page));
                        paged.addAll(ids(page));
                    }
                    assertEquals(ids, paged, "pages cover every row exactly once in the same order");
                    var over = repository.search(tenant, q("limit=3&offset=99"));
                    assertEquals(List.of(), over.get("items"));
                    assertEquals(10L, total(over));
                    var tied = ids(repository.search(tenant, q("updatedFrom=2026-01-01&updatedTo=2026-01-01&limit=200&status=DRAFT")));
                    assertEquals(1, tied.size());
                    var tieOrder = ids(repository.search(tenant, q("limit=200&q=TIE")));
                    assertEquals(tieOrder.stream().sorted(Comparator.reverseOrder()).toList(), tieOrder,
                            "identical updated_at falls back to id desc");

                    /* count/list stay consistent while another connection updates rows */
                    try (var writer = singlePool(pg, "s01_search_runtime", password)) {
                        var write = new JdbcTemplate(writer);
                        write.queryForObject("select set_config('audit.tenant',?,false)", String.class, SPACE);
                        for (int round = 0; round < 20; round++) {
                            var page = repository.search(tenant, q("status=REGISTERED&limit=2&offset=0"));
                            assertEquals(4L, total(page));
                            assertEquals(2, size(page));
                            write.update("update dispute_case set updated_at=now() where space=? and title='WILDCARD'", SPACE);
                        }
                    }

                    /* MB-15 legacy array and its ordering are untouched */
                    login("finder");
                    var baseline = repository.search(tenant, q("limit=200&status=REGISTERED"));
                    assertEquals(4, size(baseline));
                    assertEquals(10, repository.cases(tenant).size(), "the old array keeps its full size, unpaged");
                    assertEquals(ids(repository.search(tenant, q("limit=200"))).get(0),
                            String.valueOf(repository.cases(tenant).get(0).get("id")));
                } finally {
                    SecurityContextHolder.clearContext();
                }
            }
        }
    }

    private static int bad(String query) {
        try {
            parse(query);
            return 200;
        } catch (IllegalArgumentException expected) {
            return 400;
        }
    }

    private static CaseSearchQuery q(String query) {
        return parse(query);
    }

    private static CaseSearchQuery parse(String query) {
        var values = new HashMap<String, String>();
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) continue;
            int split = pair.indexOf('=');
            values.put(pair.substring(0, split), pair.substring(split + 1));
        }
        return CaseSearchQuery.parse(values.get("status"), values.get("source"), values.get("tracking"),
                values.get("q"), values.get("updatedFrom"), values.get("updatedTo"), values.get("offset"),
                values.get("limit"));
    }

    private static long total(Map<String, Object> page) {
        return ((Number) page.get("total")).longValue();
    }

    private static int size(Map<String, Object> page) {
        return ((List<?>) page.get("items")).size();
    }

    private static Set<String> titles(Map<String, Object> page) {
        var out = new LinkedHashSet<String>();
        ((List<?>) page.get("items")).forEach(item -> out.add(String.valueOf(((Map<?, ?>) item).get("title"))));
        return out;
    }

    private static List<String> ids(Map<String, Object> page) {
        var out = new ArrayList<String>();
        ((List<?>) page.get("items")).forEach(item -> out.add(String.valueOf(((Map<?, ?>) item).get("id"))));
        return out;
    }

    private static void seed(JdbcTemplate admin) {
        admin.update("insert into app_user(username,password_hash,role,space) values('finder','unused','OWNER',?),('outsider','unused','OWNER','user:outsider')",
                SPACE);
        case_(admin, "ALPHA 100%", "RELATION", "REGISTERED", "CN-A_1", null, "2026-01-01T00:00:00Z", SPACE);
        case_(admin, "ALPHA 100% (2)", "RELATION", "REGISTERED", "CN-A2", null, "2026-01-01T23:59:59Z", SPACE);
        case_(admin, "BETA", "LEGACY", "DISPUTE_SENT", "CN-B", null, "2026-01-02T00:00:00Z", SPACE);
        case_(admin, "TIE-A", "RELATION", "DRAFT", null, "CN-TIE-A", "2026-01-01T12:00:00Z", SPACE);
        case_(admin, "TIE-B", "RELATION", "CLOSED", null, "CN-TIE-B", "2026-01-01T12:00:00Z", SPACE);
        case_(admin, "中文案件", "RELATION", "APPROVED", null, "顺丰123", "2026-01-01T12:00:00Z", SPACE);
        case_(admin, "WILDCARD", "RELATION", "REGISTERED", "CN%X", null, "2026-01-01T06:00:00Z", SPACE);
        case_(admin, "UNDERSCORE", "RELATION", "REGISTERED", "CN_Y", null, "2026-01-01T06:00:00Z", SPACE);
        case_(admin, "PLAIN", "RELATION", "IN_PROGRESS", "CNQY", null, "2026-01-01T07:00:00Z", SPACE);
        case_(admin, "BOUNDARY-LEGACY", "LEGACY", "DISPUTE_SENT", "CN-Z", null, "2026-01-01T03:00:00Z", SPACE);
        case_(admin, "OUTSIDER", "RELATION", "REGISTERED", "CN-A_1", null, "2026-01-01T00:00:00Z", "user:outsider");
    }

    private static void case_(JdbcTemplate admin, String title, String source, String status, String trackingId,
            String trackingSnapshot, String updatedAt, String space) {
        admin.update("insert into dispute_case(id,space,case_source,title,created_by,status,tracking_id,tracking_snapshot,"
                + "updated_at,currency,claim_amount) values(?,?,?,?,'fixture','" + status + "',?,?,?::timestamptz,'CNY',1.00)",
                UUID.randomUUID(), space, source, title, trackingId, trackingSnapshot, updatedAt);
    }

    private static void login(String username) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(username, null, List.of()));
    }

    private static HikariDataSource singlePool(PostgreSQLContainer<?> pg, String username, String password) {
        var config = new HikariConfig();
        config.setJdbcUrl(pg.getJdbcUrl());
        config.setUsername(username);
        config.setPassword(password);
        config.setMaximumPoolSize(1);
        config.setMinimumIdle(0);
        return new HikariDataSource(config);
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
}

