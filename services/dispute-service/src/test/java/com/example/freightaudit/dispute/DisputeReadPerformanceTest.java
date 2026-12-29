package com.example.freightaudit.dispute;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.dispute.auditremote.AuditAuthorityClient;
import com.example.freightaudit.dispute.domain.CaseRepository;
import com.example.freightaudit.dispute.domain.CaseSearchQuery;
import com.example.freightaudit.dispute.domain.mapper.CaseQueryMapper;
import com.example.freightaudit.dispute.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.dispute.security.TenantContext;
import com.example.freightaudit.dispute.security.TenantDataSource;
import com.example.freightaudit.dispute.security.TenantTransactions;
import com.example.freightaudit.dispute.security.mapper.TenantContextMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.*;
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
 * P2-A / P2-04（D-MB-03）：dispute 案件读路径原 JDBC（含逐行占用计数 N+1）与 MyBatis Mapper
 * 在同库同 seed 交替测量；线协议统计语句执行/往返（P01/P02），连接获取/持有统计 P05。
 */
@EnabledIfSystemProperty(named="dispute.performance",matches="true")
class DisputeReadPerformanceTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("dispute_p2a_perf");
    static final String RUNTIME_ROLE="dispute_p2a_perf_runtime";
    static final String RUNTIME_PASSWORD="p2a-only";
    static final int SAMPLES=2000,WARMUP=300;
    static{PG.start();}

    @AfterAll static void stop(){if(PG!=null)PG.stop();}

    @Test void disputeReadPathsStayWithinP2_04Thresholds() throws Exception {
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
        UUID run=UUID.randomUUID(),firstCase=UUID.randomUUID();
        for(int g=1;g<=60;g++){
            UUID id=g==1?firstCase:UUID.randomUUID();
            UUID line=UUID.randomUUID(),diff=UUID.randomUUID();
            admin.update("""
                insert into dispute_case(id,run_id,tracking_id,status,version,space,case_source,currency,claim_amount,title,
                 created_by,updated_at,origin)
                values(?,?,?,?,0,?,'RELATION','USD',10.00,?,'perf',now()-(?||' seconds')::interval,'RUNTIME')
                """,id,run,"1Z-"+String.format("%06d",g),g%2==0?"DRAFT":"PENDING_REVIEW",space,"Case "+g,g);
            admin.update("""
                insert into confirmed_difference(id,space,charge_line_id,obligation_key,currency,confirmed_amount,reason,
                 charge_revision_no,fee_code,original_amount,statement_number,external_line_id,tracking_normalized)
                values(?,?,?,'DUPLICATE','USD',10.00,'重复收费',1,'BASE',12.00,'ST-1','EL-1',?)
                """,diff,space,line,"1Z-"+String.format("%06d",g));
            admin.update("insert into case_allocation(id,space,case_id,difference_id,amount,state) values(?,?,?,?,?,'REGISTERED')",
                UUID.randomUUID(),space,id,diff,new java.math.BigDecimal("10.00"));
        }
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
                AuditAuthorityClient stub=new AuditAuthorityClient("","", "dispute-host",1000){
                    @Override public JsonNode eligibilityPage(TenantContext tenant,UUID inputRevisionId,int offset,int limit){
                        return Json.MAPPER.createObjectNode().set("rows",Json.MAPPER.createArrayNode());
                    }
                };
                var repository=new CaseRepository(jdbc,tx,stub,null,template.getMapper(CaseQueryMapper.class),
                    template.getMapper(com.example.freightaudit.dispute.domain.mapper.CaseWriteMapper.class),
                    template.getMapper(com.example.freightaudit.dispute.domain.mapper.EventWriteMapper.class));
                var oracle=new CaseQueryMigrationTest.Oracle(jdbc,tx);
                TenantContext tenant=new TenantContext("perf",space,"REVIEWER");
                CaseSearchQuery filter=CaseSearchQuery.parse(null,null,null,null,null,null,"0","50");

                Map<String,Supplier<Object>> baseline=new LinkedHashMap<>();
                Map<String,Supplier<Object>> target=new LinkedHashMap<>();
                baseline.put("case_search",()->oracle.search(tenant,filter));
                target.put("case_search",()->repository.search(tenant,filter));
                baseline.put("case_cases",()->oracle.cases(tenant));
                target.put("case_cases",()->repository.cases(tenant));
                baseline.put("case_detail",()->oracle.detail(tenant,firstCase));
                target.put("case_detail",()->{var detail=repository.detail(tenant,firstCase);detail.remove("actions");return detail;});

                Path outDir=System.getProperty("dispute.perf.out")==null?null:Path.of(System.getProperty("dispute.perf.out"));
                if(outDir!=null)Files.createDirectories(outDir);
                var summary=new StringBuilder("{\n");
                boolean first=true;
                for(String op:baseline.keySet()){
                    var base=measure(proxy,timing,baseline.get(op));
                    var next=measure(proxy,timing,target.get(op));
                    assertEquals(Json.write(base.lastResult),Json.write(next.lastResult),"结果等价 "+op);
                    summary.append(first?"":",\n").append(compare(op,base,next));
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
                    if(outDir!=null)writeCsv(outDir.resolve(op+"-raw.csv"),base,next);
                }
                summary.append("\n}\n");
                if(outDir!=null){
                    Files.writeString(outDir.resolve("dispute-perf-summary.json"),summary.toString(),StandardCharsets.UTF_8);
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
