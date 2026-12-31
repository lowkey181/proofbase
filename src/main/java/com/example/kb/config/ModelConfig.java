package com.example.kb.config;

import com.example.kb.observability.MetricsService;
import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Spring AI 客户端装配：embedding、rerank、ChatModel 和 ChatClient（带 advisor 链）。 */
@Configuration
public class ModelConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean(destroyMethod = "close")
    public ExecutorService kbExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean
    public ResilientCaller resilientCaller(KbProperties props) {
        return new ResilientCaller(props);
    }

    @Bean
    public EmbeddingModel embeddingModel(KbProperties props, ResilientCaller caller, MetricsService metrics) {
        KbProperties.ModelProps p = props.model("embedding");
        EmbeddingModel delegate = p.isLocal()
                ? new LocalHashEmbeddingModel(Math.max(1, p.getDimensions()), p.versionTag())
                : new HttpEmbeddingModel(p, new HttpModelClient(props.getStore().getConnectTimeout()));
        return new GovernedEmbeddingModel(delegate, p, caller, metrics);
    }

    @Bean
    public RerankModel rerankModel(KbProperties props, ResilientCaller caller, MetricsService metrics) {
        return new GovernedRerankModel(props.model("rerank"), caller, metrics);
    }

    @Bean
    public KbChatModel kbChatModel(KbProperties props, ResilientCaller caller, MetricsService metrics) {
        KbProperties.ModelProps p = props.model("generation");
        GenerationProvider provider = p.isLocal()
                ? new LocalExtractiveProvider(p.versionTag())
                : new HttpChatProvider(p, new HttpModelClient(props.getStore().getConnectTimeout()));
        return new KbChatModel(provider, p, caller, metrics);
    }

    @Bean
    public ChatClient chatClient(KbChatModel kbChatModel, MetricsService metrics) {
        return ChatClient.builder(kbChatModel)
                .defaultAdvisors(new TraceCallAdvisor(metrics))
                .build();
    }
}
