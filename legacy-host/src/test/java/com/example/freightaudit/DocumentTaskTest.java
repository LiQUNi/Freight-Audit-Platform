package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import static com.example.freightaudit.Json.*;
import com.example.freightaudit.boundary.*;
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
    @AfterEach void clear(){SecurityContextHolder.clearContext();com.example.freightaudit.security.IdentityContext.clear();cleanupSeeds();}
    /** The queue directory and storage budgets are instance-wide, so seeded rows must not leak between tests. */
    static void cleanupSeeds(){
        if(pg==null||!pg.isRunning())return;
        try(var owner=pool(pg.getUsername(),pg.getPassword())){
            var admin=new JdbcTemplate(owner);
            admin.update("delete from document_task where created_by='seed'");
            admin.update("delete from document_task_directory where id not in (select id from document_task)");
            admin.execute("alter table source_document disable trigger source_document_immutable");
            try{admin.update("delete from source_document where uploaded_by='seed'");}
            finally{admin.execute("alter table source_document enable trigger source_document_immutable");}
            admin.update("delete from tariff_candidate where actor='seed'");
        }
    }

    static HikariDataSource pool(String user,String password){
        var c=new HikariConfig();c.setJdbcUrl(pg.getJdbcUrl());c.setUsername(user);c.setPassword(password);
        c.setMaximumPoolSize(3);c.setMinimumIdle(0);return new HikariDataSource(c);
    }
    static record Scope(String role,HikariDataSource owner,TenantAccess access,JdbcTemplate jdbc,TenantTransactions tx,
        ContractRepository contracts,DocumentTaskRepository tasks,DocumentTaskService uploads,DocumentParser parser,
        DocumentTaskWorker worker,SourceDocuments documents,com.example.freightaudit.reconciliation.ParcelRelationRepository relations,
        com.example.freightaudit.reconciliation.BillCandidateRepository bills,
        com.example.freightaudit.ingestion.ParcelRelationImportService importer,
        com.example.freightaudit.ingestion.BillCandidateImportService billUploads,
        DocumentIntake intake,ExtractionEvidence evidence,CandidateConfirmation confirmation,
        TestMappers.LegacyMappers mappers) {}
    static Scope scope(String prefix,String... users) throws Exception {
        HikariDataSource owner=pool(pg.getUsername(),pg.getPassword());var admin=new JdbcTemplate(owner);
        String role=prefix+"_runtime",password=UUID.randomUUID().toString();
        admin.execute("create role "+role+" login password '"+password+"' nosuperuser nobypassrls");
        admin.execute("grant usage on schema public to "+role);
        admin.execute("grant select,insert,update,delete on tariff_version,tariff_candidate,tariff_candidate_page,tariff_candidate_block,tariff_field_review,source_document,audit_event,audit_alert,document_task,extraction,document_task_image,bill_candidate,bill_candidate_line,tariff_rate_attachment,tariff_rate_row,tariff_rate_mapping,tariff_version_attachment,dataset,audit_run,parcel_input_revision,parcel_shipment,parcel_shipment_revision,carrier_statement,charge_line,charge_revision,input_charge,charge_adjustment,expected_charge,charge_assessment,charge_finding,charge_duplicate_review to "+role);
        admin.execute("grant usage,select on all sequences in schema public to "+role);
        admin.execute("grant execute on all functions in schema public to "+role);
        for(String user:users)admin.update("insert into app_user(username,password_hash,role,space) values(?, 'unused','OWNER',?)",user,"user:"+user);
        var runtime=pool(role,password);var scoped=new TenantDataSource(runtime);
        var jdbc=new JdbcTemplate(scoped);var access=new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
        var tx=new TenantTransactions(new DataSourceTransactionManager(scoped),TestMappers.tenants(scoped),access);
        var m=TestMappers.legacy(scoped);
        var contracts=new ContractRepository(m.contractWrites(),m.rateAttachments(),tx,TestMappers.contracts(scoped),new com.example.freightaudit.contract.CandidateEvidence(m.candidateEvidence(),tx,null,null,false),null);var tasks=new DocumentTaskRepository(m.documentTasks(),tx);
        var parser=new DocumentParser();var uploads=new DocumentTaskService(tasks,access);
        var p6b=TestMappers.p6b(scoped);
        var relations=new com.example.freightaudit.reconciliation.ParcelRelationRepository(p6b.relations(),tx);
        var bills=new com.example.freightaudit.reconciliation.BillCandidateRepository(m.billCandidates(),tx);
        var importer=new com.example.freightaudit.ingestion.ParcelRelationImportService(relations,access,
            new com.example.freightaudit.security.AlertRepository(p6b.alerts(),new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));
        var intake=new LocalDocumentIntake(uploads);
        var identity=new LocalIdentityAccess(access);
        var billUploads=new com.example.freightaudit.ingestion.BillCandidateImportService(relations,bills,tasks,intake,importer,access);
        var confirmation=new LocalCandidateConfirmation(billUploads,contracts);
        var handoff=new LocalCandidateHandoff(contracts,bills);
        var documents=new SourceDocuments(m.sourceDocuments(),tx);
        var evidence=new LocalExtractionEvidence(contracts,documents,tasks);
        var worker=new DocumentTaskWorker(tasks,handoff,parser,identity,
            new com.example.freightaudit.security.AlertRepository(p6b.alerts(),new io.micrometer.core.instrument.simple.SimpleMeterRegistry()),true);
        return new Scope(role,owner,access,jdbc,tx,contracts,tasks,uploads,parser,worker,documents,relations,bills,importer,billUploads,
            intake,evidence,confirmation,m);
    }
    static TenantContext login(TenantAccess access,String user){
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user,null,List.of()));
        // V3-03-C：连接期不再查身份表，测试直读时显式绑定已解析租户。
        com.example.freightaudit.security.IdentityContext.clear();
        com.example.freightaudit.security.IdentityContext.open("user:"+user,user,null);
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
            assertEquals("268435456",admin.queryForObject("select metrics->>'javaMaxHeapBytes' from document_task where id=?",String.class,receipt.id()),
                "per-document heap budget");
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
    static byte[] png(String text) throws Exception {
        var image=new java.awt.image.BufferedImage(900,260,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var graphics=image.createGraphics();graphics.setColor(java.awt.Color.WHITE);graphics.fillRect(0,0,900,260);
        graphics.setColor(java.awt.Color.BLACK);graphics.setFont(new java.awt.Font("Arial",java.awt.Font.PLAIN,60));
        graphics.drawString(text,40,150);graphics.dispose();
        var out=new ByteArrayOutputStream();javax.imageio.ImageIO.write(image,"png",out);image.flush();return out.toByteArray();
    }
    static ContractTerms terms(UUID candidate){
        return new ContractTerms("CN","IMG-2026",ContractTerms.ROUTE,ContractTerms.SERVICE,ContractTerms.CURRENCY,
            LocalDate.of(2026,1,1),LocalDate.of(2026,12,31),5000,ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,
            500,100,2800,400,true,"合同约定偏远地区在交运时已确认授权方可收取",1200,0,
            ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED,ContractTerms.ROUNDING,candidate);
    }

    @Test void imageContractAndBillCandidateFlow() throws Exception {
        var scope=scope("d07","d07_alice","d07_bob");
        try{
            var admin=new JdbcTemplate(scope.owner());var alice=login(scope.access(),"d07_alice");
            var one=new org.springframework.mock.web.MockMultipartFile("file","contract-1.png","image/png",png("CONTRACT FIRST 28.00"));
            var two=new org.springframework.mock.web.MockMultipartFile("file","contract-2.png","image/png",png("REMOTE 12.00"));
            var receipt=scope.uploads().receiveImages(DocumentTaskRepository.IMAGE,List.of(one,two),Map.of());
            var same=scope.uploads().receiveImages(DocumentTaskRepository.IMAGE,List.of(one,two),Map.of());
            assertEquals(receipt.get("taskId"),same.get("taskId"),"the same ordered image group is received once");
            assertThrows(IllegalArgumentException.class,()->scope.uploads().receiveImages(DocumentTaskRepository.IMAGE,
                List.of(new org.springframework.mock.web.MockMultipartFile("file","fake.png","image/png","not an image".getBytes())),Map.of()));
            assertTrue(scope.worker().processOne());
            UUID imageTask=(UUID)receipt.get("taskId");
            var done=scope.tasks().task(alice,imageTask);
            assertEquals("READY",done.status(),done.diagnostic());
            var pages=scope.contracts().pages(alice,done.candidateId());
            assertEquals(2,pages.size());
            assertEquals("IMAGE",admin.queryForObject("select source_kind from tariff_candidate where id=?",String.class,done.candidateId()));
            assertEquals(2,admin.queryForObject("select count(*) from document_task_image where task_id=?",Integer.class,imageTask));
            assertEquals(2,admin.queryForObject("select count(*) from source_document where space='user:d07_alice' and kind='CONTRACT'",Integer.class));
            var terms=terms(done.candidateId());
            UUID version=scope.contracts().draft(alice,UUID.randomUUID(),terms,write(terms.toJson()));
            var details=scope.contracts().reviewDetails(alice,version);
            assertEquals("IMAGE",details.get("sourceKind"));
            var manual=ContractFieldEvidence.FIELDS.stream()
                .map(f->new ContractFieldEvidence.Item(f,"MANUAL",1,List.of(),"对照图片合同原件逐项人工核对并记录本次依据")).toList();
            var forged=new ArrayList<>(manual);
            forged.set(0,new ContractFieldEvidence.Item("carrier","MANUAL",9,List.of(),"伪造页码不应被接受"));
            assertThrows(IllegalArgumentException.class,()->scope.contracts().review(alice,version,
                new ContractFieldEvidence.Review(details.get("termsHash").toString(),forged,true)));
            UUID review=scope.contracts().review(alice,version,new ContractFieldEvidence.Review(details.get("termsHash").toString(),manual,true));
            assertEquals("IMAGE",admin.queryForObject("select source_kind from tariff_field_review where id=?",String.class,review));
            assertEquals("IMAGE",parse(admin.queryForObject("select items::text from tariff_field_review where id=?",String.class,review)).get(0).path("source").asText());
            scope.contracts().submit(alice,version);scope.contracts().approve(alice,version);scope.contracts().publish(alice,version);
            assertEquals("PUBLISHED",admin.queryForObject("select status from tariff_version where id=?",String.class,version));
            var warehouse=new org.springframework.mock.web.MockMultipartFile("warehouse","warehouse.csv","text/csv",
                "运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\n1Z999,2026-03-02,500,10,10,10,是,否\n"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var emptyBills=new org.springframework.mock.web.MockMultipartFile("bills","bills.csv","text/csv",
                "账单号,行号,运单号,费目,计费克,收费分\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var preview=scope.importer().preview("CN","IMG-2026",warehouse,emptyBills);
            var imported=scope.importer().confirm("图片合同运单","CN","IMG-2026",warehouse,emptyBills,preview.get("hash").toString());
            assertNotNull(imported.get("id"));
            // A bill original is reviewed into typed lines, then confirmed into charge facts.
            var billImage=new org.springframework.mock.web.MockMultipartFile("file","bill-1.png","image/png",png("BILL TOTAL 42.00"));
            var uploaded=scope.billUploads().upload("CN","IMG-2026","S-001",List.of(billImage));
            UUID billTask=(UUID)uploaded.get("taskId");
            assertTrue(scope.worker().processOne());
            var billRow=scope.bills().byTask(alice,billTask);
            assertNotNull(billRow,billRow==null?String.valueOf(uploaded.get("diagnostic")):"");
            UUID bill=(UUID)billRow.get("id");
            var detail=scope.bills().detail(alice,bill);
            assertFalse(((List<?>)detail.get("pages")).isEmpty());
            assertThrows(IllegalArgumentException.class,()->scope.billUploads().saveLines(bill,
                new com.example.freightaudit.ingestion.BillCandidateImportService.LinesRequest(List.of(
                    new com.example.freightaudit.ingestion.BillCandidateImportService.LineInput(1,"1","1Z999","BASE","ORIGINAL","",500,3000,1,List.of("p1-w999"),"")))));
            var saved=scope.billUploads().saveLines(bill,new com.example.freightaudit.ingestion.BillCandidateImportService.LinesRequest(List.of(
                new com.example.freightaudit.ingestion.BillCandidateImportService.LineInput(1,"1","1Z999","BASE","ORIGINAL","",500,3000,1,List.of(),"人工录入：账单图片基础费 30.00 元"),
                new com.example.freightaudit.ingestion.BillCandidateImportService.LineInput(2,"2","1Z999","REMOTE","ORIGINAL","",500,1200,1,List.of(),"人工录入：账单图片偏远费 12.00 元"))));
            assertEquals(2,((List<?>)saved.get("lines")).size());
            var confirmed=scope.confirmation().confirmBill(bill);
            UUID input=(UUID)confirmed.get("id");
            assertEquals("PUBLISHED",admin.queryForObject("select status from parcel_input_revision where id=?",String.class,input));
            assertEquals(1,admin.queryForObject("select count(*) from parcel_shipment_revision where input_revision_id=?",Integer.class,input));
            assertEquals(2,admin.queryForObject("select count(*) from charge_revision where space='user:d07_alice'",Integer.class));
            var eligible=admin.queryForList("select net_billed,difference from charge_assessment where space='user:d07_alice' and eligibility='ELIGIBLE'");
            assertEquals(1,eligible.size(),admin.queryForList("select r.fee_code,a.calculation_state,a.quality,a.conclusion,a.eligibility,a.net_billed,a.difference from charge_assessment a join charge_revision r on r.space=a.space and r.id=a.charge_revision_id where a.space='user:d07_alice'").toString());
            assertEquals(0,new java.math.BigDecimal("30.00").compareTo((java.math.BigDecimal)eligible.getFirst().get("net_billed")));
            assertEquals(0,new java.math.BigDecimal("2.00").compareTo((java.math.BigDecimal)eligible.getFirst().get("difference")));
            assertEquals("CONFIRMED",admin.queryForObject("select status from bill_candidate where id=?",String.class,bill));
            assertThrows(IllegalArgumentException.class,()->scope.confirmation().confirmBill(bill));
            assertThrows(org.springframework.dao.DataAccessException.class,()->admin.update(
                "update bill_candidate_line set amount_cents=1 where space='user:d07_alice' and bill_id=?",bill));
            var bob=login(scope.access(),"d07_bob");
            assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->scope.bills().detail(bob,bill));
            assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->scope.tasks().task(bob,imageTask));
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

    // R4-03-04 attack and budget matrix ---------------------------------------
    static byte[] pdfPages(int count) throws Exception {
        try(var pdf=new PDDocument()){
            for(int i=0;i<count;i++)pdf.addPage(new PDPage());
            var out=new ByteArrayOutputStream();pdf.save(out);return out.toByteArray();
        }
    }
    static byte[] pdfBox(float width,float height) throws Exception {
        try(var pdf=new PDDocument()){
            var page=new PDPage(new org.apache.pdfbox.pdmodel.common.PDRectangle(width,height));
            pdf.addPage(page);
            try(var content=new PDPageContentStream(pdf,page)){
                content.beginText();content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),10);
                content.newLineAtOffset(10,10);content.showText("PIXEL");content.endText();
            }
            var out=new ByteArrayOutputStream();pdf.save(out);return out.toByteArray();
        }
    }
    static byte[] encryptedPdf() throws Exception {
        try(var pdf=new PDDocument()){
            pdf.addPage(new PDPage());
            var policy=new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy("owner","user",
                new org.apache.pdfbox.pdmodel.encryption.AccessPermission());
            policy.setEncryptionKeyLength(128);
            pdf.protect(policy);
            var out=new ByteArrayOutputStream();pdf.save(out);return out.toByteArray();
        }
    }
    /** Seven legal per-entry 32 MiB members inflate past the 200 MiB container budget while staying tiny on disk. */
    static byte[] docxArchiveBomb() throws Exception {
        var out=new ByteArrayOutputStream();byte[] chunk=new byte[1024*1024];int members=7,chunks=32;
        try(var zip=new ZipOutputStream(out)){
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write("<Types/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write("<document/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
            for(int i=1;i<=members;i++){
                zip.putNextEntry(new ZipEntry("word/media/padding"+i+".bin"));
                for(int j=0;j<chunks;j++)zip.write(chunk);
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
    static byte[] xlsxWithFormula() throws Exception {
        try(var book=new org.apache.poi.xssf.usermodel.XSSFWorkbook()){
            var row=book.createSheet("Rates").createRow(0);
            row.createCell(0).setCellValue(1);row.createCell(1).setCellFormula("A1+1");
            var out=new ByteArrayOutputStream();book.write(out);return out.toByteArray();
        }
    }
    static byte[] xlsxExternalLink() throws Exception {
        var out=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(out)){
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write("<Types/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
            zip.putNextEntry(new ZipEntry("xl/workbook.xml"));
            zip.write("<workbook/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
            zip.putNextEntry(new ZipEntry("xl/externallinks/externalLink1.xml"));
            zip.write("<externalLink/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
        }
        return out.toByteArray();
    }
    static DocumentTaskRepository.Receipt receive(DocumentTaskRepository tasks,TenantContext tenant,String kind,
            byte[] bytes,String filename,String mediaType) throws Exception {
        return tasks.receive(tenant,kind,com.example.freightaudit.ingestion.AuditStore.hash(bytes),filename,mediaType,
            bytes.length,new ByteArrayInputStream(bytes));
    }
    static void attack(Scope scope,TenantContext tenant,String name,String kind,byte[] bytes,String media,
            String diagnostic,String guidance) throws Exception {
        var receipt=receive(scope.tasks(),tenant,kind,bytes,name,media);
        assertTrue(scope.worker().processOne(),"worker processes "+name);
        var task=scope.tasks().task(tenant,receipt.id());
        assertEquals("FAILED",task.status(),name);
        assertNull(task.candidateId(),name);
        assertEquals(diagnostic,task.diagnostic(),name);
        assertTrue(DocumentTaskService.reason(task.diagnostic()).contains(guidance),
            name+" guidance: "+DocumentTaskService.reason(task.diagnostic()));
    }
    static void seedTask(JdbcTemplate admin,String space,String status,long bytes,int index){
        String sha=String.format("%064x",index);
        UUID source=UUID.randomUUID(),task=UUID.randomUUID();
        admin.update("insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content)"
            +" values(?,?,'CONTRACT',?,'application/pdf','seed.pdf',1,'seed',decode('00','hex'))",source,space,sha);
        admin.update("insert into document_task(id,space,kind,sha256,filename,media_type,byte_size,source_document_id,"
            +"created_by,created_role,context,status) values(?,?,'CONTRACT_PDF',?,'seed.pdf','application/pdf',?,?,"
            +"'seed','OWNER','{}'::jsonb,?)",task,space,sha,bytes,source,status);
    }

    static void seedSource(JdbcTemplate admin,String space,long bytes,int index){
        String sha=String.format("%064x",index);
        UUID candidate=UUID.randomUUID(),source=UUID.randomUUID();
        admin.update("insert into tariff_candidate(id,space,actor,source_hash,masked_source,prediction,model,prompt_version)"
            +" values(?,?,'seed',repeat('0',64),'','{}'::jsonb,'test','v1')",candidate,space);
        admin.update("insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,candidate_id)"
            +" values(?,?,'CONTRACT',?,'application/pdf','seed.pdf',?,'seed',?)",source,space,sha,bytes,candidate);
    }

    @Test void attackInputsFailClosedAndKeepOriginals() throws Exception {
        var scope=scope("d05x","d05x_alice");
        var admin=new JdbcTemplate(scope.owner());var alice=login(scope.access(),"d05x_alice");
        attack(scope,alice,"corrupt.pdf",DocumentTaskRepository.PDF,
            "%PDF-1.4\nthis is not a pdf".getBytes(java.nio.charset.StandardCharsets.UTF_8),"application/pdf","INVALID_OR_UNSUPPORTED_PDF","损坏");
        attack(scope,alice,"encrypted.pdf",DocumentTaskRepository.PDF,encryptedPdf(),"application/pdf","ENCRYPTED_PDF","未加密");
        attack(scope,alice,"pages.pdf",DocumentTaskRepository.PDF,pdfPages(31),"application/pdf","PAGE_LIMIT","30 页");
        attack(scope,alice,"pixel.pdf",DocumentTaskRepository.PDF,pdfBox(6000,3000),"application/pdf","PIXEL_LIMIT","1200 万像素");
        attack(scope,alice,"bomb.docx",DocumentTaskRepository.DOCX,docxArchiveBomb(),
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document","ARCHIVE_LIMIT","超限");
        var disguised=receive(scope.tasks(),alice,DocumentTaskRepository.DOCX,pdf("DISGUISED AS DOCX"),"fake.docx","application/pdf");
        assertTrue(scope.worker().processOne());
        var failed=scope.tasks().task(alice,disguised.id());
        assertEquals("FAILED",failed.status());assertNull(failed.candidateId());
        assertTrue(DocumentTaskService.reason(failed.diagnostic()).contains("损坏"));
        var formula=scope.parser().parseXlsx(xlsxWithFormula(),null);
        assertEquals("FAILED",formula.status);assertEquals("FORMULA_CELL",formula.reason);formula.close();
        var external=scope.parser().parseXlsx(xlsxExternalLink(),null);
        assertEquals("FAILED",external.status);assertEquals("EXTERNAL_LINK",external.reason);external.close();
        byte[] imageBytes=pdf("IMAGE");
        var image=new org.springframework.mock.web.MockMultipartFile("files","fake.png","image/png",imageBytes);
        assertThrows(IllegalArgumentException.class,()->scope.uploads().receiveImages(DocumentTaskRepository.IMAGE,List.of(image),Map.of()));
        assertEquals(6,admin.queryForObject("select count(*) from source_document where space='user:d05x_alice' and content is not null",Integer.class));
        assertEquals(0,admin.queryForObject("select count(*) from tariff_candidate where space='user:d05x_alice'",Integer.class));
    }

    @Test void quotasRejectBeforeStoring() throws Exception {
        var saved=scope("d05q1","d05q1_alice");
        var savedAdmin=new JdbcTemplate(saved.owner());var savedOwner=login(saved.access(),"d05q1_alice");
        for(int i=0;i<DocumentTaskRepository.MAX_SAVED_PER_SPACE;i++)
            seedTask(savedAdmin,"user:d05q1_alice","READY",1,i+1);
        var savedError=assertThrows(IllegalStateException.class,()->
            receive(saved.tasks(),savedOwner,DocumentTaskRepository.PDF,pdf("SAVED LIMIT"),"saved.pdf"));
        assertTrue(savedError.getMessage().contains("100"),savedError.getMessage());

        var bytes=scope("d05q2","d05q2_alice");
        var bytesAdmin=new JdbcTemplate(bytes.owner());var bytesOwner=login(bytes.access(),"d05q2_alice");
        seedSource(bytesAdmin,"user:d05q2_alice",DocumentTaskRepository.MAX_SPACE_BYTES,300);
        var bytesError=assertThrows(IllegalStateException.class,()->
            receive(bytes.tasks(),bytesOwner,DocumentTaskRepository.PDF,pdf("SPACE BYTES"),"bytes.pdf"));
        assertTrue(bytesError.getMessage().contains("1 GiB"),bytesError.getMessage());

        var instance=scope("d05q3","d05q3_alice");
        var instanceAdmin=new JdbcTemplate(instance.owner());var instanceOwner=login(instance.access(),"d05q3_alice");
        for(int i=0;i<10;i++)seedSource(instanceAdmin,"user:q"+i,DocumentTaskRepository.MAX_SPACE_BYTES,400+i);
        var instanceError=assertThrows(IllegalStateException.class,()->
            receive(instance.tasks(),instanceOwner,DocumentTaskRepository.PDF,pdf("INSTANCE BYTES"),"instance.pdf"));
        assertTrue(instanceError.getMessage().contains("10 GiB"),instanceError.getMessage());
        cleanupSeeds();

        var backlog=scope("d05q4","d05q4_alice");
        var backlogAdmin=new JdbcTemplate(backlog.owner());var backlogOwner=login(backlog.access(),"d05q4_alice");
        for(int i=0;i<DocumentTaskRepository.MAX_BACKLOG;i++)seedTask(backlogAdmin,"user:b"+i,"QUEUED",1,200+i);
        var backlogError=assertThrows(IllegalStateException.class,()->
            receive(backlog.tasks(),backlogOwner,DocumentTaskRepository.PDF,pdf("BACKLOG"),"backlog.pdf"));
        assertTrue(backlogError.getMessage().contains("队列已满"),backlogError.getMessage());
    }

    @Test void boundaryPortsKeepReceiptHandoffAtomicAndRejectRevokedWorker() throws Exception {
        var scope=scope("b01","b01_alice","b01_bob");
        try{
            var admin=new JdbcTemplate(scope.owner());var alice=login(scope.access(),"b01_alice");
            byte[] first=pdf("BOUNDARY FIRST 2800");
            Path temp=Files.createTempFile("boundary-",".pdf");Files.write(temp,first);
            var receipt=scope.intake().receive(new DocumentIntake.Receipt(DocumentTaskRepository.PDF,
                "boundary.pdf","application/pdf",first.length,com.example.freightaudit.ingestion.AuditStore.hash(first),temp),Map.of());
            UUID task=(UUID)receipt.get("taskId");
            assertTrue(Files.notExists(temp),"the receipt consumes the handed temporary file");
            Path again=Files.createTempFile("boundary-",".pdf");Files.write(again,first);
            var same=scope.intake().receive(new DocumentIntake.Receipt(DocumentTaskRepository.PDF,
                "renamed.pdf","application/pdf",first.length,com.example.freightaudit.ingestion.AuditStore.hash(first),again),Map.of());
            assertEquals(task,same.get("taskId"),"same tenant/content is received once through the port");
            assertTrue(scope.worker().processOne());
            assertEquals("READY",scope.intake().status(task).get("status"));
            UUID candidate=(UUID)scope.intake().status(task).get("id");
            assertNotNull(candidate);
            var original=scope.evidence().candidateOriginal(alice,candidate);
            assertArrayEquals(first,scope.evidence().smallOriginal(alice,original),"evidence returns the original bytes");
            assertEquals(1,scope.evidence().pages(alice,candidate).size());
            // Evidence is tenant scoped, not addressable by id alone.
            var bob=login(scope.access(),"b01_bob");
            assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,
                ()->scope.evidence().candidateOriginal(bob,candidate));
            assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->scope.evidence().pages(bob,candidate));
            login(scope.access(),"b01_alice");
            // A failed candidate handoff must never leave a READY task without its candidate.
            admin.execute("revoke insert on tariff_candidate from "+scope.role());
            byte[] second=pdf("BOUNDARY SECOND 2900");
            Path failedTemp=Files.createTempFile("boundary-",".pdf");Files.write(failedTemp,second);
            var failed=scope.intake().receive(new DocumentIntake.Receipt(DocumentTaskRepository.PDF,
                "failed.pdf","application/pdf",second.length,com.example.freightaudit.ingestion.AuditStore.hash(second),failedTemp),Map.of());
            UUID failedTask=(UUID)failed.get("taskId");
            assertTrue(scope.worker().processOne());
            var failedStatus=scope.intake().status(failedTask);
            assertEquals("FAILED",failedStatus.get("status"),"handoff failure is surfaced as a failed task");
            assertNull(failedStatus.get("id"),"a failed handoff exposes no candidate");
            admin.execute("grant insert on tariff_candidate to "+scope.role());
            assertEquals(0,admin.queryForObject("select count(*) from document_task where space='user:b01_alice' "
                +"and status='READY' and candidate_id is null",Integer.class),"READY implies a visible candidate");
            // A revoked uploader is not rebuilt into a background identity.
            byte[] third=pdf("BOUNDARY THIRD 3000");
            Path thirdTemp=Files.createTempFile("boundary-",".pdf");Files.write(thirdTemp,third);
            var queued=scope.intake().receive(new DocumentIntake.Receipt(DocumentTaskRepository.PDF,
                "revoked.pdf","application/pdf",third.length,com.example.freightaudit.ingestion.AuditStore.hash(third),thirdTemp),Map.of());
            admin.update("update app_user set enabled=false where username='b01_alice'");
            scope.worker().processOne();
            assertEquals("CANCELLED",admin.queryForObject("select status from document_task where id=?",String.class,queued.get("taskId")));
            assertEquals("AUTHORIZATION_REVOKED",admin.queryForObject("select diagnostic from document_task where id=?",String.class,queued.get("taskId")));
        }finally{SecurityContextHolder.clearContext();scope.owner().close();}
    }
}
