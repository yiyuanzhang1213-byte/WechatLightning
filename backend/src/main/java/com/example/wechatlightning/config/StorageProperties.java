package com.example.wechatlightning.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.storage")
public record StorageProperties(String generatedImagesDir, String logsDir) {

    public String resolvedGeneratedImagesDir() {
        return generatedImagesDir == null || generatedImagesDir.isBlank() ? "generated_images" : generatedImagesDir;
    }

    public String resolvedLogsDir() {
        return logsDir == null || logsDir.isBlank() ? "logs" : logsDir;
    }
}
