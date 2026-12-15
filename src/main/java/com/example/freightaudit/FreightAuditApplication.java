package com.example.freightaudit;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class FreightAuditApplication {
    public static void main(String[] args) {
        var context=SpringApplication.run(FreightAuditApplication.class, args);
        if(context.getEnvironment().getProperty("audit.bootstrap-only",Boolean.class,false))context.close();
    }
    @Bean Clock clock() { return Clock.systemUTC(); }
}
