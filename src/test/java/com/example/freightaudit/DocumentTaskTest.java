package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import static com.example.freightaudit.Json.*;
import com.example.freightaudit.contract.*;
import com.example.freightaudit.ingestion.SourceDocuments;
import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.security.*;
import com.zaxxer.hikari.*;
import java.io.*;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.zip.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

/** D05 persistent receipt worker and D06 DOCX parsing/evidence. */
class DocumentTaskTest {
    static PostgreSQLContainer<?> pg;
    @BeforeAll static void start(){
        pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("r4_document_tasks");pg.start();
        Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
    }
    @AfterAll static void stop(){if(pg!=null)pg.stop();}
    @AfterEach void clear(){SecurityContextHolder.clearContext();}

    static HikariDataSource pool(String user,String password){
        var c=new HikariConfig();c.setJdbcUrl(pg.getJdbcUrl());c.setUsername(user);c.setPassword(password);
        c.setMaximumPoolSize(3);c.setMinimumIdle(0);return new HikariDataSource(c);
    }
    static record Scope(String role,HikariDataSource owner,TenantAccess access,JdbcTemplate jdbc,TenantTransactions tx,
        ContractRepository contracts,DocumentTaskRepository tasks,DocumentParser parser,DocumentTaskWorker worker,SourceDocuments documents){}
    static Scope scope(String prefix,String... users) throws Exception {
        HikariDataSource owner=pool(pg.getUsername(),pg.getPassword());var admin=new JdbcTemplate(owner);
        String role=prefix+"_runtime",password=UUID.randomUUID().toString();
        admin.execute("create role "+role+" login password '"+password+"' nosuperuser nobypassrls");
        admin.execute("grant usage on schema public to "+role);
        admin.execute("grant select,insert,update,delete on tariff_version,tariff_candidate,tariff_candidate_page,tariff_candidate_block,tariff_field_review,source_document,audit_event,document_task,extraction to "+role);
        admin.execute("grant usage,select on all sequences in schema public to "+role);
        admin.execute("grant execute on all functions in schema public to "+role);
        for(String user:users)admin.update("insert into app_user(username,password_hash,role,space) values(?, 'unused','OWNER',?)",user,"user:"+user);
        var runtime=pool(role,password);var scoped=new TenantDataSource(runtime);
        var jdbc=new JdbcTemplate(scoped);var access=new TenantAccess(jdbc);
        var tx=new TenantTransactions(new DataSourceTransactionManager(scoped),jdbc,access);
        var contracts=new ContractRepository(jdbc,tx);var tasks=new DocumentTaskRepository(jdbc,tx);
        var parser=new DocumentParser();var worker=new DocumentTaskWorker(tasks,contracts,parser,access,jdbc,true);
        return new Scope(role,owner,access,jdbc,tx,contracts,tasks,parser,worker,new SourceDocuments(jdbc,tx));
    }
    static TenantContext login(TenantAccess access,String user){
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user,null,List.of()));
        return access.current();
    }
    static byte[] pdf(String text) throws Exception {
        try(var pdf=new PDDocument()){
            var page=new PDPage();pdf.addPage(page);
            try(var content=new PDPageContentStream(pdf,page)){
                content.beginText();content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),18);
                content.newLineAtOffset(40,700);content.showText(text);content.endText();
            }
            var out=new ByteArrayOutputStream();pdf.save(out);return out.toByteArray();
        }
    }
    static DocumentTaskRepository.Receipt receive(DocumentTaskRepository tasks,TenantContext tenant,String kind,byte[] bytes,String filename) throws Exception {
        return tasks.receive(tenant,kind,com.example.freightaudit.ingestion.AuditStore.hash(bytes),filename,"application/pdf",bytes.length,new ByteArrayInputStream(bytes));
    }

    @Test void persistentReceiptQueuesRunsPersistsAndRecovers() throws Exception {
        var scope=scope("d05","d05_alice","d05_bob");
        try{
            var admin=new JdbcTemplate(scope.owner());var alice=login(scope.access(),"d05_alice");
            byte[] first=pdf("D05 FIRST CONTRACT 2800");
            var receipt=receive(scope.tasks(),alice,DocumentTaskRepository.PDF,first,"first.pdf");
            assertEquals("QUEUED",receipt.status());
            var same=receive(scope.tasks(),alice,DocumentTaskRepository.PDF,first,"renamed.pdf");
            assertEquals(receipt.id(),same.id(),"the same tenant/content/kind is received once");
            assertEquals(1,admin.queryForObject("select count(*) from document_task where space='user:d05_alice'",Integer.class));
            assertEquals(1,admin.queryForObject("select count(*) from source_document where space='user:d05_alice' and content is not null",Integer.class));
            receive(scope.tasks(),alice,DocumentTaskRepository.PDF,pdf("D05 SECOND 2900"),"second.pdf");
            var third=receive(scope.tasks(),alice,DocumentTaskRepository.PDF,pdf("D05 THIRD 3000"),"third.pdf");
            assertThrows(IllegalStateException.class,()->receive(scope.tasks(),alice,DocumentTaskRepository.PDF,pdf("D05 FOURTH 3100"),"fourth.pdf"));
            // The queue order is oldest first; the first task is parsed by the bounded worker.
            assertTrue(scope.worker().processOne());
            var done=scope.tasks().task(alice,receipt.id());
            assertEquals("READY",done.status());
            assertNotNull(done.candidateId());
            assertEquals(1,done.progressTotal());
            var pages=scope.contracts().pages(alice,done.candidateId());
            assertEquals(1,pages.size());
            assertEquals("TEXT",pages.getFirst().get("method"));
            assertEquals("0",admin.queryForObject("select metrics->>'inheritedSecrets' from document_task where id=?",String.class,receipt.id()));
            assertEquals(3,admin.queryForObject("select count(*) from audit_event where space='user:d05_alice' and action='DOCUMENT_TASK_QUEUED'",Integer.class));
            var source=scope.documents().get(alice,done.sourceDocumentId());
            assertArrayEquals(first,scope.documents().legacyBytes(alice,source));
            assertEquals("first.pdf",source.filename());
            // Another tenant cannot address the task or its candidate.
            var bob=login(scope.access(),"d05_bob");
            assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->scope.tasks().task(bob,receipt.id()));
            assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->scope.contracts().pages(bob,done.candidateId()));
            // A claimed-but-interrupted RUNNING task is recoverable and remains locatable.
            login(scope.access(),"d05_alice");
            var second=receive(scope.tasks(),alice,DocumentTaskRepository.PDF,pdf("D05 RECOVERY 3200"),"recover.pdf");
            assertTrue(scope.tasks().claim(alice,second.id(),"dead-worker",600));
            assertEquals("RUNNING",scope.tasks().task(alice,second.id()).status());
            scope.worker().recover(true);
            var recovered=scope.tasks().task(alice,second.id());
            assertEquals("QUEUED",recovered.status());
            assertEquals(1,recovered.attempts());
            while(scope.worker().processOne()){/* drain the queue in creation order */}
            assertEquals("READY",scope.tasks().task(alice,second.id()).status());
            assertEquals("READY",scope.tasks().task(alice,third.id()).status());
            // Cancelling a queued item keeps the original source and produces no candidate.
            var cancelled=receive(scope.tasks(),alice,DocumentTaskRepository.PDF,pdf("D05 CANCEL 3300"),"cancel.pdf");
            scope.tasks().cancel(alice,cancelled.id());
            assertEquals("CANCELLED",scope.tasks().task(alice,cancelled.id()).status());
            assertNull(scope.tasks().task(alice,cancelled.id()).candidateId());
            assertFalse(scope.worker().processOne(),"cancelled receipts never run");
            // Losing membership before the task starts terminates it instead of retrying forever.
            var revoked=receive(scope.tasks(),alice,DocumentTaskRepository.PDF,pdf("D05 REVOKED 3400"),"revoked.pdf");
            admin.update("update app_user set enabled=false where username='d05_alice'");
            scope.worker().processOne();
            assertEquals("CANCELLED",admin.queryForObject("select status from document_task where id=?",String.class,revoked.id()));
            assertEquals("AUTHORIZATION_REVOKED",admin.queryForObject("select diagnostic from document_task where id=?",String.class,revoked.id()));
            admin.update("update app_user set enabled=true where username='d05_alice'");
            login(scope.access(),"d05_alice");
            // A running task can be cancelled; the bounded worker is interrupted and keeps no candidate.
            var running=receive(scope.tasks(),alice,DocumentTaskRepository.PDF,DocumentParserTest.mixedPdf(),"cancel-running.pdf");
            var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
            try{
                var future=executor.submit(()->scope.worker().processOne());
                long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
                while(!"RUNNING".equals(scope.tasks().task(alice,running.id()).status())&&System.nanoTime()<deadline)Thread.sleep(50);
                assertEquals("RUNNING",scope.tasks().task(alice,running.id()).status(),"worker must claim before cancellation");
                scope.tasks().cancel(alice,running.id());scope.worker().interrupt(running.id());
                assertTrue(future.get(60,java.util.concurrent.TimeUnit.SECONDS));
            }finally{executor.shutdownNow();}
            assertEquals("CANCELLED",scope.tasks().task(alice,running.id()).status());
            assertNull(scope.tasks().task(alice,running.id()).candidateId());
            // A file above the 20 MiB receipt budget is rejected inside the bounded worker.
            byte[] oversized=new byte[21*1024*1024];System.arraycopy("%PDF-".getBytes(),0,oversized,0,5);
            try(var parsed=scope.parser().parse(oversized)){assertEquals("FAILED",parsed.status);assertEquals("FILE_LIMIT",parsed.reason);}
            // The audit event is part of the receipt transaction.
            admin.execute("revoke insert on audit_event from "+scope.role());
            byte[] rollback=pdf("D05 AUDIT ROLLBACK 3500");
            assertThrows(org.springframework.dao.DataAccessException.class,()->receive(scope.tasks(),alice,DocumentTaskRepository.PDF,rollback,"rollback.pdf"));
            admin.execute("grant insert on audit_event to "+scope.role());
            assertEquals(0,admin.queryForObject("select count(*) from document_task where sha256=?",Integer.class,com.example.freightaudit.ingestion.AuditStore.hash(rollback)));
            assertEquals(0,admin.queryForObject("select count(*) from source_document where space='user:d05_alice' and sha256=?",Integer.class,com.example.freightaudit.ingestion.AuditStore.hash(rollback)));
        }finally{SecurityContextHolder.clearContext();scope.owner().close();}
    }

    @Test void docxBlocksImagesEvidenceAndArchiveAttacks() throws Exception {
        var scope=scope("d06","d06_alice");
        try{
            var admin=new JdbcTemplate(scope.owner());var alice=login(scope.access(),"d06_alice");
            byte[] docx=docx();
            Files.createDirectories(Path.of("reports/r4/R4-03-02"));Files.write(Path.of("reports/r4/R4-03-02/synthetic-contract.docx"),docx);
            var receipt=receive(scope.tasks(),alice,DocumentTaskRepository.DOCX,docx,"contract.docx");
            assertTrue(scope.worker().processOne());
            var done=scope.tasks().task(alice,receipt.id());
            assertEquals("READY",done.status(),done.diagnostic());
            var blocks=scope.contracts().blocks(alice,done.candidateId());
            assertTrue(blocks.size()>=3,blocks.toString());
            assertTrue(blocks.stream().anyMatch(b->b.get("text_content").toString().contains("首重 28.00 CNY")));
            assertTrue(blocks.stream().anyMatch(b->b.get("text_content").toString().contains("2026-01-01")));
            var image=blocks.stream().filter(b->b.get("has_image").equals(Boolean.TRUE)).findFirst().orElseThrow();
            assertTrue(image.get("text_content").toString().contains("1200"),"embedded image OCR text");
            var output=new ByteArrayOutputStream();scope.contracts().blockImage(alice,done.candidateId(),((Number)image.get("block_number")).intValue(),output);
            assertTrue(output.size()>0);
            // Build a draft on the DOCX candidate and review the first-weight field from a paragraph.
            var terms=new ContractTerms("CN","DOCX-EVIDENCE",ContractTerms.ROUTE,ContractTerms.SERVICE,ContractTerms.CURRENCY,
                LocalDate.of(2026,1,1),LocalDate.of(2026,12,31),5000,ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,
                500,100,2800,400,true,"合同约定偏远地区在交运时已确认授权方可收取",1200,800,
                ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED,ContractTerms.ROUNDING,done.candidateId());
            UUID version=scope.contracts().draft(alice,UUID.randomUUID(),terms,write(terms.toJson()));
            var details=scope.contracts().reviewDetails(alice,version);
            assertEquals("DOCX",details.get("sourceKind"));
            assertTrue(((List<?>)details.get("pages")).isEmpty());
            var sourceBlock=blocks.stream().filter(b->b.get("text_content").toString().contains("首重 28.00 CNY")).findFirst().orElseThrow();
            int number=((Number)sourceBlock.get("block_number")).intValue();
            String anchorId=parse(sourceBlock.get("anchors").toString()).get(0).path("id").asText();
            var manual=ContractFieldEvidence.FIELDS.stream().map(f->new ContractFieldEvidence.Item(f,"MANUAL",0,List.of(),"对照合成DOCX原件逐项人工核对并记录依据",number)).toList();
            var items=new ArrayList<>(manual);
            items.set(ContractFieldEvidence.FIELDS.indexOf("firstCents"),new ContractFieldEvidence.Item("firstCents","SOURCE",0,List.of(anchorId),"",number));
            var request=new ContractFieldEvidence.Review(details.get("termsHash").toString(),items,true);
            var forged=new ArrayList<>(manual);
            forged.set(0,new ContractFieldEvidence.Item("carrier","SOURCE",1,List.of(anchorId),""));
            assertThrows(IllegalArgumentException.class,()->scope.contracts().review(alice,version,new ContractFieldEvidence.Review(details.get("termsHash").toString(),forged,true)),
                "a fabricated DOCX page number is rejected");
            var crossBlock=new ArrayList<>(manual);
            crossBlock.set(ContractFieldEvidence.FIELDS.indexOf("firstCents"),new ContractFieldEvidence.Item("firstCents","SOURCE",0,List.of("b999"),"",number));
            assertThrows(IllegalArgumentException.class,()->scope.contracts().review(alice,version,new ContractFieldEvidence.Review(details.get("termsHash").toString(),crossBlock,true)));
            UUID review=scope.contracts().review(alice,version,request);
            assertNotNull(review);
            var stored=parse(admin.queryForObject("select items::text from tariff_field_review where id=?",String.class,review));
            var first=stored.get(ContractFieldEvidence.FIELDS.indexOf("firstCents"));
            assertEquals("SOURCE",s(first,"mode"));
            assertEquals(number,first.path("block").asInt());
            assertEquals("2800",s(first,"value"));
            scope.contracts().submit(alice,version);scope.contracts().approve(alice,version);scope.contracts().publish(alice,version);
            assertEquals("PUBLISHED",admin.queryForObject("select status from tariff_version where id=?",String.class,version));
            assertEquals("DOCX",admin.queryForObject("select source_kind from tariff_field_review where id=?",String.class,review));
            // Archive protections happen before POI expands the document.
            assertEquals("MACRO_DOCUMENT",docxFailure(scope.parser(),rebuild(docx,zip->put(zip,"word/vbaProject.bin","macro".getBytes()))));
            assertEquals("EXTERNAL_LINK",docxFailure(scope.parser(),rebuild(docx,zip->put(zip,"word/_rels/document.xml.rels",
                "<Relationships><Relationship Id=\"rId9\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink\" Target=\"http://example.invalid\" TargetMode=\"External\"/></Relationships>".getBytes()))));
            assertEquals("EMBEDDED_OBJECT",docxFailure(scope.parser(),rebuild(docx,zip->put(zip,"word/embeddings/oleObject1.bin","ole".getBytes()))));
            assertEquals("INVALID_ARCHIVE_PATH",docxFailure(scope.parser(),rebuild(docx,zip->put(zip,"../escape.xml","x".getBytes()))));
            assertEquals("ENTRY_LIMIT",docxFailure(scope.parser(),rebuild(docx,zip->{for(int i=0;i<2100;i++)put(zip,"word/media/dummy-"+i+".bin","x".getBytes());})));
        }finally{SecurityContextHolder.clearContext();scope.owner().close();}
    }
    static String docxFailure(DocumentParser parser,byte[] bytes) throws Exception {
        try(var parsed=parser.parseDocx(bytes,null)){assertEquals("FAILED",parsed.status);return parsed.reason;}
    }
    interface ZipEditor {void edit(ZipOutputStream zip) throws IOException;}
    static void put(ZipOutputStream zip,String name,byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));zip.write(bytes);zip.closeEntry();
    }
    static byte[] rebuild(byte[] source,ZipEditor editor) throws IOException {
        var output=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(output);var input=new ZipInputStream(new ByteArrayInputStream(source))){
            ZipEntry entry;
            while((entry=input.getNextEntry())!=null){
                if(entry.getName().startsWith("word/_rels/document.xml.rels")||entry.getName().startsWith("word/vbaProject.bin"))continue;
                zip.putNextEntry(new ZipEntry(entry.getName()));input.transferTo(zip);zip.closeEntry();
            }
            editor.edit(zip);
        }
        return output.toByteArray();
    }
    static byte[] docx() throws Exception {
        try(var doc=new org.apache.poi.xwpf.usermodel.XWPFDocument()){
            doc.createParagraph().createRun().setText("中美小包合同 DOCX-2026 中国至美国 标准小包 人民币");
            doc.createParagraph().createRun().setText("首重 28.00 CNY，首重 500 克，续重 100 克，续重 4.00 元");
            doc.createParagraph().createRun().setText("旺季费按基础运费 8% 计算并四舍五入到分，续重向上取整");
            var table=doc.createTable(2,2);
            table.getRow(0).getCell(0).setText("生效日期");
            table.getRow(0).getCell(1).setText("2026-01-01 至 2026-12-31");
            table.getRow(1).getCell(0).setText("偏远费");
            table.getRow(1).getCell(1).setText("偏远地区在交运时已确认授权方可收取；偏远费 12.00 CNY");
            var image=new java.awt.image.BufferedImage(1200,500,java.awt.image.BufferedImage.TYPE_INT_RGB);
            var graphics=image.createGraphics();graphics.setColor(java.awt.Color.WHITE);graphics.fillRect(0,0,1200,500);
            graphics.setColor(java.awt.Color.BLACK);graphics.setFont(new java.awt.Font("Arial",java.awt.Font.PLAIN,80));
            graphics.drawString("EMBEDDED 1200",80,200);graphics.dispose();
            var png=new ByteArrayOutputStream();javax.imageio.ImageIO.write(image,"png",png);
            var run=doc.createParagraph().createRun();
            run.addPicture(new ByteArrayInputStream(png.toByteArray()),org.apache.poi.xwpf.usermodel.Document.PICTURE_TYPE_PNG,"scan.png",
                org.apache.poi.util.Units.toEMU(400),org.apache.poi.util.Units.toEMU(160));
            image.flush();
            var out=new ByteArrayOutputStream();doc.write(out);return out.toByteArray();
        }
    }
}
