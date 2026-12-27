package com.example.freightaudit.identity;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** V3 identity 服务入口：身份目录唯一权威与动作复核；不持有浏览器会话。 */
@SpringBootApplication
public class IdentityServiceApplication {
    public static void main(String[] args){
        var context=SpringApplication.run(IdentityServiceApplication.class,args);
        // 一次性 migrator 模式：完成 Flyway 迁移后关闭上下文并退出（与 legacy-host 引导语义一致）。
        if(context.getEnvironment().getProperty("identity.bootstrap-only",Boolean.class,false))context.close();
    }
}
