package com.example.freightaudit.ingestion;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import io.micrometer.observation.*;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.JdkClientHttpRequestFactory;

@Component
public class ModelGateway {
    private final ChatClient client;
    private final ObservationRegistry observations;
    private final MeterRegistry metrics;
    private final boolean worker;
    @org.springframework.beans.factory.annotation.Autowired
    public ModelGateway(@Value("${audit.model-key}") String key,@Value("${audit.model-base-url}") String base,
            @Value("${audit.model}") String model,ObservationRegistry observations,MeterRegistry metrics,
            @Value("${audit.role:all}") String role) {
        this(key,base,model,observations,metrics,Duration.ofSeconds(45),role);
    }
    public ModelGateway(String key,String base,String model,ObservationRegistry observations,MeterRegistry metrics) {
        this(key,base,model,observations,metrics,Duration.ofSeconds(45),"all");
    }
    public ModelGateway(String key,String base,String model,ObservationRegistry observations,MeterRegistry metrics,Duration timeout) {
        this(key,base,model,observations,metrics,timeout,"all");
    }
    public ModelGateway(String key,String base,String model,ObservationRegistry observations,MeterRegistry metrics,Duration timeout,String role) {
        this.observations=observations;this.metrics=metrics;
        this.worker=com.example.freightaudit.security.AuditRole.isWorker(role);
        if(worker||key.isBlank()||key.startsWith("your_")) { client=null;return; }
        var options=OpenAiChatOptions.builder().apiKey(key).baseUrl(base.replaceAll("/+$","")).model(model).temperature(0.0)
            // Approved per-call output budget is 2000 tokens; one call per document, 45s wall.
            .maxTokens(2000)
            .extraBody(Map.of("thinking",Map.of("type","disabled")))
            .responseFormat(OpenAiChatModel.ResponseFormat.builder().type(OpenAiChatModel.ResponseFormat.Type.JSON_OBJECT).build())
            .timeout(timeout).maxRetries(0).build();
        var chat=OpenAiChatModel.builder().options(options).observationRegistry(observations).meterRegistry(metrics).build();
        client=ChatClient.builder(chat).build();
    }
    public boolean available() { return client!=null; }
    public String generate(String scene,String instructions,String input) {
        if(worker) throw new IllegalStateException("worker 角色不执行模型调用");
        if(client==null) throw new IllegalStateException("请配置 DEEPSEEK_API_KEY 后使用模型功能");
        return Observation.createNotStarted("audit.model",observations).lowCardinalityKeyValue("scene",scene).observe(()->{
            ChatResponse response=client.prompt().system(instructions+"\nReturn a JSON object only. Preserve supplied facts.").user(input).call().chatResponse();
            if(response==null||response.getResult()==null)throw new IllegalArgumentException("DeepSeek 未返回结果");
            String finish=response.getResult().getMetadata().getFinishReason();
            if(finish!=null&&!finish.equalsIgnoreCase("stop"))throw new IllegalArgumentException("DeepSeek 输出未完成或被拦截，请缩短输入后重试");
            var usage=response.getMetadata().getUsage();
            if(usage!=null) {
                if(usage.getPromptTokens()!=null) metrics.counter("audit.model.tokens","scene",scene,"direction","input").increment(usage.getPromptTokens());
                if(usage.getCompletionTokens()!=null) metrics.counter("audit.model.tokens","scene",scene,"direction","output").increment(usage.getCompletionTokens());
            }
            String text=response.getResult().getOutput().getText();
            if(text==null||text.isBlank())throw new IllegalArgumentException("DeepSeek 返回空内容，请重试或人工录入");
            if(!com.example.freightaudit.Json.parse(text).isObject())throw new IllegalArgumentException("DeepSeek 返回格式错误，需要 JSON 对象");
            return text;
        });
    }
}
