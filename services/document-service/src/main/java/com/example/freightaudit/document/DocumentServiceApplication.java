package com.example.freightaudit.document;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/** V3 document 服务入口：api 与 worker 同一构建，由 DOCUMENT_ROLE 选择启动角色。 */
@SpringBootApplication
@EnableScheduling
public class DocumentServiceApplication {
    public static void main(String[] args){
        var context=SpringApplication.run(DocumentServiceApplication.class,args);
        // 一次性 migrator 模式：完成 Flyway 迁移后关闭上下文并退出（与 legacy-host 引导语义一致）。
        if(context.getEnvironment().getProperty("document.bootstrap-only",Boolean.class,false))context.close();
    }
}
