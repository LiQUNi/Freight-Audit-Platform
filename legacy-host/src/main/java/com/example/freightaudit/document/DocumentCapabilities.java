package com.example.freightaudit.document;

import com.example.freightaudit.security.TenantAccess;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 远程模式下“模型/脱敏是否可用”由 document 回答（03/06）：页面按钮与真实能力一致，
 * 缓存 30 s；document 不可达时按不可用处理，不开启会造成 503 的入口。
 */
@Component
public class DocumentCapabilities {
    private final RemoteDocumentClient remote;
    private final RemoteReplies replies;
    private final TenantAccess access;
    private final boolean enabled;
    private volatile long checkedAt=Long.MIN_VALUE;
    private volatile boolean model;
    private volatile boolean privacy;
    public DocumentCapabilities(RemoteDocumentClient remote,RemoteReplies replies,TenantAccess access,
            @Value("${audit.document.remote-enabled:false}") boolean enabled){
        this.remote=remote;this.replies=replies;this.access=access;this.enabled=enabled;
    }
    public boolean enabled(){return enabled;}
    public boolean model(){refresh();return enabled&&model;}
    public boolean privacy(){refresh();return enabled&&privacy;}
    private void refresh(){
        if(!enabled)return;
        long now=System.nanoTime();
        if(checkedAt!=Long.MIN_VALUE&&now-checkedAt<Duration.ofSeconds(30).toNanos())return;
        synchronized(this){
            if(checkedAt!=Long.MIN_VALUE&&now-checkedAt<Duration.ofSeconds(30).toNanos())return;
            try{
                var body=replies.object(remote.capabilities(access.current()));
                model=Boolean.TRUE.equals(body.get("model"));privacy=Boolean.TRUE.equals(body.get("privacy"));
            }catch(RuntimeException unavailable){model=false;privacy=false;}
            checkedAt=System.nanoTime();
        }
    }
}
