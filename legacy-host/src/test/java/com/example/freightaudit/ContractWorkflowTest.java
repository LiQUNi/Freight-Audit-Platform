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
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

/** D01: draft revision, review workflow, withdrawal, date overlap and role separation. */
class ContractWorkflowTest {
    static ContractTerms terms(String contract,LocalDate from,LocalDate through,int divisor){
        return new ContractTerms("CN",contract,ContractTerms.ROUTE,ContractTerms.SERVICE,ContractTerms.CURRENCY,from,through,divisor,
            ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,500,100,2800,400,false,"",0,800,
            ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED,ContractTerms.ROUNDING,null);
    }
    @Test void organizationWorkflowKeepsRevisionsAndPublicationGuards() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("r4_contract_workflow")){
            pg.start();Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
            try(var owner=pool(pg,pg.getUsername(),pg.getPassword())){
                var admin=new JdbcTemplate(owner);String password=UUID.randomUUID().toString();
                admin.execute("create role workflow_runtime login password '"+password+"' nosuperuser nobypassrls");
                admin.execute("grant usage on schema public to workflow_runtime");
                admin.execute("grant select,insert,update,delete on tariff_version,tariff_candidate,tariff_candidate_page,tariff_field_review,source_document,audit_event,tariff_rate_attachment,tariff_rate_row,tariff_rate_mapping,tariff_version_attachment to workflow_runtime");
                admin.execute("grant usage,select on all sequences in schema public to workflow_runtime");
                admin.execute("grant execute on all functions in schema public to workflow_runtime");
                for(String user:List.of("boss","buyer","checker","keeper"))
                    admin.update("insert into app_user(username,password_hash,role,space) values(?, 'unused','OWNER',?)",user,"user:"+user);
                admin.update("insert into organization(space,name,created_by) values('org:d01','示例企业','boss')");
                admin.update("insert into membership(space,username,role) values('org:d01','boss','MANAGER'),('org:d01','buyer','LOGISTICS'),('org:d01','checker','REVIEWER'),('org:d01','keeper','MANAGER')");
                try(var runtime=pool(pg,"workflow_runtime",password);var scoped=new TenantDataSource(runtime)){
                    var jdbc=new JdbcTemplate(scoped);var access=new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    var tx=new TenantTransactions(new DataSourceTransactionManager(scoped),TestMappers.tenants(scoped),access);
                    var m=TestMappers.legacy(scoped);
                    var repo=new ContractRepository(m.contractWrites(),m.rateAttachments(),tx,TestMappers.contracts(scoped),new com.example.freightaudit.contract.CandidateEvidence(m.candidateEvidence(),tx,null,null,false),null);
                    var boss=login(access,"boss","MANAGER");
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->repo.draft(boss,UUID.randomUUID(),terms("C1",LocalDate.of(2026,10,1),LocalDate.of(2026,10,15),5000),Json.write(terms("C1",LocalDate.of(2026,10,1),LocalDate.of(2026,10,15),5000).toJson())));
                    var buyer=login(access,"buyer","LOGISTICS");
                    UUID v1=repo.draft(buyer,UUID.randomUUID(),terms("C1",LocalDate.of(2026,10,1),LocalDate.of(2026,10,15),5000),Json.write(terms("C1",LocalDate.of(2026,10,1),LocalDate.of(2026,10,15),5000).toJson()));
                    repo.submit(buyer,v1);
                    var buyerForApprove=buyer;
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->repo.approve(buyerForApprove,v1));
                    var checker=login(access,"checker","REVIEWER");
                    var checkerForPublish=checker;
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->repo.publish(checkerForPublish,v1));
                    repo.returnToDraft(checker,v1,"首重价格与原件不一致，请更正后重新送审");
                    assertEquals("RETURNED",status(admin,v1));
                    buyer=login(access,"buyer","LOGISTICS");
                    UUID v2=repo.revise(buyer,v1,terms("C1",LocalDate.of(2026,10,1),LocalDate.of(2026,10,15),6000));
                    assertEquals("REVISED",status(admin,v1));
                    var changes=repo.list(buyer).stream().filter(r->v2.equals(r.get("id"))).findFirst().orElseThrow();
                    assertNotNull(changes.get("previous_terms"));
                    assertEquals(2,((Number)changes.get("revision_no")).intValue());
                    repo.submit(buyer,v2);
                    var buyerForPublishCheck=buyer;
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->repo.publish(buyerForPublishCheck,v2));
                    checker=login(access,"checker","REVIEWER");
                    repo.approve(checker,v2);
                    var keeper=login(access,"keeper","MANAGER");
                    repo.publish(keeper,v2);
                    assertEquals("PUBLISHED",status(admin,v2));
                    assertNotNull(admin.queryForObject("select published_at from tariff_version where id=?",Object.class,v2));

                    buyer=login(access,"buyer","LOGISTICS");
                    UUID overlap=repo.draft(buyer,UUID.randomUUID(),terms("C1",LocalDate.of(2026,10,10),LocalDate.of(2026,10,20),7000),Json.write(terms("C1",LocalDate.of(2026,10,10),LocalDate.of(2026,10,20),7000).toJson()));
                    repo.submit(buyer,overlap);
                    checker=login(access,"checker","REVIEWER");
                    repo.approve(checker,overlap);
                    keeper=login(access,"keeper","MANAGER");
                    var keeperForOverlap=keeper;
                    assertThrows(IllegalArgumentException.class,()->repo.publish(keeperForOverlap,overlap));
                    assertEquals("IN_REVIEW",status(admin,overlap));

                    repo.withdraw(keeper,v2);
                    assertEquals("WITHDRAWN",status(admin,v2));
                    assertNotNull(admin.queryForObject("select published_at from tariff_version where id=?",Object.class,v2));
                    repo.publish(keeper,overlap);
                    assertEquals("PUBLISHED",status(admin,overlap));
                    assertEquals(1,admin.queryForObject("select count(*) from tariff_version where space='org:d01' and contract='C1' and status='PUBLISHED'",Integer.class));

                    buyer=login(access,"buyer","LOGISTICS");
                    UUID late=repo.draft(buyer,UUID.randomUUID(),terms("C1",LocalDate.of(2026,11,1),LocalDate.of(2026,11,30),6000),Json.write(terms("C1",LocalDate.of(2026,11,1),LocalDate.of(2026,11,30),6000).toJson()));
                    repo.submit(buyer,late);
                    checker=login(access,"checker","REVIEWER");
                    repo.approve(checker,late);
                    keeper=login(access,"keeper","MANAGER");
                    repo.publish(keeper,late);
                    assertEquals(2,admin.queryForObject("select count(*) from tariff_version where space='org:d01' and contract='C1' and status='PUBLISHED'",Integer.class));
                    assertEquals(2,admin.queryForObject("select count(*) from tariff_version where space='org:d01' and contract='C1' and status='PUBLISHED' and divisor in (7000,6000)",Integer.class));

                    buyer=login(access,"buyer","LOGISTICS");
                    UUID next=repo.revise(buyer,overlap,terms("C1",LocalDate.of(2026,12,1),LocalDate.of(2026,12,31),6000));
                    assertEquals("PUBLISHED",status(admin,overlap));
                    assertEquals("DRAFT",status(admin,next));

                    UUID rollback=repo.draft(buyer,UUID.randomUUID(),terms("C2",LocalDate.of(2026,10,1),LocalDate.of(2026,10,15),5000),Json.write(terms("C2",LocalDate.of(2026,10,1),LocalDate.of(2026,10,15),5000).toJson()));
                    admin.execute("revoke insert on audit_event from workflow_runtime");
                    var buyerForRollback=buyer;
                    assertThrows(org.springframework.dao.DataAccessException.class,()->repo.submit(buyerForRollback,rollback));
                    assertEquals("DRAFT",status(admin,rollback));
                    admin.execute("grant insert on audit_event to workflow_runtime");
                    assertEquals(1,admin.queryForObject("select count(*) from tariff_version where space='org:d01' and id=? and status='DRAFT'",Integer.class,rollback));
                }finally{SecurityContextHolder.clearContext();}
            }
        }
    }
    private static String status(JdbcTemplate admin,UUID id){return admin.queryForObject("select status from tariff_version where id=?",String.class,id);}
    private static TenantContext login(TenantAccess access,String user,String role){
        var token=UsernamePasswordAuthenticationToken.authenticated(user,null,List.of(new SimpleGrantedAuthority("ROLE_"+role)));
        token.setDetails(new SecurityConfiguration.Organization("org:d01",role));
        SecurityContextHolder.getContext().setAuthentication(token);
        return access.current();
    }
    private static HikariDataSource pool(PostgreSQLContainer<?> pg,String user,String password){
        var c=new HikariConfig();c.setJdbcUrl(pg.getJdbcUrl());c.setUsername(user);c.setPassword(password);
        c.setMaximumPoolSize(2);c.setMinimumIdle(0);return new HikariDataSource(c);
    }
}
