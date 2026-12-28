package com.example.freightaudit.document;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.document.domain.CandidateWriter;
import com.example.freightaudit.document.domain.DocumentRepository;
import com.example.freightaudit.document.domain.DocumentTaskWorker;
import com.example.freightaudit.document.domain.mapper.DocumentQueueMapper;
import com.example.freightaudit.document.parser.DocumentParser;
import com.example.freightaudit.document.security.AuthorityClient;
import com.example.freightaudit.document.security.EnvelopeVerifier;
import com.example.freightaudit.document.security.TenantContext;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-02-B / 02-04：多进程领取、租约 fencing 与取消/完成竞争。
 * 两个 worker 实例共用一个库模拟两个进程；被接管后旧租约写入必须 0 行。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "document.worker.enabled=false",
    "document.database-allow-owner=true",
    "document.internal.secret=test-secret-0123456789abcdef"})
class DocumentClaimFencingTest extends DocumentTestSupport {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("document_v3_02_claim");
    static{PG.start();}
    static final com.sun.net.httpserver.HttpServer AUTHORITY=AuthorityStub.start(AuthorityStub.Mode.ALLOW);
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry registry){
        DocumentTestSupport.datasource(registry,PG,AUTHORITY);
    }
    @Autowired DocumentRepository tasks;
    @Autowired CandidateWriter candidates;
    @Autowired DocumentParser parser;
    @Autowired AuthorityClient authority;
    @Autowired DocumentQueueMapper queue;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void resetAuthority(){AuthorityStub.reset(AuthorityStub.Mode.ALLOW);}

    private DocumentTaskWorker worker(){
        return new DocumentTaskWorker(tasks,candidates,parser,authority,queue,true,"worker",false);
    }
    private TenantContext tenant(String space,String actor,String role,String action) throws Exception{
        var envelope=envelope(actor,space,role,action,EnvelopeVerifier.requestDigest("GET","/internal/documents/tasks"),
            nonce(),Instant.now(),30);
        return verifier.verify(envelope.json(),envelope.signature(),action,
            EnvelopeVerifier.requestDigest("GET","/internal/documents/tasks"));
    }

    @Test void twoWorkersOnlyOneClaims() throws Exception {
        String space=space("claim");
        var uploaded=upload("CONTRACT_PDF","contract.pdf","application/pdf",pdf("V3-02 CLAIM 28.00"),space,"alice","LOGISTICS");
        UUID task=UUID.fromString(uploaded.json().path("taskId").asText());
        var first=worker();var second=worker();
        try(var pool=Executors.newFixedThreadPool(2)){
            List<Callable<Boolean>> calls=List.of(first::processOne,second::processOne);
            int claimed=0;
            for(var future:pool.invokeAll(calls))if(future.get())claimed++;
            assertEquals(1,claimed,"同一任务只有一个执行者获得租约");
        }
        assertEquals(1,jdbc.queryForObject("select attempts from document_task where id=?",Integer.class,task));
        assertEquals("READY",jdbc.queryForObject("select status from document_task where id=?",String.class,task));
    }

    @Test void staleLeaseWritesAreRejectedAfterRecovery() throws Exception {
        String space=space("lease");
        var uploaded=upload("CONTRACT_PDF","contract.pdf","application/pdf",pdf("V3-02 LEASE 28.00"),space,"alice","LOGISTICS");
        UUID task=UUID.fromString(uploaded.json().path("taskId").asText());
        TenantContext context=tenant(space,"alice","LOGISTICS","DOCUMENT_STATUS");
        assertTrue(tasks.claim(context,task,"owner-a",600));
        assertFalse(tasks.claim(context,task,"owner-b",600),"已被领取的任务不能再被领取");
        assertFalse(tasks.progress(context,task,"owner-b",1,0),"非租约所有者不能写入进度");
        jdbc.update("update document_task set lease_expires_at=now()-interval '1 minute' where id=?",task);
        assertEquals(1,tasks.recover(false),"只恢复租约过期的任务");
        assertEquals("QUEUED",jdbc.queryForObject("select status from document_task where id=?",String.class,task));
        assertTrue(tasks.claim(context,task,"owner-b",600));
        assertFalse(tasks.progress(context,task,"owner-a",2,0),"旧执行者写入被拒绝");
        assertFalse(tasks.ready(context,task,"owner-a",UUID.randomUUID(),1,java.util.Map.of()),"旧执行者不能完成任务");
        assertTrue(tasks.progress(context,task,"owner-b",2,0));
        var owner=jdbc.queryForObject("select lease_owner||':'||status from document_task where id=?",String.class,task);
        assertEquals("owner-b:RUNNING",owner);
    }

    @Test void cancelWinsOverCompletion() throws Exception {
        String space=space("cancel");
        var uploaded=upload("CONTRACT_PDF","contract.pdf","application/pdf",pdf("V3-02 CANCEL 28.00"),space,"alice","LOGISTICS");
        UUID task=UUID.fromString(uploaded.json().path("taskId").asText());
        TenantContext context=tenant(space,"alice","LOGISTICS","DOCUMENT_STATUS");
        assertTrue(tasks.claim(context,task,"owner-a",600));
        tasks.cancel(context,task);
        assertTrue(tasks.cancellationRequested(context,task));
        assertFalse(tasks.ready(context,task,"owner-a",UUID.randomUUID(),1,java.util.Map.of()),
            "已请求取消的任务不能完成");
        assertTrue(tasks.completeCancel(context,task,"owner-a"));
        assertEquals("CANCELLED",jdbc.queryForObject("select status from document_task where id=?",String.class,task));
        assertNull(jdbc.queryForObject("select candidate_id from document_task where id=?",UUID.class,task));
    }
}
