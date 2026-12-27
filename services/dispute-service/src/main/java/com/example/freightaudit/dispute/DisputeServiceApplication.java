package com.example.freightaudit.dispute;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

/** V3 dispute 服务入口：独立端口/迁移/运行账号，经签名信封接受内部调用。 */
@SpringBootApplication
@EnableScheduling
public class DisputeServiceApplication {
    public static void main(String[] args){SpringApplication.run(DisputeServiceApplication.class,args);}
    /** 金额与到期口径统一用服务器时钟；测试可注入固定时钟。 */
    @Bean Clock clock(){return Clock.systemUTC();}
}
