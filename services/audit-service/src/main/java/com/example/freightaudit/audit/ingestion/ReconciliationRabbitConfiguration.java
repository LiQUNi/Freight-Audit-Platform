package com.example.freightaudit.audit.ingestion;

import com.example.freightaudit.audit.reconciliation.*;
import java.util.*;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.*;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;

@Configuration
@ConditionalOnProperty(name="audit.reconciliation.mode",havingValue="rabbit")
public class ReconciliationRabbitConfiguration {
    public static final String EXCHANGE="freight.reconciliation.v1",KEY="run.requested.v1",
        QUEUE="freight.reconciliation.run.v1",DLX="freight.reconciliation.dlx.v1",DLQ="freight.reconciliation.dlq.v1";
    @Bean(name="reconciliationPublisherScheduler") org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler publisherScheduler(){
        var scheduler=new org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler();scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("reconciliation-publisher-");return scheduler;
    }
    @Bean(name="taskScheduler") org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler existingScheduler(){
        var scheduler=new org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler();scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("application-scheduler-");return scheduler;
    }
    @Bean CachingConnectionFactory reconciliationRabbitConnection(
            @Value("${spring.rabbitmq.host:localhost}") String host,@Value("${spring.rabbitmq.port:5672}") int port,
            @Value("${spring.rabbitmq.username:}") String user,@Value("${spring.rabbitmq.password:}") String password,
            @Value("${spring.rabbitmq.virtual-host:/}") String vhost){
        if(user.isBlank()||user.equals("guest")||password.length()<16)throw new IllegalArgumentException("消息服务需独立非guest账号和至少16字符密码");
        var cf=new CachingConnectionFactory(host,port);cf.setUsername(user);cf.setPassword(password);cf.setVirtualHost(vhost);
        cf.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);cf.setPublisherReturns(true);
        cf.setConnectionTimeout(3000);cf.setChannelCheckoutTimeout(3000);cf.setRequestedHeartBeat(15);
        cf.getRabbitConnectionFactory().setHandshakeTimeout(3000);
        cf.getRabbitConnectionFactory().setChannelRpcTimeout(3000);
        cf.getRabbitConnectionFactory().setShutdownTimeout(1000);
        return cf;
    }
    @Bean RabbitTemplate reconciliationRabbitTemplate(CachingConnectionFactory cf){
        var template=new RabbitTemplate(cf);template.setMandatory(true);return template;
    }
    @Bean Declarables reconciliationTopology(@Value("${audit.reconciliation.consumer-timeout-ms:3600000}") long consumerTimeoutMs){
        return new Declarables(new DirectExchange(EXCHANGE,true,false),new DirectExchange(DLX,true,false),
            QueueBuilder.durable(QUEUE).quorum().deadLetterExchange(DLX).deadLetterRoutingKey("rejected")
                .withArgument("x-consumer-timeout",consumerTimeoutMs).withArgument("x-delivery-limit",10).build(),
            QueueBuilder.durable(DLQ).withArgument("x-message-ttl",604800000L).withArgument("x-max-length",10000).build(),
            new Binding(QUEUE,Binding.DestinationType.QUEUE,EXCHANGE,KEY,Map.of()),
            new Binding(DLQ,Binding.DestinationType.QUEUE,DLX,"rejected",Map.of()));
    }
    @Bean SimpleMessageListenerContainer reconciliationConsumer(CachingConnectionFactory cf,
            ReconciliationRabbitTransport transport,@Value("${audit.bootstrap-only:false}") boolean bootstrap,
            @Value("${audit.reconciliation.dispatch-enabled:true}") boolean enabled,
            @Value("${audit.reconciliation.consumer-enabled:true}") boolean consumerEnabled,
            @Value("${audit.role:all}") String role){
        var container=new SimpleMessageListenerContainer(cf);container.setQueueNames(QUEUE);
        container.setAcknowledgeMode(AcknowledgeMode.MANUAL);container.setPrefetchCount(1);
        container.setConcurrentConsumers(2);container.setMaxConcurrentConsumers(2);container.setRecoveryInterval(10000);
        container.setMissingQueuesFatal(false);
        container.setAutoStartup(enabled&&!bootstrap&&consumerEnabled
            &&com.example.freightaudit.audit.security.AuditRole.runsReconciliationExecution(role));
        container.setDefaultRequeueRejected(false);
        container.setMessageListener((org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener)transport::receive);
        return container;
    }
}
