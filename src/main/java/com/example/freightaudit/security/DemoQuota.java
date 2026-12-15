package com.example.freightaudit.security;

import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
public class DemoQuota {
    private final Clock clock;
    private LocalDate day;
    private int total;
    private final Map<String,Integer> sessions=new HashMap<>(),ips=new HashMap<>();
    private final Map<String,Instant> last=new HashMap<>();
    public DemoQuota(Clock clock) {this.clock=clock;}
    public synchronized void acquire(String session,String ip) {
        LocalDate today=LocalDate.now(clock.withZone(ZoneOffset.UTC));
        if(!today.equals(day)) {day=today;total=0;sessions.clear();ips.clear();last.clear();}
        if(total>=150||sessions.getOrDefault(session,0)>=5||ips.getOrDefault(ip,0)>=20) throw new IllegalArgumentException("今日模型额度已用完");
        if(last.containsKey(session)&&Duration.between(last.get(session),clock.instant()).getSeconds()<5) throw new IllegalArgumentException("请间隔5秒后再调用");
        total++;sessions.merge(session,1,Integer::sum);ips.merge(ip,1,Integer::sum);last.put(session,clock.instant());
    }
}
