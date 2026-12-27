package com.example.wechatlightning.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.workflow")
public record WorkflowProperties(
        Integer maxConcurrent,
        Integer queueCapacity,
        Duration demoStageDelay,
        Integer maxHtmlChars,
        Integer maxHtmlBytes) {

    public int resolvedMaxConcurrent() {
        return maxConcurrent == null || maxConcurrent < 1 ? 2 : maxConcurrent;
    }

    public int resolvedQueueCapacity() {
        return queueCapacity == null || queueCapacity < 0 ? 8 : queueCapacity;
    }

    public Duration resolvedDemoStageDelay() {
        return demoStageDelay == null || demoStageDelay.isNegative() ? Duration.ofMillis(1200) : demoStageDelay;
    }

    public int resolvedMaxHtmlChars() {
        return maxHtmlChars == null || maxHtmlChars < 1 ? 100_000 : maxHtmlChars;
    }

    public int resolvedMaxHtmlBytes() {
        return maxHtmlBytes == null || maxHtmlBytes < 1 ? 1_000_000 : maxHtmlBytes;
    }
}
