package com.example.freightaudit.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static com.example.freightaudit.ingestion.ReconciliationRabbitConfiguration.*;
import com.example.freightaudit.Json;
import com.example.freightaudit.contract.ContractTerms;
import com.example.freightaudit.ingestion.*;
import com.example.freightaudit.reconciliation.*;
import com.zaxxer.hikari.*;
import java.time.LocalDate;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.core.*;
import org.springframework.amqp.rabbit.connection.*;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.testcontainers.containers.*;
import org.testcontainers.containers.wait.strategy.Wait;

@SpringBootTest(properties={"audit.identity.mode=embedded","spring.flyway.enabled=false","spring.batch.jdbc.initialize-schema=never","audit.model-key=",
    "audit.schedule.enabled=false","management.tracing.export.otlp.enabled=false","audit.reconciliation.mode=rabbit",
    "audit.reconciliation.publish-ms=3600000","audit.reconciliation.reconcile-ms=3600000"})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ReconciliationRabbitHttpTest {
    static PostgreSQLContainer<?> pg;
    static GenericContainer<?> broker;
    static HikariDataSource owner;
    static JdbcTemplate admin;
    static String brokerPassword=UUID.randomUUID().toString();
    @Autowired WebApplicationContext application;
    @Autowired ReconciliationRabbitTransport transport;
    @Autowired ReconciliationOutboxRepository outbox;
    @Autowired RabbitTemplate rabbit;
    @Autowired SimpleMessageListenerContainer consumer;
    @Autowired ParcelRelationRepository relations;
    @Autowired TenantAccess access;
    @Autowired TenantTransactions transactions;
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) throws Exception {
        pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("rabbit_http");pg.start();
        broker=new GenericContainer<>("rabbitmq:4.4.2-alpine").withEnv("RABBITMQ_DEFAULT_USER","s02_test")
            .withEnv("RABBITMQ_DEFAULT_PASS",brokerPassword).withExposedPorts(5672)
            .waitingFor(Wait.forLogMessage(".*Server startup complete.*",1));broker.start();
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(pg.getUsername());config.setPassword(pg.getPassword());
        owner=new HikariDataSource(config);admin=new JdbcTemplate(owner);
        Flyway.configure().dataSource(owner).load().migrate();
        new ResourceDatabasePopulator(new ClassPathResource("org/springframework/batch/core/schema-postgresql.sql")).execute(owner);
        String password=UUID.randomUUID().toString();
        new RuntimeDatabaseProvisioner().grantRuntime(admin,true,"rabbit_runtime",password).run(new DefaultApplicationArguments());
        com.example.freightaudit.support.IdentityFunctionGrants.grant(admin,"rabbit_runtime");
        properties.add("spring.datasource.url",pg::getJdbcUrl);properties.add("spring.datasource.username",()->"rabbit_runtime");properties.add("spring.datasource.password",()->password);
        properties.add("spring.rabbitmq.host",broker::getHost);properties.add("spring.rabbitmq.port",()->broker.getMappedPort(5672));
        properties.add("spring.rabbitmq.username",()->"s02_test");properties.add("spring.rabbitmq.password",()->brokerPassword);
    }
    @AfterAll static void close(){if(owner!=null)owner.close();if(pg!=null)pg.stop();if(broker!=null)broker.stop();}
    @BeforeEach void previousScenarioMustSettle() throws Exception {waitQueueEmpty();}
    @Test @Order(1) void actualBrokerDeliversAtomicHttpIntentAndDuplicateCompletionIsNoop() throws Exception {
        UUID run=submit("rabbit_owner");
        var row=admin.queryForMap("select o.*,d.state from reconciliation_outbox o join reconciliation_dispatch d on d.space=o.space and d.id=o.dispatch_id where o.run_id=?",run);
        assertEquals("PENDING",row.get("status"));assertEquals("READY",row.get("state"));
        assertEquals(0,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,run));
        transport.publish();await(run,"DONE");
        assertEquals("SENT",admin.queryForObject("select status from reconciliation_outbox where run_id=?",String.class,run));
        String digest=digest(run,"rabbit_owner");
        long token=admin.queryForObject("select fencing_token from audit_run where id=?",Long.class,run);
        var m=new ReconciliationMessage((UUID)row.get("event_id"),(UUID)row.get("dispatch_id"),run,1,1);
        send(m.bytes(),EXCHANGE,KEY);send(m.bytes(),EXCHANGE,KEY);
        waitQueueEmpty();
        assertEquals(digest,digest(run,"rabbit_owner"));
        assertEquals(token,admin.queryForObject("select fencing_token from audit_run where id=?",Long.class,run));
        assertEquals(1,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,run));
        assertEquals(1,admin.queryForObject("select attempts from reconciliation_dispatch where run_id=?",Integer.class,run));
        assertEquals(false,admin.queryForObject("select rolsuper or rolbypassrls from pg_roles where rolname='rabbit_runtime'",Boolean.class));
    }
    @Test @Order(2) void mandatoryReturnDoesNotMarkSentAndExpiredPublisherReusesEventId() throws Exception {
        consumer.stop();
        try{
            UUID run=submit("rabbit_return");
            var p=outbox.claim("publisher-test-one");assertNotNull(p);assertEquals(run,p.message().runId());
            var correlation=new CorrelationData(UUID.randomUUID().toString());
            rabbit.send(EXCHANGE,"unbound.test.route",new Message(p.message().bytes(),new MessageProperties()),correlation);
            var ack=correlation.getFuture().get(5,java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(ack.isAck());assertNotNull(correlation.getReturned(),"broker confirms unroutable publications too");
            outbox.published(p,"publisher-test-one",ack.isAck()&&correlation.getReturned()==null,"MANDATORY_RETURN");
            assertEquals("PENDING",admin.queryForObject("select status from reconciliation_outbox where run_id=?",String.class,run));
            admin.update("update reconciliation_outbox set next_attempt_at=now() where run_id=?",run);
            var pending=outbox.claim("publisher-test-two");assertEquals(p.message().eventId(),pending.message().eventId());
            send(pending.message().bytes(),EXCHANGE,KEY); // Real confirm, then simulated publisher death before SENT.
            assertEquals("SENDING",admin.queryForObject("select status from reconciliation_outbox where run_id=?",String.class,run));
            admin.update("update reconciliation_outbox set lease_until=clock_timestamp()-interval '1 second' where run_id=?",run);
            transport.publish();
            assertEquals(p.message().eventId(),admin.queryForObject("select event_id from reconciliation_outbox where run_id=?",UUID.class,run));
        }finally{consumer.start();}
        waitQueueEmpty();
        assertEquals(1,admin.queryForObject("select attempts from reconciliation_dispatch where space='user:rabbit_return'",Integer.class));
    }
    @Test @Order(3) void malformedMessagesAreSanitizedBeforeDurableDlqAndCannotImpersonateTenant() throws Exception {
        send("{\"password\":\"synthetic-do-not-retain\",\"space\":\"user:rabbit_owner\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8),EXCHANGE,KEY);
        Message rejected=receiveDlq();
        assertEquals("{\"reason\":\"INVALID_ENVELOPE\"}",new String(rejected.getBody(),java.nio.charset.StandardCharsets.UTF_8));
        assertNull(rejected.getMessageProperties().getHeaders().get("password"));
        send(new ReconciliationMessage(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),1,1).bytes(),EXCHANGE,KEY);
        assertEquals("UNKNOWN_OR_MISMATCHED_EVENT",Json.parse(new String(receiveDlq().getBody(),java.nio.charset.StandardCharsets.UTF_8)).path("reason").asText());
        assertEquals(2,admin.queryForObject("select count(*) from charge_assessment",Integer.class));
    }
    @Test @Order(4) void brokerUnavailablePreservesCommittedIntentThenRecoversWithoutDbExecution() throws Exception {
        consumer.stop();
        try{
            assertEquals(0,broker.execInContainer("rabbitmqctl","stop_app").getExitCode());
            UUID run=submit("rabbit_outage");transport.publish();
            assertEquals("QUEUED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
            assertEquals("PENDING",admin.queryForObject("select status from reconciliation_outbox where run_id=?",String.class,run));
            application.getBean(ReconciliationDispatchWorker.class).poll();
            assertEquals(0,admin.queryForObject("select attempts from reconciliation_dispatch where run_id=?",Integer.class,run));
            assertEquals(0,broker.execInContainer("rabbitmqctl","start_app").getExitCode());
            admin.update("update reconciliation_outbox set next_attempt_at=now() where run_id=?",run);
            transport.publish();consumer.start();await(run,"DONE");
            assertEquals("COMPLETED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
        }finally{consumer.start();}
    }
    @Test @Order(5) void actualBrokerNackKeepsOutboxPendingEvenWhenAnotherBoundQueueAccepted() throws Exception {
        consumer.stop();var brokerAdmin=new RabbitAdmin(rabbit);
        String rejectQueue="s02.test.reject-publish";
        try{
            brokerAdmin.declareQueue(QueueBuilder.durable(rejectQueue).withArgument("x-max-length",1).withArgument("x-overflow","reject-publish").build());
            brokerAdmin.declareBinding(new Binding(rejectQueue,Binding.DestinationType.QUEUE,EXCHANGE,KEY,Map.of()));
            send("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8),"",rejectQueue);
            UUID run=submit("rabbit_nack");transport.publish();
            assertEquals("PENDING",admin.queryForObject("select status from reconciliation_outbox where run_id=?",String.class,run));
            assertEquals(1,admin.queryForObject("select attempts from reconciliation_outbox where run_id=?",Integer.class,run));
            assertEquals("CONFIRM_OR_ROUTING_FAILED",admin.queryForObject("select last_error_code from reconciliation_outbox where run_id=?",String.class,run));
            brokerAdmin.deleteQueue(rejectQueue);
            admin.update("update reconciliation_outbox set next_attempt_at=now() where run_id=?",run);
            transport.publish();consumer.start();await(run,"DONE");
            assertEquals(1,admin.queryForObject("select attempts from reconciliation_dispatch where run_id=?",Integer.class,run));
        }finally{brokerAdmin.deleteQueue(rejectQueue);consumer.start();}
    }
    @Test @Order(6) void publisherExhaustionIsVisibleAndOnlyAuthorizedResumeCreatesFreshGeneration() throws Exception {
        UUID run=submit("rabbit_dead");
        admin.update("update reconciliation_outbox set attempts=10 where run_id=?",run);
        transport.publish();transport.publish();
        assertEquals("DEAD",admin.queryForObject("select status from reconciliation_outbox where run_id=?",String.class,run));
        assertTrue(admin.queryForObject("select error from audit_run where id=?",String.class,run).contains("手工继续"));
        assertEquals(1,admin.queryForObject("select count(*) from audit_event where action='RECONCILIATION_OUTBOX_DEAD' and resource_id=?",Integer.class,run.toString()));
        var dead=admin.queryForMap("select * from reconciliation_outbox where run_id=?",run);
        send(new ReconciliationMessage((UUID)dead.get("event_id"),(UUID)dead.get("dispatch_id"),run,1,1).bytes(),EXCHANGE,KEY);
        waitQueueEmpty();
        assertEquals(0,admin.queryForObject("select attempts from reconciliation_dispatch where run_id=?",Integer.class,run),"DEAD transport cannot automatically start a pending business run");
        var mvc=MockMvcBuilders.webAppContextSetup(application).apply(springSecurity()).build();
        mvc.perform(post("/api/relations/runs/"+run+"/resume").with(user("rabbit_owner").roles("OWNER")).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(post("/api/relations/runs/"+run+"/resume").with(user("rabbit_dead").roles("OWNER")).with(csrf())).andExpect(status().isAccepted());
        transport.publish();
        for(int i=0;i<600;i++){
            if(admin.queryForObject("select count(*) from reconciliation_dispatch where run_id=? and generation=2 and state='DONE'",Integer.class,run)==1)break;
            Thread.sleep(50);
        }
        assertEquals(1,admin.queryForObject("select count(*) from reconciliation_dispatch where run_id=? and generation=2 and state='DONE'",Integer.class,run));
        assertEquals(0,admin.queryForObject("select count(*) from audit_alert where space='user:rabbit_dead' and state<>'RESOLVED'",Integer.class));
    }
    @Test @Order(7) void backlogIsNotReplayedButMissingDeliveryIsReconciledWithoutChangingEventId() throws Exception {
        waitQueueEmpty();
        consumer.stop();UUID run;
        try{
            run=submit("rabbit_repair");transport.publish();
            UUID event=admin.queryForObject("select event_id from reconciliation_outbox where run_id=?",UUID.class,run);
            admin.update("update reconciliation_outbox set sent_at=clock_timestamp()-interval '16 minutes' where run_id=?",run);
            transport.reconcileDeliveries();
            assertEquals(0,admin.queryForObject("select recovery_count from reconciliation_outbox where run_id=?",Integer.class,run));
            assertEquals(1,admin.queryForObject("select count(*) from audit_alert where space='user:rabbit_repair' and code='RUN_QUEUE_DELAYED'",Integer.class));
            var lost=rabbit.receive(QUEUE);assertNotNull(lost);
            assertEquals(event,ReconciliationMessage.parse(lost.getBody()).eventId());
            assertEquals(0,new RabbitAdmin(rabbit).getQueueInfo(QUEUE).getMessageCount());
            transport.reconcileDeliveries();
            transport.publish();
            assertEquals(event,admin.queryForObject("select event_id from reconciliation_outbox where run_id=?",UUID.class,run));
            assertEquals(1,admin.queryForObject("select recovery_count from reconciliation_outbox where run_id=?",Integer.class,run));
        }finally{consumer.start();}
        await(run,"DONE");
        assertEquals(1,admin.queryForObject("select attempts from reconciliation_dispatch where run_id=?",Integer.class,run));
    }
    @Test @Order(8) void actualPausedBrokerTimesOutConfirmationWithoutHoldingDatabaseTransaction() throws Exception {
        consumer.stop();UUID run=submit("rabbit_timeout");
        var docker=org.testcontainers.DockerClientFactory.instance().client();
        docker.pauseContainerCmd(broker.getContainerId()).exec();
        try(var executor=java.util.concurrent.Executors.newSingleThreadExecutor()){
            var publishing=executor.submit(transport::publish);
            for(int i=0;i<100;i++){
                if("SENDING".equals(admin.queryForObject("select status from reconciliation_outbox where run_id=?",String.class,run)))break;
                Thread.sleep(20);
            }
            assertEquals("SENDING",admin.queryForObject("select status from reconciliation_outbox where run_id=?",String.class,run));
            assertEquals(0,admin.queryForObject("select count(*) from pg_stat_activity where usename='rabbit_runtime' and state='idle in transaction'",Integer.class));
            publishing.get(12,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("PENDING",admin.queryForObject("select status from reconciliation_outbox where run_id=?",String.class,run));
            assertEquals(0,admin.queryForObject("select attempts from reconciliation_dispatch where run_id=?",Integer.class,run));
        }finally{docker.unpauseContainerCmd(broker.getContainerId()).exec();consumer.start();}
        // The timed-out publication may have reached the queue. Retrying the same event is safe.
        admin.update("update reconciliation_outbox set next_attempt_at=now() where run_id=?",run);
        transport.publish();await(run,"DONE");
        assertEquals(1,admin.queryForObject("select attempts from reconciliation_dispatch where run_id=?",Integer.class,run));
    }
    @Test @Order(9) void outboxInsertFailureRollsBackActualHttpSourceDispatchAndOriginalBytes() throws Exception {
        String name="rabbit_atomic";seed(name);
        var mvc=MockMvcBuilders.webAppContextSetup(application).apply(springSecurity()).build();
        var hash=Json.parse(mvc.perform(form("preview").with(user(name).roles("OWNER")).with(csrf())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("hash").asText();
        admin.execute("""
            create function test_outbox_atomic_failure() returns trigger language plpgsql as $$
            begin
             if new.space='user:rabbit_atomic' then raise exception 'synthetic outbox insert failure'; end if;
             return new;
            end $$;
            create trigger test_outbox_atomic_failure before insert on reconciliation_outbox
             for each row execute function test_outbox_atomic_failure();
            """);
        try{
            var failure=assertThrows(jakarta.servlet.ServletException.class,()->mvc.perform(form("import").param("name","synthetic rollback")
                .param("confirmation",hash).with(user(name).roles("OWNER")).with(csrf())));
            assertTrue(failure.getCause() instanceof org.springframework.dao.DataAccessException);
            for(String table:List.of("dataset","parcel_input_revision","parcel_shipment","parcel_shipment_revision",
                "carrier_statement","charge_line","charge_revision","source_document","audit_run","reconciliation_dispatch","reconciliation_outbox"))
                assertEquals(0,admin.queryForObject("select count(*) from "+table+" where space=?",Integer.class,"user:"+name),table);
        }finally{
            admin.execute("drop trigger test_outbox_atomic_failure on reconciliation_outbox");admin.execute("drop function test_outbox_atomic_failure()");
        }
    }
    private static void seed(String name){
        String space="user:"+name;
        admin.update("insert into app_user(username,password_hash,role,space) values(?,'unused','OWNER',?)",name,space);
        var terms=new ContractTerms("TEST","C-RABBIT",ContractTerms.ROUTE,ContractTerms.SERVICE,ContractTerms.CURRENCY,
            LocalDate.of(2026,1,1),LocalDate.of(2026,12,31),5000,ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,
            500,100,5600,400,true,"synthetic remote evidence",1200,800,ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED,ContractTerms.ROUNDING,null);
        admin.update("insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,published_at,published_by) values(?,?,'TEST','C-RABBIT',date '2026-01-01',date '2026-12-31',5000,?::jsonb,?,'PUBLISHED',now(),?)",UUID.randomUUID(),space,Json.write(terms.toJson()),name,name);
    }
    @Test @Order(10) void latePublishExhaustionDoesNotRaiseUnresolvedFailureForAlreadyCompletedBusiness() throws Exception {
        UUID run=admin.queryForObject("select id from audit_run where space='user:rabbit_owner'",UUID.class);
        assertEquals("COMPLETED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
        // A confirm may be lost after the consumer's completion transaction committed.
        admin.update("update reconciliation_outbox set status='PENDING',attempts=10 where run_id=?",run);
        transport.publish();
        assertEquals(0,admin.queryForObject("select count(*) from audit_alert where space='user:rabbit_owner' and code='RUN_OUTBOX_DEAD' and state<>'RESOLVED'",Integer.class));
        assertEquals("COMPLETED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
        assertEquals(1,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,run));
        long quarantined=new RabbitAdmin(rabbit).getQueueInfo(DLQ).getMessageCount();
        var event=admin.queryForMap("select * from reconciliation_outbox where run_id=?",run);
        send(new ReconciliationMessage((UUID)event.get("event_id"),(UUID)event.get("dispatch_id"),run,1,1).bytes(),EXCHANGE,KEY);
        waitQueueEmpty();
        assertEquals(quarantined,new RabbitAdmin(rabbit).getQueueInfo(DLQ).getMessageCount(),
            "a legitimate completed duplicate must ACK even if transport retries exhausted later");
    }
    private UUID submit(String name) throws Exception {
        seed(name);
        var mvc=MockMvcBuilders.webAppContextSetup(application).apply(springSecurity()).build();
        var hash=Json.parse(mvc.perform(form("preview").with(user(name).roles("OWNER")).with(csrf())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("hash").asText();
        return UUID.fromString(Json.parse(mvc.perform(form("import").param("name","synthetic rabbit fixture").param("confirmation",hash).with(user(name).roles("OWNER")).with(csrf()))
            .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString()).path("run").asText());
    }
    @Test @Order(11) void productionPublisherDoesNotMarkSentWhenRealBindingIsMissing() throws Exception {
        consumer.stop();var brokerAdmin=new RabbitAdmin(rabbit);
        var binding=new Binding(QUEUE,Binding.DestinationType.QUEUE,EXCHANGE,KEY,Map.of());
        UUID run;
        try{
            run=submit("rabbit_production_return");
            brokerAdmin.removeBinding(binding);
            transport.publish();
            assertEquals("PENDING",admin.queryForObject("select status from reconciliation_outbox where run_id=?",String.class,run));
            assertEquals("CONFIRM_OR_ROUTING_FAILED",admin.queryForObject("select last_error_code from reconciliation_outbox where run_id=?",String.class,run));
            assertEquals(1,admin.queryForObject("select attempts from reconciliation_outbox where run_id=?",Integer.class,run));
            assertEquals(0,admin.queryForObject("select attempts from reconciliation_dispatch where run_id=?",Integer.class,run));
        }finally{brokerAdmin.declareBinding(binding);consumer.start();}
        await(run,"DONE");
        assertEquals("COMPLETED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
    }
    private static org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder form(String action){
        return multipart("/api/relations/"+action)
            .file(new MockMultipartFile("warehouse","warehouse.csv","text/csv",(ParcelRelationImportService.WAREHOUSE_HEADER+"\nRAB1,2026-10-15,500,10,10,10,否,否\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            .file(new MockMultipartFile("bills","bills.csv","text/csv",(ParcelRelationImportService.BILLS_HEADER+"\nOCT1,L1,RAB1,BASE,500,6960\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            .param("carrier","TEST").param("contract","C-RABBIT");
    }
    private void send(byte[] body,String exchange,String key) throws Exception {
        var p=new MessageProperties();p.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        var c=new CorrelationData(UUID.randomUUID().toString());rabbit.send(exchange,key,new Message(body,p),c);
        assertTrue(c.getFuture().get(5,java.util.concurrent.TimeUnit.SECONDS).isAck());assertNull(c.getReturned());
    }
    private Message receiveDlq() throws Exception {
        for(int i=0;i<200;i++){var m=rabbit.receive(DLQ);if(m!=null)return m;Thread.sleep(50);}throw new AssertionError("no durable sanitized DLQ record");
    }
    private void waitQueueEmpty() throws Exception {
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        while(System.nanoTime()<deadline){
            transport.publish();
            if(admin.queryForObject("select count(*) from reconciliation_dispatch where state='CLAIMED'",Integer.class)==0
                &&admin.queryForObject("select count(*) from reconciliation_outbox where status in ('PENDING','SENDING')",Integer.class)==0
                &&new RabbitAdmin(rabbit).getQueueInfo(QUEUE).getMessageCount()==0){
                var pending=broker.execInContainer("rabbitmqctl","-q","list_queues","name","messages_ready","messages_unacknowledged");
                assertEquals(0,pending.getExitCode());
                if(pending.getStdout().lines().anyMatch(line->line.equals(QUEUE+"\t0\t0")))return;
            }
            Thread.sleep(100);
        }
        fail("publisher retries and broker ready/unacked deliveries did not settle");
    }
    private void await(UUID run,String state) throws Exception {
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        while(System.nanoTime()<deadline){
            // Automatic publisher is deliberately spaced one hour apart in this fixture.
            // Drive the real poll, retaining the database's actual backoff deadlines.
            transport.publish();
            if(state.equals(admin.queryForObject("select state from reconciliation_dispatch where run_id=?",String.class,run)))return;
            Thread.sleep(50);
        }
        fail("dispatch did not reach "+state+": "+admin.queryForMap("select * from reconciliation_dispatch where run_id=?",run));
    }
    private String digest(UUID run,String actor){
        var tenant=access.worker("user:"+actor,actor,null);
        return transactions.read(tenant,()->relations.resultDigest(tenant,run));
    }
}
