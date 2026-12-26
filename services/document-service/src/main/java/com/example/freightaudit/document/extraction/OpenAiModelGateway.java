package com.example.freightaudit.document.extraction;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.Map;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * OpenAI 兼容模型网关（02-C 从过渡单体迁入）：每次调用预算 2000 tokens、45 s、不重试、
 * 只接受 JSON 对象；密钥未配置或 worker 角色时不可用，不伪造结果。
 */
@Component
public class OpenAiModelGateway implements ModelGateway {
    private final ChatClient client;
    private final ObservationRegistry observations;
    private final MeterRegistry metrics;
    private final boolean worker;
    private final String model;
    public OpenAiModelGateway(@Value("${document.model-key:}") String key,
            @Value("${document.model-base-url:}") String base,
            @Value("${document.model:}") String model,
            @Value("${document.role:all}") String role,
            ObjectProvider<ObservationRegistry> observations,
            ObjectProvider<MeterRegistry> metrics){
        this.model=model;
        this.observations=observations.getIfAvailable(()->ObservationRegistry.NOOP);
        this.metrics=metrics.getIfAvailable(SimpleMeterRegistry::new);
        this.worker="worker".equals(role);
        if(worker||key==null||key.isBlank()||key.startsWith("your_")){client=null;return;}
        var options=OpenAiChatOptions.builder().apiKey(key).baseUrl(base.replaceAll("/+$","")).model(model).temperature(0.0)
            .maxTokens(2000)
            .extraBody(Map.of("thinking",Map.of("type","disabled")))
            .responseFormat(OpenAiChatModel.ResponseFormat.builder().type(OpenAiChatModel.ResponseFormat.Type.JSON_OBJECT).build())
            .timeout(Duration.ofSeconds(45)).maxRetries(0).build();
        var chat=OpenAiChatModel.builder().options(options).observationRegistry(this.observations).meterRegistry(this.metrics).build();
        client=ChatClient.builder(chat).build();
    }
    @Override public boolean available(){return client!=null;}
    @Override public String model(){return client==null?"manual":model;}
    @Override public String generate(String scene,String instructions,String input){
        if(worker)throw new IllegalStateException("worker 角色不执行模型调用");
        if(client==null)throw new IllegalStateException("请配置 DOCUMENT_MODEL_KEY 后使用模型功能");
        return Observation.createNotStarted("document.model",observations).lowCardinalityKeyValue("scene",scene).observe(()->{
            ChatResponse response=client.prompt().system(instructions+"\nReturn a JSON object only. Preserve supplied facts.").user(input).call().chatResponse();
            if(response==null||response.getResult()==null)throw new IllegalArgumentException("DeepSeek 未返回结果");
            String finish=response.getResult().getMetadata().getFinishReason();
            if(finish!=null&&!finish.equalsIgnoreCase("stop"))throw new IllegalArgumentException("DeepSeek 输出未完成或被拦截，请缩短输入后重试");
            var usage=response.getMetadata().getUsage();
            if(usage!=null){
                if(usage.getPromptTokens()!=null)metrics.counter("document.model.tokens","scene",scene,"direction","input").increment(usage.getPromptTokens());
                if(usage.getCompletionTokens()!=null)metrics.counter("document.model.tokens","scene",scene,"direction","output").increment(usage.getCompletionTokens());
            }
            String text=response.getResult().getOutput().getText();
            if(text==null||text.isBlank())throw new IllegalArgumentException("DeepSeek 返回空内容，请重试或人工录入");
            if(!com.example.freightaudit.document.Json.parse(text).isObject())throw new IllegalArgumentException("DeepSeek 返回格式错误，需要 JSON 对象");
            return text;
        });
    }
}
