package com.example.freightaudit.audit;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

/** V3 audit 服务入口：独立端口/迁移/运行账号，经签名信封接受内部调用。 */
@SpringBootApplication
@EnableScheduling
public class AuditServiceApplication {
    public static void main(String[] args){
        var context=SpringApplication.run(AuditServiceApplication.class,args);
        // 一次性 migrator 模式：完成 Flyway 迁移后关闭上下文并退出（与 legacy-host 引导语义一致）。
        if(context.getEnvironment().getProperty("audit.bootstrap-only",Boolean.class,false))context.close();
    }
    /** 日期口径（有效期/紧急度）统一用服务器时钟；测试可注入固定时钟。 */
    @Bean Clock clock(){return Clock.systemUTC();}
}
