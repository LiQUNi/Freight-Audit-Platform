package com.example.freightaudit.audit;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** V3 audit 服务入口：独立端口/迁移/运行账号，经签名信封接受内部调用。 */
@SpringBootApplication
public class AuditServiceApplication {
    public static void main(String[] args){SpringApplication.run(AuditServiceApplication.class,args);}
}
