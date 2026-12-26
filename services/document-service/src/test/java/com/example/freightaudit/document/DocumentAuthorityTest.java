package com.example.freightaudit.document;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.document.domain.DocumentTaskWorker;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-02-B / 02-02：过渡 authority 远程复核。
 * 覆盖角色变化、authority 不可达、解析中被撤权（交接前拒绝）与恢复后继续领取。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "document.worker.enabled=false",
    "document.database-allow-owner=true",
    "document.internal.secret=test-secret-0123456789abcdef"})
class DocumentAuthorityTest extends DocumentTestSupport {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("document_v3_02_authority");
    static{PG.start();}
    static final com.sun.net.httpserver.HttpServer AUTHORITY=AuthorityStub.start(AuthorityStub.Mode.ALLOW);
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry registry){
        DocumentTestSupport.datasource(registry,PG,AUTHORITY);
    }
    @Autowired DocumentTaskWorker worker;
    @BeforeEach void resetAuthority(){AuthorityStub.reset(AuthorityStub.Mode.ALLOW);}

    @Test void roleChangeDeniesUserActionWithoutTask() throws Exception {
        AuthorityStub.mode=AuthorityStub.Mode.DENY_ROLE;
        String space=space("role");
        var response=upload("CONTRACT_PDF","contract.pdf","application/pdf",pdf("V3-02 ROLE 28.00"),space,"alice","LOGISTICS");
        assertEquals(409,response.status(),response.text());
        assertEquals("ROLE_CHANGED",response.json().path("code").asText());
        assertEquals(0,jdbc.queryForObject("select count(*) from document_task where space=?",Integer.class,space));
    }

    @Test void authorityUnavailableRejectsUserAction() throws Exception {
        AuthorityStub.mode=AuthorityStub.Mode.UNAVAILABLE;
        String space=space("down");
        var response=upload("CONTRACT_PDF","contract.pdf","application/pdf",pdf("V3-02 DOWN 28.00"),space,"alice","LOGISTICS");
        assertEquals(503,response.status(),response.text());
        assertEquals("IDENTITY_UNAVAILABLE",response.json().path("code").asText());
        assertEquals(0,jdbc.queryForObject("select count(*) from document_task where space=?",Integer.class,space));
    }

    @Test void revocationDuringParsingCancelsBeforeHandoff() throws Exception {
        String space=space("revoke");
        byte[] bytes=pdf("V3-02 REVOKE 28.00");
        var uploaded=upload("CONTRACT_PDF","contract.pdf","application/pdf",bytes,space,"alice","LOGISTICS");
        assertEquals(200,uploaded.status(),uploaded.text());
        UUID task=UUID.fromString(uploaded.json().path("taskId").asText());
        AuthorityStub.QUEUE.add(AuthorityStub.Mode.ALLOW);          // 领取复核
        AuthorityStub.QUEUE.add(AuthorityStub.Mode.DENY_MEMBER);    // 交接前复核
        assertTrue(worker.processOne(),"任务被领取并完成字节解析");
        assertEquals("CANCELLED",jdbc.queryForObject("select status from document_task where id=?",String.class,task));
        assertNull(jdbc.queryForObject("select candidate_id from document_task where id=?",UUID.class,task),
            "撤权任务不产生候选");
        assertEquals(0,jdbc.queryForObject("select count(*) from document_outbox where aggregate_id=?",Integer.class,task));
        assertEquals(1,jdbc.queryForObject("select count(*) from source_document where space=? and content is not null",
            Integer.class,space),"原件仍保留");
    }

    @Test void authorityOutagePausesClaimsThenResumes() throws Exception {
        String space=space("pause");
        var uploaded=upload("CONTRACT_PDF","contract.pdf","application/pdf",pdf("V3-02 PAUSE 28.00"),space,"alice","LOGISTICS");
        UUID task=UUID.fromString(uploaded.json().path("taskId").asText());
        AuthorityStub.mode=AuthorityStub.Mode.UNAVAILABLE;
        assertFalse(worker.processOne(),"authority 不可达时不领取新任务");
        assertEquals("QUEUED",jdbc.queryForObject("select status from document_task where id=?",String.class,task));
        AuthorityStub.mode=AuthorityStub.Mode.ALLOW;
        assertTrue(worker.processOne(),"恢复后继续处理");
        assertEquals("READY",jdbc.queryForObject("select status from document_task where id=?",String.class,task));
        assertNotNull(jdbc.queryForObject("select candidate_id from document_task where id=?",UUID.class,task));
    }
}
