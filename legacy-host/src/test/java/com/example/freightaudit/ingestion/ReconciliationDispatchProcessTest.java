package com.example.freightaudit.ingestion;

import static org.junit.jupiter.api.Assertions.*;
import static com.example.freightaudit.ingestion.ReconciliationRunTest.*;
import com.example.freightaudit.reconciliation.ReconciliationDispatchRepository;
import java.util.*;
import java.nio.file.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class ReconciliationDispatchProcessTest {
    @BeforeAll static void start(){ReconciliationRunTest.start();}
    @AfterAll static void stop(){ReconciliationRunTest.stop();}
    @AfterEach void clear(){org.springframework.security.core.context.SecurityContextHolder.clearContext();}
    @Test void committedReadyIntentSurvivesDispatcherKillAndReplacementJvmPublishes() throws Exception {
        try(var s=scope("dispatch_process","dispatch_process_owner")){
            var admin=new JdbcTemplate(s.owner);
            admin.execute("grant select,insert,update,delete on reconciliation_dispatch,reconciliation_outbox to "+s.role);
            contract(admin,"user:dispatch_process_owner","TEST","C-RUN");login(s.access,"dispatch_process_owner");
            var warehouse=warehouse(2);var bills=bills(2);
            String hash=Objects.toString(s.importer.preview("TEST","C-RUN",warehouse,bills).get("hash"));
            UUID input=(UUID)s.importer.confirm("process fixture","TEST","C-RUN",warehouse,bills,hash).get("id");
            UUID published=admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input);
            var tenant=s.access.current();UUID run=s.relations.inWrite(tenant,()->s.importer.prepareRun(tenant,input));
            var dispatch=new ReconciliationDispatchRepository(com.example.freightaudit.TestMappers.p6b(s.jdbc.getDataSource()).dispatch(),s.tx,s.access,s.relations);
            UUID intent=dispatch.request(tenant,run,"RECALCULATE");
            var evidence=Path.of("reports/tech-upgrade/S02-B/process");Files.createDirectories(evidence);
            var processes=new ArrayList<Process>();
            try{
                new TransactionTemplate(new DataSourceTransactionManager(s.owner)).execute(status->{
                    admin.queryForObject("select pg_advisory_xact_lock(824701,2)",Object.class);
                    try{
                        var first=process(s,evidence.resolve("before-kill.log"));processes.add(first);
                        ready(first,evidence.resolve("before-kill.log"));
                        assertEquals("READY",admin.queryForObject("select state from reconciliation_dispatch where id=?",String.class,intent));
                        first.destroyForcibly();assertTrue(first.waitFor(10,TimeUnit.SECONDS));
                        assertEquals(published,admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input));
                    }catch(Exception failure){throw new IllegalStateException(failure);}
                    return null;
                });
                var replacement=process(s,evidence.resolve("replacement.log"));processes.add(replacement);ready(replacement,evidence.resolve("replacement.log"));
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(30);
                while(!"DONE".equals(admin.queryForObject("select state from reconciliation_dispatch where id=?",String.class,intent))&&System.nanoTime()<deadline)Thread.sleep(50);
                assertEquals("DONE",admin.queryForObject("select state from reconciliation_dispatch where id=?",String.class,intent));
                assertEquals(run,admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input));
                assertEquals(2,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,run));
                Files.writeString(evidence.resolve("result.json"),com.example.freightaudit.Json.write(Map.of("dispatcherKilled",true,"replacementPublished",true,"run",run,"intent",intent,"distinctRows",2,"oldPublishedPreservedBeforeReplacement",true)));
            }finally{for(var process:processes)if(process.isAlive()){process.destroyForcibly();process.waitFor(10,TimeUnit.SECONDS);}}
        }
    }
    private static Process process(Scope scope,Path log) throws Exception {
        var builder=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-cp",
            System.getProperty("surefire.test.class.path",System.getProperty("java.class.path")),ReconciliationDispatchProcessProbe.class.getName())
            .redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("S02_TEST_JDBC_URL",scope.runtime.getJdbcUrl());builder.environment().put("S02_TEST_DB_USER",scope.role);builder.environment().put("S02_TEST_DB_PASSWORD",scope.runtime.getPassword());
        return builder.start();
    }
    private static void ready(Process process,Path log) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
        while(System.nanoTime()<deadline){
            assertTrue(process.isAlive(),"dispatcher probe exited; inspect "+log);
            if(Files.exists(log)&&Files.readString(log).contains("S02_DISPATCH_READY roleSafe=true"))return;
            Thread.sleep(50);
        }
        fail("dispatcher probe did not become ready: "+log);
    }
}
