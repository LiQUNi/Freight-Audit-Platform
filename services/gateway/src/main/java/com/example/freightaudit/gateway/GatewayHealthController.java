package com.example.freightaudit.gateway;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 健康分区：入口自身健康只取决于本进程；上游健康单独报告，
 * document 故障不得让身份与其他独立页面（或入口自己）被标记为 DOWN。
 */
@RestController
public class GatewayHealthController {
    private final GatewayProxy proxy;
    public GatewayHealthController(GatewayProxy proxy){this.proxy=proxy;}

    @GetMapping("/health")
    public Map<String,Object> health(){
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("status","UP");
        out.put("role","gateway");
        return out;
    }

    @GetMapping("/health/upstreams")
    public Map<String,Object> upstreams(){
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("status","UP");
        out.put("upstreams",proxy.upstreamHealth());
        return out;
    }
}
