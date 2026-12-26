package com.example.freightaudit.security;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.FreightAuditApplication;
import com.example.freightaudit.contract.DocumentTaskWorker;
import com.example.freightaudit.ingestion.*;
import com.example.freightaudit.reconciliation.*;
import com.zaxxer.hikari.*;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.boot.*;
import org.springframework.boot.builder.SpringApplicationBuilder;

import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.*;
import org.testcontainers.containers.wait.strategy.Wait;

/** S02-D: same JAR role isolation, health DB/scheduling distinction, low-cardinality metrics, V46 aggregate function. */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ReconciliationRoleAndHealthTest {
    static PostgreSQLContainer<?> pg;
    static GenericContainer<?> broker;
    static HikariDataSource owner;
    static JdbcTemplate admin;
    static String runtimePassword=UUID.randomUUID().toString();
    static String brokerPassword=UUID.randomUUID().toString();
    static UUID legacyDataset=UUID.randomUUID(),legacyRun=UUID.randomUUID();
    static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    @BeforeAll static void start() throws Exception {
        pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("role_health");pg.start();
        broker=new GenericContainer<>("rabbitmq:4.4.2-alpine").withEnv("RABBITMQ_DEFAULT_USER","s02_test")
            .withEnv("RABBITMQ_DEFAULT_PASS",brokerPassword).withExposedPorts(5672)
            .waitingFor(Wait.forLogMessage(".*Server startup complete.*",1));broker.start();
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(pg.getUsername());config.setPassword(pg.getPassword());
        owner=new HikariDataSource(config);admin=new JdbcTemplate(owner);
        Flyway.configure().dataSource(owner).load().migrate();
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
            new org.springframework.core.io.ClassPathResource("org/springframework/batch/core/schema-postgresql.sql")).execute(owner);
        new RuntimeDatabaseProvisioner().grantRuntime(admin,true,"role_runtime",runtimePassword).run(new DefaultApplicationArguments());
        admin.update("insert into dataset(id,space,name,kind,sha256,body,created_by) values(?,?,'legacy-ds','SAMPLE',?, '{}'::jsonb,'owner')",
            legacyDataset,"user:legacy",UUID.randomUUID().toString().replace("-","")+"a".repeat(0));
        admin.update("insert into audit_run(id,space,dataset_id,status,rule_version,as_of_date) values(?,?,?,'STARTING','RULES-V1',date '2026-01-01')",
            legacyRun,"user:legacy",legacyDataset);
    }
    @AfterAll static void close(){if(owner!=null)owner.close();if(pg!=null)pg.stop();if(broker!=null)broker.stop();}
    private static Map<String,Object> baseProperties(String role){
        var props=new LinkedHashMap<String,Object>();
        props.put("spring.datasource.url",pg.getJdbcUrl());props.put("spring.datasource.username",pg.getUsername());
        props.put("spring.datasource.password",pg.getPassword());
        props.put("spring.flyway.enabled","false");props.put("spring.batch.jdbc.initialize-schema","never");
        props.put("spring.batch.job.enabled","false");props.put("management.tracing.export.otlp.enabled","false");
        props.put("management.endpoints.web.exposure.include","health,info,prometheus");
        props.put("spring.rabbitmq.host",broker.getHost());props.put("spring.rabbitmq.port",broker.getMappedPort(5672));
        props.put("spring.rabbitmq.username","s02_test");props.put("spring.rabbitmq.password",brokerPassword);
        props.put("audit.role",role);props.put("audit.reconciliation.mode","rabbit");
        props.put("audit.reconciliation.publish-ms","3600000");props.put("audit.reconciliation.reconcile-ms","3600000");
        props.put("audit.reconciliation.poll-ms","3600000");props.put("audit.reconciliation.metrics-ms","3600000");
        props.put("audit.reconciliation.recovery-ms","3600000");props.put("audit.document.poll-ms","3600000");
        props.put("audit.model-key","dummy-key-must-not-enable-worker");props.put("audit.demo.enabled","false");
        props.put("audit.database-allow-owner","true");
        props.put("audit.recover-on-startup","true");props.put("audit.schedule.enabled","true");
        props.put("audit.schedule.cron","0 0 3 * * *");props.put("server.port","0");props.put("server.address","127.0.0.1");
        props.put("spring.main.banner-mode","off");
        return props;
    }
    private static ConfigurableApplicationContext run(String role,WebApplicationType type){
        var app=new SpringApplication(FreightAuditApplication.class);
        app.setWebApplicationType(type);
        var args=baseProperties(role).entrySet().stream().map(e->"--"+e.getKey()+"="+e.getValue()).toArray(String[]::new);
        return app.run(args);
    }
    @Test @Order(1) void workerOnlyProcessHasNoWebNoSeedNoModelNoDocumentOrBatchRecoveryButConsumes() throws Exception {
        ConfigurableApplicationContext worker=null;
        try{
            worker=run("worker",WebApplicationType.NONE);
            assertFalse(worker instanceof org.springframework.web.context.WebApplicationContext,"worker 不得启动 HTTP 服务");
            assertFalse(worker.getBean(DocumentTaskWorker.class).isEnabled(),"worker 关闭原文档任务 worker/recovery/schedule");
            assertFalse(worker.getBean(ReconciliationDispatchWorker.class).isExecutionEnabled());
            var transport=worker.getBean(ReconciliationRabbitTransport.class);
            assertFalse(transport.isPublisherEnabled(),"worker 不承担 outbox publisher");
            var container=worker.getBean(SimpleMessageListenerContainer.class);
            assertTrue(container.isAutoStartup(),"worker 启用复算 consumer");
            long deadline=System.nanoTime()+Duration.ofSeconds(10).toNanos();
            while(!container.isRunning()&&System.nanoTime()<deadline)Thread.sleep(100);
            assertTrue(container.isRunning(),"worker consumer 应连接真实 broker");
            var gateway=worker.getBean(ModelGateway.class);
            assertFalse(gateway.available(),"worker 即使误配模型 key 也不得可用");
            var failure=assertThrows(IllegalStateException.class,()->gateway.generate("x","y","z"));
            assertTrue(failure.getMessage().contains("worker"));
            assertEquals(0,admin.queryForObject("select count(*) from app_user where username='admin'",Integer.class),
                "worker 不得执行用户 seed");
            assertEquals("STARTING",admin.queryForObject("select status from audit_run where id=?",String.class,legacyRun),
                "worker 不得执行 AuditBatch 启动恢复");
        }finally{if(worker!=null)worker.close();}
    }
    @Test @Order(2) void webRolePublishesRunsDocumentTasksSeedsHealthAndDistinguishesDatabaseFromScheduling() throws Exception {
        ConfigurableApplicationContext web=null;
        try{
            web=run("web",WebApplicationType.SERVLET);
            assertTrue(web.getBean(DocumentTaskWorker.class).isEnabled());
            assertFalse(web.getBean(ReconciliationDispatchWorker.class).isExecutionEnabled());
            var transport=web.getBean(ReconciliationRabbitTransport.class);
            assertTrue(transport.isPublisherEnabled());
            var container=web.getBean(SimpleMessageListenerContainer.class);
            assertFalse(container.isAutoStartup(),"web 角色不启动复算 consumer");
            assertEquals(0,admin.queryForObject("select count(*) from app_user where username='admin'",Integer.class),
                "V3-03-D：宿主不再 seed 账号，账号只由 identity 创建");
            assertEquals("FAILED",admin.queryForObject("select status from audit_run where id=?",String.class,legacyRun),
                "web 角色执行 AuditBatch 启动恢复");
            int port=Integer.parseInt(web.getEnvironment().getProperty("local.server.port"));
            var healthy=get(port);
            assertEquals(200,healthy.statusCode());
            assertTrue(healthy.body().contains("\"status\":\"healthy\""));
            assertTrue(healthy.body().contains("\"database\":\"up\""));
            assertTrue(healthy.body().contains("\"scheduling\":\"ready\""));
            assertTrue(healthy.body().contains("\"role\":\"web\""));
            web.getBean(ReconciliationSchedulingState.class).degrade("BROKER_UNAVAILABLE");
            var degraded=get(port);
            assertEquals(200,degraded.statusCode(),"broker 故障只降级调度，不得让 web 健康检查不可用");
            assertTrue(degraded.body().contains("\"status\":\"healthy\""));
            assertTrue(degraded.body().contains("\"scheduling\":\"degraded\""));
            assertTrue(degraded.body().contains("BROKER_UNAVAILABLE"));
            var docker=DockerClientFactory.instance().client();
            docker.pauseContainerCmd(pg.getContainerId()).exec();
            try{
                var down=get(port);
                assertEquals(503,down.statusCode(),"核心数据库不可用必须与调度 degraded 区分");
                assertTrue(down.body().contains("\"status\":\"unhealthy\""));
                assertTrue(down.body().contains("\"database\":\"down\""));
                assertTrue(down.body().contains("\"scheduling\":\"unknown\""));
            }finally{docker.unpauseContainerCmd(pg.getContainerId()).exec();}
            assertEquals(200,get(port).statusCode());
            var metrics=web.getBean(ReconciliationMetrics.class);
            web.getBean(ReconciliationOutboxRepository.class).refreshMetrics(metrics);
            var registry=web.getBean(MeterRegistry.class);
            var names=new HashSet<String>();
            registry.getMeters().forEach(meter->{
                names.add(meter.getId().getName());
                assertTrue(meter.getId().getTags().stream().noneMatch(tag->tag.getKey().equalsIgnoreCase("tenant")||tag.getKey().equalsIgnoreCase("space")),
                    "租户身份不得进入指标标签");
            });
            for(String required:List.of("audit.reconciliation.dispatch","audit.reconciliation.publish","audit.reconciliation.confirm",
                    "audit.reconciliation.return","audit.reconciliation.retry","audit.reconciliation.dead","audit.reconciliation.queue.depth",
                    "audit.reconciliation.queue.age.seconds","audit.reconciliation.run.duration","audit.reconciliation.chunk.duration",
                    "audit.reconciliation.lease.lost"))assertTrue(names.contains(required),"缺少低基数指标 "+required);
            var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername("role_runtime");
            config.setPassword(runtimePassword);config.setMaximumPoolSize(2);
            try(var pool=new HikariDataSource(config)){
                var runtimeJdbc=new JdbcTemplate(pool);
                var snapshot=runtimeJdbc.queryForObject("select audit_reconciliation_metrics()::text",String.class);
                assertTrue(snapshot.contains("outboxPending")&&snapshot.contains("oldestPendingAgeSeconds"));
                assertFalse(runtimeJdbc.queryForObject("select rolsuper or rolbypassrls from pg_roles where rolname='role_runtime'",Boolean.class));
                var identityFunctions=runtimeJdbc.queryForList("""
                    select p.proname from pg_proc p join pg_namespace n on n.oid=p.pronamespace
                    where n.nspname='public' and p.proname in ('audit_login','audit_identity_space','audit_register_account',
                        'audit_member_role','audit_initial_manager','audit_invitation_consumed','audit_account_invitable','audit_platform_admin')
                    and has_function_privilege('role_runtime',p.oid,'EXECUTE')
                    """,String.class);
                assertTrue(identityFunctions.isEmpty(),
                    "V3-03-D：运行账号不得再执行身份函数，回退到旧写路径必须 permission denied："+identityFunctions);
            }
            assertTrue(AuditFailpoint.NONE.active("HALT_MID_CHUNK")==false);
        }finally{if(web!=null)web.close();}
    }
    private static HttpResponse<String> get(int port) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/health")).timeout(Duration.ofSeconds(12)).GET().build(),
            HttpResponse.BodyHandlers.ofString());
    }
    @Test @Order(3) void failpointIsOffByDefaultAndRoleValidationRejectsUnknown() {
        assertFalse(new AuditFailpoint("",0).active("HALT_MID_CHUNK"));
        assertTrue(new AuditFailpoint("halt_after_chunk_2",0).active("HALT_AFTER_CHUNK_2"));
        assertEquals("all",AuditRole.validate(" "));
        assertThrows(IllegalArgumentException.class,()->AuditRole.validate("scheduler"));
        assertTrue(FreightAuditApplication.isWorker(new String[]{"--audit.role=worker"}));
        assertFalse(FreightAuditApplication.isWorker(new String[]{"--audit.role=web"}));
    }
}
