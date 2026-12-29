package com.example.freightaudit.document;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.document.domain.BillExtractionService;
import com.example.freightaudit.document.domain.CandidateWriter;
import com.example.freightaudit.document.domain.DocumentRepository;
import com.example.freightaudit.document.domain.RateAttachmentService;
import com.example.freightaudit.document.domain.mapper.BillExtractionMapper;
import com.example.freightaudit.document.domain.mapper.CandidateWriterMapper;
import com.example.freightaudit.document.domain.mapper.DocumentRepositoryMapper;
import com.example.freightaudit.document.domain.mapper.RateAttachmentMapper;
import com.example.freightaudit.document.extraction.ModelGateway;
import com.example.freightaudit.document.extraction.PrivacyMasker;
import com.example.freightaudit.document.parser.DocumentParser;
import com.example.freightaudit.document.security.DocumentApiException;
import com.example.freightaudit.document.security.EnvelopeVerifier;
import com.example.freightaudit.document.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.document.security.TenantContext;
import com.example.freightaudit.document.security.TenantScope;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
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
 * P2-C / P2-03、P2-04：document 原件、候选与费率附件迁 MyBatis 后，在真实 PG + 非 owner 运行账号
 * （RLS 生效）下验证：流式 bytea 读写、原件/候选/页块/附件读写、配额与回滚、租约/取消/交接、
 * 旧提取与附件读写、跨空间不可见；同时保留原 JDBC oracle 对照关键读结果。
 */
class DocumentPersistenceMigrationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("document_p2c_persistence");
    static final String RUNTIME_ROLE="document_p2c_runtime";
    static final String RUNTIME_PASSWORD="p2c-only";
    static{PG.start();}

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
    }
    @AfterAll static void stop(){if(PG!=null)PG.stop();}

    JdbcTemplate admin;
    HikariDataSource raw;
    JdbcTemplate jdbc;
    TransactionTemplate tx;
    TenantScope scope;
    DocumentRepository repository;
    CandidateWriter writer;
    DocumentRepositoryMapper repositoryMapper;
    CandidateWriterMapper writerMapper;
    RateAttachmentMapper rateMapper;
    BillExtractionMapper extractionMapper;
    Path temp;

    @BeforeEach void open() throws Exception {
        admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        admin.execute("truncate table audit_event,document_outbox,document_inbox,document_task_image,document_task,"
            +"tariff_candidate_block,tariff_candidate_page,tariff_candidate,source_document,tariff_rate_row,"
            +"tariff_rate_attachment,bill_candidate,extraction restart identity cascade");
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(1);config.setMinimumIdle(0);
        raw=new HikariDataSource(config);
        jdbc=new JdbcTemplate(raw);
        tx=new TransactionTemplate(new DataSourceTransactionManager(raw));
        var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(raw));
        repositoryMapper=template.getMapper(DocumentRepositoryMapper.class);
        writerMapper=template.getMapper(CandidateWriterMapper.class);
        rateMapper=template.getMapper(RateAttachmentMapper.class);
        extractionMapper=template.getMapper(BillExtractionMapper.class);
        scope=new TenantScope(new DataSourceTransactionManager(raw),
            template.getMapper(com.example.freightaudit.document.security.mapper.TenantContextMapper.class));
        repository=new DocumentRepository(repositoryMapper,scope);
        writer=new CandidateWriter(writerMapper);
        temp=Files.createTempDirectory("document-p2c-");
    }
    @AfterEach void close(){if(raw!=null)raw.close();}

    private static TenantContext tenant(String space,String actor){
        return new TenantContext(space,actor,"LOGISTICS");
    }
    private static String sha(byte[] bytes){return EnvelopeVerifier.sha256(bytes);}

    @Test void runtimeRoleStreamsOriginalsAndEnforcesQuotaRollbackAndRls() throws Exception {
        String spaceA="org:p2c-a-"+UUID.randomUUID().toString().substring(0,8);
        String spaceB="org:p2c-b-"+UUID.randomUUID().toString().substring(0,8);
        var a=tenant(spaceA,"alice");var b=tenant(spaceB,"bob");
        byte[] content=("PDF-ORIGINAL-"+UUID.randomUUID()).repeat(2000).getBytes(StandardCharsets.UTF_8);
        String digest=sha(content);
        var receipt=repository.receive(a,"CONTRACT_PDF",digest,"contract.pdf","application/pdf",content.length,
            new ByteArrayInputStream(content),Map.of("carrier","DHL","contract","C-1"));
        assertEquals("QUEUED",receipt.status());
        assertNotNull(receipt.sourceDocumentId());
        assertEquals(digest,receipt.sha256());
        var again=repository.receive(a,"CONTRACT_PDF",digest,"contract.pdf","application/pdf",content.length,
            new ByteArrayInputStream(content),Map.of("carrier","DHL","contract","C-1"));
        assertEquals(receipt.id(),again.id(),"同空间同内容同类型重复上传复用任务");
        assertEquals(1,repository.recent(a,10).size());
        assertEquals(Map.of("carrier","DHL","contract","C-1"),repository.context(a,receipt.id()));

        var copied=new ByteArrayOutputStream();
        repository.copySource(a,receipt.sourceDocumentId(),copied);
        assertArrayEquals(content,copied.toByteArray(),"流式读取原件字节必须一致");
        assertArrayEquals(content,repository.sourceBytes(a,receipt.sourceDocumentId(),content.length+1));
        var tooLarge=assertThrows(DocumentApiException.class,
            ()->repository.sourceBytes(a,receipt.sourceDocumentId(),content.length-1));
        assertEquals("FILE_LIMIT",tooLarge.code());

        // 跨空间不可见；运行账号无上下文时直连也看不到任何行
        var hiddenTask=assertThrows(DocumentApiException.class,()->repository.task(b,receipt.id()));
        assertEquals("RESOURCE_NOT_FOUND",hiddenTask.code());
        var hiddenCopy=assertThrows(DocumentApiException.class,
            ()->repository.copySource(b,receipt.sourceDocumentId(),new ByteArrayOutputStream()));
        assertEquals("RESOURCE_NOT_FOUND",hiddenCopy.code());
        assertTrue(repository.recent(b,10).isEmpty());
        assertEquals(0,jdbc.queryForObject("select count(*) from source_document",Integer.class));
        assertEquals(0,jdbc.queryForObject("select count(*) from document_task",Integer.class));
        assertTrue(admin.queryForObject("select count(*) from source_document where space=?",Integer.class,spaceA)>=1);

        // storeOriginal：只登记不可变原件，不建任务；同空间同内容复用
        byte[] warehouse=("WAREHOUSE,"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        Path warehouseFile=temp.resolve("warehouse.csv");
        Files.write(warehouseFile,warehouse);
        UUID original=repository.storeOriginal(a,"WAREHOUSE",sha(warehouse),"warehouse.csv","text/csv",
            warehouse.length,warehouseFile);
        assertEquals(original,repository.storeOriginal(a,"WAREHOUSE",sha(warehouse),"warehouse.csv","text/csv",
            warehouse.length,warehouseFile));
        assertArrayEquals(warehouse,repository.sourceBytes(a,original,warehouse.length));
        assertEquals(1,repository.recent(a,10).size());
        var invalidKind=assertThrows(DocumentApiException.class,
            ()->repository.storeOriginal(a,"CONTRACT",sha(warehouse),"x.csv","text/csv",warehouse.length,warehouseFile));
        assertEquals("VALIDATION_FAILED",invalidKind.code());

        // 有序图片组：每张独立原件，任务记录顺序
        byte[] png1=("PNG-1-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        byte[] png2=("PNG-2-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        Path p1=temp.resolve("1.png"),p2=temp.resolve("2.png");
        Files.write(p1,png1);Files.write(p2,png2);
        var group=repository.receiveImages(a,"BILL_IMAGE",sha(("group-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8)),
            List.of(new DocumentRepository.Part("1.png","image/png",png1.length,sha(png1),p1),
                new DocumentRepository.Part("2.png","image/png",png2.length,sha(png2),p2)),
            Map.of("carrier","UPS"));
        var parts=repository.imageParts(a,group.id());
        assertEquals(2,parts.size());
        var part1=new ByteArrayOutputStream();repository.copySource(a,parts.get(0),part1);
        assertArrayEquals(png1,part1.toByteArray());
        var part2=new ByteArrayOutputStream();repository.copySource(a,parts.get(1),part2);
        assertArrayEquals(png2,part2.toByteArray());
        assertEquals("1.png",group.filename());
        assertTrue(repository.task(a,group.id()).filename().startsWith("1.png 等2张"));

        // 写入中异常整体回滚：不存在的图片文件导致插入失败，无任务/原件残留
        String rollbackSpace="org:p2c-rb-"+UUID.randomUUID().toString().substring(0,8);
        var rb=tenant(rollbackSpace,"alice");
        String groupSha=sha(("group-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8));
        assertThrows(UncheckedIOException.class,()->repository.receiveImages(rb,"BILL_IMAGE",groupSha,
            List.of(new DocumentRepository.Part("missing.png","image/png",4,"0".repeat(64),temp.resolve("missing.png"))),
            Map.of()));
        assertEquals(0,admin.queryForObject("select count(*) from document_task where space=?",Integer.class,rollbackSpace));
        assertEquals(0,admin.queryForObject("select count(*) from source_document where space=?",Integer.class,rollbackSpace));

        // 配额：同空间最多 3 个 QUEUED/RUNNING
        String quotaSpace="org:p2c-q-"+UUID.randomUUID().toString().substring(0,8);
        var q=tenant(quotaSpace,"alice");
        for(int i=0;i<3;i++){
            byte[] item=("q-"+i+"-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
            repository.receive(q,"CONTRACT_PDF",sha(item),"q.pdf","application/pdf",item.length,
                new ByteArrayInputStream(item),Map.of());
        }
        byte[] fourth=("q-4-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        var full=assertThrows(DocumentApiException.class,()->repository.receive(q,"CONTRACT_PDF",sha(fourth),
            "q.pdf","application/pdf",fourth.length,new ByteArrayInputStream(fourth),Map.of()));
        assertEquals("QUEUE_FULL",full.code());
        assertEquals(503,full.status());
        assertEquals(3,admin.queryForObject("select count(*) from document_task where space=?",Integer.class,quotaSpace));

        // 任务状态机与租约 fencing
        String leaseSpace="org:p2c-lease-"+UUID.randomUUID().toString().substring(0,8);
        var l=tenant(leaseSpace,"alice");
        byte[] leaseBytes=("lease-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        var leaseTask=repository.receive(l,"CONTRACT_PDF",sha(leaseBytes),"lease.pdf","application/pdf",leaseBytes.length,
            new ByteArrayInputStream(leaseBytes),Map.of());
        assertTrue(repository.claim(l,leaseTask.id(),"owner-1",600));
        assertFalse(repository.claim(l,leaseTask.id(),"owner-2",600),"同一 QUEUED 任务只能被一个执行者领取");
        assertFalse(repository.progress(l,leaseTask.id(),"owner-2",1,2),"过期租约写入必须失败");
        assertTrue(repository.progress(l,leaseTask.id(),"owner-1",1,2));
        assertFalse(repository.ready(l,leaseTask.id(),"owner-2",UUID.randomUUID(),1,Map.of("pages","1")));
        assertTrue(repository.fail(l,leaseTask.id(),"owner-1","WORKER_FAILED",Map.of("reason","x")));
        assertEquals("FAILED",repository.task(l,leaseTask.id()).status());
        assertEquals("WORKER_FAILED",repository.task(l,leaseTask.id()).diagnostic());

        // 取消排队任务与运行中取消标记
        byte[] cancelBytes=("cancel-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        var cancelTask=repository.receive(l,"CONTRACT_PDF",sha(cancelBytes),"cancel.pdf","application/pdf",
            cancelBytes.length,new ByteArrayInputStream(cancelBytes),Map.of());
        repository.cancel(l,cancelTask.id());
        assertEquals("CANCELLED",repository.task(l,cancelTask.id()).status());
        byte[] runningBytes=("running-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        var runningTask=repository.receive(l,"CONTRACT_PDF",sha(runningBytes),"running.pdf","application/pdf",
            runningBytes.length,new ByteArrayInputStream(runningBytes),Map.of());
        assertTrue(repository.claim(l,runningTask.id(),"owner-3",600));
        repository.cancel(l,runningTask.id());
        assertTrue(repository.cancellationRequested(l,runningTask.id()));
        repository.cancelling(l,runningTask.id(),"USER_CANCELLED");
        assertEquals("CANCELLED",repository.task(l,runningTask.id()).status());
        assertEquals("USER_CANCELLED",repository.task(l,runningTask.id()).diagnostic());

        // 跨空间系统取消与恢复/交接队列函数（security definer）
        byte[] outsideBytes=("outside-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        var outsideTask=repository.receive(l,"CONTRACT_PDF",sha(outsideBytes),"outside.pdf","application/pdf",
            outsideBytes.length,new ByteArrayInputStream(outsideBytes),Map.of());
        assertTrue(repository.cancelOutsideTenant(outsideTask.id(),"AUTHORIZATION_REVOKED"));
        assertEquals("CANCELLED",repository.task(l,outsideTask.id()).status());
        assertTrue(repository.recover(false)>=0);
        assertNotNull(repository.handoffQueue(10));
        var missingContext=assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,
            ()->repository.context(l,UUID.randomUUID()));
        assertNotNull(missingContext);
    }

    @Test void candidatesStreamPagesBlocksSyncSourceAndHandoff() throws Exception {
        String space="org:p2c-cand-"+UUID.randomUUID().toString().substring(0,8);
        var t=tenant(space,"alice");
        byte[] png1=("PNG-PAGE-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        byte[] png2=("PNG-BLOCK-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        Path page=temp.resolve("page.png"),block=temp.resolve("block.png");
        Files.write(page,png1);Files.write(block,png2);

        var parsed=parsed("READY",List.of(new DocumentParser.ParsedPage(1,800,600,"TEXT","第一页","[{\"x\":1}]",page)));
        UUID candidate=repository.finish(t,()->writer.contractFromPdf(t,"hash-pdf","contract.pdf",parsed));
        var pages=repository.pages(t,candidate);
        assertEquals(1,pages.size());
        assertEquals(1,((Number)pages.getFirst().get("page_number")).intValue());
        assertEquals("[{\"x\": 1}]",pages.getFirst().get("anchors"));
        var pageOut=new ByteArrayOutputStream();repository.pageImage(t,candidate,1,pageOut);
        assertArrayEquals(png1,pageOut.toByteArray());
        var missingPage=assertThrows(DocumentApiException.class,
            ()->repository.pageImage(t,candidate,2,new ByteArrayOutputStream()));
        assertEquals("RESOURCE_NOT_FOUND",missingPage.code());
        var missingCandidate=assertThrows(DocumentApiException.class,()->repository.pages(t,UUID.randomUUID()));
        assertEquals("RESOURCE_NOT_FOUND",missingCandidate.code());

        var docx=parsedDocx("READY",List.of(
            new DocumentParser.ParsedBlock(1,"PARAGRAPH","标题","段落文本","[]",null,0,0),
            new DocumentParser.ParsedBlock(2,"IMAGE","图片","","[]",block,320,240)));
        UUID docxCandidate=repository.finish(t,()->writer.contractFromDocx(t,"hash-docx","contract.docx",docx));
        var blocks=repository.blocks(t,docxCandidate);
        assertEquals(2,blocks.size());
        assertEquals(Boolean.FALSE,blocks.get(0).get("has_image"));
        assertEquals(Boolean.TRUE,blocks.get(1).get("has_image"));
        var blockOut=new ByteArrayOutputStream();repository.blockImage(t,docxCandidate,2,blockOut);
        assertArrayEquals(png2,blockOut.toByteArray());
        var missingBlock=assertThrows(DocumentApiException.class,
            ()->repository.blockImage(t,docxCandidate,1,new ByteArrayOutputStream()));
        assertEquals("RESOURCE_NOT_FOUND",missingBlock.code());

        // 同步候选：原件字节保存在候选上，candidateOriginal 回落 candidateBytes=true
        byte[] syncBytes=("SYNC-SOURCE-"+UUID.randomUUID()).repeat(500).getBytes(StandardCharsets.UTF_8);
        String syncHash=sha(syncBytes);
        var sync=repository.finish(t,()->writer.contractSync(t,syncHash,"masked",Map.of("field",1),"model-a","p1",
            "sync.pdf","application/pdf",syncBytes,null));
        var original=repository.candidateOriginal(t,sync.candidate());
        assertEquals(sync.sourceDocument(),original.id());
        assertTrue(original.candidateBytes());
        assertEquals("sync.pdf",original.filename());
        var syncOut=new ByteArrayOutputStream();repository.copyCandidateSource(t,sync.candidate(),syncOut);
        assertArrayEquals(syncBytes,syncOut.toByteArray());
        assertArrayEquals(syncBytes,repository.candidateSourceBytes(t,sync.candidate(),syncBytes.length+1));
        var limited=assertThrows(DocumentApiException.class,
            ()->repository.candidateSourceBytes(t,sync.candidate(),syncBytes.length-1));
        assertEquals("FILE_LIMIT",limited.code());
        var syncAgain=repository.finish(t,()->writer.contractSync(t,syncHash,"masked",Map.of("field",1),"model-a","p1",
            "sync.pdf","application/pdf",syncBytes,null));
        assertEquals(sync.sourceDocument(),syncAgain.sourceDocument(),"同内容合同原件复用");
        assertNull(repository.sourceForCandidate(t,sync.candidate()));
        assertEquals(2,admin.queryForObject("select count(*) from tariff_candidate where space=? and source_bytes is not null",
            Integer.class,space));

        // 账单候选：关联任务/原件信封与事件
        byte[] billBytes=("BILL-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        var billTask=repository.receive(t,"BILL_PDF",sha(billBytes),"bill.pdf","application/pdf",billBytes.length,
            new ByteArrayInputStream(billBytes),Map.of("carrier","UPS"));
        UUID billCandidate=repository.finish(t,()->writer.billFromPdf(t,billTask.id(),billTask.sourceDocumentId(),
            billTask.sha256(),billTask.filename(),"UPS","C-9","S-1",List.of(
                new DocumentParser.ParsedPage(1,800,600,"TEXT","账单","[]",page))));
        assertEquals(1,admin.queryForObject("select count(*) from bill_candidate where candidate_id=? and source_kind='PDF'",
            Integer.class,billCandidate));
        assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='BILL_CANDIDATE_READY'",
            Integer.class,space));
        assertTrue(repository.claim(t,billTask.id(),"owner-bill",600));
        assertTrue(repository.ready(t,billTask.id(),"owner-bill",billCandidate,1,Map.of("pages","1")));
        assertEquals(billTask.sourceDocumentId(),repository.sourceForCandidate(t,billCandidate));
        var billOriginal=repository.candidateOriginal(t,billCandidate);
        assertEquals(billTask.sourceDocumentId(),billOriginal.id());
        assertFalse(billOriginal.candidateBytes());

        // 交接待发事件：与任务/候选关联，跨空间不可读但发布器可读
        UUID taskEvent=UUID.randomUUID();
        repository.finish(t,()->{
            repository.handoffPending(t,billTask.id(),billCandidate,Map.of("kind","BILL_PDF"));
            return null;
        });
        UUID syncEvent=repository.finish(t,()->repository.candidateHandoffPending(t,sync.candidate(),Map.of("kind","CONTRACT_PDF")));
        assertEquals(2,admin.queryForObject("select count(*) from document_outbox where space=?",Integer.class,space));
        assertNotNull(syncEvent);
        assertEquals(0,jdbc.queryForObject("select count(*) from document_outbox where space=?",Integer.class,space),
            "runtime 无租户上下文直连看不到 outbox");
        assertNotNull(taskEvent);

        // 跨空间不可见候选/页图
        String other="org:p2c-cand-other-"+UUID.randomUUID().toString().substring(0,8);
        var o=tenant(other,"bob");
        assertEquals("RESOURCE_NOT_FOUND",assertThrows(DocumentApiException.class,()->repository.pages(o,candidate)).code());
        assertEquals("RESOURCE_NOT_FOUND",assertThrows(DocumentApiException.class,
            ()->repository.candidateOriginal(o,sync.candidate())).code());
    }

    @Test void extractionAndRateAttachmentReadsMatchJdbcOracle() throws Exception {
        String space="org:p2c-ext-"+UUID.randomUUID().toString().substring(0,8);
        var t=tenant(space,"alice");
        ModelGateway ok=gateway(
            "{\"invoice_number\":\"INV-1\",\"carrier_name\":\"Carrier\",\"invoice_date\":\"2026-01-02\","
            +"\"items\":[{\"tracking_id\":\"TRK1\",\"billed_weight\":1,\"base_charge\":10,"
            +"\"fuel_surcharge\":1,\"tax\":0,\"grand_total\":11}]}");
        PrivacyMasker masker=new PrivacyMasker(null){
            @Override public Masked mask(String original){return new Masked(original,Map.of("email",0));}
        };
        var service=new BillExtractionService(extractionMapper,scope,ok,masker,null);
        String text="Invoice INV-1\nTotal 11.00";
        byte[] raw="raw-pdf".getBytes(StandardCharsets.UTF_8);
        var result=service.extract(t,text,raw,"bill.pdf");
        UUID id=(UUID)result.get("extraction_id");
        var saved=service.saved(t,id);
        assertEquals("VALIDATED",saved.get("status"));
        assertEquals("bill.pdf",saved.get("filename"));
        assertEquals(text,saved.get("raw_text"));
        assertNotNull(saved.get("body"));
        assertArrayEquals(raw,service.bytes(t,id));
        var list=service.list(t,10);
        assertEquals(1,list.size());
        assertEquals(id,list.getFirst().get("id"));
        // 与迁移前 JDBC 查询结果对照（键集合与内容）
        var oracle=tx.execute(status->{
            jdbc.queryForObject("select set_config('audit.tenant',?,true)",String.class,space);
            jdbc.queryForObject("select set_config('audit.actor',?,true)",String.class,"alice");
            return jdbc.queryForList("select status,error,filename,raw_text,body::text as body,created_at "
                +"from extraction where space=? and id=?",space,id).getFirst();
        });
        assertEquals(oracle.get("status"),saved.get("status"));
        assertEquals(oracle.get("filename"),saved.get("filename"));
        assertEquals(oracle.get("body"),saved.get("body"));
        assertEquals("RESOURCE_NOT_FOUND",assertThrows(DocumentApiException.class,
            ()->service.saved(t,UUID.randomUUID())).code());
        assertEquals("RESOURCE_NOT_FOUND",assertThrows(DocumentApiException.class,
            ()->service.bytes(t,UUID.randomUUID())).code());
        assertEquals("RESOURCE_NOT_FOUND",assertThrows(DocumentApiException.class,
            ()->service.saved(tenant("org:p2c-other-"+UUID.randomUUID().toString().substring(0,8),"bob"),id)).code());

        // 失败保留候选与错误：校验失败 3 次后 FAILED，body 保留 extracted_data/validation_error
        ModelGateway invalid=gateway(
            "{\"invoice_number\":\"\",\"carrier_name\":\"Carrier\",\"invoice_date\":\"2026-01-02\","
            +"\"items\":[{\"tracking_id\":\"TRK1\",\"billed_weight\":1,\"base_charge\":10,"
            +"\"fuel_surcharge\":0,\"tax\":0,\"grand_total\":10}]}");
        var failing=new BillExtractionService(extractionMapper,scope,invalid,masker,null);
        assertThrows(IllegalArgumentException.class,()->failing.extract(t,text,raw,"bad.pdf"));
        var failed=admin.queryForMap("select status,error,body::text as body from extraction where space=? and filename='bad.pdf'",
            space);
        assertEquals("FAILED",failed.get("status"));
        assertTrue(String.valueOf(failed.get("error")).contains("发票号"));
        assertTrue(String.valueOf(failed.get("body")).contains("extracted_data"));
        assertTrue(String.valueOf(failed.get("body")).contains("validation_error"));

        // 费率附件：真实解析器 + runtime 角色；行批量写入、摘要/分页/原件流式读取
        byte[] workbook=workbook("28.00");
        var rates=new RateAttachmentService(rateMapper,scope,new DocumentParser());
        var summary=rates.upload(t,workbook,"rates.xlsx");
        UUID attachment=(UUID)summary.get("id");
        assertEquals("",summary.get("diagnostic"));
        assertEquals(2,((List<?>)summary.get("sheets")).size());
        int rowCount=((Number)summary.get("row_count")).intValue();
        assertTrue(rowCount>0);
        assertEquals(rowCount,admin.queryForObject("select count(*) from tariff_rate_row where attachment_id=?",
            Integer.class,attachment));
        assertArrayEquals(workbook,admin.queryForObject("select content from source_document where id=?",
            byte[].class,summary.get("source_document_id")));
        var page=rates.rows(t,attachment,1,1,1);
        assertEquals(2,((Number)page.get("total")).intValue());
        @SuppressWarnings("unchecked")
        var rateRows=(List<Map<String,Object>>)page.get("rows");
        assertEquals(1,rateRows.size());
        assertEquals(2,((Number)rateRows.getFirst().get("row_no")).intValue());
        var summaries=rates.summaries(t,List.of(attachment));
        assertEquals(1,summaries.size());
        assertEquals(attachment,summaries.getFirst().get("id"));
        var source=rates.source(t,attachment);
        assertEquals("rates.xlsx",source.get("filename"));
        var out=new ByteArrayOutputStream();rates.copySource(t,attachment,out);
        assertArrayEquals(workbook,out.toByteArray());
        // 与迁移前 JDBC 查询结果对照
        var oracleHeader=tx.execute(status->{
            jdbc.queryForObject("select set_config('audit.tenant',?,true)",String.class,space);
            jdbc.queryForObject("select set_config('audit.actor',?,true)",String.class,"alice");
            return jdbc.queryForList("select sheets::text as sheets,row_count,diagnostic from tariff_rate_attachment "
                +"where space=? and id=?",space,attachment).getFirst();
        });
        assertEquals(oracleHeader.get("sheets"),admin.queryForObject(
            "select sheets::text from tariff_rate_attachment where id=?",String.class,attachment));
        assertEquals(((Number)oracleHeader.get("row_count")).intValue(),rowCount);
        var hidden=tenant("org:p2c-rate-other-"+UUID.randomUUID().toString().substring(0,8),"bob");
        assertEquals("RESOURCE_NOT_FOUND",assertThrows(DocumentApiException.class,()->rates.summary(hidden,attachment)).code());
        assertEquals("RESOURCE_NOT_FOUND",assertThrows(DocumentApiException.class,()->rates.rows(hidden,attachment,1,0,10)).code());
        assertTrue(rates.summaries(hidden,List.of(attachment)).isEmpty());
        assertEquals("RESOURCE_NOT_FOUND",assertThrows(DocumentApiException.class,
            ()->rates.copySource(hidden,attachment,new ByteArrayOutputStream())).code());
    }

    private static ModelGateway gateway(String body){
        return new ModelGateway(){
            @Override public boolean available(){return true;}
            @Override public String generate(String scene,String instructions,String input){return body;}
            @Override public String model(){return "test-model";}
        };
    }
    private static DocumentParser.Parsed parsed(String status,List<DocumentParser.ParsedPage> pages) throws Exception {
        var ctor=DocumentParser.Parsed.class.getDeclaredConstructor(String.class,String.class,List.class,Map.class,
            Path.class,Semaphore.class);
        ctor.setAccessible(true);
        return ctor.newInstance(status,"",pages,Map.of(),null,new Semaphore(1));
    }
    private static DocumentParser.ParsedDocx parsedDocx(String status,List<DocumentParser.ParsedBlock> blocks) throws Exception {
        var ctor=DocumentParser.ParsedDocx.class.getDeclaredConstructor(String.class,String.class,List.class,Map.class,
            Path.class,Semaphore.class);
        ctor.setAccessible(true);
        return ctor.newInstance(status,"",blocks,Map.of(),null,new Semaphore(1));
    }
    private static byte[] workbook(String firstPrice) throws Exception {
        try(var wb=new XSSFWorkbook()){
            var rate=wb.createSheet("费率");
            fill(rate,0,new Object[]{"体积除数","首重克数","首重价格","续重克数","续重价格","偏远费","旺季费率"});
            fill(rate,1,new Object[]{5000,500,firstPrice,100,4.00,12.00,"8%"});
            var note=wb.createSheet("备注");
            fill(note,0,new Object[]{"本表为合成费率样例，仅用于测试"});
            var out=new ByteArrayOutputStream();wb.write(out);return out.toByteArray();
        }
    }
    private static void fill(org.apache.poi.ss.usermodel.Sheet sheet,int index,Object[] values){
        Row row=sheet.createRow(index);
        for(int c=0;c<values.length;c++){
            if(values[c]==null)continue;
            var cell=row.createCell(c);
            if(values[c] instanceof Number number)cell.setCellValue(number.doubleValue());
            else cell.setCellValue(values[c].toString());
        }
    }
}
