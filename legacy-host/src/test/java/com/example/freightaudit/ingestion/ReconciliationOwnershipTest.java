package com.example.freightaudit.ingestion;

import static org.junit.jupiter.api.Assertions.*;
import static com.example.freightaudit.ingestion.ReconciliationRunTest.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;

/** Real PG16/runtime role counterexamples for S02 execution ownership. */
class ReconciliationOwnershipTest {
    @BeforeAll static void database(){ReconciliationRunTest.start();}
    @AfterAll static void closeDatabase(){ReconciliationRunTest.stop();}
    @AfterEach void clear(){SecurityContextHolder.clearContext();com.example.freightaudit.security.IdentityContext.clear();}

    private UUID input(Scope scope,String user) {
        contract(new JdbcTemplate(scope.owner),"user:"+user,"TEST","C-RUN");
        login(scope.access,user);
        var warehouse=warehouse(2);var bills=bills(2);
        String hash=String.valueOf(scope.importer.preview("TEST","C-RUN",warehouse,bills).get("hash"));
        return (UUID)scope.importer.confirm("S02 ownership","TEST","C-RUN",warehouse,bills,hash).get("id");
    }

    @Test void expiredLeaseCannotCommitFailCancelOrPublish() throws Exception {
        try(var s=scope("mqexpired","mq_expired")) {
            UUID input=input(s,"mq_expired");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            UUID run=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            long token=((Number)s.relations.claim(t,run,"executor-a",600).get("token")).longValue();
            admin.update("update audit_run set lease_expires_at=clock_timestamp()-interval '1 second' where id=?",run);
            assertEquals(0,s.relations.commitChunk(t,run,token,"executor-a",0,0,600),"expired token must not renew itself");
            assertEquals(0,s.relations.failRun(t,run,token,"executor-a","stale failure"));
            assertEquals(0,s.relations.cancelConfirmed(t,run,token,"executor-a","stale cancel"));
            assertEquals(0,s.relations.completeRun(t,run,token,"executor-a",input,0,Map.of()));
            assertEquals("RUNNING",admin.queryForObject("select status from audit_run where id=?",String.class,run));
            long nextToken=((Number)s.relations.claim(t,run,"executor-b",600).get("token")).longValue();
            assertEquals(token+1,nextToken);
            assertEquals(0,s.relations.commitChunk(t,run,token,"executor-b",0,0,600));
            assertEquals(0,s.relations.failRun(t,run,token,"executor-b","stale generation"));
            assertEquals(0,s.relations.completeRun(t,run,token,"executor-b",input,0,Map.of()));
            s.importer.cancel(run);
            assertEquals(0,s.relations.cancelConfirmed(t,run,token,"executor-b","stale generation"));
        }
    }

    @Test void startupRecoveryCannotStealLiveLeaseEvenWithCancelRequested() throws Exception {
        try(var s=scope("mqlive","mq_live")) {
            UUID input=input(s,"mq_live");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            UUID run=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            s.relations.claim(t,run,"live-worker",600);
            s.importer.cancel(run);
            assertEquals(0,s.relations.recoverRuns());
            assertEquals("RUNNING",admin.queryForObject("select status from audit_run where id=?",String.class,run));
            assertEquals("live-worker",admin.queryForObject("select lease_owner from audit_run where id=?",String.class,run));
            admin.update("update audit_run set lease_expires_at=clock_timestamp()-interval '1 second' where id=?",run);
            assertEquals(1,s.relations.recoverRuns());
            assertEquals("CANCELLED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
            assertEquals(0,s.relations.recoverRuns());
        }
    }

    @Test void incompleteCheckpointCannotPublish() throws Exception {
        try(var s=scope("mqcomplete","mq_complete")) {
            UUID input=input(s,"mq_complete");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            UUID published=admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input);
            UUID run=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            long token=((Number)s.relations.claim(t,run,"executor-a",600).get("token")).longValue();
            assertEquals(0,s.relations.completeRun(t,run,token,"executor-a",input,2,Map.of()),"offset zero must not publish total two");
            assertEquals(published,admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input));
        }
    }

    @Test void wrongOwnerCannotWriteEvenWithCurrentToken() throws Exception {
        try(var s=scope("mqowner","mq_owner")) {
            UUID input=input(s,"mq_owner");var t=s.access.current();
            UUID run=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            long token=((Number)s.relations.claim(t,run,"owner-a",600).get("token")).longValue();
            assertEquals(0,s.relations.commitChunk(t,run,token,"owner-b",0,0,600));
            assertEquals(0,s.relations.failRun(t,run,token,"owner-b","wrong owner"));
            assertEquals(0,s.relations.completeRun(t,run,token,"owner-b",input,0,Map.of()));
            s.importer.cancel(run);
            assertEquals(0,s.relations.cancelConfirmed(t,run,token,"owner-b","wrong owner"));
            assertEquals(1,s.relations.cancelConfirmed(t,run,token,"owner-a","user cancel"));
        }
    }

    @Test void concurrentCreationJoinsOneRunAndTransactionRemainsUsable() throws Exception {
        try(var s=scope("mqcreate","mq_create")) {
            UUID input=input(s,"mq_create");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            var start=new java.util.concurrent.CountDownLatch(1);
            try(var pool=java.util.concurrent.Executors.newFixedThreadPool(6)) {
                var pending=new ArrayList<java.util.concurrent.Future<UUID>>();
                for(int i=0;i<6;i++)pending.add(pool.submit(()->{
                    assertTrue(start.await(10,java.util.concurrent.TimeUnit.SECONDS));
                    return s.relations.inWrite(t,()->{
                        UUID run=s.importer.prepareRun(t,input);
                        s.relations.event(t,"S02_CONCURRENT_START",run.toString(),Map.of());
                        return run;
                    });
                }));
                start.countDown();var ids=new HashSet<UUID>();
                for(var result:pending)ids.add(result.get(20,java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(1,ids.size());
                assertEquals(1,admin.queryForObject("select count(*) from audit_run where input_revision_id=? and status='QUEUED'",Integer.class,input));
                assertEquals(6,admin.queryForObject("select count(*) from audit_event where action='S02_CONCURRENT_START' and space=?",Integer.class,t.tenant()));
            }
        }
    }

    @Test void failedResumeCannotCompeteWithNewActiveRun() throws Exception {
        try(var s=scope("mqresume","mq_resume")) {
            UUID input=input(s,"mq_resume");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            UUID failed=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            admin.update("update audit_run set status='FAILED' where id=?",failed);
            UUID active=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            assertThrows(ConcurrentModificationException.class,()->s.importer.resume(failed));
            assertEquals("FAILED",admin.queryForObject("select status from audit_run where id=?",String.class,failed));
            assertEquals("QUEUED",admin.queryForObject("select status from audit_run where id=?",String.class,active));
        }
    }

    @Test void activeRunWithDifferentDigestIsNotSilentlyJoined() throws Exception {
        try(var s=scope("mqdigest","mq_digest")) {
            UUID input=input(s,"mq_digest");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            UUID dataset=admin.queryForObject("select dataset_id from parcel_input_revision where id=?",UUID.class,input);
            assertThrows(ConcurrentModificationException.class,()->s.relations.inWrite(t,()->s.relations.startRun(
                t,dataset,input,t.actor(),java.time.LocalDate.of(2026,12,17),"0".repeat(64),
                ParcelRelationImportService.IMPLEMENTATION,2,"RECALCULATE")));
        }
    }

    @Test void recoveryAuditFailureRollsBackState() throws Exception {
        try(var s=scope("mqaudit","mq_audit")) {
            UUID input=input(s,"mq_audit");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            UUID run=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            s.relations.claim(t,run,"dead-worker",600);
            admin.update("update audit_run set lease_expires_at=clock_timestamp()-interval '1 second' where id=?",run);
            admin.execute("""
                create function s02_recovery_audit_failure() returns trigger language plpgsql as $$
                begin if new.action='RUN_RECOVERED' then raise exception 'injected recovery audit failure'; end if;
                return new; end $$
                """);
            admin.execute("create trigger s02_recovery_audit_failure before insert on audit_event for each row execute function s02_recovery_audit_failure()");
            try {
                assertThrows(org.springframework.dao.DataAccessException.class,()->s.relations.recoverRuns());
                assertEquals("RUNNING",admin.queryForObject("select status from audit_run where id=?",String.class,run));
                assertEquals("dead-worker",admin.queryForObject("select lease_owner from audit_run where id=?",String.class,run));
            } finally {
                admin.execute("drop trigger s02_recovery_audit_failure on audit_event");
                admin.execute("drop function s02_recovery_audit_failure()");
            }
            assertEquals(1,s.relations.recoverRuns());
        }
    }

    private org.springframework.mock.web.MockMultipartFile changedFile(
            org.springframework.mock.web.MockMultipartFile file,String from,String to) throws Exception {
        return new org.springframework.mock.web.MockMultipartFile(file.getName(),file.getOriginalFilename(),file.getContentType(),
            new String(file.getBytes(),java.nio.charset.StandardCharsets.UTF_8).replace(from,to).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    private Map<String,Object> confirm(Scope s,org.springframework.mock.web.MockMultipartFile warehouse,
            org.springframework.mock.web.MockMultipartFile bills){
        String hash=String.valueOf(s.importer.preview("TEST","C-RUN",warehouse,bills).get("hash"));
        return s.importer.confirm("S02 source guard","TEST","C-RUN",warehouse,bills,hash);
    }
    private void assertSourceConflict(Throwable failure){
        for(Throwable cause=failure;cause!=null;cause=cause.getCause())
            if(cause instanceof java.sql.SQLException sql&&"P0206".equals(sql.getSQLState()))return;
        fail("expected source consistency SQLSTATE P0206, received "+failure,failure);
    }

    @Test void queuedRunRejectsCrossInputRevisionAndRollsBackWholeImport() throws Exception {
        try(var s=scope("mqsource","mq_source")) {
            UUID input=input(s,"mq_source");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            UUID queued=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            int datasets=admin.queryForObject("select count(*) from dataset where space=?",Integer.class,t.tenant());
            var bills=changedFile(bills(2),"6960","7060");
            assertSourceConflict(assertThrows(RuntimeException.class,()->confirm(s,warehouse(2),bills)));
            assertEquals(datasets,admin.queryForObject("select count(*) from dataset where space=?",Integer.class,t.tenant()));
            assertEquals(2,admin.queryForObject("select count(*) from charge_revision where space=?",Integer.class,t.tenant()));
            assertEquals("QUEUED",admin.queryForObject("select status from audit_run where id=?",String.class,queued));
            s.importer.cancel(queued);
            UUID revised=(UUID)confirm(s,warehouse(2),bills).get("id");
            assertNotEquals(input,revised);
            assertEquals(4,admin.queryForObject("select count(*) from charge_revision where space=?",Integer.class,t.tenant()));
        }
    }

    @Test void independentShipmentsCanRunWhileAnotherInputIsQueued() throws Exception {
        try(var s=scope("mqindependent","mq_independent")) {
            UUID input=input(s,"mq_independent");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            UUID queued=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            var warehouse=changedFile(warehouse(2),"CN","ZZ");
            var bills=changedFile(changedFile(bills(2),"CN","ZZ"),"OCT1","INDEPENDENT");
            UUID other=(UUID)confirm(s,warehouse,bills).get("run");
            assertEquals("COMPLETED",admin.queryForObject("select status from audit_run where id=?",String.class,other));
            assertEquals("QUEUED",admin.queryForObject("select status from audit_run where id=?",String.class,queued));
        }
    }

    @Test void manifestRejectsChangedDependencyAfterFailedRunWithoutPublishing() throws Exception {
        try(var s=scope("mqchanged","mq_changed")) {
            UUID input=input(s,"mq_changed");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            UUID previous=admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input);
            UUID failed=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            admin.update("update audit_run set status='FAILED' where id=?",failed);
            confirm(s,warehouse(2),changedFile(bills(2),"6960","7060"));
            assertTrue(assertThrows(IllegalArgumentException.class,()->s.importer.resume(failed)).getMessage().contains("计算依赖已变化"));
            assertEquals(previous,admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input));
            assertEquals("FAILED",admin.queryForObject("select status from audit_run where id=?",String.class,failed));
        }
    }

    @Test void contractWithdrawalIsBlockedAndManifestCannotBeRewritten() throws Exception {
        try(var s=scope("mqcontract","mq_contract")) {
            UUID input=input(s,"mq_contract");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            UUID queued=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            assertThrows(org.springframework.dao.DataAccessException.class,()->s.relations.inWrite(t,()->s.jdbc.update(
                "update tariff_version set status='WITHDRAWN',withdrawn_by=?,withdrawn_at=now() where space=? and status='PUBLISHED'",t.actor(),t.tenant())));
            assertEquals("PUBLISHED",admin.queryForObject("select status from tariff_version where space=?",String.class,t.tenant()));
            assertThrows(org.springframework.dao.DataAccessException.class,()->s.relations.inWrite(t,()->s.jdbc.update(
                "update audit_run set input_manifest=jsonb_set(input_manifest,'{digest}',to_jsonb(repeat('0',64))) where space=? and id=?",t.tenant(),queued)));
            s.importer.cancel(queued);
            assertEquals(1,s.relations.inWrite(t,()->s.jdbc.update(
                "update tariff_version set status='WITHDRAWN',withdrawn_by=?,withdrawn_at=now() where space=? and status='PUBLISHED'",t.actor(),t.tenant())));
        }
    }

    @Test void downgradedActorCannotExecuteQueuedRunAndSystemFailureIsAudited() throws Exception {
        try(var s=scope("mqauth","mq_auth")) {
            UUID input=input(s,"mq_auth");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            UUID queued=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            assertEquals(t.actor(),admin.queryForObject("select request_actor from audit_run where id=?",String.class,queued));
            admin.update("update app_user set role='VIEWER' where username=?",t.actor());
            assertThrows(org.springframework.security.access.AccessDeniedException.class,()->s.importer.executeRun(t,input,queued));
            assertEquals("FAILED",admin.queryForObject("select status from audit_run where id=?",String.class,queued));
            assertTrue(admin.queryForObject("select error from audit_run where id=?",String.class,queued).startsWith("AUTHORIZATION_REVOKED"));
            assertEquals(0,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,queued));
            assertEquals("system",admin.queryForObject("select actor from audit_event where resource_id=? and action='PARCEL_RELATION_AUTHORIZATION_REVOKED'",String.class,queued.toString()));
            assertEquals(t.actor(),SecurityContextHolder.getContext().getAuthentication().getName(),"system recovery restores the caller thread");
        }
    }

    @Test void revokedDuringChunkRollsBackChunkAndCannotPublish() throws Exception {
        try(var s=scope("mqmidrevoke","mq_midrevoke")) {
            UUID input=input(s,"mq_midrevoke");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            UUID previous=admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input);
            UUID queued=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            var revoked=new ParcelRelationImportService(s.relations,s.access,s.alerts){
                @Override int rateChunk(com.example.freightaudit.security.TenantContext tenant,UUID run,UUID revision,int offset,int limit){
                    int rated=super.rateChunk(tenant,run,revision,offset,limit);
                    admin.update("update app_user set enabled=false where username=?",tenant.actor());
                    return rated;
                }
            };
            assertThrows(org.springframework.security.access.AccessDeniedException.class,()->revoked.executeRun(t,input,queued));
            assertEquals("FAILED",admin.queryForObject("select status from audit_run where id=?",String.class,queued));
            assertEquals(0,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,queued));
            assertEquals(0,admin.queryForObject("select chunk_offset from audit_run where id=?",Integer.class,queued));
            assertEquals(previous,admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input));
        }
    }

    @Test void unassignedAdjustmentReferenceAndLaterSourceRevisionAreBothProtected() throws Exception {
        try(var s=scope("mqreference","mq_reference")) {
            UUID input=input(s,"mq_reference");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            UUID queued=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            var warehouse=changedFile(warehouse(1),"CN","ZZ");
            var bills=new org.springframework.mock.web.MockMultipartFile("bills","adjustments.csv","text/csv",
                (ParcelRelationImportService.BILLS_HEADER+"\nADJ,ADJ1,MISSING,SUPPLEMENT:OCT1/L000000,0,100\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertSourceConflict(assertThrows(RuntimeException.class,()->confirm(s,warehouse,bills)));
            assertEquals(0,admin.queryForObject("select count(*) from charge_adjustment where space=?",Integer.class,t.tenant()));
            s.importer.cancel(queued);
            confirm(s,warehouse,bills);
            assertEquals(1,admin.queryForObject("select count(*) from charge_adjustment where space=? and shipment_id is null",Integer.class,t.tenant()));
            UUID next=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            assertSourceConflict(assertThrows(RuntimeException.class,()->confirm(s,warehouse,changedFile(bills,",100",",200"))));
            assertEquals("QUEUED",admin.queryForObject("select status from audit_run where id=?",String.class,next));
            assertEquals(1,admin.queryForObject("select count(*) from charge_revision where space=? and line_kind='SUPPLEMENT'",Integer.class,t.tenant()));
        }
    }

    @Test void missingLegacyManifestIsRejectedWithoutUpgradingCheckpointInPlace() throws Exception {
        try(var s=scope("mqlegacy","mq_legacy")) {
            UUID input=input(s,"mq_legacy");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            var old=admin.queryForMap("select * from audit_run where input_revision_id=?",input);
            UUID legacy=s.relations.inWrite(t,()->s.relations.startRun(t,(UUID)old.get("dataset_id"),input,t.actor(),
                java.time.LocalDate.of(2026,12,17),old.get("input_digest").toString(),ParcelRelationImportService.IMPLEMENTATION,2,"RECALCULATE"));
            assertTrue(assertThrows(IllegalArgumentException.class,()->s.importer.resume(legacy)).getMessage().contains("缺少完整输入清单"));
            assertNull(admin.queryForObject("select input_manifest from audit_run where id=?",Object.class,legacy));
            assertEquals(0,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,legacy));
        }
    }

    @Test void sourceConflictHasExplicit409ChineseResponseAtTheImportEntry() throws Exception {
        try(var s=scope("mqhttp","mq_http")) {
            UUID input=input(s,"mq_http");var t=s.access.current();
            s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            var warehouse=warehouse(2);var bills=changedFile(bills(2),"6960","7060");
            String hash=String.valueOf(s.importer.preview("TEST","C-RUN",warehouse,bills).get("hash"));
            var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders
                .standaloneSetup(new com.example.freightaudit.web.ParcelRelations(s.importer))
                .setControllerAdvice(new com.example.freightaudit.web.ErrorAdvice()).build();
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/relations/import")
                .file(warehouse).file(bills).param("carrier","TEST").param("contract","C-RUN")
                .param("name","source conflict").param("confirmation",hash).accept(org.springframework.http.MediaType.APPLICATION_JSON))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.detail",
                    org.hamcrest.Matchers.containsString("复算")));
        }
    }

    private int independentRecoveryProcesses(Scope scope) throws Exception {
        var processes=new ArrayList<Process>();
        try {
            for(int i=0;i<2;i++){
                var builder=new ProcessBuilder(java.nio.file.Path.of(System.getProperty("java.home"),"bin","java").toString(),
                    "-cp",System.getProperty("surefire.test.class.path",System.getProperty("java.class.path")),
                    ReconciliationRecoveryProbe.class.getName()).redirectErrorStream(true);
                builder.environment().put("S02_TEST_JDBC_URL",scope.runtime.getJdbcUrl());
                builder.environment().put("S02_TEST_DB_USER",scope.role);
                builder.environment().put("S02_TEST_DB_PASSWORD",scope.runtime.getPassword());
                processes.add(builder.start());
            }
            int count=0;
            for(var process:processes){
                assertTrue(process.waitFor(30,java.util.concurrent.TimeUnit.SECONDS),"recovery subprocess timed out");
                String output=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                assertEquals(0,process.exitValue(),output);
                var match=java.util.regex.Pattern.compile("S02_RECOVERED=(\\d+)").matcher(output);
                assertTrue(match.find(),output);count+=Integer.parseInt(match.group(1));
            }
            return count;
        } finally {for(var process:processes)if(process.isAlive())process.destroyForcibly();}
    }

    @Test void twoIndependentJvmRecoveriesPreserveLiveLeaseAndResolveExpiredCancelOnce() throws Exception {
        try(var s=scope("mqprocess","mq_process")) {
            UUID input=input(s,"mq_process");var t=s.access.current();var admin=new JdbcTemplate(s.owner);
            UUID run=s.relations.inWrite(t,()->s.importer.prepareRun(t,input));
            s.relations.claim(t,run,"live-process",600);s.importer.cancel(run);
            assertEquals(0,independentRecoveryProcesses(s));
            assertEquals("RUNNING",admin.queryForObject("select status from audit_run where id=?",String.class,run));
            admin.update("update audit_run set lease_expires_at=clock_timestamp()-interval '1 second' where id=?",run);
            assertEquals(1,independentRecoveryProcesses(s));
            assertEquals("CANCELLED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
            assertEquals(1,admin.queryForObject("select count(*) from audit_event where resource_id=? and action='RUN_RECOVERED'",Integer.class,run.toString()));
        }
    }

    @Test void parallelWorkerThreadsRevalidateAndBindEachDatabaseActorThenClearContext() throws Exception {
        try(var s=scope("mqthreads","mq_threads_a","mq_threads_b")) {
            UUID a=input(s,"mq_threads_a");var ta=s.access.current();
            UUID ra=s.relations.inWrite(ta,()->s.importer.prepareRun(ta,a));
            UUID b=input(s,"mq_threads_b");var tb=s.access.current();
            UUID rb=s.relations.inWrite(tb,()->s.importer.prepareRun(tb,b));
            SecurityContextHolder.clearContext();
            try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
                var first=pool.submit(()->{
                    var worker=s.access.worker(ta.tenant(),ta.actor(),ta.organizationRole());
                    s.relations.inRead(worker,()->{
                        assertEquals(ta.actor(),s.jdbc.queryForObject("select current_setting('audit.actor')",String.class));
                        assertEquals(ta.tenant(),s.jdbc.queryForObject("select current_setting('audit.tenant')",String.class));
                        return null;
                    });
                    s.importer.executeRun(worker,a,ra);
                    assertEquals(0,s.jdbc.queryForObject("select count(*) from audit_run",Integer.class));
                    assertNull(SecurityContextHolder.getContext().getAuthentication());
                    return true;
                });
                var second=pool.submit(()->{
                    var worker=s.access.worker(tb.tenant(),tb.actor(),tb.organizationRole());
                    s.relations.inRead(worker,()->{
                        assertEquals(tb.actor(),s.jdbc.queryForObject("select current_setting('audit.actor')",String.class));
                        assertEquals(tb.tenant(),s.jdbc.queryForObject("select current_setting('audit.tenant')",String.class));
                        return null;
                    });
                    s.importer.executeRun(worker,b,rb);
                    assertEquals(0,s.jdbc.queryForObject("select count(*) from audit_run",Integer.class));
                    assertNull(SecurityContextHolder.getContext().getAuthentication());
                    return true;
                });
                assertTrue(first.get(30,java.util.concurrent.TimeUnit.SECONDS));
                assertTrue(second.get(30,java.util.concurrent.TimeUnit.SECONDS));
            }
        }
    }

    @Test void manifestDigestIsCanonicalAcrossDatabaseSessionTimeZones() throws Exception {
        try(var s=scope("mqtimezone","mq_timezone")) {
            UUID input=input(s,"mq_timezone");var t=s.access.current();
            String utc=s.relations.inRead(t,()->{
                s.jdbc.queryForObject("select set_config('TimeZone','UTC',true)",String.class);
                return s.jdbc.queryForObject("select audit_reconciliation_manifest(?,?)->>'digest'",String.class,t.tenant(),input);
            });
            String losAngeles=s.relations.inRead(t,()->{
                s.jdbc.queryForObject("select set_config('TimeZone','America/Los_Angeles',true)",String.class);
                String digest=s.jdbc.queryForObject("select audit_reconciliation_manifest(?,?)->>'digest'",String.class,t.tenant(),input);
                assertEquals("America/Los_Angeles",s.jdbc.queryForObject("select current_setting('TimeZone')",String.class));
                return digest;
            });
            assertEquals(utc,losAngeles,"identical source revisions must not depend on a JVM/database session time zone");
        }
    }
}
