package com.example.freightaudit.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** V3 访问入口（03-C）：浏览器与外部客户端的统一入口，只做受控反向代理。 */
@SpringBootApplication
public class GatewayApplication {
    public static void main(String[] args){SpringApplication.run(GatewayApplication.class,args);}
}
