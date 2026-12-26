package com.example.freightaudit.gateway;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

/**
 * 受控反向代理：只转发，不做业务授权，不缓存身份。
 * 连接失败→502、响应超时→504、上游 5xx 原样返回；下载按字节上限流式转发，超限立即中断。
 */
@Component
public class GatewayProxy {
    private static final Set<String> HOP_BY_HOP=Set.of("connection","keep-alive","proxy-authenticate","proxy-authorization",
        "te","trailer","transfer-encoding","upgrade","host","content-length");
    private final GatewayRoutes routes;
    private final HttpClient http;
    public GatewayProxy(GatewayRoutes routes){
        this.routes=routes;
        this.http=HttpClient.newBuilder().connectTimeout(routes.connectTimeout()).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** 把入口请求转发到匹配上游并把响应写回；返回上游状态码，便于测试断言。 */
    public int forward(String method,HttpServletRequest request,HttpServletResponse response) throws IOException{
        GatewayRoutes.Route route=routes.routeFor(request.getRequestURI());
        if(!routes.configured(route)){
            writeError(response,502,"UPSTREAM_NOT_CONFIGURED","上游 "+route.name()+" 未配置");
            return 502;
        }
        String path=strip(route.prefix(),request.getRequestURI());
        String query=request.getQueryString();
        URI target=URI.create(route.baseUrl()+path+(query==null?"":"?"+query));
        HttpRequest.BodyPublisher body=body(request);
        var builder=HttpRequest.newBuilder(target).timeout(routes.responseTimeout()).method(method,body);
        copyRequestHeaders(request,builder);
        HttpResponse<InputStream> upstream;
        try{
            upstream=http.send(builder.build(),HttpResponse.BodyHandlers.ofInputStream());
        }catch(HttpConnectTimeoutException|ConnectException failure){
            writeError(response,502,"UPSTREAM_UNAVAILABLE","上游 "+route.name()+" 不可达");
            return 502;
        }catch(HttpTimeoutException failure){
            writeError(response,504,"UPSTREAM_TIMEOUT","上游 "+route.name()+" 响应超时");
            return 504;
        }catch(IOException failure){
            writeError(response,504,"UPSTREAM_TIMEOUT","上游 "+route.name()+" 响应超时");
            return 504;
        }catch(InterruptedException failure){
            Thread.currentThread().interrupt();
            writeError(response,504,"UPSTREAM_TIMEOUT","上游调用被中断");
            return 504;
        }
        int status=upstream.statusCode();
        response.setStatus(status);
        String location=upstream.headers().firstValue("location").orElse(null);
        upstream.headers().map().forEach((name,values)->{
            if(HOP_BY_HOP.contains(name.toLowerCase(Locale.ROOT)))return;
            if(name.equalsIgnoreCase("location"))return;
            values.forEach(value->response.addHeader(name,value));
        });
        // 跳转地址改写到入口：避免把上游内部地址/端口暴露给浏览器。
        if(location!=null)response.setHeader("Location",rewriteLocation(location,route,origin(request)));
        try(InputStream in=upstream.body()){
            stream(in,response.getOutputStream(),response);
        }
        return status;
    }

    private void stream(InputStream in,OutputStream out,HttpServletResponse response) throws IOException{
        byte[] buffer=new byte[8192];
        long total=0;
        int read;
        while((read=in.read(buffer))>=0){
            total+=read;
            if(total>routes.maxDownloadBytes()){
                response.setStatus(502);
                throw new IOException("上游响应超过入口下载上限");
            }
            out.write(buffer,0,read);
            out.flush();
        }
    }
    private static String strip(String prefix,String path){
        if(prefix.isEmpty())return path;
        String stripped=path.substring(prefix.length());
        return stripped.isEmpty()?"/":stripped;
    }
    private static String origin(HttpServletRequest request){
        String host=request.getHeader("Host");
        if(host==null||host.isBlank())host=request.getServerName()+":"+request.getServerPort();
        return request.getScheme()+"://"+host;
    }
    /** 上游跳转地址改写到入口前缀；非本上游的绝对地址保持原样。 */
    private static String rewriteLocation(String location,GatewayRoutes.Route route,String origin){
        String rest=location.startsWith(route.baseUrl())?location.substring(route.baseUrl().length()):location;
        if(!rest.startsWith("/"))return location;
        return origin+route.prefix()+rest;
    }
    private static HttpRequest.BodyPublisher body(HttpServletRequest request) throws IOException{
        String method=request.getMethod();
        if("GET".equals(method)||"HEAD".equals(method)||"DELETE".equals(method)&&request.getContentLengthLong()<=0)
            return HttpRequest.BodyPublishers.noBody();
        return HttpRequest.BodyPublishers.ofInputStream(()->{
            try{return request.getInputStream();}
            catch(IOException failure){throw new java.io.UncheckedIOException(failure);}
        });
    }
    private static void copyRequestHeaders(HttpServletRequest request,HttpRequest.Builder builder){
        for(String name:List.copyOf(java.util.Collections.list(request.getHeaderNames()))){
            if(HOP_BY_HOP.contains(name.toLowerCase(Locale.ROOT)))continue;
            if(name.equalsIgnoreCase("content-type"))continue;
            request.getHeaders(name).asIterator().forEachRemaining(value->builder.header(name,value));
        }
        String contentType=request.getContentType();
        if(contentType!=null)builder.header("Content-Type",contentType);
    }
    static void writeError(HttpServletResponse response,int status,String code,String message) throws IOException{
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        String body="{\"code\":\""+code+"\",\"message\":\""+message+"\"}";
        response.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
        response.getOutputStream().flush();
    }
    /** 上游健康探针：只读 /health 或 /actuator/health，1 s 超时，不影响入口自身健康。 */
    public boolean upstreamHealthy(GatewayRoutes.Route route){
        if(!routes.configured(route))return false;
        try{
            var request=HttpRequest.newBuilder(URI.create(route.baseUrl()+route.healthPath()))
                .timeout(java.time.Duration.ofSeconds(1)).GET().build();
            var response=http.send(request,HttpResponse.BodyHandlers.ofString());
            return response.statusCode()/100==2;
        }catch(InterruptedException failure){
            Thread.currentThread().interrupt();
            return false;
        }catch(Exception failure){
            return false;
        }
    }
    public Map<String,Object> upstreamHealth(){
        Map<String,Object> out=new java.util.LinkedHashMap<>();
        for(GatewayRoutes.Upstream upstream:GatewayRoutes.Upstream.values()){
            GatewayRoutes.Route route=routes.route(upstream);
            Map<String,Object> entry=new java.util.LinkedHashMap<>();
            entry.put("configured",routes.configured(route));
            entry.put("up",routes.configured(route)&&upstreamHealthy(route));
            out.put(route.name(),entry);
        }
        return out;
    }
}
