package com.example.freightaudit.security;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;

/** Redis transport and atomic Lua script execution for shared model quota. */
@Component
public class SharedQuotaStore {
    static final String HASH_KEY="freight:{modelquota}";
    private static final String CORE_RESOURCE="redis/quota-core.lua";
    private final StringRedisTemplate redis;
    private final DefaultRedisScript<String> script;
    private final LongSupplier controlledClock;

    @Autowired
    public SharedQuotaStore(StringRedisTemplate redis) {
        this(redis,productionScript(),null);
    }

    SharedQuotaStore(StringRedisTemplate redis,String luaScript,LongSupplier controlledClock) {
        this.redis=redis;
        this.script=new DefaultRedisScript<>(luaScript,String.class);
        this.controlledClock=controlledClock;
    }

    static String coreScript() {
        try {
            return StreamUtils.copyToString(new ClassPathResource(CORE_RESOURCE).getInputStream(),StandardCharsets.UTF_8);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("无法加载配额脚本",failure);
        }
    }

    static String productionScript() {
        return coreScript()+"\nlocal t=redis.call('TIME')\nreturn quota_acquire(tonumber(t[1]),tonumber(t[2]),KEYS,ARGV)\n";
    }

    long nowMillis() {
        if(controlledClock!=null)return controlledClock.getAsLong();
        Long millis=redis.execute((RedisCallback<Long>)connection->connection.serverCommands().time(TimeUnit.MILLISECONDS));
        if(millis==null)throw new IllegalStateException("Redis TIME 无返回");
        return millis;
    }

    String acquire(long expectedDay,String epoch,boolean initialize,String sessionDigest,String ipDigest,long nowMs) {
        String[] args={
            String.valueOf(expectedDay),epoch,initialize?"1":"0",sessionDigest,ipDigest,
            String.valueOf(SharedModelQuota.GLOBAL_LIMIT),String.valueOf(SharedModelQuota.SESSION_LIMIT),
            String.valueOf(SharedModelQuota.IP_LIMIT),String.valueOf(SharedModelQuota.COOLDOWN_MS),
            String.valueOf(SharedModelQuota.TTL_BUFFER_SECONDS),String.valueOf(nowMs)
        };
        return redis.execute(script,List.of(HASH_KEY),args);
    }

    void verifyReady() {
        redis.execute((RedisCallback<Void>)connection->{
            connection.serverCommands().info();
            Properties policy=connection.serverCommands().getConfig("maxmemory-policy");
            if(policy==null||!"noeviction".equalsIgnoreCase(policy.getProperty("maxmemory-policy")))
                throw new IllegalStateException("REDIS_POLICY");
            Properties aof=connection.serverCommands().getConfig("appendonly");
            if(aof==null||!"yes".equalsIgnoreCase(aof.getProperty("appendonly")))
                throw new IllegalStateException("REDIS_AOF");
            return null;
        });
    }
}
