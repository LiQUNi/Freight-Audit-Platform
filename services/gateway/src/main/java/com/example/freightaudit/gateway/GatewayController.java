package com.example.freightaudit.gateway;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 访问入口兜底路由：按前缀选择上游（/document、/identity，其余宿主），只转发。 */
@RestController
public class GatewayController {
    private final GatewayProxy proxy;
    public GatewayController(GatewayProxy proxy){this.proxy=proxy;}

    @RequestMapping("/**")
    public void proxy(HttpServletRequest request,HttpServletResponse response) throws IOException{
        proxy.forward(request.getMethod(),request,response);
    }
}
