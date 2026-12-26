package com.example.freightaudit.identity;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** V3 identity 服务入口：身份目录唯一权威与动作复核；不持有浏览器会话。 */
@SpringBootApplication
public class IdentityServiceApplication {
    public static void main(String[] args){SpringApplication.run(IdentityServiceApplication.class,args);}
}
