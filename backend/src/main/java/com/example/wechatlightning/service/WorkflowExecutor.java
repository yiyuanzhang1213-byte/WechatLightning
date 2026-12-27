package com.example.wechatlightning.service;

import java.util.concurrent.atomic.AtomicInteger;

import com.example.wechatlightning.config.WorkflowProperties;

import jakarta.annotation.PreDestroy;

import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * 有界工作线程池：固定并发数 + 有界队列。
 * 已提交未完成数量（运行中 + 排队中）达到 maxConcurrent + queueCapacity 时拒绝新任务。
 *
 * <p>容量判断使用自维护的 in-flight 计数，而不是 ThreadPoolExecutor 的近似 taskCount/completedTaskCount：
 * 后者在任务切换瞬间可能低估占用量，导致并发闸门偶发放行（测试曾复现 202 而非 429）。</p>
 */
@Component
public class WorkflowExecutor {

    private final ThreadPoolTaskExecutor delegate;
    private final AtomicInteger inFlight = new AtomicInteger();
    private final int capacity;
    private final int maxConcurrent;
    private final int queueCapacity;

    public WorkflowExecutor(WorkflowProperties properties) {
        this.maxConcurrent = properties.resolvedMaxConcurrent();
        this.queueCapacity = properties.resolvedQueueCapacity();
        this.capacity = maxConcurrent + queueCapacity;

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(maxConcurrent);
        executor.setMaxPoolSize(maxConcurrent);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("article-worker-");
        executor.setRejectedExecutionHandler(new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.setAwaitTerminationSeconds(1);
        executor.initialize();
        this.delegate = executor;
    }

    public boolean hasCapacity() {
        return pendingCount() < capacity;
    }

    public long pendingCount() {
        return inFlight.get();
    }

    public void execute(Runnable task) {
        inFlight.incrementAndGet();
        try {
            delegate.execute(() -> {
                try {
                    task.run();
                } finally {
                    inFlight.decrementAndGet();
                }
            });
        } catch (RuntimeException ex) {
            inFlight.decrementAndGet();
            throw ex;
        }
    }

    public int maxConcurrent() {
        return maxConcurrent;
    }

    public int queueCapacity() {
        return queueCapacity;
    }

    public int capacity() {
        return capacity;
    }

    @PreDestroy
    public void shutdown() {
        delegate.shutdown();
    }
}
