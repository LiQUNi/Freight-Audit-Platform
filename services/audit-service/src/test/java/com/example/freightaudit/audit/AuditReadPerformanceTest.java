package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.ingestion.AuditStore;
import com.example.freightaudit.audit.ingestion.QueueRepository;
import com.example.freightaudit.audit.ingestion.mapper.AuditQueryMapper;
import com.example.freightaudit.audit.ingestion.mapper.QueueQueryMapper;
import com.example.freightaudit.audit.security.AlertRepository;
import com.example.freightaudit.audit.security.IdentityContext;
import com.example.freightaudit.audit.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.TenantDataSource;
import com.example.freightaudit.audit.security.TenantTransactions;
import com.example.freightaudit.audit.security.mapper.AlertQueryMapper;
import com.example.freightaudit.audit.security.mapper.TenantContextMapper;
import com.example.freightaudit.audit.web.ChineseLabels;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P2-A / P2-04（D-MB-03）：同隔离 PG、同 seed、交替执行原 JDBC 读路径与新 MyBatis Mapper，
 * 每路径 >=2000 样本 nearest-rank 分位；同时用 PG 线协议代理统计语句执行与 Sync 往返（P01/P02），
 * 用 DataSource 包装统计连接获取/持有（P05）。只有 -Daudit.performance=true 时运行。
 */
@EnabledIfSystemProperty(named="audit.performance",matches="true")
class AuditReadPerformanceTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p2a_perf");
    static final String RUNTIME_ROLE="audit_p2a_perf_runtime";
    static final String RUNTIME_PASSWORD="p2a-only";
    static final int SAMPLES=2000,WARMUP=300;
    static{PG.start();}

    @AfterAll static void stop(){if(PG!=null)PG.stop();}

    @Test void auditReadPathsStayWithinP2_04Thresholds() throws Exception {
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
        String space="org:perf-"+UUID.randomUUID().toString().substring(0,8);
        UUID dataset=UUID.randomUUID(),run=UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?)",
            dataset,"perf","UPS","f".repeat(64),"{}","perf",space);
        admin.update("insert into audit_run(id,dataset_id,space,status,completed_count,statistics) values(?,?,?,'COMPLETED',1500,?::jsonb)",
            run,dataset,space,"{\"channels\":{\"UPS_EDI:UPS\":{\"count\":1500,\"outliers\":10,\"mean\":1.2,\"standardDeviation\":0.3}},\"flagged\":[\"1Z-000001\"],\"zScores\":{\"1Z-000001\":2.1}}");
        admin.update("""
            insert into shipment_result(run_id,space,tracking_id,currency,status,recoverable,body)
            select ?,?,'1Z-'||lpad(g::text,6,'0'),
             case when g%2=0 then 'USD' else 'CNY' end,
             case when g%4=0 then 'ANOMALY_DETECTED' when g%4=1 then 'CLEAN' else 'AWAITING_INVOICE' end,
             case when g%4=1 then 0 else (g%5)*5 end,
             jsonb_build_object('trackingId','1Z-'||lpad(g::text,6,'0'),'carrier','UPS','channel','UPS_EDI',
              'scanDate','2026-10-15','qualityIssues','[]'::jsonb,
              'findings',case when g%3=0 then jsonb_build_array(jsonb_build_object('code','WEIGHT_MISMATCH')) else '[]'::jsonb end,
              'evidence',jsonb_build_object('primaryInvoice','INV-'||g))
            from generate_series(1,1500) g
            """,run,space);
        admin.update("""
            insert into dataset(id,name,kind,sha256,body,created_by,space,created_at)
            select gen_random_uuid(),'d'||g,case when g%2=0 then 'UPS' else 'PARCEL' end,lpad(to_hex(g),64,'0'),
             '{}'::jsonb,'perf',?,now()-(g||' seconds')::interval
            from generate_series(1,300) g
            """,space);
        admin.update("""
            insert into audit_run(id,dataset_id,space,status,completed_count,created_at)
            select gen_random_uuid(),d.id,?,'COMPLETED',g,now()-(g||' seconds')::interval
            from (select id,row_number() over(order by created_at desc) g from dataset where space=? and kind in ('UPS','PARCEL')) d
            """,space,space);
        admin.update("""
            insert into audit_alert(id,space,business_type,business_id,code,severity,message,state,occurrences,detail,first_seen_at,last_seen_at)
            select gen_random_uuid(),?,'RUN','BIZ-'||g,'RUN_FAILED','WARNING','perf',
             case when g%3=0 then 'OPEN' when g%3=1 then 'ACKNOWLEDGED' else 'RESOLVED' end,1,
             jsonb_build_object('i',g),now()-(g||' seconds')::interval,now()-(g||' seconds')::interval
            from generate_series(1,2000) g
            """,space);

        try(var proxy=new PgWireProxy(PG.getHost(),PG.getMappedPort(5432))){
            var config=new HikariConfig();
            config.setJdbcUrl("jdbc:postgresql://127.0.0.1:"+proxy.port()+"/"+PG.getDatabaseName()+"?sslmode=disable&gssEncMode=disable");
            config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
            config.setMaximumPoolSize(2);config.setMinimumIdle(2);
            var raw=new HikariDataSource(config);
            var timing=new TimingDataSource(raw);
            var scoped=new TenantDataSource(timing);
            try{
                var jdbc=new JdbcTemplate(scoped);
                var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
                var tx=new TenantTransactions(new DataSourceTransactionManager(scoped),template.getMapper(TenantContextMapper.class));
                var zh=new ChineseLabels();
                var clock=Clock.fixed(Instant.parse("2026-10-20T00:00:00Z"),ZoneId.of("Asia/Shanghai"));
                var store=new AuditStore(jdbc,ObservationRegistry.create(),template.getMapper(AuditQueryMapper.class),
                    template.getMapper(com.example.freightaudit.audit.ingestion.mapper.ImportMapper.class),
                    template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RunMapper.class),
                    template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper.class),
                    template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
                var queue=new QueueRepository(template.getMapper(QueueQueryMapper.class),tx,zh,clock);
                var alerts=new AlertRepository(new SimpleMeterRegistry(),template.getMapper(AlertQueryMapper.class),template.getMapper(com.example.freightaudit.audit.security.mapper.AlertWriteMapper.class),template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
                var legacyQueue=new AuditQueryMigrationTest.LegacyQueueOracle(jdbc,tx,zh,clock);
                TenantContext tenant=new TenantContext("perf",space,"LOGISTICS");
                Map<String,String> filter=Map.of("q","1Z","state","待复核");
                var auditMapper=template.getMapper(AuditQueryMapper.class);

                Map<String,Supplier<Object>> baseline=new LinkedHashMap<>();
                Map<String,Supplier<Object>> target=new LinkedHashMap<>();
                baseline.put("queue_page",()->legacyQueue.page(tenant,run,filter,0,50));
                target.put("queue_page",()->queue.page(tenant,run,filter,0,50));
                baseline.put("queue_summary",()->legacyQueue.summary(tenant,run,filter,true));
                target.put("queue_summary",()->queue.summary(tenant,run,filter,true));
                baseline.put("audit_datasets",()->IdentityContext.with(space,"perf","LOGISTICS",
                    ()->jdbc.queryForList("select id,name,kind,sha256,created_at,scheduled from dataset where space=? and kind in ('UPS','PARCEL') order by created_at desc",space)));
                target.put("audit_datasets",()->IdentityContext.with(space,"perf","LOGISTICS",store::datasets));
                baseline.put("audit_runs",()->IdentityContext.with(space,"perf","LOGISTICS",
                    ()->jdbc.queryForList("select r.id,r.dataset_id,r.status,r.completed_count,r.created_at,r.error,d.name,d.kind from audit_run r join dataset d on d.id=r.dataset_id where d.space=? and d.kind in ('UPS','PARCEL') order by r.created_at desc",space)));
                target.put("audit_runs",()->IdentityContext.with(space,"perf","LOGISTICS",store::runs));
                baseline.put("result_page",()->IdentityContext.with(space,"perf","LOGISTICS",()->{
                    String status=jdbc.queryForObject("select status from audit_run where id=?",String.class,run);
                    var rows=jdbc.query("""
                        with page as materialized (select tracking_id from shipment_result where run_id=? order by tracking_id limit ? offset ?)
                        select s.queue_body::text from page p cross join lateral
                         (select queue_body from shipment_result where run_id=? and tracking_id=p.tracking_id limit 1) s
                        order by p.tracking_id""",(rs,i)->rs.getString(1),run,50,0,run);
                    Long total=jdbc.queryForObject("select completed_count from audit_run where id=?",Long.class,run);
                    return Map.of("status",status,"rows",rows,"total",total);
                }));
                target.put("result_page",()->IdentityContext.with(space,"perf","LOGISTICS",()->{
                    String status=auditMapper.runStatus(run);
                    var rows=auditMapper.resultPage(run,null,50,0);
                    Long total=auditMapper.completedCount(run);
                    return Map.of("status",status,"rows",rows,"total",total);
                }));
                baseline.put("alert_list",()->IdentityContext.with(space,"perf","LOGISTICS",
                    ()->jdbc.queryForList("""
                        select id,business_type,business_id,code,severity,message,state,occurrences,detail,
                         first_seen_at,last_seen_at,acknowledged_by,acknowledged_at,resolved_by,resolved_at
                        from audit_alert where space=? and state=? order by case state when 'OPEN' then 0 when 'ACKNOWLEDGED' then 1 else 2 end,last_seen_at desc limit ?
                        """,space,"OPEN",50)));
                target.put("alert_list",()->IdentityContext.with(space,"perf","LOGISTICS",()->alerts.list(tenant,"OPEN",50)));

                Path outDir=System.getProperty("audit.perf.out")==null?null:Path.of(System.getProperty("audit.perf.out"));
                if(outDir!=null)Files.createDirectories(outDir);
                var summary=new StringBuilder("{\n");
                boolean first=true;
                for(String op:baseline.keySet()){
                    var base=measure(proxy,timing,baseline.get(op));
                    var next=measure(proxy,timing,target.get(op));
                    // 校验两条路径结果等价（避免只测快而不等价）
                    assertEquals(Json.write(base.lastResult),Json.write(next.lastResult),"结果等价 "+op);
                    var entry=compare(op,base,next);
                    summary.append(first?"":",\n").append(entry);
                    first=false;
                    assertTrue(next.p95Nanos<=base.p95Nanos*1.10,
                        op+" p95 比值超 1.10："+next.p95Nanos+" vs "+base.p95Nanos);
                    assertTrue(next.p99Nanos<=base.p99Nanos*1.15,
                        op+" p99 比值超 1.15："+next.p99Nanos+" vs "+base.p99Nanos);
                    assertTrue(next.p95HoldNanos<=base.p95HoldNanos*1.10+50_000,
                        op+" 连接持有 p95 超 1.10："+next.p95HoldNanos+" vs "+base.p95HoldNanos);
                    assertTrue(next.p95AcquireNanos<=base.p95AcquireNanos*1.10+50_000,
                        op+" 连接获取 p95 超 1.10："+next.p95AcquireNanos+" vs "+base.p95AcquireNanos);
                    assertTrue(next.statementsMedian<=base.statementsMedian,
                        op+" SQL 执行次数增加："+next.statementsMedian+" vs "+base.statementsMedian);
                    assertTrue(next.roundTripsMedian<=base.roundTripsMedian,
                        op+" 协议往返增加："+next.roundTripsMedian+" vs "+base.roundTripsMedian);
                    if(outDir!=null){
                        writeCsv(outDir.resolve(op+"-raw.csv"),base,next);
                    }
                }
                summary.append("\n}\n");
                if(outDir!=null){
                    Files.writeString(outDir.resolve("audit-perf-summary.json"),summary.toString(),StandardCharsets.UTF_8);
                    Files.writeString(outDir.resolve("env.txt"),"PG="+PG.getDockerImageName()+" samples="+SAMPLES+" warmup="+WARMUP
                        +" cpu="+Runtime.getRuntime().availableProcessors()+" java="+System.getProperty("java.version")+"\n",StandardCharsets.UTF_8);
                }
                System.out.println(summary);
            }finally{raw.close();}
        }
    }

    record Stats(long[] nanos,long[] statements,long[] roundTrips,long[] acquire,long[] hold,Object lastResult,
            long p50Nanos,long p95Nanos,long p99Nanos,long p95AcquireNanos,long p95HoldNanos,
            double statementsPerOp,double roundTripsPerOp,long statementsMedian,long roundTripsMedian){}

    private Stats measure(PgWireProxy proxy,TimingDataSource timing,Supplier<Object> call){
        for(int i=0;i<WARMUP;i++)call.get();
        long[] nanos=new long[SAMPLES],statements=new long[SAMPLES],roundTrips=new long[SAMPLES],
            acquire=new long[SAMPLES],hold=new long[SAMPLES];
        Object last=null;
        for(int i=0;i<SAMPLES;i++){
            timing.reset();
            long s0=proxy.statements(),z0=proxy.roundTrips();
            long t0=System.nanoTime();
            last=call.get();
            nanos[i]=System.nanoTime()-t0;
            statements[i]=proxy.statements()-s0;
            roundTrips[i]=proxy.roundTrips()-z0;
            acquire[i]=timing.acquireNanos();hold[i]=timing.holdNanos();
        }
        long[] sorted=nanos.clone();Arrays.sort(sorted);
        long[] sortedAcquire=acquire.clone();Arrays.sort(sortedAcquire);
        long[] sortedHold=hold.clone();Arrays.sort(sortedHold);
        long[] sortedStatements=statements.clone();Arrays.sort(sortedStatements);
        long[] sortedRoundTrips=roundTrips.clone();Arrays.sort(sortedRoundTrips);
        return new Stats(nanos,statements,roundTrips,acquire,hold,last,
            pct(sorted,50),pct(sorted,95),pct(sorted,99),pct(sortedAcquire,95),pct(sortedHold,95),
            Arrays.stream(statements).average().orElse(0),Arrays.stream(roundTrips).average().orElse(0),
            pct(sortedStatements,50),pct(sortedRoundTrips,50));
    }
    private static long pct(long[] sorted,int p){
        int rank=(int)Math.ceil(p/100.0*sorted.length);
        return sorted[Math.max(0,Math.min(sorted.length-1,rank-1))];
    }
    private static String compare(String op,Stats base,Stats next){
        return "  \""+op+"\": {\"base_p50\":"+base.p50Nanos+",\"base_p95\":"+base.p95Nanos+",\"base_p99\":"+base.p99Nanos
            +",\"target_p50\":"+next.p50Nanos+",\"target_p95\":"+next.p95Nanos+",\"target_p99\":"+next.p99Nanos
            +",\"p95_ratio\":"+String.format(Locale.ROOT,"%.4f",(double)next.p95Nanos/base.p95Nanos)
            +",\"p99_ratio\":"+String.format(Locale.ROOT,"%.4f",(double)next.p99Nanos/base.p99Nanos)
            +",\"base_acquire_p95\":"+base.p95AcquireNanos+",\"target_acquire_p95\":"+next.p95AcquireNanos
            +",\"base_hold_p95\":"+base.p95HoldNanos+",\"target_hold_p95\":"+next.p95HoldNanos
            +",\"base_statements\":"+base.statementsPerOp+",\"target_statements\":"+next.statementsPerOp
            +",\"base_statements_median\":"+base.statementsMedian+",\"target_statements_median\":"+next.statementsMedian
            +",\"base_round_trips\":"+base.roundTripsPerOp+",\"target_round_trips\":"+next.roundTripsPerOp
            +",\"base_round_trips_median\":"+base.roundTripsMedian+",\"target_round_trips_median\":"+next.roundTripsMedian+"}";
    }
    private static void writeCsv(Path file,Stats base,Stats next) throws Exception {
        var lines=new ArrayList<String>(2*SAMPLES+1);
        lines.add("path,iteration,nanos,statements,round_trips,acquire_nanos,hold_nanos");
        for(int i=0;i<SAMPLES;i++)lines.add("base,"+i+","+base.nanos[i]+","+base.statements[i]+","+base.roundTrips[i]+","+base.acquire[i]+","+base.hold[i]);
        for(int i=0;i<SAMPLES;i++)lines.add("target,"+i+","+next.nanos[i]+","+next.statements[i]+","+next.roundTrips[i]+","+next.acquire[i]+","+next.hold[i]);
        Files.write(file,lines,StandardCharsets.UTF_8);
    }

    /** 最小 PG 线协议代理：仅转发并统计客户端 Query/Execute 与服务器 ReadyForQuery。 */
    static final class PgWireProxy implements AutoCloseable {
        private final ServerSocket server;
        private final String host;private final int port;
        private final AtomicLong statements=new AtomicLong(),roundTrips=new AtomicLong();
        private final List<Socket> sockets=new java.util.concurrent.CopyOnWriteArrayList<>();
        private volatile boolean closed;
        PgWireProxy(String host,int port) throws Exception {
            this.host=host;this.port=port;this.server=new ServerSocket(0,50,java.net.InetAddress.getByName("127.0.0.1"));
            Thread accept=new Thread(this::accept,"pg-wire-accept");accept.setDaemon(true);accept.start();
        }
        int port(){return server.getLocalPort();}
        long statements(){return statements.get();}
        long roundTrips(){return roundTrips.get();}
        private void accept(){
            while(!closed){
                try{
                    Socket client=server.accept();
                    Socket upstream=new Socket(host,port);
                    client.setTcpNoDelay(true);upstream.setTcpNoDelay(true);
                    sockets.add(client);sockets.add(upstream);
                    Thread.ofVirtual().start(()->forward(client,upstream,true));
                    Thread.ofVirtual().start(()->forward(upstream,client,false));
                }catch(Exception failure){if(!closed)return;}
            }
        }
        private void forward(Socket from,Socket to,boolean clientToServer){
            try(var in=new BufferedInputStream(from.getInputStream(),65536);
                    var out=new BufferedOutputStream(to.getOutputStream(),65536)){
                DataInputStream data=new DataInputStream(in);
                boolean startup=clientToServer;
                while(true){
                    if(startup){
                        int length=data.readInt();
                        byte[] payload=new byte[length-4];
                        data.readFully(payload);
                        int code=payload.length>=4?((payload[0]&0xff)<<24)|((payload[1]&0xff)<<16)|((payload[2]&0xff)<<8)|(payload[3]&0xff):0;
                        out.write((length>>>24)&0xff);out.write((length>>>16)&0xff);out.write((length>>>8)&0xff);out.write(length&0xff);
                        out.write(payload);out.flush();
                        if(code!=80877103&&code!=80877104&&code!=80877102)startup=false;
                    }else{
                        int type=data.read();
                        if(type<0)break;
                        int length=data.readInt();
                        byte[] payload=new byte[length-4];
                        data.readFully(payload);
                        out.write(type);out.write((length>>>24)&0xff);out.write((length>>>16)&0xff);
                        out.write((length>>>8)&0xff);out.write(length&0xff);out.write(payload);
                        if(clientToServer&&(type=='Q'||type=='E'))statements.incrementAndGet();
                        if(!clientToServer&&type=='Z')roundTrips.incrementAndGet();
                        if(in.available()==0)out.flush();
                    }
                }
                out.flush();
            }catch(Exception ignored){}
        }
        @Override public void close() throws Exception {
            closed=true;server.close();
            for(Socket socket:sockets)try{socket.close();}catch(Exception ignored){}
        }
    }

    /** DataSource 包装：统计连接获取与持有时间（P05）。 */
    static final class TimingDataSource extends DelegatingDataSource {
        private final ThreadLocal<long[]> current=ThreadLocal.withInitial(()->new long[3]);
        TimingDataSource(DataSource target){super(target);}
        void reset(){long[] acc=current.get();acc[0]=0;acc[1]=0;acc[2]=0;}
        long acquireNanos(){return current.get()[0];}
        long holdNanos(){return current.get()[1];}
        @Override public Connection getConnection() throws java.sql.SQLException {
            long t0=System.nanoTime();
            Connection real=super.getConnection();
            long t1=System.nanoTime();
            long[] acc=current.get();acc[0]+=t1-t0;acc[2]++;
            boolean[] closed={false};
            return (Connection)java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},(proxy,method,args)->{
                    if(method.getName().equals("close")&&!closed[0]){
                        closed[0]=true;acc[1]+=System.nanoTime()-t1;
                    }
                    try{return method.invoke(real,args);}
                    catch(java.lang.reflect.InvocationTargetException failure){throw failure.getTargetException();}
                });
        }
    }
}
