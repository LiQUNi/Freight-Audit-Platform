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
    public static void main(String[] args){SpringApplication.run(AuditServiceApplication.class,args);}
    /** 日期口径（有效期/紧急度）统一用服务器时钟；测试可注入固定时钟。 */
    @Bean Clock clock(){return Clock.systemUTC();}
}
