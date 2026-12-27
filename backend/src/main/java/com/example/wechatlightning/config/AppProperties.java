package com.example.wechatlightning.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProperties(boolean demoMode, String apiKey) {

    public boolean apiKeyEnabled() {
        return apiKey != null && !apiKey.isBlank();
    }

    public String resolvedApiKey() {
        return apiKey == null ? "" : apiKey.trim();
    }
}
