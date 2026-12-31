package com.example.kb.config;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * E-09 外部模型调用治理：按类型（generation / embedding / rerank）提供超时、指数退避重试
 * 和熔断（失败率与打开时长通过 kb.model.<kind>.* 配置）。
 */
@Component
public class ResilientCaller {

    public static class ModelTimeoutException extends RuntimeException {
        public ModelTimeoutException(String message) {
            super(message);
        }
    }

    private final KbProperties props;
    private final ExecutorService timeoutExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, Retry> retries = new HashMap<>();
    private final Map<String, CircuitBreaker> breakers = new HashMap<>();

    public ResilientCaller(KbProperties props) {
        this.props = props;
    }

    private synchronized Retry retryOf(String kind) {
        return retries.computeIfAbsent(kind, k -> {
            KbProperties.ModelProps p = props.model(k);
            RetryConfig config = RetryConfig.custom()
                    .maxAttempts(Math.max(1, p.getRetries() + 1))
                    .intervalFunction(IntervalFunction.ofExponentialBackoff(Duration.ofMillis(50), 2.0))
                    .retryExceptions(Throwable.class)
                    .build();
            return RetryRegistry.of(config).retry(k);
        });
    }

    private synchronized CircuitBreaker breaker(String kind) {
        return breakers.computeIfAbsent(kind, k -> {
            KbProperties.ModelProps p = props.model(k);
            CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                    .failureRateThreshold((float) (Math.max(1, Math.min(100, p.getCbFailureRate() * 100))))
                    .waitDurationInOpenState(Duration.ofSeconds(Math.max(1, p.getCbOpenSeconds())))
                    .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                    .slidingWindowSize(10)
                    .minimumNumberOfCalls(4)
                    .build();
            return CircuitBreakerRegistry.of(config).circuitBreaker(k);
        });
    }

    public CircuitBreaker circuitBreaker(String kind) {
        return breaker(kind);
    }

    public Retry retry(String kind) {
        return retry(kind);
    }

    public <T> T call(String kind, Supplier<T> action) {
        KbProperties.ModelProps p = props.model(kind);
        long timeoutMs = Math.max(1, p.getTimeout().toMillis());
        Supplier<T> timed = () -> withTimeout(action, timeoutMs);
        Supplier<T> decorated = Retry.decorateSupplier(retryOf(kind), CircuitBreaker.decorateSupplier(breaker(kind), timed));
        return decorated.get();
    }

    public void run(String kind, Runnable action) {
        call(kind, () -> {
            action.run();
            return null;
        });
    }

    /**
     * 流式调用不重试，也不包整条流的超时：delta 一旦发出，重试会重复输出。
     * 只有熔断器观察流式响应；连接/读取超时由提供方 HTTP 客户端按
     * kb.model.<kind>.stream-timeout 控制。
     */
    public void runStream(String kind, Runnable action) {
        breaker(kind).executeRunnable(action);
    }

    private <T> T withTimeout(Supplier<T> action, long timeoutMs) {
        Future<T> future = timeoutExecutor.submit(action::get);
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new ModelTimeoutException("model call timed out after " + timeoutMs + "ms");
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new ModelTimeoutException("model call interrupted");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException(cause);
        }
    }
}
