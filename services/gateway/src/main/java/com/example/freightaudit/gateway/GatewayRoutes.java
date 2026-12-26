package com.example.freightaudit.gateway;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 路由表与超时：真实上游地址、路径前缀与剥离规则、连接/响应/总时限、下载大小上限。
 * 未配置的上游视为不可用（502/503），入口不会因此把自己标记为 DOWN。
 */
@Component
public class GatewayRoutes {
    public record Route(String name,String prefix,String baseUrl,String healthPath){}
    public enum Upstream { HOST, DOCUMENT, IDENTITY }

    private final Map<Upstream,Route> routes;
    private final Duration connectTimeout;
    private final Duration responseTimeout;
    private final long maxDownloadBytes;
    public GatewayRoutes(@Value("${gateway.host-url:http://127.0.0.1:8086}") String host,
            @Value("${gateway.document-url:}") String document,
            @Value("${gateway.identity-url:}") String identity,
            @Value("${gateway.connect-timeout-ms:2000}") long connectTimeoutMs,
            @Value("${gateway.response-timeout-ms:15000}") long responseTimeoutMs,
            @Value("${gateway.max-download-bytes:67108864}") long maxDownloadBytes){
        this.routes=new LinkedHashMap<>();
        routes.put(Upstream.HOST,new Route("host","",normalize(host),"/health"));
        routes.put(Upstream.DOCUMENT,new Route("document","/document",normalize(document),"/actuator/health"));
        routes.put(Upstream.IDENTITY,new Route("identity","/identity",normalize(identity),"/actuator/health"));
        this.connectTimeout=Duration.ofMillis(clamp(connectTimeoutMs,200,10000));
        this.responseTimeout=Duration.ofMillis(clamp(responseTimeoutMs,500,120000));
        this.maxDownloadBytes=Math.max(maxDownloadBytes,1024);
    }
    /** 最长前缀优先；未匹配走宿主入口。 */
    public Route routeFor(String path){
        Route matched=routes.get(Upstream.HOST);
        for(Route route:routes.values()){
            if(route.prefix().isEmpty())continue;
            if((path.equals(route.prefix())||path.startsWith(route.prefix()+"/"))&&route.prefix().length()>matched.prefix().length())
                matched=route;
        }
        return matched;
    }
    public Route route(Upstream upstream){return routes.get(upstream);}
    public Duration connectTimeout(){return connectTimeout;}
    public Duration responseTimeout(){return responseTimeout;}
    public long maxDownloadBytes(){return maxDownloadBytes;}
    public boolean configured(Route route){return route!=null&&!route.baseUrl().isBlank();}
    private static String normalize(String value){return value==null?"":value.replaceAll("/+$","");}
    private static long clamp(long value,long min,long max){return Math.min(Math.max(value,min),max);}
}
