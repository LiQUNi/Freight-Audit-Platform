package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.contract.ContractRepository;
import com.example.freightaudit.contract.ContractSearchQuery;
import com.example.freightaudit.security.*;
import com.zaxxer.hikari.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * MB-17..MB-19: contract version list parity with the previous JDBC query, filters, effective
 * window boundaries, pagination and tenant isolation on real PostgreSQL.
 */
class ContractReadModelParityTest {
    private static final String SPACE = "user:shop";
    private static final String OTHER = "user:rival";

    @Test
    void contractVersionsMatchLegacyOracleAndFilterWithinTenant() throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("s01_contract_parity")) {
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword()).load().migrate();
            try (var owner = pool(pg, pg.getUsername(), pg.getPassword())) {
                var admin = new JdbcTemplate(owner);
                String password = UUID.randomUUID().toString();
                admin.execute("create role s01_contract_runtime login password '" + password + "' nosuperuser nobypassrls");
                admin.execute("grant usage on schema public to s01_contract_runtime");
                admin.execute("grant select,insert,update,delete on all tables in schema public to s01_contract_runtime");
                admin.execute("grant usage,select on all sequences in schema public to s01_contract_runtime");
                admin.execute("grant execute on all functions in schema public to s01_contract_runtime");
                seed(admin);
                try (var runtime = pool(pg, "s01_contract_runtime", password); var scoped = new TenantDataSource(runtime)) {
                    var jdbc = new JdbcTemplate(scoped);
                    var access = new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    var transactions = new TenantTransactions(new DataSourceTransactionManager(scoped), TestMappers.tenants(scoped), access);
                    var mapper = TestMappers.contracts(scoped);
                    var m = TestMappers.legacy(scoped);
                    var repository = new ContractRepository(m.contractWrites(),m.rateAttachments(), transactions, mapper,new com.example.freightaudit.contract.CandidateEvidence(m.candidateEvidence(),transactions,null,null,false),null);
                    login("shop");
                    var tenant = access.current();

                    /* MB-17 legacy oracle: every field, order and type identical */
                    var expected = jdbc.queryForList(LEGACY_LIST_SQL, SPACE);
                    var actual = repository.list(tenant);
                    assertEquals(expected.size(), actual.size());
                    for (int i = 0; i < expected.size(); i++) {
                        var want = expected.get(i);
                        var got = actual.get(i);
                        assertEquals(new ArrayList<>(want.keySet()), new ArrayList<>(got.keySet()), "key order row " + i);
                        for (String key : want.keySet()) assertEquals(want.get(key), got.get(key), "row " + i + " field " + key);
                    }
                    assertEquals(5, actual.size());
                    assertEquals("WITHDRAWN", actual.get(0).get("status"), "start_date desc puts March first");
                    assertTrue(((String) actual.get(0).get("terms")).startsWith("{"), "terms stays a JSON string");
                    assertNull(actual.get(0).get("previous_terms"));
                    assertNull(actual.get(0).get("candidate_id"));

                    /* MB-18 filters, effective window boundaries and pagination */
                    assertEquals(4L, total(repository.search(tenant, q("carrier=CN"))));
                    assertEquals(2L, total(repository.search(tenant, q("contract=C-A"))));
                    assertEquals(1L, total(repository.search(tenant, q("status=PUBLISHED"))));
                    assertEquals(3L, total(repository.search(tenant, q("effectiveOn=2026-01-31"))), "end date is inclusive");
                    assertEquals(2L, total(repository.search(tenant, q("effectiveOn=2026-01-01"))), "start date is inclusive");
                    assertEquals(3L, total(repository.search(tenant, q("effectiveOn=2026-02-01"))));
                    assertEquals(3L, total(repository.search(tenant, q("effectiveOn=2026-03-15"))));
                    assertEquals(1L, total(repository.search(tenant, q("carrier=CN&status=DRAFT"))));
                    assertEquals(1L, total(repository.search(tenant, q("status=DRAFT&effectiveOn=2026-01-20"))),
                            "non-published rows are still found by their effective window");
                    var paged = new ArrayList<String>();
                    for (int offset = 0; offset < 5; offset += 2) {
                        var page = repository.search(tenant, q("limit=2&offset=" + offset));
                        assertEquals(5L, total(page));
                        paged.addAll(ids(page));
                    }
                    assertEquals(ids(repository.search(tenant, q("limit=200"))), paged, "pages cover every version once");
                    var over = repository.search(tenant, q("limit=2&offset=99"));
                    assertEquals(List.of(), over.get("items"));
                    assertEquals(5L, total(over));

                    /* Invalid input is rejected before SQL */
                    assertEquals(400, bad("status=UNKNOWN"));
                    assertEquals(400, bad("limit=0"));
                    assertEquals(400, bad("limit=201"));
                    assertEquals(400, bad("offset=-1"));
                    assertEquals(400, bad("offset=999999999999"));
                    assertEquals(400, bad("effectiveOn=2026-02-30"));
                    assertEquals(400, bad("contract=" + "C".repeat(81)));
                    assertEquals(400, bad("carrier=" + "N".repeat(81)));

                    /* MB-19 tenant isolation, space-scoped joins and revoked privileges */
                    login("rival");
                    var rival = access.current();
                    assertEquals(1, repository.list(rival).size());
                    assertEquals(1L, total(repository.search(rival, q("contract=C-A"))), "same contract number stays in its tenant");
                    assertEquals(0L, total(repository.search(rival, q("contract=C-C"))));
                    login("shop");
                    var legacy = repository.list(tenant);
                    assertEquals(List.of("candidate-one.txt", "candidate-two.txt"), legacy.stream()
                            .map(row -> (String) row.get("source_filename")).filter(Objects::nonNull).sorted().toList());
                    assertTrue(legacy.stream().anyMatch(row -> Boolean.TRUE.equals(row.get("evidence_reviewed"))));
                    assertTrue(legacy.stream().anyMatch(row -> Boolean.TRUE.equals(row.get("evidence_required"))
                            && Boolean.FALSE.equals(row.get("evidence_reviewed"))));
                    admin.execute("revoke select on tariff_version from s01_contract_runtime");
                    assertThrows(org.springframework.dao.DataAccessException.class, () -> repository.list(tenant));
                    admin.execute("grant select on tariff_version to s01_contract_runtime");
                    assertEquals(5, repository.list(tenant).size());
                } finally {
                    SecurityContextHolder.clearContext();
                }
            }
        }
    }

    private static long total(Map<String, Object> page) {
        return ((Number) page.get("total")).longValue();
    }

    private static List<String> ids(Map<String, Object> page) {
        var out = new ArrayList<String>();
        ((List<?>) page.get("items")).forEach(item -> out.add(String.valueOf(((Map<?, ?>) item).get("id"))));
        return out;
    }

    private static int bad(String query) {
        try {
            parse(query);
            return 200;
        } catch (IllegalArgumentException expected) {
            return 400;
        }
    }

    private static ContractSearchQuery q(String query) {
        return parse(query);
    }

    private static ContractSearchQuery parse(String query) {
        var values = new HashMap<String, String>();
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) continue;
            int split = pair.indexOf('=');
            values.put(pair.substring(0, split), pair.substring(split + 1));
        }
        return ContractSearchQuery.parse(values.get("carrier"), values.get("contract"), values.get("status"),
                values.get("effectiveOn"), values.get("offset"), values.get("limit"));
    }

    private static void seed(JdbcTemplate admin) {
        admin.update("insert into app_user(username,password_hash,role,space) values('shop','unused','OWNER',?),('rival','unused','OWNER',?)",
                SPACE, OTHER);
        UUID candidate1 = UUID.randomUUID(), candidate2 = UUID.randomUUID();
        for (var row : List.of(new Object[]{candidate1, "candidate-one.txt"}, new Object[]{candidate2, "candidate-two.txt"}))
            admin.update("insert into tariff_candidate(id,space,actor,source_hash,masked_source,prediction,model,prompt_version,"
                    + "source_filename,parse_status) values(?,?,'shop',?,'masked','{}','offline','v1',?,'READY')",
                    row[0], SPACE, "b".repeat(64), row[1]);

        UUID c1 = version(admin, "CN", "C-A", "2026-01-01", "2026-01-31", "PUBLISHED", 1, null, null, "2026-01-01T00:00:00Z");
        version(admin, "CN", "C-A", "2026-02-01", "2026-02-28", "REVISED", 2, c1, null, null);
        UUID c3 = version(admin, "CN", "C-B", "2026-01-15", "2026-03-15", "DRAFT", 1, null, candidate1, null);
        UUID c4 = version(admin, "UPS", "C-C", "2026-01-01", "2026-12-31", "IN_REVIEW", 3, c3, candidate2, null);
        version(admin, "CN", "C-D", "2026-03-01", "2026-03-31", "WITHDRAWN", 1, null, null, "2026-03-01T00:00:00Z");
        admin.update("update tariff_version set withdrawn_at=now() where space=? and contract='C-D'", SPACE);

        admin.update("insert into tariff_field_review(id,space,version_id,candidate_id,terms_snapshot,source_hash,items,reviewer)"
                + " values(?,?,?,?, (select terms from tariff_version where id=?),?,?::jsonb,'shop')",
                UUID.randomUUID(), SPACE, c4, candidate2, c4, "c".repeat(64), reviewItems());

        UUID rival = UUID.randomUUID();
        admin.update("insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,"
                + "revision_no,route,service,currency,published_at,published_by) values(?,?,'CN','C-A','2026-01-01','2026-01-31',"
                + "5000,'{}','rival','PUBLISHED',1,'CN-US','STANDARD_PARCEL','CNY',now(),'rival')", rival, OTHER);
    }

    private static String reviewItems() {
        return "[{\"field\":\"carrier\"},{\"field\":\"contract\"},{\"field\":\"route\"},{\"field\":\"service\"},"
                + "{\"field\":\"currency\"},{\"field\":\"from\"},{\"field\":\"through\"},{\"field\":\"divisor\"},"
                + "{\"field\":\"firstGrams\"},{\"field\":\"firstCents\"},{\"field\":\"stepGrams\"}]";
    }

    private static UUID version(JdbcTemplate admin, String carrier, String contract, String start, String end,
            String status, int revision, UUID supersedes, UUID candidate, String publishedAt) {
        UUID id = UUID.randomUUID();
        admin.update("insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,"
                + "revision_no,supersedes_id,candidate_id,route,service,currency,published_at,published_by) values(?,?,?,?,?::date,"
                + "?::date,5000,'{\"contract\":\"" + contract + "\"}'::jsonb,'shop','" + status + "',?,?,?,"
                + "'CN-US','STANDARD_PARCEL','CNY'," + (publishedAt == null ? "null" : "?::timestamptz") + ",'shop')",
                publishedAt == null
                        ? new Object[]{id, SPACE, carrier, contract, start, end, revision, supersedes, candidate}
                        : new Object[]{id, SPACE, carrier, contract, start, end, revision, supersedes, candidate, publishedAt});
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
        select v.id,v.terms::text as terms,v.status,v.revision_no,v.supersedes_id,v.published_at,v.published_by,v.withdrawn_at,
         v.author,v.candidate_id,v.route,v.service,v.currency,v.submitted_at,v.reviewed_at,v.return_reason,
         c.source_filename,c.parse_status,v.evidence_required,
         p.terms::text as previous_terms,p.revision_no as previous_revision,
         exists(select 1 from tariff_field_review r where r.space=v.space and r.version_id=v.id and r.terms_snapshot=v.terms) as evidence_reviewed
        from tariff_version v left join tariff_candidate c on c.space=v.space and c.id=v.candidate_id
        left join tariff_version p on p.space=v.space and p.id=v.supersedes_id
        where v.space=? order by v.start_date desc,v.revision_no desc,v.id
        """;

    @org.junit.jupiter.api.AfterEach void clearIdentityBinding(){com.example.freightaudit.security.IdentityContext.clear();SecurityContextHolder.clearContext();}
}
