package com.example.freightaudit;

import java.time.Clock;
import java.util.Locale;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class FreightAuditApplication {
    public static void main(String[] args) {
        var application=new SpringApplication(FreightAuditApplication.class);
        // Worker-only processes have no HTTP entry: no controllers, sessions or business endpoints.
        if(isWorker(args))application.setWebApplicationType(WebApplicationType.NONE);
        var context=application.run(args);
        if(context.getEnvironment().getProperty("audit.bootstrap-only",Boolean.class,false))context.close();
    }
    public static boolean isWorker(String[] args){
        String role=System.getProperty("audit.role",System.getenv("AUDIT_ROLE"));
        for(var arg:args){
            if(arg.startsWith("--audit.role="))role=arg.substring("--audit.role=".length());
        }
        return role!=null&&"worker".equals(role.trim().toLowerCase(Locale.ROOT));
    }
    @Bean Clock clock() { return Clock.systemUTC(); }
}
