package com.example.freightaudit.document;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.document.domain.DocumentRepository;
import com.example.freightaudit.document.domain.mapper.DocumentRepositoryMapper;
import com.example.freightaudit.document.domain.mapper.RateAttachmentMapper;
import com.example.freightaudit.document.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.document.security.TenantContext;
import com.example.freightaudit.document.security.TenantScope;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P2-C / P2-04（P06）：同一隔离 PG、同一运行账号与数据下，交替执行原 JDBC 基线与 MyBatis
 * 流式原件读取、费率行批量写入；记录 p50/p95/p99、rows/s 与内存增量，门槛按 04-test-and-benchmark。
 * 仅在 -Ddocument.performance=true 时运行。
 */
@EnabledIfSystemProperty(named="document.performance",matches="true")
class DocumentPersistencePerformanceTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("document_p2c_perf");
    static final String RUNTIME_ROLE="document_p2c_perf_runtime";
    static final String RUNTIME_PASSWORD="p2c-perf-only";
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

    @Test void streamAndBatchStayWithinThresholds() throws Exception {
        var allocatedBean=(com.sun.management.ThreadMXBean)java.lang.management.ManagementFactory.getThreadMXBean();
        long threadId=Thread.currentThread().getId();
        var admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        admin.execute("truncate table audit_event,document_outbox,document_inbox,document_task_image,document_task,"
            +"tariff_candidate_block,tariff_candidate_page,tariff_candidate,source_document,tariff_rate_row,"
            +"tariff_rate_attachment,bill_candidate,extraction restart identity cascade");
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(1);config.setMinimumIdle(0);
        try(var raw=new HikariDataSource(config)){
            var jdbc=new JdbcTemplate(raw);
            var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(raw));
            var scope=new TenantScope(new DataSourceTransactionManager(raw),
                template.getMapper(com.example.freightaudit.document.security.mapper.TenantContextMapper.class));
            var repository=new DocumentRepository(template.getMapper(DocumentRepositoryMapper.class),scope);
            var rateMapper=template.getMapper(RateAttachmentMapper.class);
            String space="org:p2c-perf-"+UUID.randomUUID().toString().substring(0,8);
            var tenant=new TenantContext(space,"alice","LOGISTICS");
            var summary=new LinkedHashMap<String,Object>();

            // 1) 流式原件读取：2 MiB 原件，交替 120 次 + 20 次预热
            byte[] content=new byte[2*1024*1024];
            new java.util.Random(20261229L).nextBytes(content);
            String digest=com.example.freightaudit.document.security.EnvelopeVerifier.sha256(content);
            var receipt=repository.receive(tenant,"CONTRACT_PDF",digest,"perf.pdf","application/pdf",content.length,
                new ByteArrayInputStream(content),Map.of("carrier","PERF"));
            int warmup=150,samples=500;
            double[] baselineStream=new double[samples],targetStream=new double[samples];
            long baselineHeap=0,targetHeap=0;
            var baselineOut=new ByteArrayOutputStream(content.length);
            var targetOut=new ByteArrayOutputStream(content.length);
            for(int i=-warmup;i<samples;i++){
                boolean baselineFirst=(i%2==0);
                double first=0,second=0;
                for(int order=0;order<2;order++){
                    boolean baseline=(order==0)==baselineFirst;
                    var out=baseline?baselineOut:targetOut;
                    out.reset();
                    long before=usedHeap();
                    long start=System.nanoTime();
                    if(baseline)baselineCopy(jdbc,scope,tenant,receipt.sourceDocumentId(),out);
                    else repository.copySource(tenant,receipt.sourceDocumentId(),out);
                    long elapsed=System.nanoTime()-start;
                    long delta=usedHeap()-before;
                    assertEquals(content.length,out.size(),"流式读取长度必须一致");
                    if(i==samples-1)assertArrayEquals(content,out.toByteArray(),"流式读取字节必须一致");
                    if(baseline){first=elapsed;if(i>=0)baselineHeap=Math.max(baselineHeap,delta);}
                    else{second=elapsed;if(i>=0)targetHeap=Math.max(targetHeap,delta);}
                }
                if(i>=0){
                    if(baselineFirst){baselineStream[i]=first;targetStream[i]=second;}
                    else{baselineStream[i]=second;targetStream[i]=first;}
                }
            }
            summary.put("stream_copy_bytes",content.length);
            summary.put("stream_copy",metric(baselineStream,targetStream));
            summary.put("stream_copy_heap_delta_bytes",Map.of("baseline",baselineHeap,"target",targetHeap));

            // 2) 费率行批量写入：每轮 5000 行分 10 批（每批 500），基线与目标各 5 轮交替
            byte[] sourceBytes=("perf-source-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
            UUID source=UUID.randomUUID();
            admin.update("insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) "
                +"values(?,?,'RATE_ATTACHMENT',?,?,?,?,?,?)",source,space,
                com.example.freightaudit.document.security.EnvelopeVerifier.sha256(sourceBytes),
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet","rates.xlsx",
                sourceBytes.length,"alice",sourceBytes);
            int rounds=25,batchSize=500,batches=10,rowsPerRound=batches*batchSize;
            List<UUID> baselineAttachments=new ArrayList<>(),targetAttachments=new ArrayList<>();
            for(int i=0;i<rounds;i++){
                UUID baselineId=UUID.randomUUID(),targetId=UUID.randomUUID();
                for(var id:List.of(baselineId,targetId)){
                    admin.update("insert into tariff_rate_attachment(id,space,source_document_id,sha256,filename,byte_size,uploaded_by) "
                        +"values(?,?,?,?,?,?,?)",id,space,source,"0".repeat(64),"rates.xlsx",sourceBytes.length,"alice");
                }
                baselineAttachments.add(baselineId);targetAttachments.add(targetId);
            }
            double[] baselineBatch=new double[rounds*batches],targetBatch=new double[rounds*batches];
            long[] baselineAlloc=new long[rounds*batches],targetAlloc=new long[rounds*batches];
            long baselineBatchHeap=0,targetBatchHeap=0;
            for(int round=0;round<rounds;round++){
                for(int batch=0;batch<batches;batch++){
                    boolean baselineFirst=((round+batch)%2==0);
                    for(int order=0;order<2;order++){
                        boolean baseline=(order==0)==baselineFirst;
                        UUID attachment=baseline?baselineAttachments.get(round):targetAttachments.get(round);
                        int rowBase=batch*batchSize;
                        var baselineParams=new ArrayList<Object[]>();
                        var targetParams=new ArrayList<Map<String,Object>>();
                        if(baseline){
                            for(int row=0;row<batchSize;row++){
                                int rowNo=rowBase+row+1;
                                baselineParams.add(new Object[]{space,attachment,1,rowNo,
                                    com.example.freightaudit.document.Json.write(cellsList(rowNo))});
                            }
                        }else{
                            for(int row=0;row<batchSize;row++){
                                int rowNo=rowBase+row+1;
                                targetParams.add(Map.of("space",space,"attachment_id",attachment,"sheet_index",1,"row_no",rowNo,
                                    "cells",cellsList(rowNo)));
                            }
                        }
                        long before=usedHeap();
                        long allocBefore=allocatedBean.getThreadAllocatedBytes(threadId);
                        long start=System.nanoTime();
                        if(baseline){
                            scope.write(tenant,()->{
                                jdbc.batchUpdate("insert into tariff_rate_row(space,attachment_id,sheet_index,row_no,cells) "
                                    +"values(?,?,?,?,?::jsonb)",baselineParams);
                                return null;
                            });
                        }else{
                            String rowsJson=com.example.freightaudit.document.Json.write(targetParams);
                            scope.write(tenant,()->{
                                rateMapper.insertRows(rowsJson);
                                return null;
                            });
                        }
                        long elapsed=System.nanoTime()-start;
                        long alloc=allocatedBean.getThreadAllocatedBytes(threadId)-allocBefore;
                        long delta=usedHeap()-before;
                        int sample=round*batches+batch;
                        if(baseline){
                            baselineBatch[sample]=elapsed;baselineAlloc[sample]=alloc;
                            baselineBatchHeap=Math.max(baselineBatchHeap,delta);
                        }else{
                            targetBatch[sample]=elapsed;targetAlloc[sample]=alloc;
                            targetBatchHeap=Math.max(targetBatchHeap,delta);
                        }
                    }
                }
            }
            for(int round=0;round<rounds;round++){
                assertEquals(rowsPerRound,admin.queryForObject("select count(*) from tariff_rate_row where attachment_id=?",
                    Integer.class,baselineAttachments.get(round)));
                assertEquals(rowsPerRound,admin.queryForObject("select count(*) from tariff_rate_row where attachment_id=?",
                    Integer.class,targetAttachments.get(round)));
            }
            summary.put("batch_rows_per_round",rowsPerRound);
            summary.put("batch_size",batchSize);
            summary.put("batch_samples",baselineBatch.length);
            summary.put("rate_batch_insert",metric(baselineBatch,targetBatch));
            summary.put("rate_batch_insert_heap_delta_bytes",Map.of("baseline",baselineBatchHeap,"target",targetBatchHeap));
            summary.put("rate_batch_insert_alloc_bytes",Map.of(
                "baseline_p50",pLong(baselineAlloc,50),"baseline_p95",pLong(baselineAlloc,95),
                "target_p50",pLong(targetAlloc,50),"target_p95",pLong(targetAlloc,95)));
            System.gc();
            summary.put("post_gc_heap_delta_bytes",usedHeap());
            String json=com.example.freightaudit.document.Json.write(summary);
            String output=System.getProperty("document.perf.output","");
            if(!output.isBlank())Files.writeString(Path.of(output),json,StandardCharsets.UTF_8);
            System.out.println("DOCUMENT_PERF_SUMMARY "+json);
        }
    }

    private static void baselineCopy(JdbcTemplate jdbc,TenantScope scope,TenantContext tenant,UUID source,
            ByteArrayOutputStream output){
        scope.read(tenant,()->jdbc.query("select content from source_document where space=? and id=? and content is not null",
            rows->{
                if(!rows.next())throw new IllegalStateException("missing original");
                try(var input=rows.getBinaryStream(1)){input.transferTo(output);}
                catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}
                return null;
            },tenant.tenant(),source));
    }
    private static String cells(int rowNo){
        return "[{\"column\":\"A\",\"text\":\"R"+rowNo+"\",\"type\":\"string\"},"
            +"{\"column\":\"B\",\"text\":\"28.00\",\"type\":\"number\"}]";
    }
    private static List<Object[]> cellsList(int rowNo){
        return List.of(new Object[]{"A","R"+rowNo,"string"},new Object[]{"B","28.00","number"});
    }
    private static long usedHeap(){
        var runtime=Runtime.getRuntime();
        return runtime.totalMemory()-runtime.freeMemory();
    }
    private static Map<String,Object> metric(double[] baseline,double[] target){
        double b50=p(baseline,50),b95=p(baseline,95),b99=p(baseline,99);
        double t50=p(target,50),t95=p(target,95),t99=p(target,99);
        double ratio95=t95/b95,ratio99=t99/b99;
        var out=new LinkedHashMap<String,Object>();
        out.put("baseline_ms",Map.of("p50",ms(b50),"p95",ms(b95),"p99",ms(b99)));
        out.put("target_ms",Map.of("p50",ms(t50),"p95",ms(t95),"p99",ms(t99)));
        out.put("ratio",Map.of("p50",round(t50/b50),"p95",round(ratio95),"p99",round(ratio99)));
        System.out.println("DOCUMENT_PERF_METRIC "+com.example.freightaudit.document.Json.write(out));
        assertTrue(ratio95<=1.10,"p95 相对基线超过 1.10x："+ratio95);
        assertTrue(ratio99<=1.15,"p99 相对基线超过 1.15x："+ratio99);
        return out;
    }
    private static long pLong(long[] values,int percentile){
        var sorted=Arrays.copyOf(values,values.length);Arrays.sort(sorted);
        int index=(int)Math.ceil(percentile/100.0*sorted.length)-1;
        return sorted[Math.max(0,Math.min(sorted.length-1,index))];
    }
    private static double p(double[] values,int percentile){
        var sorted=Arrays.copyOf(values,values.length);Arrays.sort(sorted);
        int index=(int)Math.ceil(percentile/100.0*sorted.length)-1;
        return sorted[Math.max(0,Math.min(sorted.length-1,index))];
    }
    private static double ms(double nanos){return round(nanos/1_000_000.0);}
    private static double round(double value){return Math.round(value*1000.0)/1000.0;}
}
