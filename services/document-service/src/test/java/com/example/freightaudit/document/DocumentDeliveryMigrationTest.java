package com.example.freightaudit.document;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.document.domain.CandidateWriter;
import com.example.freightaudit.document.domain.DocumentEventPublisher;
import com.example.freightaudit.document.domain.DocumentRepository;
import com.example.freightaudit.document.domain.mapper.CandidateWriterMapper;
import com.example.freightaudit.document.domain.mapper.DocumentEventMapper;
import com.example.freightaudit.document.domain.mapper.DocumentQueueMapper;
import com.example.freightaudit.document.domain.mapper.DocumentRepositoryMapper;
import com.example.freightaudit.document.security.EnvelopeVerifier;
import com.example.freightaudit.document.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.document.security.TenantContext;
import com.example.freightaudit.document.security.TenantScope;
import com.example.freightaudit.document.security.mapper.EnvelopeNonceMapper;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P2-D / P2-02、P2-03：outbox 发布器、任务队列与信封 nonce 迁 MyBatis 后，在真实 PG +
 * 非 owner 运行账号（RLS 生效）下验证：security definer 函数跨空间读取/推进、失败重试、
 * 即时发布幂等、队列函数、nonce 防重放；原件/候选/READY/handoff 与 P2-C 仓储共同验证。
 */
class DocumentDeliveryMigrationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("document_p2d_delivery");
    static final String RUNTIME_ROLE="document_p2d_runtime";
    static final String RUNTIME_PASSWORD="p2d-only";
    static final String SECRET="test-secret-0123456789abcdef";
    static{PG.start();}
    enum HostMode{OK,FAIL}
    static volatile HostMode hostMode=HostMode.OK;
    static final List<String> RECEIVED=Collections.synchronizedList(new ArrayList<>());
    static HttpServer HOST;

    @BeforeAll static void migrateAndProvision() throws Exception {
        Flyway.configure().dataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword())
            .locations("classpath:db/migration").load().migrate();
        try(var connection=java.sql.DriverManager.getConnection(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword());
                var statement=connection.createStatement()){
            statement.execute("create role "+RUNTIME_ROLE+" login password '"+RUNTIME_PASSWORD+"' nosuperuser nobypassrls");
            statement.execute("grant usage on schema public to "+RUNTIME_ROLE);
            statement.execute("grant select,insert,update,delete on all tables in schema public to "+RUNTIME_ROLE);
            statement.execute("grant usage,select on all sequences in schema public to "+RUNTIME_ROLE);
            statement.execute("grant execute on all functions in schema public to "+RUNTIME_ROLE);
        }
        HOST=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        HOST.createContext("/internal/document-events",exchange->{
            String body=new String(exchange.getRequestBody().readAllBytes(),UTF_8);
            RECEIVED.add(body);
            byte[] out=(hostMode==HostMode.FAIL?"{\"reasonCode\":\"BOOM\"}":"{\"status\":\"CONSUMED\"}").getBytes(UTF_8);
            exchange.sendResponseHeaders(hostMode==HostMode.FAIL?500:200,out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        HOST.start();
    }
    @AfterAll static void stop(){
        if(HOST!=null)HOST.stop(0);
        if(PG!=null)PG.stop();
    }

    JdbcTemplate admin;
    HikariDataSource raw;
    JdbcTemplate jdbc;
    TenantScope scope;
    DocumentRepository repository;
    CandidateWriter writer;
    DocumentEventMapper eventMapper;
    DocumentQueueMapper queueMapper;
    EnvelopeNonceMapper nonceMapper;
    DocumentEventPublisher publisher;

    @BeforeEach void open() throws Exception {
        hostMode=HostMode.OK;RECEIVED.clear();
        admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        admin.execute("truncate table audit_event,document_outbox,document_inbox,document_task_image,document_task,"
            +"tariff_candidate_block,tariff_candidate_page,tariff_candidate,source_document,tariff_rate_row,"
            +"tariff_rate_attachment,bill_candidate,extraction,identity_envelope_nonce restart identity cascade");
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(1);config.setMinimumIdle(0);
        raw=new HikariDataSource(config);
        jdbc=new JdbcTemplate(raw);
        var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(raw));
        scope=new TenantScope(new DataSourceTransactionManager(raw),
            template.getMapper(com.example.freightaudit.document.security.mapper.TenantContextMapper.class));
        repository=new DocumentRepository(template.getMapper(DocumentRepositoryMapper.class),scope);
        writer=new CandidateWriter(template.getMapper(CandidateWriterMapper.class));
        eventMapper=template.getMapper(DocumentEventMapper.class);
        queueMapper=template.getMapper(DocumentQueueMapper.class);
        nonceMapper=template.getMapper(EnvelopeNonceMapper.class);
        publisher=new DocumentEventPublisher(eventMapper,"http://127.0.0.1:"+HOST.getAddress().getPort(),SECRET,true,false);
    }
    @AfterEach void close(){if(raw!=null)raw.close();}

    private record ReadyTask(String space,UUID task,UUID candidate,TenantContext tenant){}
    private ReadyTask readyTask(String prefix,boolean withHandoff) throws Exception {
        String space="org:p2d-"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);
        var tenant=new TenantContext(space,"alice","LOGISTICS");
        byte[] bytes=("DOC-"+UUID.randomUUID()).getBytes(UTF_8);
        String digest=EnvelopeVerifier.sha256(bytes);
        var receipt=repository.receive(tenant,"CONTRACT_PDF",digest,"contract.pdf","application/pdf",bytes.length,
            new ByteArrayInputStream(bytes),Map.of());
        byte[] candidateBytes=("CAND-"+UUID.randomUUID()).getBytes(UTF_8);
        var sync=repository.finish(tenant,()->writer.contractSync(tenant,EnvelopeVerifier.sha256(candidateBytes),
            "masked",Map.of("f",1),"model","p1","c.pdf","application/pdf",candidateBytes,null));
        assertTrue(repository.claim(tenant,receipt.id(),"owner-1",600));
        assertTrue(repository.ready(tenant,receipt.id(),"owner-1",sync.candidate(),1,Map.of("pages","1")));
        if(withHandoff){
            repository.finish(tenant,()->{
                repository.handoffPending(tenant,receipt.id(),sync.candidate(),Map.of("taskId",receipt.id().toString(),
                    "candidateId",sync.candidate().toString(),"purpose","CONTRACT"));
                return null;
            });
        }
        return new ReadyTask(space,receipt.id(),sync.candidate(),tenant);
    }

    @Test void publisherFlushRetryAndPublishNowUseDefinerFunctionsUnderRuntimeRole() throws Exception {
        // 队列函数：运行账号无租户上下文也可读待领取任务（仅 QUEUED）
        String queueSpace="org:p2d-queue-"+UUID.randomUUID().toString().substring(0,8);
        var queueTenant=new TenantContext(queueSpace,"alice","LOGISTICS");
        byte[] queuedBytes=("QUEUED-"+UUID.randomUUID()).getBytes(UTF_8);
        var queuedReceipt=repository.receive(queueTenant,"CONTRACT_PDF",EnvelopeVerifier.sha256(queuedBytes),
            "queued.pdf","application/pdf",queuedBytes.length,new ByteArrayInputStream(queuedBytes),Map.of());
        var queued=queueMapper.queue();
        assertFalse(queued.isEmpty(),"document_queue() 应返回待领取任务");
        assertEquals(queuedReceipt.id(),queued.getFirst().get("id"));
        assertEquals(queueSpace,queued.getFirst().get("space"));
        assertEquals("alice",queued.getFirst().get("created_by"));
        assertEquals("LOGISTICS",queued.getFirst().get("created_role"));
        var first=readyTask("flush",true);
        // runtime 无租户上下文直连看不到 outbox；definer 函数可见
        assertEquals(0,jdbc.queryForObject("select count(*) from document_outbox",Integer.class));
        assertEquals(1,eventMapper.pending(10).size());
        assertEquals("PENDING",repository.task(first.tenant(),first.task()).handoffStatus());

        // 正常交付：宿主确认后推进 DELIVERED，重复 flush 不再发送
        assertEquals(1,publisher.flush());
        assertEquals("DELIVERED",repository.task(first.tenant(),first.task()).handoffStatus());
        assertEquals(1,RECEIVED.size());
        assertEquals("ExtractionReady",com.example.freightaudit.document.Json.parse(RECEIVED.getFirst())
            .path("eventType").asText());
        assertEquals(first.task().toString(),com.example.freightaudit.document.Json.parse(RECEIVED.getFirst())
            .path("aggregateId").asText());
        assertEquals(0,publisher.flush());
        assertEquals(1,RECEIVED.size());

        // 宿主失败：保持 FAILED 并重试成功；事件 attempts 递增且只保留一份 outbox
        var retry=readyTask("retry",true);
        hostMode=HostMode.FAIL;
        assertEquals(0,publisher.flush());
        assertEquals("FAILED",repository.task(retry.tenant(),retry.task()).handoffStatus());
        assertEquals(1,admin.queryForObject("select handoff_attempts from document_task where id=?",Integer.class,retry.task()));
        assertEquals("HOST_500:BOOM",admin.queryForObject("select last_error from document_outbox where aggregate_id=?",
            String.class,retry.task()));
        hostMode=HostMode.OK;
        assertEquals(1,publisher.flush());
        assertEquals("DELIVERED",repository.task(retry.tenant(),retry.task()).handoffStatus());
        assertEquals(1,admin.queryForObject("select count(*) from document_outbox where aggregate_id=?",Integer.class,retry.task()));
        assertEquals(2,admin.queryForObject("select attempts from document_outbox where aggregate_id=?",Integer.class,retry.task()));

        // 即时发布：成功返回 true；已发布再调用返回 true 且不重复发送；不存在返回 false
        var immediate=readyTask("now",true);
        UUID eventId=(UUID)eventMapper.pending(10).stream()
            .filter(row->immediate.task().equals(row.get("aggregate_id"))).findFirst().orElseThrow().get("event_id");
        int before=RECEIVED.size();
        assertTrue(publisher.publishNow(eventId));
        assertEquals("DELIVERED",repository.task(immediate.tenant(),immediate.task()).handoffStatus());
        assertEquals(before+1,RECEIVED.size());
        assertTrue(publisher.publishNow(eventId));
        assertEquals(before+1,RECEIVED.size(),"已发布事件不重复发送");
        assertFalse(publisher.publishNow(UUID.randomUUID()));
        assertNotNull(eventMapper.outboxEvent(eventId).getFirst().get("published_at"));
    }

    @Test void envelopeNonceRejectsReplayUnderRuntimeRole() throws Exception {
        String nonce="n-"+UUID.randomUUID();
        assertEquals(1,nonceMapper.insert(nonce,"legacy-host"));
        assertEquals(0,nonceMapper.insert(nonce,"legacy-host"),"同一 nonce 第二次插入必须返回 0 行");
        assertEquals(1,admin.queryForObject("select count(*) from identity_envelope_nonce where nonce=?",Integer.class,nonce));
        assertEquals(1,nonceMapper.insert("n-"+UUID.randomUUID(),"legacy-host"));
        // 跨空间不可见任务与候选
        var ready=readyTask("rls",true);
        var other=new TenantContext("org:p2d-other-"+UUID.randomUUID().toString().substring(0,8),"bob","LOGISTICS");
        assertEquals("RESOURCE_NOT_FOUND",assertThrows(
            com.example.freightaudit.document.security.DocumentApiException.class,
            ()->repository.task(other,ready.task())).code());
    }
}
