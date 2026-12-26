package com.example.freightaudit.document;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/** V3 document 服务入口：api 与 worker 同一构建，由 DOCUMENT_ROLE 选择启动角色。 */
@SpringBootApplication
@EnableScheduling
public class DocumentServiceApplication {
    public static void main(String[] args){SpringApplication.run(DocumentServiceApplication.class,args);}
}
