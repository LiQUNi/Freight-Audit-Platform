package com.example.freightaudit.security;

import static org.junit.jupiter.api.Assertions.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/** Real PostgreSQL + real Redis verification for S03-C shared model quota. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SharedModelQuotaIntegrationTest {
    static final String SECRET="s03c-test-hmac-secret-0123456789";
    static final String REDIS_PASSWORD="s03c-redis-"+UUID.randomUUID();
    static PostgreSQLContainer<?> pg;
    static GenericContainer<?> redisContainer;
    static HikariDataSource ownerPool,runtimePoolA,runtimePoolB;
    static JdbcTemplate admin,jdbcA,jdbcB;
    static LettuceConnectionFactory factoryA,factoryB;
    static StringRedisTemplate redisA,redisB;
    static AtomicLong controlledNow=new AtomicLong(Instant.parse("2026-12-18T12:00:00Z").toEpochMilli());
    SharedQuotaStore controlledStoreA,controlledStoreB,productionStore;
    com.example.freightaudit.security.mapper.QuotaMapper quotaMapperA,quotaMapperB;
    SharedModelQuota quotaA,quotaB;
    String runtimeRole="quota_runtime",runtimePassword=UUID.randomUUID().toString();

    @BeforeAll void start() throws Exception {
        pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("s03_quota");
        pg.start();
        redisContainer=new GenericContainer<>("redis:7").withExposedPorts(6379)
            .withCommand("redis-server","--appendonly","yes","--appendfsync","always","--maxmemory","64mb","--maxmemory-policy","noeviction","--requirepass",REDIS_PASSWORD)
            .waitingFor(Wait.forLogMessage(".*Ready to accept connections.*\\n",1));
        redisContainer.start();
        Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
        ownerPool=pool(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword(),2);
        admin=new JdbcTemplate(ownerPool);
        new RuntimeDatabaseProvisioner().grantRuntime(admin,true,runtimeRole,runtimePassword).run(new DefaultApplicationArguments());
        com.example.freightaudit.support.IdentityFunctionGrants.grant(admin,runtimeRole);
        runtimePoolA=pool(pg.getJdbcUrl(),runtimeRole,runtimePassword,3);
        runtimePoolB=pool(pg.getJdbcUrl(),runtimeRole,runtimePassword,3);
        jdbcA=new JdbcTemplate(runtimePoolA);
        jdbcB=new JdbcTemplate(runtimePoolB);
        quotaMapperA=com.example.freightaudit.TestMappers.p6c(runtimePoolA).quota();
        quotaMapperB=com.example.freightaudit.TestMappers.p6c(runtimePoolB).quota();
        factoryA=redisFactory();
        factoryB=redisFactory();
        redisA=new StringRedisTemplate(factoryA);redisA.afterPropertiesSet();
        redisB=new StringRedisTemplate(factoryB);redisB.afterPropertiesSet();
        productionStore=new SharedQuotaStore(redisA);
        controlledStoreA=new SharedQuotaStore(redisA,controlledScript(),controlledNow::get);
        controlledStoreB=new SharedQuotaStore(redisB,controlledScript(),controlledNow::get);
        quotaA=new SharedModelQuota(controlledStoreA,quotaMapperA,"shared",SECRET);
        quotaB=new SharedModelQuota(controlledStoreB,quotaMapperB,"shared",SECRET);
        assertEquals("ready",quotaA.readiness());
    }

    @AfterAll void stop() {
        if(redisA!=null&&factoryA!=null)factoryA.destroy();
        if(redisB!=null&&factoryB!=null)factoryB.destroy();
        if(runtimePoolA!=null)runtimePoolA.close();
        if(runtimePoolB!=null)runtimePoolB.close();
        if(ownerPool!=null)ownerPool.close();
        if(redisContainer!=null)redisContainer.stop();
        if(pg!=null)pg.stop();
    }

    @BeforeEach void reset() {
        controlledNow.set(Instant.parse("2026-12-18T12:00:00Z").toEpochMilli());
        admin.update("delete from audit_quota_day");
        redisA.delete(SharedQuotaStore.HASH_KEY);
        assertEquals("ready",quotaA.readiness());
    }

    @Test void controlMarkerIsForcedRlsAndRuntimeCanOnlyUseItGlobally() {
        assertEquals(true,admin.queryForObject("select relforcerowsecurity from pg_class where oid='audit_quota_day'::regclass",Boolean.class));
        assertEquals(false,admin.queryForObject("select rolsuper or rolbypassrls from pg_roles where rolname=?",Boolean.class,runtimeRole));
        assertEquals(true,admin.queryForObject("select has_table_privilege(?,'audit_quota_day','SELECT') and has_table_privilege(?,'audit_quota_day','INSERT')",Boolean.class,runtimeRole,runtimeRole));
        assertEquals("audit_quota_day_control",admin.queryForObject("select policyname from pg_policies where tablename='audit_quota_day'",String.class));
        assertEquals(0,admin.queryForObject("select count(*) from information_schema.columns where table_name='audit_quota_day' and column_name in ('space','tenant','ip','session','user_id')",Integer.class));
    }

    @Test void twoInstancesShareGlobal150WithDistinctSessionsAndIps() throws Exception {
        int requests=151;
        ExecutorService pool=Executors.newFixedThreadPool(16);
        CountDownLatch start=new CountDownLatch(1);
        List<Future<String>> futures=new ArrayList<>();
        for(int i=0;i<requests;i++){
            final int index=i;
            futures.add(pool.submit(()->{
                start.await(10,TimeUnit.SECONDS);
                SharedModelQuota instance=index%2==0?quotaA:quotaB;
                return instance.acquire("session-"+index,"ip-"+index);
            }));
        }
        start.countDown();
        Map<String,Integer> counts=new HashMap<>();
        for(var future:futures)counts.merge(future.get(20,TimeUnit.SECONDS),1,Integer::sum);
        pool.shutdownNow();
        assertEquals(150,counts.getOrDefault("ALLOWED",0));
        assertEquals(1,counts.getOrDefault("GLOBAL_LIMIT",0));
        assertEquals("150",redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"total"));
        assertNotNull(redisA.getExpire(SharedQuotaStore.HASH_KEY));
        assertTrue(redisA.getExpire(SharedQuotaStore.HASH_KEY)>0);
    }

    @Test void sessionLimit5IpLimit20AndCooldown4999Vs5000AreExactAndRejectionsDoNotConsume() {
        // Session limit 5; advance 5s between allowed calls so only session quota is exercised.
        for(int i=0;i<5;i++){
            assertEquals("ALLOWED",quotaA.acquire("session-one","ip-"+i));
            controlledNow.addAndGet(5000);
        }
        assertEquals("SESSION_LIMIT",quotaA.acquire("session-one","ip-new"));
        assertEquals("5",redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"total"));
        assertEquals(null,redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"ip:ip-new"));
        assertEquals("5",redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"s:"+digest("session:session-one")));

        reset();
        for(int i=0;i<20;i++)assertEquals("ALLOWED",quotaB.acquire("ip-session-"+i,"shared-ip"));
        assertEquals("IP_LIMIT",quotaB.acquire("new-session","shared-ip"));
        assertEquals("20",redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"total"));
        assertNull(redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"s:"+digest("session:new-session")));

        reset();
        long base=controlledNow.get();
        assertEquals("ALLOWED",quotaA.acquire("cool-session","cool-ip"));
        controlledNow.set(base+4999);
        assertEquals("COOLDOWN",quotaA.acquire("cool-session","cool-ip"));
        assertEquals("1",redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"total"));
        assertEquals("1",redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"ip:"+digest("ip:cool-ip")));
        controlledNow.set(base+5000);
        assertEquals("ALLOWED",quotaA.acquire("cool-session","cool-ip"));
        assertEquals("2",redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"total"));
    }

    @Test void concurrentSameSessionAllowsExactlyOne() throws Exception {
        ExecutorService pool=Executors.newFixedThreadPool(12);
        CountDownLatch start=new CountDownLatch(1);
        List<Future<String>> futures=new ArrayList<>();
        for(int i=0;i<12;i++){
            futures.add(pool.submit(()->{
                start.await(10,TimeUnit.SECONDS);
                return quotaA.acquire("same-session","same-ip");
            }));
        }
        start.countDown();
        Map<String,Integer> counts=new HashMap<>();
        for(var future:futures)counts.merge(future.get(20,TimeUnit.SECONDS),1,Integer::sum);
        pool.shutdownNow();
        assertEquals(1,counts.getOrDefault("ALLOWED",0));
        assertEquals(11,counts.getOrDefault("COOLDOWN",0));
        assertEquals("1",redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"total"));
    }

    @Test void utcDayRolloverTtlAndRetryDay() {
        controlledNow.set(Instant.parse("2026-12-18T23:59:59Z").toEpochMilli());
        assertEquals("ALLOWED",quotaA.acquire("roll-session","roll-ip"));
        Long ttl=redisA.getExpire(SharedQuotaStore.HASH_KEY);
        assertNotNull(ttl);
        assertTrue(ttl>=3595&&ttl<=3605,"TTL 应覆盖到次日 UTC 边界加缓冲，实际 "+ttl);
        long oldDay=Math.floorDiv(controlledNow.get(),86_400_000L);
        String epoch=admin.queryForObject("select epoch from audit_quota_day",String.class);
        String retry=controlledStoreA.acquire(oldDay,epoch,true,digest("session:x"),digest("ip:x"),controlledNow.get()+1000);
        assertEquals("RETRY_DAY",retry);
        assertEquals("1",redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"total"));
        controlledNow.addAndGet(1000);
        assertEquals("ALLOWED",quotaA.acquire("roll-session","roll-ip"),"UTC 日切后冷却和计数应重置");
        assertEquals("1",redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"total"));
        assertEquals(2,admin.queryForObject("select count(*) from audit_quota_day",Integer.class));
    }

    @Test void redisDataLossBlocksCurrentUtcDayAndRecoversOnNextUtcDay() {
        assertEquals("ALLOWED",quotaA.acquire("loss-session","loss-ip"));
        redisA.delete(SharedQuotaStore.HASH_KEY);
        assertEquals("DATA_LOST",quotaA.acquire("loss-session-2","loss-ip-2"));
        assertEquals("DATA_LOST",quotaA.acquire("loss-session-2","loss-ip-2"));
        assertFalse(Boolean.TRUE.equals(redisA.hasKey(SharedQuotaStore.HASH_KEY)));
        controlledNow.addAndGet(86_400_000L);
        assertEquals("ALLOWED",quotaA.acquire("loss-session-2","loss-ip-2"));
        assertEquals("1",redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"total"));
    }

    @Test void misconfiguredPolicyAndSecretFailClosedWithoutLocalFallback() {
        admin.update("delete from audit_quota_day");
        redisA.delete(SharedQuotaStore.HASH_KEY);
        try {
            redisA.execute((org.springframework.data.redis.core.RedisCallback<Object>)connection->{
                connection.serverCommands().setConfig("maxmemory-policy","allkeys-lru");
                return null;
            });
            SharedModelQuota misconfigured=new SharedModelQuota(controlledStoreA,quotaMapperA,"shared",SECRET);
            assertEquals("misconfigured",misconfigured.readiness());
            assertEquals("MISCONFIGURED",misconfigured.acquire("s","ip"));
        } finally {
            redisA.execute((org.springframework.data.redis.core.RedisCallback<Object>)connection->{
                connection.serverCommands().setConfig("maxmemory-policy","noeviction");
                return null;
            });
        }
        SharedModelQuota shortSecret=new SharedModelQuota(controlledStoreA,quotaMapperA,"shared","short");
        assertEquals("misconfigured",shortSecret.readiness());
        assertEquals("MISCONFIGURED",shortSecret.acquire("s","ip"));
        SharedModelQuota local=new SharedModelQuota(controlledStoreA,quotaMapperA,"local","");
        assertEquals("local",local.readiness());
        assertThrows(IllegalArgumentException.class,()->new SharedModelQuota(controlledStoreA,quotaMapperA,"invalid",""));
        assertEquals("ready",new SharedModelQuota(controlledStoreA,quotaMapperA,"shared",SECRET).readiness());
    }

    @Test void productionScriptUsesRedisTimeHmacDigestsAndNoSensitiveHashFields() {
        admin.update("delete from audit_quota_day");
        redisA.delete(SharedQuotaStore.HASH_KEY);
        SharedModelQuota production=new SharedModelQuota(productionStore,quotaMapperA,"shared",SECRET);
        assertEquals("ready",production.readiness());
        String rawSession="RAW-SESSION-SECRET-123",rawIp="203.0.113.77";
        assertEquals("ALLOWED",production.acquire(rawSession,rawIp));
        Map<Object,Object> hash=redisA.opsForHash().entries(SharedQuotaStore.HASH_KEY);
        assertEquals(Set.of("day","epoch","total","s:"+digest("session:"+rawSession),"ip:"+digest("ip:"+rawIp),"last:"+digest("session:"+rawSession)),hash.keySet());
        String serialized=hash.toString();
        assertFalse(serialized.contains(rawSession));
        assertFalse(serialized.contains(rawIp));
        assertTrue(redisA.getExpire(SharedQuotaStore.HASH_KEY)>0);
    }

    @Test void productionScriptUsesRedisTimeAndIgnoresClientSubmittedMillis() {
        admin.update("delete from audit_quota_day");
        redisA.delete(SharedQuotaStore.HASH_KEY);
        long actual=productionStore.nowMillis();
        long day=Math.floorDiv(actual,86_400_000L);
        LocalDate date=LocalDate.ofEpochDay(day);
        String epoch=UUID.randomUUID().toString();
        assertEquals(1,admin.update("insert into audit_quota_day(day,epoch) values(?,?)",date,epoch));
        String sessionDigest=digest("session:time-session"),ipDigest=digest("ip:time-ip");
        long manipulated=actual+10_000_000L;
        assertEquals("ALLOWED",productionStore.acquire(day,epoch,true,sessionDigest,ipDigest,manipulated));
        long lastMs=Long.parseLong(String.valueOf(redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"last:"+sessionDigest)));
        assertTrue(Math.abs(lastMs-actual)<5000,"生产脚本必须以 Redis TIME 为准");
        assertTrue(Math.abs(lastMs-manipulated)>5_000_000,"不得接受客户端提交的毫秒时间");
        String beforeTotal=String.valueOf(redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"total"));
        assertEquals("RETRY_DAY",productionStore.acquire(day-1,epoch,true,sessionDigest,ipDigest,manipulated));
        assertEquals(beforeTotal,redisA.opsForHash().get(SharedQuotaStore.HASH_KEY,"total"),"RETRY_DAY 不得产生任何扣减");
    }

    private static String controlledScript() {
        return SharedQuotaStore.coreScript()+"\nlocal now=tonumber(ARGV[11])\nreturn quota_acquire(math.floor(now/1000),(now%1000)*1000,KEYS,ARGV)\n";
    }

    @Test void demoQuotaFacadeKeepsMessagesAndRecordsLowCardinalityMetrics() {
        admin.update("delete from audit_quota_day");
        redisA.delete(SharedQuotaStore.HASH_KEY);
        var registry=new SimpleMeterRegistry();
        var beans=new StaticListableBeanFactory();beans.addBean("meterRegistry",registry);
        var quota=new DemoQuota(Clock.fixed(Instant.parse("2026-12-18T12:00:00Z"),ZoneOffset.UTC),"shared",quotaA,beans.getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class));
        String rawSession="metric-session-raw",rawIp="198.51.100.9";
        quota.acquire(rawSession,rawIp);
        var cooldown=assertThrows(IllegalArgumentException.class,()->quota.acquire(rawSession,rawIp));
        assertEquals("请间隔5秒后再调用",cooldown.getMessage());
        var metrics=registry.getMeters();
        var counter=metrics.stream().filter(m->m.getId().getName().equals("audit.quota.calls")).toList();
        assertTrue(counter.size()>=2);
        for(var meter:metrics){
            for(var tag:meter.getId().getTags()){
                assertFalse(tag.getValue().contains(rawSession));
                assertFalse(tag.getValue().contains(rawIp));
                assertFalse(Set.of("tenant","space","ip","session").contains(tag.getKey()));
            }
        }
        assertTrue(counter.stream().anyMatch(m->"allowed".equals(m.getId().getTag("outcome"))));
        assertTrue(counter.stream().anyMatch(m->"COOLDOWN".equals(m.getId().getTag("reason"))));
        // Unavailable mapping and fail-closed.
        redisA.delete(SharedQuotaStore.HASH_KEY);
        var unavailable=assertThrows(IllegalArgumentException.class,()->quota.acquire("next-session","next-ip"));
        assertEquals("模型配额服务暂不可用，请稍后重试或人工录入",unavailable.getMessage());
    }

    private static String digest(String value){
        try{
            var mac=javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8),"HmacSHA256"));
            var out=new StringBuilder();
            for(byte b:mac.doFinal(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)))out.append(String.format("%02x",b));
            return out.toString();
        }catch(Exception failure){throw new IllegalStateException(failure);}
    }

    private static LettuceConnectionFactory redisFactory(){
        var standalone=new RedisStandaloneConfiguration(redisContainer.getHost(),redisContainer.getMappedPort(6379));
        standalone.setPassword(REDIS_PASSWORD);
        var client=LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(300)).shutdownTimeout(Duration.ofMillis(200)).build();
        var factory=new LettuceConnectionFactory(standalone,client);
        factory.afterPropertiesSet();
        return factory;
    }

    private static HikariDataSource pool(String url,String user,String password,int size){
        var config=new HikariConfig();config.setJdbcUrl(url);config.setUsername(user);config.setPassword(password);
        config.setMaximumPoolSize(size);config.setMinimumIdle(0);return new HikariDataSource(config);
    }
}
