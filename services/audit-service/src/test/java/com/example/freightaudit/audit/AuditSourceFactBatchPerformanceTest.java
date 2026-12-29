package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.audit.reconciliation.mapper.RelationQueryMapper;
import com.example.freightaudit.audit.reconciliation.mapper.SourceFactMapper;
import com.example.freightaudit.audit.security.IdentityContext;
import com.example.freightaudit.audit.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.TenantDataSource;
import com.example.freightaudit.audit.security.TenantTransactions;
import com.example.freightaudit.audit.security.mapper.TenantContextMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P3-C / P3-03（P01/P02/P06）：同隔离 PG、同 seed、交替执行原 JDBC batch/数组查询与新 MyBatis
 * 集合 SQL；源事实表为追加不可删，写入样本使用独立输入/版本号以保持两路径同形；统计协议语句执行
 * 与 Sync 往返、nearest-rank 分位与吞吐（rows/s），校验结果等价与堆增长。仅 -Daudit.performance=true 时运行。
 */
@EnabledIfSystemProperty(named="audit.performance",matches="true")
class AuditSourceFactBatchPerformanceTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p3c_perf");
    static final String RUNTIME_ROLE="audit_p3c_perf_runtime";
    static final String RUNTIME_PASSWORD="p3c-perf";
    static final int READ_SAMPLES=500,READ_WARMUP=50,WRITE_SAMPLES=40,WRITE_WARMUP=5,ADJ_SAMPLES=30,ADJ_WARMUP=3;
    static{PG.start();}

    @AfterAll static void stop(){if(PG!=null)PG.stop();}

    @Test void batchSourceFactPathsStayWithinP3Thresholds() throws Exception {
        Flyway.configure().dataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()).load().migrate();
        try(var connection=java.sql.DriverManager.getConnection(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword());
                var statement=connection.createStatement()){
            statement.execute("create role "+RUNTIME_ROLE+" login password '"+RUNTIME_PASSWORD+"' nosuperuser nobypassrls");
            statement.execute("grant usage on schema public to "+RUNTIME_ROLE);
            statement.execute("grant select,insert,update,delete on all tables in schema public to "+RUNTIME_ROLE);
            statement.execute("grant usage,select on all sequences in schema public to "+RUNTIME_ROLE);
            statement.execute("grant execute on all functions in schema public to "+RUNTIME_ROLE);
        }
        var admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        String space="org:p3cperf-"+UUID.randomUUID().toString().substring(0,8);
        UUID document=UUID.randomUUID();
        int shipmentCalls=WRITE_WARMUP+WRITE_SAMPLES;
        UUID[] inputsB=new UUID[shipmentCalls],inputsT=new UUID[shipmentCalls];
        for(int j=0;j<shipmentCalls;j++){
            inputsB[j]=UUID.randomUUID();inputsT[j]=UUID.randomUUID();
            for(var pair:List.of(new Object[]{inputsB[j],"dA-"+j},new Object[]{inputsT[j],"dT-"+j})){
                UUID dataset=UUID.randomUUID();
                admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?)",
                    dataset,pair[1],"PARCEL",(UUID.randomUUID().toString()+UUID.randomUUID().toString()).replace("-",""),"{}","perf",space);
                admin.update("""
                    insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,status,version,created_by)
                    values(?,?,?,?,?,'CN-US','STANDARD_PARCEL','CNY','FILE','DRAFT',1,'perf')
                    """,pair[0],space,dataset,"UPS","C-PERF");
            }
        }
        admin.update("""
            insert into parcel_shipment(id,space,carrier,tracking_normalized)
            select gen_random_uuid(),?,'UPS','CN'||lpad(g::text,6,'0') from generate_series(0,519) g
            """,space);
        var shipments=new LinkedHashMap<String,UUID>();
        for(var row:admin.queryForList("select id,tracking_normalized from parcel_shipment where space=? order by tracking_normalized",space))
            shipments.put(String.valueOf(row.get("tracking_normalized")),(UUID)row.get("id"));
        UUID statement=UUID.randomUUID();
        admin.update("insert into carrier_statement(id,space,carrier,statement_number) values(?,?,?,?)",statement,space,"UPS","ST-PERF");
        admin.update("""
            insert into charge_line(id,space,statement_id,external_line_id,identity_status)
            select gen_random_uuid(),?,?,'L'||lpad(g::text,6,'0'),'CONFIRMED' from generate_series(0,519) g
            """,space,statement);
        var lines=new LinkedHashMap<String,UUID>();
        for(var row:admin.queryForList("select id,external_line_id from charge_line where space=? order by external_line_id",space))
            lines.put(String.valueOf(row.get("external_line_id")),(UUID)row.get("id"));
        var lineIds=new ArrayList<UUID>(lines.values());
        admin.update("""
            with numbered as (
              select l.id as line_id,l.space,'CN'||lpad((row_number() over(order by l.external_line_id)-1)::text,6,'0') as tracking
              from charge_line l where l.space=?
            )
            insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,
             currency,original_amount,source_document_id,source_anchor,origin,confirmed)
            select gen_random_uuid(),n.space,n.line_id,1,s.id,n.tracking,'BASE','ORIGINAL','CNY',4500.00,?,'seed','FILE',true
            from numbered n join parcel_shipment s on s.space=n.space and s.tracking_normalized=n.tracking
            """,space,document);
        admin.update("""
            with target_lines as (
              select l.id as line_id,l.space,
               'CN'||lpad((row_number() over(order by l.external_line_id)-1)::text,6,'0') as tracking
              from charge_line l where l.space=? and l.external_line_id<'L000100'
            )
            insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,
             currency,original_amount,source_document_id,source_anchor,origin,confirmed)
            select gen_random_uuid(),t.space,t.line_id,r.rev,s.id,t.tracking,'BASE','ORIGINAL','CNY',4500.00,?,'adj-seed','FILE',true
            from target_lines t join generate_series(2,72) r(rev) on true
            join parcel_shipment s on s.space=t.space and s.tracking_normalized=t.tracking
            where r.rev between 2 and 34 or r.rev between 40 and 72
            """,space,document);
        admin.execute("analyze");

        var baseShipmentRuns=new ArrayList<List<Object[]>>();
        var targetShipmentRuns=new ArrayList<List<Object[]>>();
        for(int j=0;j<shipmentCalls;j++){
            var baseRun=new ArrayList<Object[]>(500);var targetRun=new ArrayList<Object[]>(500);
            for(int i=0;i<500;i++){
                String tracking=String.format("CN%06d",i);
                UUID shipment=shipments.get(tracking);
                baseRun.add(new Object[]{UUID.randomUUID(),space,inputsB[j],shipment,tracking,"RAW-"+i,
                    java.sql.Date.valueOf("2026-10-15"),new BigDecimal("500"),new BigDecimal("10"),new BigDecimal("10"),
                    new BigDecimal("10"),true,"HANDED_OVER",document,"批次 "+i,null});
                targetRun.add(new Object[]{UUID.randomUUID(),space,inputsT[j],shipment,tracking,"RAW-"+i,
                    java.sql.Date.valueOf("2026-10-15"),new BigDecimal("500"),new BigDecimal("10"),new BigDecimal("10"),
                    new BigDecimal("10"),true,"HANDED_OVER",document,"批次 "+i,null});
            }
            baseShipmentRuns.add(baseRun);targetShipmentRuns.add(targetRun);
        }
        var baseChargeRuns=new ArrayList<List<Object[]>>();
        var targetChargeRuns=new ArrayList<List<Object[]>>();
        for(int j=0;j<shipmentCalls;j++){
            var baseRun=new ArrayList<Object[]>(500);var targetRun=new ArrayList<Object[]>(500);
            for(int i=0;i<500;i++){
                UUID line=lineIds.get(i),shipment=shipments.get(String.format("CN%06d",i));
                baseRun.add(new Object[]{UUID.randomUUID(),space,line,1000+j,shipment,"CN"+String.format("%06d",i),"BASE","ORIGINAL","CNY",new BigDecimal("4000.00"),document,"第 "+(1000+j)+" 版"});
                targetRun.add(new Object[]{UUID.randomUUID(),space,line,2000+j,shipment,"CN"+String.format("%06d",i),"BASE","ORIGINAL","CNY",new BigDecimal("4000.00"),document,"第 "+(2000+j)+" 版"});
            }
            baseChargeRuns.add(baseRun);targetChargeRuns.add(targetRun);
        }
        int adjCalls=ADJ_WARMUP+ADJ_SAMPLES;
        var sourceIds=new HashMap<String,UUID>();
        for(var row:admin.queryForList("""
            select id,charge_line_id,revision from charge_revision
            where space=? and (revision between 2 and 34 or revision between 40 and 72)
            """,space))
            sourceIds.put(row.get("charge_line_id")+":"+row.get("revision"),(UUID)row.get("id"));
        var baseAdjRuns=new ArrayList<List<Object[]>>();
        var targetAdjRuns=new ArrayList<List<Object[]>>();
        for(int j=0;j<adjCalls;j++){
            var baseRun=new ArrayList<Object[]>(100);var targetRun=new ArrayList<Object[]>(100);
            for(int i=0;i<100;i++){
                UUID line=lineIds.get(i),shipment=shipments.get(String.format("CN%06d",i));
                String refLine=String.format("L%06d",i);
                UUID baseSource=sourceIds.get(line+":"+(2+j)),targetSource=sourceIds.get(line+":"+(40+j));
                assertNotNull(baseSource,"基线调整源事实 "+line+":"+(2+j));
                assertNotNull(targetSource,"目标调整源事实 "+line+":"+(40+j));
                baseRun.add(new Object[]{UUID.randomUUID(),space,baseSource,"ORIGINAL",shipment,"CNY","基线待处理","ST-PERF",refLine,"perf"});
                targetRun.add(new Object[]{UUID.randomUUID(),space,targetSource,"ORIGINAL",shipment,"CNY","目标待处理","ST-PERF",refLine,"perf"});
            }
            baseAdjRuns.add(baseRun);targetAdjRuns.add(targetRun);
        }
        var pairs=new ArrayList<Object[]>();
        for(int i=0;i<500;i++)pairs.add(new Object[]{statement,String.format("L%06d",i)});
        var readLines=new ArrayList<>(lineIds.subList(0,500));
        var readTrackings=new ArrayList<>(shipments.keySet()).subList(0,500);

        try(var proxy=new AuditReadPerformanceTest.PgWireProxy(PG.getHost(),PG.getMappedPort(5432))){
            var config=new HikariConfig();
            config.setJdbcUrl("jdbc:postgresql://127.0.0.1:"+proxy.port()+"/"+PG.getDatabaseName()+"?sslmode=disable&gssEncMode=disable");
            config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
            config.setMaximumPoolSize(2);config.setMinimumIdle(2);
            var raw=new HikariDataSource(config);
            var timing=new AuditReadPerformanceTest.TimingDataSource(raw);
            var scoped=new TenantDataSource(timing);
            try{
                var jdbc=new JdbcTemplate(scoped);
                var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
                var tx=new TenantTransactions(new DataSourceTransactionManager(scoped),template.getMapper(TenantContextMapper.class));
                var relations=new ParcelRelationRepository(jdbc,tx,template.getMapper(RelationQueryMapper.class),
                    template.getMapper(SourceFactMapper.class),
                    template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RunMapper.class),
                    template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RatingReadMapper.class),
                    template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper.class),
                    template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
                TenantContext tenant=new TenantContext("perf",space,"LOGISTICS");

                Map<String,Supplier<Object>> baseline=new LinkedHashMap<>();
                Map<String,Supplier<Object>> target=new LinkedHashMap<>();
                Map<String,Integer> rowsPerOp=new HashMap<>();
                Map<String,Integer> samples=new HashMap<>();

                String shipmentSql="""
                    insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,tracking_normalized,
                     original_tracking,ship_date,scale_grams,length_cm,width_cm,height_cm,mass_unit,dimension_unit,
                     remote_authorized,status,source_document_id,source_anchor,origin,tariff_version_id)
                    values(?,?,?,?,?,?,?,?,?,?,?,'g','cm',?,?,?,?,'FILE',?)
                    """;
                var shipmentCursorB=new AtomicInteger();
                var shipmentCursorT=new AtomicInteger();
                baseline.put("batch_shipment_revisions",()->tx.write(tenant,()->{
                    jdbc.batchUpdate(shipmentSql,baseShipmentRuns.get(shipmentCursorB.getAndIncrement()));return null;}));
                target.put("batch_shipment_revisions",()->tx.write(tenant,()->{
                    relations.batchShipmentRevisions(tenant,targetShipmentRuns.get(shipmentCursorT.getAndIncrement()));return null;}));
                rowsPerOp.put("batch_shipment_revisions",500);
                samples.put("batch_shipment_revisions",WRITE_SAMPLES);

                String chargeSql="""
                    insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,
                     currency,original_amount,source_document_id,source_anchor,origin,confirmed)
                    values(?,?,?,?,?,?,?,?,?,?,?,?,'FILE',true)
                    """;
                var chargeCursorB=new AtomicInteger();
                var chargeCursorT=new AtomicInteger();
                baseline.put("batch_charge_revisions",()->tx.write(tenant,()->{
                    jdbc.batchUpdate(chargeSql,baseChargeRuns.get(chargeCursorB.getAndIncrement()));return null;}));
                target.put("batch_charge_revisions",()->tx.write(tenant,()->{
                    relations.batchChargeRevisions(tenant,targetChargeRuns.get(chargeCursorT.getAndIncrement()));return null;}));
                rowsPerOp.put("batch_charge_revisions",500);
                samples.put("batch_charge_revisions",WRITE_SAMPLES);

                String adjSql="""
                    insert into charge_adjustment(id,space,source_revision_id,target_revision_id,kind,target_kind,shipment_id,
                     currency,state,reason,reference_statement,reference_line,created_by)
                    values(?,?,?,null,?,'ORIGINAL',?,?,'PENDING',?,?,?,?)
                    on conflict(space,source_revision_id) do nothing
                    """;
                var adjCursorB=new AtomicInteger();
                var adjCursorT=new AtomicInteger();
                baseline.put("batch_pending_adjustments",()->tx.write(tenant,()->{
                    jdbc.batchUpdate(adjSql,baseAdjRuns.get(adjCursorB.getAndIncrement()));return null;}));
                target.put("batch_pending_adjustments",()->tx.write(tenant,()->{
                    relations.batchPendingAdjustments(tenant,targetAdjRuns.get(adjCursorT.getAndIncrement()));return null;}));
                rowsPerOp.put("batch_pending_adjustments",100);
                samples.put("batch_pending_adjustments",ADJ_SAMPLES);

                baseline.put("charge_line_ids",()->IdentityContext.with(space,"perf","LOGISTICS",()->{
                    var out=new TreeMap<String,UUID>();
                    jdbc.execute((java.sql.Connection connection)->{
                        var statements=new Object[pairs.size()];
                        var external=new String[pairs.size()];
                        for(int i=0;i<pairs.size();i++){statements[i]=pairs.get(i)[0];external[i]=String.valueOf(pairs.get(i)[1]);}
                        try(var st=connection.prepareStatement("""
                            select c.id,c.statement_id,c.external_line_id
                            from charge_line c
                            join unnest(?::uuid[],?::text[]) as p(statement_id,external_line_id)
                              on c.statement_id=p.statement_id and c.external_line_id=p.external_line_id
                            where c.space=?
                            """)){
                            st.setArray(1,connection.createArrayOf("uuid",statements));
                            st.setArray(2,connection.createArrayOf("text",external));
                            st.setString(3,space);
                            try(var result=st.executeQuery()){
                                while(result.next())out.put(result.getObject("statement_id",UUID.class)+"\u0000"+result.getString("external_line_id"),
                                    result.getObject("id",UUID.class));
                            }
                        }
                        return null;
                    });
                    return out;
                }));
                target.put("charge_line_ids",()->IdentityContext.with(space,"perf","LOGISTICS",()->{
                    var out=new TreeMap<String,UUID>();
                    out.putAll(relations.chargeLineIds(tenant,pairs));
                    return out;
                }));
                samples.put("charge_line_ids",READ_SAMPLES);

                baseline.put("latest_charges",()->IdentityContext.with(space,"perf","LOGISTICS",()->{
                    var args=new ArrayList<Object>();args.add(space);args.addAll(readLines);
                    var marks=String.join(",",java.util.Collections.nCopies(readLines.size(),"?"));
                    var out=new TreeMap<UUID,Map<String,Object>>();
                    for(var row:jdbc.queryForList("""
                        select distinct on (charge_line_id)
                         id,charge_line_id,revision,fee_code,line_kind,original_amount,shipment_id,currency
                        from charge_revision where space=? and charge_line_id in (%s)
                        order by charge_line_id,revision desc
                        """.formatted(marks),args.toArray()))out.put((UUID)row.get("charge_line_id"),row);
                    return out;
                }));
                target.put("latest_charges",()->IdentityContext.with(space,"perf","LOGISTICS",()->{
                    var out=new TreeMap<UUID,Map<String,Object>>();
                    out.putAll(relations.latestCharges(tenant,readLines));
                    return out;
                }));
                samples.put("latest_charges",READ_SAMPLES);

                baseline.put("shipment_ids",()->IdentityContext.with(space,"perf","LOGISTICS",()->{
                    var args=new ArrayList<Object>();args.add(space);args.add("UPS");args.addAll(readTrackings);
                    var marks=String.join(",",java.util.Collections.nCopies(readTrackings.size(),"?"));
                    var out=new TreeMap<String,UUID>();
                    for(var row:jdbc.queryForList("select id,tracking_normalized from parcel_shipment where space=? and carrier=?"
                        +" and tracking_normalized in ("+marks+")",args.toArray()))
                        out.put(String.valueOf(row.get("tracking_normalized")),(UUID)row.get("id"));
                    return out;
                }));
                target.put("shipment_ids",()->IdentityContext.with(space,"perf","LOGISTICS",()->{
                    var out=new TreeMap<String,UUID>();
                    out.putAll(relations.shipmentIds(tenant,"UPS",readTrackings));
                    return out;
                }));
                samples.put("shipment_ids",READ_SAMPLES);

                Path outDir=System.getProperty("audit.perf.out")==null?null:Path.of(System.getProperty("audit.perf.out"));
                if(outDir!=null)Files.createDirectories(outDir);
                System.gc();
                long heapBefore=Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory();
                var summary=new StringBuilder("{\n");
                boolean first=true;
                for(String op:baseline.keySet()){
                    int n=samples.get(op),warm=n>=READ_SAMPLES?READ_WARMUP:(op.equals("batch_pending_adjustments")?ADJ_WARMUP:WRITE_WARMUP);
                    var pair=measurePair(proxy,timing,baseline.get(op),target.get(op),n,warm);
                    var base=pair[0];var next=pair[1];
                    assertEquals(Json.write(base.lastResult),Json.write(next.lastResult),"结果等价 "+op);
                    String entry=compare(op,base,next,rowsPerOp.get(op));
                    summary.append(first?"":",\n").append(entry);
                    first=false;
                    System.out.println(entry);
                    if(outDir!=null){
                        Files.writeString(outDir.resolve("p3c-batch-perf-summary.json"),
                            summary+"\n}\n",StandardCharsets.UTF_8);
                        writeCsv(outDir.resolve(op+"-raw.csv"),base,next,n);
                    }
                    // P3-03 门禁：P01 语句执行次数与 P02 协议往返不得增加（全部操作）。
                    assertTrue(next.statementsMedian<=base.statementsMedian,
                        op+" SQL 执行次数增加："+next.statementsMedian+" vs "+base.statementsMedian);
                    assertTrue(next.roundTripsMedian<=base.roundTripsMedian,
                        op+" 协议往返增加："+next.roundTripsMedian+" vs "+base.roundTripsMedian);
                    Integer rows=rowsPerOp.get(op);
                    if(rows!=null){
                        // P06 批量写：chunk 级 p95/p99 门槛与 rows/s >= 95%。
                        assertTrue(next.p95Nanos<=base.p95Nanos*1.10,
                            op+" p95 比值超 1.10："+next.p95Nanos+" vs "+base.p95Nanos);
                        assertTrue(next.p99Nanos<=base.p99Nanos*1.15,
                            op+" p99 比值超 1.15："+next.p99Nanos+" vs "+base.p99Nanos);
                        double baseRowsPerSec=rows/(base.p50Nanos/1e9),targetRowsPerSec=rows/(next.p50Nanos/1e9);
                        assertTrue(targetRowsPerSec>=baseRowsPerSec*0.95,
                            op+" 吞吐下降超 5%："+targetRowsPerSec+" vs "+baseRowsPerSec);
                    }else{
                        // 读集合查询：与批量写同一延迟门槛（P95 <= 1.10x、P99 <= 1.15x）。
                        assertTrue(next.p95Nanos<=base.p95Nanos*1.10,
                            op+" p95 比值超 1.10："+next.p95Nanos+" vs "+base.p95Nanos);
                        assertTrue(next.p99Nanos<=base.p99Nanos*1.15,
                            op+" p99 比值超 1.15："+next.p99Nanos+" vs "+base.p99Nanos);
                    }
                }
                summary.append("\n}\n");
                System.gc();
                long heapAfter=Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory();
                assertTrue(heapAfter-heapBefore<192L*1024*1024,"批量路径堆增长异常："+(heapAfter-heapBefore));
                if(outDir!=null){
                    Files.writeString(outDir.resolve("p3c-batch-perf-summary.json"),summary.toString(),StandardCharsets.UTF_8);
                    Files.writeString(outDir.resolve("env.txt"),"PG="+PG.getDockerImageName()+" readSamples="+READ_SAMPLES
                        +" writeSamples="+WRITE_SAMPLES+" adjSamples="+ADJ_SAMPLES
                        +" heapBefore="+heapBefore+" heapAfter="+heapAfter
                        +" cpu="+Runtime.getRuntime().availableProcessors()+" java="+System.getProperty("java.version")+"\n",StandardCharsets.UTF_8);
                }
                System.out.println(summary);
            }finally{raw.close();}
        }
    }

    record Stats(long[] nanos,long[] statements,long[] roundTrips,Object lastResult,
            long p50Nanos,long p95Nanos,long p99Nanos,long statementsMedian,long roundTripsMedian){}

    private Stats[] measurePair(AuditReadPerformanceTest.PgWireProxy proxy,AuditReadPerformanceTest.TimingDataSource timing,
            Supplier<Object> baseCall,Supplier<Object> targetCall,int samples,int warmup){
        for(int i=0;i<warmup;i++){baseCall.get();targetCall.get();}
        long[][] nanos=new long[2][samples],statements=new long[2][samples],roundTrips=new long[2][samples];
        Object[] last=new Object[2];
        for(int i=0;i<samples;i++){
            for(int step=0;step<2;step++){
                int path=(i%2==0)?step:1-step;
                timing.reset();
                long s0=proxy.statements(),z0=proxy.roundTrips();
                long t0=System.nanoTime();
                last[path]=(path==0?baseCall:targetCall).get();
                nanos[path][i]=System.nanoTime()-t0;
                statements[path][i]=proxy.statements()-s0;
                roundTrips[path][i]=proxy.roundTrips()-z0;
            }
        }
        Stats[] out=new Stats[2];
        for(int path=0;path<2;path++){
            long[] sorted=nanos[path].clone();Arrays.sort(sorted);
            long[] sortedStatements=statements[path].clone();Arrays.sort(sortedStatements);
            long[] sortedRoundTrips=roundTrips[path].clone();Arrays.sort(sortedRoundTrips);
            out[path]=new Stats(nanos[path],statements[path],roundTrips[path],last[path],
                pct(sorted,50),pct(sorted,95),pct(sorted,99),
                pct(sortedStatements,50),pct(sortedRoundTrips,50));
        }
        return out;
    }
    private static long pct(long[] sorted,int p){
        int rank=(int)Math.ceil(p/100.0*sorted.length);
        return sorted[Math.max(0,Math.min(sorted.length-1,rank-1))];
    }
    private static String compare(String op,Stats base,Stats next,Integer rows){
        return "  \""+op+"\": {\"base_p50\":"+base.p50Nanos+",\"base_p95\":"+base.p95Nanos+",\"base_p99\":"+base.p99Nanos
            +",\"target_p50\":"+next.p50Nanos+",\"target_p95\":"+next.p95Nanos+",\"target_p99\":"+next.p99Nanos
            +",\"p95_ratio\":"+String.format(Locale.ROOT,"%.4f",(double)next.p95Nanos/base.p95Nanos)
            +",\"p99_ratio\":"+String.format(Locale.ROOT,"%.4f",(double)next.p99Nanos/base.p99Nanos)
            +",\"base_statements_median\":"+base.statementsMedian+",\"target_statements_median\":"+next.statementsMedian
            +",\"base_round_trips_median\":"+base.roundTripsMedian+",\"target_round_trips_median\":"+next.roundTripsMedian
            +(rows==null?"":",\"rows\":"+rows+",\"base_rows_per_sec\":"+String.format(Locale.ROOT,"%.1f",rows/(base.p50Nanos/1e9))
                +",\"target_rows_per_sec\":"+String.format(Locale.ROOT,"%.1f",rows/(next.p50Nanos/1e9)))+"}";
    }
    private static void writeCsv(Path file,Stats base,Stats next,int samples) throws Exception {
        var lines=new ArrayList<String>(2*samples+1);
        lines.add("path,iteration,nanos,statements,round_trips");
        for(int i=0;i<samples;i++)lines.add("base,"+i+","+base.nanos[i]+","+base.statements[i]+","+base.roundTrips[i]);
        for(int i=0;i<samples;i++)lines.add("target,"+i+","+next.nanos[i]+","+next.statements[i]+","+next.roundTrips[i]);
        Files.write(file,lines,StandardCharsets.UTF_8);
    }
}
