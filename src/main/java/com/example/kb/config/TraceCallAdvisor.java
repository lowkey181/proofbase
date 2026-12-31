package com.example.kb.config;

import com.example.kb.observability.MetricsService;
import java.time.Duration;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;

/** ChatClient 链上的 Spring AI advisor：记录调用耗时和次数，供可观测性使用。 */
public class TraceCallAdvisor implements CallAdvisor {

    private final MetricsService metrics;

    public TraceCallAdvisor(MetricsService metrics) {
        this.metrics = metrics;
    }

    @Override
    public String getName() {
        return "traceCallAdvisor";
    }

    @Override
    public int getOrder() {
        return 0;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        long start = System.nanoTime();
        try {
            return chain.nextCall(request);
        } finally {
            if (metrics != null) {
                metrics.recordStage("chatclient", Duration.ofNanos(System.nanoTime() - start));
            }
        }
    }
}
