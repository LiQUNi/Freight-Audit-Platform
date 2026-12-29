package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.contract.*;
import com.example.freightaudit.security.*;
import com.zaxxer.hikari.*;
import java.time.LocalDate;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

class ContractRepositoryTest {
    @Test void restrictedRoleRequiresContextAndRollsBackFactsWithAudit() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("r4_contract_repository")){
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
            try(var owner=pool(pg,pg.getUsername(),pg.getPassword())){
                var admin=new JdbcTemplate(owner);
                String password=UUID.randomUUID().toString();
                admin.execute("create role contract_runtime login password '"+password+"' nosuperuser nobypassrls");
                admin.execute("grant usage on schema public to contract_runtime");
                admin.execute("grant select,insert,update on tariff_version,tariff_candidate,source_document,audit_event,tariff_rate_attachment,tariff_rate_row,tariff_rate_mapping,tariff_version_attachment to contract_runtime");
                admin.execute("grant select on tariff_field_review to contract_runtime");
                admin.execute("grant usage,select on all sequences in schema public to contract_runtime");
                admin.execute("grant execute on all functions in schema public to contract_runtime");
                admin.update("insert into app_user(username,password_hash,role,space) values('alice','unused','OWNER','user:alice'),('bob','unused','OWNER','user:bob')");
                try(var runtime=pool(pg,"contract_runtime",password);var scoped=new TenantDataSource(runtime)){
                    var jdbc=new JdbcTemplate(scoped);
                    var access=new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    var transactions=new TenantTransactions(new DataSourceTransactionManager(scoped),TestMappers.tenants(scoped),access);
                    var m=TestMappers.legacy(scoped);
                    var repository=new ContractRepository(m.contractWrites(),m.rateAttachments(),transactions,TestMappers.contracts(scoped),new com.example.freightaudit.contract.CandidateEvidence(m.candidateEvidence(),transactions,null,null,false),null);
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->repository.list(null));
                    login("alice");var alice=access.current();
                    byte[] source="%PDF-synthetic-storage".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    String hash=com.example.freightaudit.ingestion.AuditStore.hash(source);
                    UUID candidate=repository.candidate(alice,hash,"synthetic",Map.of(),"manual","source-1",source,"test.pdf");
                    assertEquals(1,admin.queryForObject("select count(*) from source_document where candidate_id=?",Integer.class,candidate));
                    var terms=new ContractTerms("CN","CONTRACT",ContractTerms.ROUTE,ContractTerms.SERVICE,ContractTerms.CURRENCY,LocalDate.of(2026,1,1),LocalDate.of(2026,12,31),5000,
                        ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,500,100,2800,400,false,"",0,0,
                        ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED,ContractTerms.ROUNDING,candidate);
                    String payload=com.example.freightaudit.Json.write(terms.toJson());
                    UUID draft=repository.draft(alice,UUID.randomUUID(),terms,payload);
                    login("bob");var bob=access.current();
                    assertTrue(repository.list(bob).isEmpty());
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->repository.list(alice));
                    assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->repository.draft(bob,UUID.randomUUID(),terms,payload));
                    assertThrows(IllegalArgumentException.class,()->repository.publish(bob,draft));
                    login("alice");
                    admin.execute("revoke insert on audit_event from contract_runtime");
                    assertThrows(org.springframework.dao.DataAccessException.class,()->repository.candidate(alice,hash,"synthetic",Map.of(),"manual","source-1",source,"failed.pdf"));
                    assertEquals(1,admin.queryForObject("select count(*) from tariff_candidate",Integer.class));
                    assertEquals(1,admin.queryForObject("select count(*) from source_document",Integer.class));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->repository.draft(alice,UUID.randomUUID(),terms,payload));
                    assertEquals(1,admin.queryForObject("select count(*) from tariff_version",Integer.class));
                    admin.execute("grant insert on audit_event to contract_runtime");
                    repository.submit(alice,draft);
                    repository.approve(alice,draft);
                    admin.execute("revoke insert on audit_event from contract_runtime");
                    assertThrows(org.springframework.dao.DataAccessException.class,()->repository.publish(alice,draft));
                    assertNull(admin.queryForObject("select published_at from tariff_version where id=?",Object.class,draft));
                    admin.execute("grant insert on audit_event to contract_runtime");
                    repository.publish(alice,draft);
                    assertNotNull(admin.queryForObject("select published_at from tariff_version where id=?",Object.class,draft));
                    assertEquals("PUBLISHED",admin.queryForObject("select status from tariff_version where id=?",String.class,draft));
                    assertEquals(5,admin.queryForObject("select count(*) from audit_event",Integer.class));
                    admin.update("update app_user set enabled=false where username='alice'");
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->repository.list(alice));
                    SecurityContextHolder.clearContext();
                    assertEquals(0,jdbc.queryForObject("select count(*) from tariff_version",Integer.class));
                }finally{SecurityContextHolder.clearContext();}
            }
        }
    }
    private static void login(String user){
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user,null,List.of()));
    }
    private static HikariDataSource pool(PostgreSQLContainer<?> pg,String user,String password){
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(user);config.setPassword(password);
        config.setMaximumPoolSize(1);config.setMinimumIdle(0);return new HikariDataSource(config);
    }
}

