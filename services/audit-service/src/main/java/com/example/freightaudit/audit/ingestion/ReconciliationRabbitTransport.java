package com.example.freightaudit.audit.ingestion;

import com.example.freightaudit.audit.reconciliation.*;
import com.example.freightaudit.audit.security.AuditFailpoint;
import com.rabbitmq.client.Channel;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import static com.example.freightaudit.audit.ingestion.ReconciliationRabbitConfiguration.*;

/** Broker is only a wakeup transport. All authority and progress remain in PostgreSQL. */
@Component
@ConditionalOnProperty(name="audit.reconciliation.mode",havingValue="rabbit")
public class ReconciliationRabbitTransport {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(ReconciliationRabbitTransport.class);
    private final ReconciliationOutboxRepository outbox;
    private final ReconciliationDispatchWorker worker;
    private final RabbitTemplate rabbit;
    private final ReconciliationMetrics metrics;
    private final ReconciliationSchedulingState state;
    private final AuditFailpoint failpoint;
    private final boolean enabled;
    private final String owner="rabbit-"+UUID.randomUUID();
    public ReconciliationRabbitTransport(ReconciliationOutboxRepository outbox,ReconciliationDispatchWorker worker,
            RabbitTemplate rabbit,@Value("${audit.bootstrap-only:false}") boolean bootstrap,
            @Value("${audit.role:all}") String role,
            @Value("${audit.reconciliation.publisher-enabled:true}") boolean publisherEnabled,
            ReconciliationMetrics metrics,ReconciliationSchedulingState state,AuditFailpoint failpoint){
        this.outbox=outbox;this.worker=worker;this.rabbit=rabbit;this.metrics=metrics;this.state=state;this.failpoint=failpoint;
        this.enabled=!bootstrap&&publisherEnabled
            &&com.example.freightaudit.audit.security.AuditRole.runsOutboxPublisher(role);
    }
    public boolean isPublisherEnabled(){return enabled;}
    @Scheduled(fixedDelayString="${audit.reconciliation.publish-ms:1000}",scheduler="reconciliationPublisherScheduler")
    public void publish(){
        if(!enabled)return;
        try{
            outbox.reconcile(null);
            for(int i=0;i<10;i++){
                var p=outbox.claim(owner);if(p==null)return;
                boolean confirmed=false;String code="BROKER_UNAVAILABLE";
                try{
                    confirmed=send(EXCHANGE,KEY,p.message().bytes(),p.message().eventId().toString(),true);
                    code="CONFIRM_OR_ROUTING_FAILED";
                }catch(Exception unavailable){
                    metrics.publishFailed();metrics.outboxRetry("broker_unavailable");state.degrade("BROKER_UNAVAILABLE");
                    log.warn("复算消息发布待重试 event={} cause={}",p.message().eventId(),unavailable.getClass().getSimpleName());
                }
                if(confirmed){
                    metrics.publishConfirmed();state.ready();
                    failpoint.halt("HALT_AFTER_CONFIRM_BEFORE_SENT");
                }else{
                    metrics.publishUnconfirmed();
                    if(!"BROKER_UNAVAILABLE".equals(code))metrics.outboxRetry("confirm_failed");
                }
                outbox.published(p,owner,confirmed,code);
                if(!confirmed)return;
            }
        }catch(org.springframework.dao.DataAccessException unavailable){
            state.degrade("DATABASE_UNAVAILABLE");
            log.warn("复算消息账本暂不可用：{}",unavailable.getClass().getSimpleName());
        }
    }
    @Scheduled(fixedDelayString="${audit.reconciliation.reconcile-ms:30000}",
        initialDelayString="${audit.reconciliation.reconcile-ms:30000}",scheduler="reconciliationPublisherScheduler")
    public void reconcileDeliveries(){
        if(!enabled)return;
        Boolean backlog=null;
        try{
            var info=new org.springframework.amqp.rabbit.core.RabbitAdmin(rabbit).getQueueInfo(QUEUE);
            if(info!=null){
                backlog=info.getMessageCount()>0;
                metrics.queueObserved(info.getMessageCount(),null);
                state.queueObserved(info.getMessageCount(),null);
            }
        }catch(org.springframework.amqp.AmqpException unavailable){
            state.degrade("BROKER_UNAVAILABLE");
            log.warn("复算队列状态暂无法确认");
        }
        try{
            outbox.reconcile(backlog);
            outbox.refreshMetrics(metrics);
            if(backlog!=null)state.ready();
        }catch(org.springframework.dao.DataAccessException unavailable){
            state.degrade("DATABASE_UNAVAILABLE");
            log.warn("复算消息对账等待数据库恢复");
        }
    }
    private boolean send(String exchange,String key,byte[] bytes,String id,boolean businessPublish) throws Exception {
        var properties=new MessageProperties();properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);properties.setMessageId(id);
        // 发布端时间戳用于“发布→消费开始”延迟；DLQ 隔离消息不计入业务指标。
        properties.setTimestamp(new java.util.Date());
        var correlation=new CorrelationData(UUID.randomUUID().toString());
        try{
            rabbit.send(exchange,key,new Message(bytes,properties),correlation);
            var confirm=correlation.getFuture().get(5,TimeUnit.SECONDS);
            if(correlation.getReturned()!=null){if(businessPublish)metrics.mandatoryReturn();return false;}
            if(confirm.isAck()){if(businessPublish)metrics.confirmAck();return true;}
            if(businessPublish)metrics.confirmNack();return false;
        }catch(java.util.concurrent.TimeoutException timeout){
            if(businessPublish)metrics.confirmTimeout();throw timeout;
        }catch(java.util.concurrent.ExecutionException failed){
            if(businessPublish)metrics.confirmNack();throw failed;
        }
    }
    public void receive(Message message,Channel channel) throws Exception {
        long tag=message.getMessageProperties().getDeliveryTag();
        var publishedAt=message.getMessageProperties().getTimestamp();
        if(publishedAt!=null)metrics.messageDelay(System.currentTimeMillis()-publishedAt.getTime());
        ReconciliationMessage envelope;
        try{envelope=ReconciliationMessage.parse(message.getBody());}
        catch(IllegalArgumentException rejected){metrics.consume("rejected");quarantine(channel,tag,"INVALID_ENVELOPE");return;}
        try{
            String space=outbox.space(envelope);
            if(space==null){metrics.consume("rejected");quarantine(channel,tag,"UNKNOWN_OR_MISMATCHED_EVENT");return;}
            var claim=outbox.claimDispatch(envelope.dispatchId(),owner);
            if(claim!=null){
                if(!space.equals(claim.get("space")))throw new IllegalStateException("调度身份映射不一致");
                worker.executeClaim(space,envelope.dispatchId(),owner);
            }else metrics.consume("duplicate");
            outbox.deferIfReady(space,envelope);
            failpoint.halt("HALT_AFTER_COMPLETE_BEFORE_ACK");
            channel.basicAck(tag,false);
            metrics.consume("success");
        }catch(org.springframework.dao.DataAccessException unavailable){
            metrics.consume("unavailable");
            // Valid envelopes contain only opaque IDs. No immediate requeue loop while DB is down.
            // The bounded SENT reconciliation restores this wakeup after DB recovery.
            state.degrade("DATABASE_UNAVAILABLE");
            log.warn("复算消费等待数据库恢复 event={}",envelope.eventId());
            quarantine(channel,tag,"DATABASE_UNAVAILABLE");
        }catch(RuntimeException rejected){
            metrics.consume("failure");
            log.warn("复算消费未完成 event={} cause={}",envelope.eventId(),rejected.getClass().getSimpleName());
            quarantine(channel,tag,"CONSUMER_FAILURE");
        }
    }
    private void quarantine(Channel channel,long tag,String code) throws Exception {
        // Never retain an attacker-supplied body or headers in DLQ/logs.
        byte[] safe=("{\"reason\":\""+code+"\"}").getBytes(StandardCharsets.UTF_8);
        try{
            if(!send(DLX,"rejected",safe,UUID.randomUUID().toString(),false))throw new IllegalStateException("隔离消息尚未确认");
        }catch(Exception unavailable){
            // Close the channel, leaving the original unacked for container recovery backoff.
            // In particular, never let a generic reject handler DLQ the unsafe raw body.
            channel.abort();throw unavailable;
        }
        channel.basicAck(tag,false);
        log.warn("复算消息安全拒绝 code={}",code);
    }
}
