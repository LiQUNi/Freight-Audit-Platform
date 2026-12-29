package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.contract.ContractRepository;
import com.example.freightaudit.contract.ContractTerms;
import com.example.freightaudit.contract.DocumentTaskRepository;
import com.example.freightaudit.contract.TariffRateAttachmentRepository;
import com.example.freightaudit.ingestion.AuditStore;
import com.example.freightaudit.ingestion.SourceDocuments;
import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.reconciliation.BillCandidateRepository;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * P6-A / P6-01：legacy 合同/文档/费率附件/账单候选/单据兼容路径经 MyBatis Mapper 执行，
 * 保持 bytea 往返、行锁/CAS、租约/取消/恢复、批量行写入、映射门槛与 RLS 语义。
 */
class LegacyCompatMigrationTest {
    @BeforeAll static void start(){
        DocumentTaskTest.pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("p6a_legacy_compat");
        DocumentTaskTest.pg.start();
        Flyway.configure().dataSource(DocumentTaskTest.pg.getJdbcUrl(),DocumentTaskTest.pg.getUsername(),
            DocumentTaskTest.pg.getPassword()).load().migrate();
    }
    @AfterAll static void stop(){
        if(DocumentTaskTest.pg!=null){DocumentTaskTest.pg.stop();DocumentTaskTest.pg=null;}
    }
    @AfterEach void clear(){
        SecurityContextHolder.clearContext();
        com.example.freightaudit.security.IdentityContext.clear();
    }

    @Test void documentTaskImagesCancelRecoverAndSourceBytesUseMapper() throws Exception {
        var scope=DocumentTaskTest.scope("p6aimg","p6a_img_alice","p6a_img_bob");
        try{
            var admin=new JdbcTemplate(scope.owner());
            var alice=DocumentTaskTest.login(scope.access(),"p6a_img_alice");
            byte[] one={1,2,3,4},two={5,6,7,8,9};
            Path first=Files.createTempFile("p6a-img1-",".png"),second=Files.createTempFile("p6a-img2-",".png");
            try{
                Files.write(first,one);Files.write(second,two);
                var parts=List.of(
                    new DocumentTaskRepository.Part("a.png","image/png",one.length,AuditStore.hash(one),first),
                    new DocumentTaskRepository.Part("b.png","image/png",two.length,AuditStore.hash(two),second));
                var receipt=scope.tasks().receiveImages(alice,DocumentTaskRepository.IMAGE,"f".repeat(64),parts,Map.of("carrier","UPS"));
                assertEquals("QUEUED",receipt.status());
                assertEquals(2,scope.tasks().imageParts(alice,receipt.id()).size());
                assertEquals("UPS",scope.tasks().context(alice,receipt.id()).get("carrier"));
                var firstOut=new ByteArrayOutputStream();
                scope.tasks().copySource(alice,scope.tasks().imageParts(alice,receipt.id()).getFirst(),firstOut);
                assertArrayEquals(one,firstOut.toByteArray());
                assertArrayEquals(one,scope.tasks().sourceBytes(alice,scope.tasks().imageParts(alice,receipt.id()).getFirst(),1024));
                assertThrows(IllegalArgumentException.class,
                    ()->scope.tasks().sourceBytes(alice,scope.tasks().imageParts(alice,receipt.id()).getFirst(),2));

                assertTrue(scope.tasks().claim(alice,receipt.id(),"owner:1",600));
                scope.tasks().progress(alice,receipt.id(),1,2);
                assertFalse(scope.tasks().cancellationRequested(alice,receipt.id()));
                scope.tasks().cancel(alice,receipt.id());
                assertTrue(scope.tasks().cancellationRequested(alice,receipt.id()),"running 取消只写 cancel_requested");
                scope.tasks().completeCancel(alice,receipt.id());
                assertEquals("CANCELLED",scope.tasks().task(alice,receipt.id()).status());
                assertFalse(scope.tasks().claim(alice,receipt.id(),"owner:2",600),"终态不可再领取");

                var queued=DocumentTaskTest.receive(scope.tasks(),alice,DocumentTaskRepository.PDF,
                    DocumentTaskTest.pdf("P6A QUEUED CANCEL 2800"),"queued.pdf");
                scope.tasks().cancel(alice,queued.id());
                assertEquals("CANCELLED",scope.tasks().task(alice,queued.id()).status());
                assertTrue(scope.tasks().recent(alice,10).size()>=2);
                assertNotNull(scope.tasks().queued());
                assertTrue(scope.tasks().recover(false)>=0);
                assertEquals(2,admin.queryForObject("select count(*) from audit_event where space='user:p6a_img_alice' and action='DOCUMENT_TASK_CANCEL'",Integer.class));

                var source=scope.documents().get(alice,receipt.sourceDocumentId());
                assertEquals("CONTRACT",source.kind());
                assertTrue(scope.documents().list(alice,0,50).stream().anyMatch(d->d.id().equals(source.id())));
                var copy=new ByteArrayOutputStream();
                scope.documents().copyTo(alice,source.id(),copy);
                assertArrayEquals(one,copy.toByteArray());
                assertArrayEquals(one,scope.documents().legacyBytes(alice,source));

                var bob=DocumentTaskTest.login(scope.access(),"p6a_img_bob");
                assertTrue(scope.documents().list(bob,0,50).isEmpty());
                assertThrows(EmptyResultDataAccessException.class,()->scope.tasks().task(bob,receipt.id()));
                assertThrows(EmptyResultDataAccessException.class,()->scope.documents().get(bob,source.id()));
                assertTrue(scope.tasks().imageParts(bob,receipt.id()).isEmpty(),"RLS 下其他租户看不到图片组");
            }finally{Files.deleteIfExists(first);Files.deleteIfExists(second);}
        }finally{SecurityContextHolder.clearContext();scope.owner().close();}
    }

    @Test void rateAttachmentRowsBatchMappingAndConsistencyGateUseMapper() throws Exception {
        var scope=DocumentTaskTest.scope("p6arate","p6a_rate_alice","p6a_rate_bob");
        try{
            var alice=DocumentTaskTest.login(scope.access(),"p6a_rate_alice");
            var terms=terms();
            UUID version=scope.contracts().draft(alice,UUID.randomUUID(),terms,Json.write(terms.toJson()));
            var repository=new TariffRateAttachmentRepository(scope.mappers().rateAttachments(),scope.tx());
            byte[] workbook=workbook(505);
            Path temp=Files.createTempFile("p6a-rate-",".xlsx");
            try{
                Files.write(temp,workbook);
                String sha=AuditStore.hash(workbook);
                UUID source=repository.insertSource(alice,
                    new TariffRateAttachmentRepository.Part("rates.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        workbook.length,sha,temp));
                UUID attachment=repository.begin(alice,version,source,sha,"rates.xlsx",workbook.length);
                int rows;
                try(var parsed=scope.parser().parseXlsx(workbook,null)){
                    assertEquals("READY",parsed.status,parsed.reason);
                    rows=repository.storeRows(alice,attachment,parsed);
                    repository.finish(alice,attachment,parsed.sheets,rows);
                }
                assertEquals(506,rows,"表头 + 505 行跨 500 行批次写入");
                var summary=repository.summary(alice,attachment);
                assertEquals(rows,((Number)summary.get("row_count")).intValue());
                assertEquals(true,summary.get("usable"));
                var page=repository.rows(alice,attachment,1,0,50);
                assertEquals(rows,((Number)page.get("total")).intValue());
                assertEquals(50,((List<?>)page.get("rows")).size());
                assertEquals(rows-500,((List<?>)repository.rows(alice,attachment,1,500,50).get("rows")).size());

                for(var entry:Map.of("divisor",5000,"firstGrams",500,"firstCents",2800,"stepGrams",100,"stepCents",400,"peakBps",0).entrySet()){
                    repository.recordMapping(alice,attachment,version,entry.getKey(),1,2,1,"v",entry.getValue());
                }
                scope.tx().read(alice,()->{
                    TariffRateAttachmentRepository.requireConsistent(scope.mappers().rateAttachments(),alice,version,terms);
                    return null;
                });
                repository.clear(alice,attachment,"peakBps");
                var blocked=assertThrows(IllegalArgumentException.class,()->scope.tx().read(alice,()->{
                    TariffRateAttachmentRepository.requireConsistent(scope.mappers().rateAttachments(),alice,version,terms);
                    return null;
                }));
                assertTrue(blocked.getMessage().contains("请先在费率附件中确认"),blocked.getMessage());

                var bob=DocumentTaskTest.login(scope.access(),"p6a_rate_bob");
                assertThrows(EmptyResultDataAccessException.class,()->repository.summary(bob,attachment));
                assertThrows(EmptyResultDataAccessException.class,()->repository.rows(bob,attachment,1,0,10));
                assertTrue(repository.list(bob,version).isEmpty());
            }finally{Files.deleteIfExists(temp);}
        }finally{SecurityContextHolder.clearContext();scope.owner().close();}
    }

    @Test void billCandidateStatementLinesReplaceConfirmAndIsolation() throws Exception {
        var scope=DocumentTaskTest.scope("p6abill","p6a_bill_alice","p6a_bill_bob");
        try{
            var alice=DocumentTaskTest.login(scope.access(),"p6a_bill_alice");
            var receipt=DocumentTaskTest.receive(scope.tasks(),alice,DocumentTaskRepository.BILL_PDF,
                DocumentTaskTest.pdf("P6A BILL STATEMENT 1200"),"bill.pdf");
            var bills=scope.bills();
            var lines=List.of(
                new BillCandidateRepository.Line(1,"EXT-1","1Z-1","1Z1","BASE","ORIGINAL","",500,1000,null,"[]","first"),
                new BillCandidateRepository.Line(2,"EXT-2","1Z-2","1Z2","CREDIT","CREDIT","EXT-1",0,-200,null,"[]",""));
            UUID id=bills.statementCandidate(alice,receipt.sourceDocumentId(),"UPS","C-1","ST-1","SHEET",lines);
            assertEquals(lines,bills.lines(alice,id));
            var detail=bills.detail(alice,id);
            assertEquals(2,((List<?>)detail.get("lines")).size());
            assertTrue(((List<?>)detail.get("pages")).isEmpty());
            assertEquals(receipt.sourceDocumentId(),bills.sourceDocument(alice,id));
            assertNull(bills.byTask(alice,receipt.id()));
            assertEquals(id,bills.bySource(alice,receipt.sourceDocumentId()).get("id"));
            assertEquals(1,bills.list(alice).size());
            assertThrows(EmptyResultDataAccessException.class,()->bills.pageAnchors(alice,UUID.randomUUID(),1));

            var replacement=List.of(
                new BillCandidateRepository.Line(1,"EXT-9","1Z-9","1Z9","BASE","ORIGINAL","",600,1200,null,"[]","replaced"));
            bills.replaceLines(alice,id,replacement);
            assertEquals(replacement,bills.lines(alice,id));

            bills.confirmed(alice,id,null);
            assertEquals("CONFIRMED",bills.header(alice,id,false).get("status"));
            var again=assertThrows(ConcurrentModificationException.class,()->bills.confirmed(alice,id,null));
            assertEquals("账单候选已被确认，请刷新后查看",again.getMessage());
            assertThrows(IllegalArgumentException.class,()->bills.replaceLines(alice,id,lines));

            var bob=DocumentTaskTest.login(scope.access(),"p6a_bill_bob");
            assertTrue(bills.list(bob).isEmpty());
            assertThrows(EmptyResultDataAccessException.class,()->bills.header(bob,id,false));
            assertThrows(EmptyResultDataAccessException.class,()->bills.lines(bob,id));
            assertNull(bills.bySource(bob,receipt.sourceDocumentId()));
        }finally{SecurityContextHolder.clearContext();scope.owner().close();}
    }

    @Test void contractCandidatePagesByteaAndIsolationUseMapper() throws Exception {
        var scope=DocumentTaskTest.scope("p6acontract","p6a_c_alice","p6a_c_bob");
        try{
            var admin=new JdbcTemplate(scope.owner());
            var alice=DocumentTaskTest.login(scope.access(),"p6a_c_alice");
            byte[] pdf=DocumentTaskTest.pdf("P6A CONTRACT PAGE 2800");
            UUID candidate;
            byte[] pageImage;
            try(var parsed=new DocumentParser().parse(pdf)){
                assertEquals("READY",parsed.status,parsed.reason);
                pageImage=Files.readAllBytes(parsed.pages.getFirst().image());
                candidate=scope.contracts().candidate(alice,AuditStore.hash(pdf),parsed.text(),Map.of(),
                    "manual","source-1",pdf,"p6a.pdf",parsed);
                var pages=scope.contracts().pages(alice,candidate);
                assertEquals(1,pages.size());
                assertEquals("TEXT",pages.getFirst().get("method"));
                assertNotNull(pages.getFirst().get("anchors"));
            }
            assertEquals("PDF",scope.contracts().candidateSourceKind(alice,candidate));
            scope.contracts().requirePage(alice,candidate,1);
            assertThrows(EmptyResultDataAccessException.class,()->scope.contracts().requirePage(alice,candidate,2));
            var out=new ByteArrayOutputStream();
            scope.contracts().pageImage(alice,candidate,1,out);
            assertArrayEquals(pageImage,out.toByteArray(),"bytea 页图原样往返");
            assertEquals(1,admin.queryForObject("""
                select count(*) from audit_event where space='user:p6a_c_alice' and action='TARIFF_EXTRACT'
                 and resource_id=? and (detail->>'pages')::int=1
                """,Integer.class,candidate.toString()));
            assertNotNull(admin.queryForObject("select source_bytes from tariff_candidate where id=?",byte[].class,candidate));

            var bob=DocumentTaskTest.login(scope.access(),"p6a_c_bob");
            assertThrows(EmptyResultDataAccessException.class,()->scope.contracts().pages(bob,candidate));
            assertThrows(EmptyResultDataAccessException.class,()->scope.contracts().candidateSourceKind(bob,candidate));
            assertThrows(EmptyResultDataAccessException.class,()->scope.contracts().pageImage(bob,candidate,1,new ByteArrayOutputStream()));
        }finally{SecurityContextHolder.clearContext();scope.owner().close();}
    }

    private static ContractTerms terms(){
        return new ContractTerms("CN","P6A-RATE",ContractTerms.ROUTE,ContractTerms.SERVICE,ContractTerms.CURRENCY,
            LocalDate.of(2026,1,1),LocalDate.of(2026,12,31),5000,ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,
            500,100,2800,400,false,"",0,0,ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED,
            ContractTerms.ROUNDING,null);
    }

    private static byte[] workbook(int rows) throws Exception {
        try(var wb=new XSSFWorkbook()){
            var sheet=wb.createSheet("费率");
            Row head=sheet.createRow(0);
            head.createCell(0).setCellValue("体积除数");head.createCell(1).setCellValue("首重克数");
            for(int i=1;i<=rows;i++){
                Row row=sheet.createRow(i);
                row.createCell(0).setCellValue(5000);
                row.createCell(1).setCellValue(500);
            }
            var out=new ByteArrayOutputStream();wb.write(out);return out.toByteArray();
        }
    }
}
