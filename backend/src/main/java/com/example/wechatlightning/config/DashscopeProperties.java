package com.example.wechatlightning.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.dashscope")
public record DashscopeProperties(
        String apiKey,
        String baseUrl,
        String textModel,
        String imageModel,
        String imageSize,
        Duration httpTimeout,
        Duration imagePollInterval,
        Duration imagePollTimeout) {

    public String resolvedBaseUrl() {
        return valueOrDefault(baseUrl, "https://dashscope.aliyuncs.com").replaceAll("/+$", "");
    }

    public String resolvedTextModel() {
        return valueOrDefault(textModel, "qwen-plus");
    }

    public String resolvedImageModel() {
        return valueOrDefault(imageModel, "qwen-image-2.0");
    }

    public String resolvedImageSize() {
        return valueOrDefault(imageSize, "1328*1328");
    }

    public Duration resolvedHttpTimeout() {
        return httpTimeout == null ? Duration.ofSeconds(60) : httpTimeout;
    }

    public Duration resolvedImagePollInterval() {
        return imagePollInterval == null ? Duration.ofSeconds(2) : imagePollInterval;
    }

    public Duration resolvedImagePollTimeout() {
        return imagePollTimeout == null ? Duration.ofMinutes(3) : imagePollTimeout;
    }

    private static String valueOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
