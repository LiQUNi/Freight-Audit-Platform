package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.ingestion.*;
import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.reconciliation.*;
import com.example.freightaudit.security.*;
import com.zaxxer.hikari.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

/** D12: provider statement CSV/XLSX maps deterministically into reviewable bill lines. */
class BillStatementImportTest {
    static PostgreSQLContainer<?> pg;
    @BeforeAll static void start(){
        pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("r4_statement_bills");pg.start();
        Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
    }
    @AfterAll static void stop(){if(pg!=null)pg.stop();}
    @AfterEach void clear(){SecurityContextHolder.clearContext();com.example.freightaudit.security.IdentityContext.clear();}

    record Scope(HikariDataSource owner,TenantAccess access,JdbcTemplate jdbc,
        BillCandidateRepository bills,BillStatementImportService statements){}
    static Scope scope(String prefix,String... users) throws Exception{
        var c=new HikariConfig();c.setJdbcUrl(pg.getJdbcUrl());c.setUsername(pg.getUsername());c.setPassword(pg.getPassword());
        c.setMaximumPoolSize(3);c.setMinimumIdle(0);
        HikariDataSource owner=new HikariDataSource(c);var admin=new JdbcTemplate(owner);
        String role=prefix+"_runtime",password=UUID.randomUUID().toString();
        admin.execute("create role "+role+" login password '"+password+"' nosuperuser nobypassrls");
        admin.execute("grant usage on schema public to "+role);
        admin.execute("grant select,insert,update,delete on source_document,bill_candidate,bill_candidate_line,tariff_candidate_page,audit_event,dataset,audit_run,parcel_input_revision,parcel_shipment,parcel_shipment_revision,carrier_statement,charge_line,charge_revision,input_charge,charge_adjustment,expected_charge,charge_assessment,charge_finding,charge_duplicate_review,audit_alert to "+role);
        admin.execute("grant usage,select on all sequences in schema public to "+role);
        admin.execute("grant execute on all functions in schema public to "+role);
        for(String user:users)admin.update("insert into app_user(username,password_hash,role,space) values(?, 'unused','OWNER',?)",user,"user:"+user);
        var runtime=new HikariConfig();runtime.setJdbcUrl(pg.getJdbcUrl());runtime.setUsername(role);runtime.setPassword(password);
        runtime.setMaximumPoolSize(3);runtime.setMinimumIdle(0);
        var runtimePool=new HikariDataSource(runtime);var scoped=new TenantDataSource(runtimePool);
        var jdbc=new JdbcTemplate(scoped);var access=new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
        var tx=new TenantTransactions(new DataSourceTransactionManager(scoped),TestMappers.tenants(scoped),access);
        var relations=new ParcelRelationRepository(TestMappers.p6b(scoped).relations(),tx);var bills=new BillCandidateRepository(TestMappers.legacy(scoped).billCandidates(),tx);
        var statements=new BillStatementImportService(relations,bills,access,new DocumentParser());
        return new Scope(owner,access,jdbc,bills,statements);
    }
    static TenantContext login(TenantAccess access,String user){
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user,null,List.of()));
        return access.current();
    }
    static final String CSV="bill,tracking,base_line,base_cents,supp_line,supp_cents,supp_ref,credit_line,credit_cents,credit_ref,currency,weight_g\n"
        +"STATEMENT-T-1,CNCSV1,L1,6960,L2,300,L1,L3,-100,L1,CNY,1200\n";
    static MockMultipartFile csv(String text){
        return new MockMultipartFile("file","statement.csv","text/csv",text.getBytes(StandardCharsets.UTF_8));
    }

    @Test void csvAndXlsxMapToReviewableLinesWithIdempotencyAndTenantBoundary() throws Exception {
        var scope=scope("d12stmt","d12_stmt_alice","d12_stmt_bob");
        try{
            var admin=new JdbcTemplate(scope.owner());var alice=login(scope.access(),"d12_stmt_alice");
            var created=scope.statements().upload("CN","STMT-2026",csv(CSV));
            UUID bill=(UUID)created.get("billId");
            assertEquals("STATEMENT-T-1",created.get("statement"));
            assertEquals(3,created.get("lines"));
            assertEquals(false,created.get("duplicate"));
            var detail=scope.bills().detail(alice,bill);
            assertEquals("SHEET",detail.get("source_kind"));
            assertNull(detail.get("task_id"));
            assertNull(detail.get("candidate_id"));
            assertNotNull(detail.get("source_document_id"));
            var lines=(List<Map<String,Object>>)detail.get("lines");
            assertEquals(3,lines.size());
            assertEquals("BASE",lines.get(0).get("fee_code"));
            assertEquals("L1",lines.get(0).get("external_line_id"));
            assertEquals("CNCSV1",lines.get(0).get("tracking_normalized"));
            assertEquals(6960,((Number)lines.get(0).get("amount_cents")).intValue());
            assertEquals(1200,((Number)lines.get(0).get("billed_grams")).intValue());
            assertEquals("SUPPLEMENT",lines.get(1).get("line_kind"));
            assertEquals("L1",lines.get(1).get("reference_line"));
            assertEquals(300,((Number)lines.get(1).get("amount_cents")).intValue());
            assertEquals("CREDIT",lines.get(2).get("line_kind"));
            assertEquals(-100,((Number)lines.get(2).get("amount_cents")).intValue());
            assertEquals("[]",lines.get(0).get("anchors"));
            // The same file is received once per tenant/source/content, even when renamed.
            var again=scope.statements().upload("CN","STMT-2026",csv(CSV));
            assertEquals(true,again.get("duplicate"));
            assertEquals(bill,again.get("billId"));
            assertEquals(1,admin.queryForObject("select count(*) from bill_candidate where space='user:d12_stmt_alice'",Integer.class));
            assertEquals(1,admin.queryForObject("select count(*) from source_document where space='user:d12_stmt_alice' and kind='INVOICE'",Integer.class));
            // Reusing the same bytes under another contract is refused instead of silently rebinding.
            assertThrows(IllegalArgumentException.class,()->scope.statements().upload("CN","OTHER-2026",csv(CSV)));
            // Another tenant can never read the candidate.
            var bob=login(scope.access(),"d12_stmt_bob");
            assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->scope.bills().detail(bob,bill));
            // XLSX statements carry the billing rows on a second sheet next to an explanation sheet.
            login(scope.access(),"d12_stmt_alice");
            var xlsx=Path.of("fixtures/r4/documents-v2/holdout/inputs/invoice-xlsx-0.xlsx");
            var file=new MockMultipartFile("file","statement.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",Files.readAllBytes(xlsx));
            var parsed=scope.statements().upload("CN","STMT-2026",file);
            assertEquals("STATEMENT-H-XLSX-0",parsed.get("statement"));
            assertEquals(3,parsed.get("lines"));
            var xlsxLines=(List<Map<String,Object>>)scope.bills().detail(alice,(UUID)parsed.get("billId")).get("lines");
            assertEquals("BASE",xlsxLines.get(0).get("fee_code"));
            assertEquals(6960,((Number)xlsxLines.get(0).get("amount_cents")).intValue());
            assertEquals("CREDIT",xlsxLines.get(2).get("line_kind"));
            assertEquals(-100,((Number)xlsxLines.get(2).get("amount_cents")).intValue());
            // A non-CNY statement or an unknown column is rejected before any charge fact exists.
            assertThrows(IllegalArgumentException.class,()->scope.statements().upload("CN","STMT-2026",
                csv(CSV.replace(",CNY,",",USD,"))));
            assertThrows(IllegalArgumentException.class,()->scope.statements().upload("CN","STMT-2026",
                csv(CSV.replace("weight_g","weight"))));
        }finally{SecurityContextHolder.clearContext();scope.owner().close();}
    }

    @Test void mappingKeepsBaseSupplementAndCreditAmountsWithoutDefaults(){
        var parsed=BillStatementParser.parseCsv(new java.io.ByteArrayInputStream(
            ("bill,tracking,base_line,base_cents,supp_line,supp_cents,supp_ref,credit_line,credit_cents,credit_ref,currency,weight_g\n"
            +"S-1,CN001,BASE,5600,,,,,,,CNY,1200\n").getBytes(StandardCharsets.UTF_8)),
            200);
        assertEquals("S-1",parsed.statement());
        var lines=BillStatementImportService.mapped(parsed);
        assertEquals(1,lines.size());
        assertEquals(5600,lines.getFirst().amountCents());
        assertEquals(1200,lines.getFirst().grams());
    }
}
