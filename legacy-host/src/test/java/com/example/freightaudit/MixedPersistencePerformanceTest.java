package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.contract.ContractRepository;
import com.example.freightaudit.dispute.CaseRepository;
import com.example.freightaudit.security.*;
import com.zaxxer.hikari.*;
import java.nio.file.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * MB-21: same data and same query shape, previous JDBC vs MyBatis, three rounds with warm-up.
 * MB-22: the mixed persistence layer stays read-only, cacheless and free of a second read path.
 */
class MixedPersistencePerformanceTest {
    @Test
    @EnabledIfSystemProperty(named = "audit.performance", matches = "true")
    void mapperQueriesStayWithinTenPercentOfLegacyJdbc() throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("s01_perf")) {
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword()).load().migrate();
            try (var owner = pool(pg, pg.getUsername(), pg.getPassword(), 2)) {
                var admin = new JdbcTemplate(owner);
                String password = UUID.randomUUID().toString();
                admin.execute("create role s01_perf_runtime login password '" + password + "' nosuperuser nobypassrls");
                admin.execute("grant usage on schema public to s01_perf_runtime");
                admin.execute("grant select,insert,update,delete on all tables in schema public to s01_perf_runtime");
                admin.execute("grant usage,select on all sequences in schema public to s01_perf_runtime");
                admin.execute("grant execute on all functions in schema public to s01_perf_runtime");
                admin.update("insert into app_user(username,password_hash,role,space) values('perf','unused','OWNER','user:perf')");
                admin.execute("insert into dispute_case(id,space,case_source,title,created_by,status,tracking_id,updated_at)"
                        + " select gen_random_uuid(),'user:perf','LEGACY','案件 '||i,'fixture','PENDING_REVIEW',"
                        + "'CN'||lpad(i::text,6,'0'),now()-(i||' seconds')::interval from generate_series(1,5000) i");
                admin.execute("insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,"
                        + "status,revision_no,route,service,currency,published_at,published_by)"
                        + " select gen_random_uuid(),'user:perf','CN','P'||lpad(i::text,4,'0'),date '2026-01-01',date '2026-01-31',"
                        + "5000,'{}','perf','PUBLISHED',1,'CN-US','STANDARD_PARCEL','CNY',now(),'perf' from generate_series(1,1000) i");
                try (var runtime = pool(pg, "s01_perf_runtime", password, 2); var scoped = new TenantDataSource(runtime)) {
                    var jdbc = new JdbcTemplate(scoped);
                    var access = new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    var transactions = new TenantTransactions(new DataSourceTransactionManager(scoped), TestMappers.tenants(scoped), access);
                    var caseRepository = new CaseRepository(transactions, TestMappers.cases(scoped), TestMappers.p6c(scoped).caseWrites());
                    var m = TestMappers.legacy(scoped);
                    var contractRepository = new ContractRepository(m.contractWrites(),m.rateAttachments(), transactions, TestMappers.contracts(scoped),new com.example.freightaudit.contract.CandidateEvidence(m.candidateEvidence(),transactions,null,null,false),null);
                    login();
                    var tenant = access.current();

                    for (int round = 1; round <= 3; round++) {
                        var legacyCases = measure(() -> transactions.read(tenant, () -> jdbc.queryForList(LEGACY_CASES)));
                        var mapperCases = measure(() -> caseRepository.cases(tenant));
                        var legacyContracts = measure(() -> transactions.read(tenant, () -> jdbc.queryForList(LEGACY_CONTRACTS)));
                        var mapperContracts = measure(() -> contractRepository.list(tenant));
                        System.out.println("PERF round=" + round + " cases_legacy=" + legacyCases.describe()
                                + " cases_mapper=" + mapperCases.describe()
                                + " contracts_legacy=" + legacyContracts.describe()
                                + " contracts_mapper=" + mapperContracts.describe());
                        assertTrue(mapperCases.p95() <= Math.max(legacyCases.p95() * 1.10, legacyCases.p95() + 2),
                                "case list p95 regressed: " + mapperCases.describe() + " vs " + legacyCases.describe());
                        assertTrue(mapperContracts.p95() <= Math.max(legacyContracts.p95() * 1.10, legacyContracts.p95() + 2),
                                "contract list p95 regressed: " + mapperContracts.describe() + " vs " + legacyContracts.describe());
                        assertEquals(200, mapperCases.sampleSize());
                        assertEquals(200, mapperContracts.sampleSize());
                        assertEquals(5000, caseRepository.cases(tenant).size());
                        assertEquals(1000, contractRepository.list(tenant).size());
                    }
                    System.out.println("PERF explain_cases="
                            + jdbc.queryForList("explain (analyze,buffers) " + LEGACY_CASES).getFirst());
                } finally {
                    SecurityContextHolder.clearContext();
                }
            }
        }
    }

    @Test
    void mixedLayerStaysReadOnlyCachelessAndSinglePath() throws Exception {
        var xml = Files.readString(Path.of("legacy-host/src/main/resources/mappers/CaseQueryMapper.xml"))
                + Files.readString(Path.of("legacy-host/src/main/resources/mappers/ContractVersionQueryMapper.xml"));
        assertFalse(xml.contains("<insert"), "no insert statements in mappers");
        assertFalse(xml.contains("<update"), "no update statements in mappers");
        assertFalse(xml.contains("<delete"), "no delete statements in mappers");
        assertFalse(xml.contains("<cache"), "no second-level cache");
        assertTrue(xml.contains("escape '\\'"), "literal wildcard escaping is explicit");
        var caseSource = Files.readString(Path.of("legacy-host/src/main/java/com/example/freightaudit/dispute/CaseRepository.java"));
        var contractSource = Files.readString(Path.of("legacy-host/src/main/java/com/example/freightaudit/contract/ContractRepository.java"));
        var caseList = methodBody(caseSource, "public List<Map<String,Object>> cases(TenantContext tenant){");
        assertTrue(caseList.contains("queries.cases("), "case list goes through the mapper");
        assertFalse(caseList.contains("db.queryForList"), "case list has no JDBC read path");
        var contractList = methodBody(contractSource, "public List<Map<String,Object>> list(TenantContext tenant){");
        assertTrue(contractList.contains("versions.versions("), "contract list goes through the mapper");
        assertFalse(contractList.contains("jdbc.queryForList"), "contract list has no JDBC read path");
        // S02 explicitly introduces AMQP outside these S01 read repositories.
        assertFalse((caseSource + contractSource).contains("org.springframework.amqp"),
                "S01 read repositories must remain independent of S02 message transport");
        // S03 explicitly introduces Redis/Lettuce only for shared model quota; S01 read repositories stay cacheless and Redis-free.
        assertFalse((caseSource + contractSource).contains("org.springframework.data.redis"),
                "S01 read repositories must remain independent of S03 quota transport");
        assertFalse((caseSource + contractSource).contains("io.lettuce"),
                "S01 read repositories must remain independent of S03 Redis client");
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "method not found: " + signature);
        int end = source.indexOf("\n    }", start);
        return source.substring(start, end < 0 ? source.length() : end);
    }

    private record Timing(int sampleSize, double p50, double p95, double max) {
        String describe() {
            return "n=" + sampleSize + ",p50=" + String.format(Locale.ROOT, "%.3f", p50)
                    + ",p95=" + String.format(Locale.ROOT, "%.3f", p95)
                    + ",max=" + String.format(Locale.ROOT, "%.3f", max);
        }
    }

    private static Timing measure(Runnable action) {
        for (int i = 0; i < 20; i++) action.run();
        var samples = new ArrayList<Long>();
        for (int i = 0; i < 200; i++) {
            long start = System.nanoTime();
            action.run();
            samples.add(System.nanoTime() - start);
        }
        Collections.sort(samples);
        double p50 = samples.get((int) (samples.size() * 0.50)) / 1_000_000.0;
        double p95 = samples.get((int) Math.min(samples.size() - 1, Math.ceil(samples.size() * 0.95) - 1)) / 1_000_000.0;
        double max = samples.getLast() / 1_000_000.0;
        return new Timing(samples.size(), p50, p95, max);
    }

    private static void login() {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated("perf", null, List.of()));
    }

    private static HikariDataSource pool(PostgreSQLContainer<?> pg, String username, String password, int size) {
        var config = new HikariConfig();
        config.setJdbcUrl(pg.getJdbcUrl());
        config.setUsername(username);
        config.setPassword(password);
        config.setMaximumPoolSize(size);
        config.setMinimumIdle(0);
        return new HikariDataSource(config);
    }

    private static final String LEGACY_CASES = """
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
        where c.space='user:perf' order by c.updated_at desc
        """;

    private static final String LEGACY_CONTRACTS = """
        select v.id,v.terms::text as terms,v.status,v.revision_no,v.supersedes_id,v.published_at,v.published_by,v.withdrawn_at,
         v.author,v.candidate_id,v.route,v.service,v.currency,v.submitted_at,v.reviewed_at,v.return_reason,
         c.source_filename,c.parse_status,v.evidence_required,
         p.terms::text as previous_terms,p.revision_no as previous_revision,
         exists(select 1 from tariff_field_review r where r.space=v.space and r.version_id=v.id and r.terms_snapshot=v.terms) as evidence_reviewed
        from tariff_version v left join tariff_candidate c on c.space=v.space and c.id=v.candidate_id
        left join tariff_version p on p.space=v.space and p.id=v.supersedes_id
        where v.space='user:perf' order by v.start_date desc,v.revision_no desc,v.id
        """;
}
