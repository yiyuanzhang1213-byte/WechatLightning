package com.example.wechatlightning.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import com.example.wechatlightning.config.StorageProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Service;

@Service
public class HttpLogService {

    private static final Pattern ACCESS_TOKEN_QUERY_PATTERN = Pattern.compile("(?i)(access_token=)[^&]+");
    private static final Pattern SECRET_QUERY_PATTERN = Pattern.compile("(?i)(secret=)[^&]+");
    private static final Pattern OSS_ACCESS_KEY_QUERY_PATTERN = Pattern.compile("(?i)(OSSAccessKeyId=)[^&]+");
    private static final Pattern OSS_SIGNATURE_QUERY_PATTERN = Pattern.compile("(?i)(Signature=)[^&]+");
    private static final Pattern JSON_ACCESS_TOKEN_PATTERN =
            Pattern.compile("(?i)(\"access_token\"\\s*:\\s*\")[^\"]+(\")");
    private static final Pattern JSON_SECRET_PATTERN =
            Pattern.compile("(?i)(\"(?:secret|api_key|apikey)\"\\s*:\\s*\")[^\"]+(\")");
    private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)(Bearer\\s+)[A-Za-z0-9._~+/=-]+");
    private static final DateTimeFormatter LOG_TIME_FORMATTER = DateTimeFormatter
            .ofPattern("yyyyMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC);

    private final StorageProperties storageProperties;
    private final ObjectMapper objectMapper;

    public HttpLogService(StorageProperties storageProperties, ObjectMapper objectMapper) {
        this.storageProperties = storageProperties;
        this.objectMapper = objectMapper;
    }

    public void save(String operation, String url, String method, Object requestBody, Object responseBody) {
        try {
            Files.createDirectories(Path.of(storageProperties.resolvedLogsDir()));
            String timestamp = LOG_TIME_FORMATTER.format(Instant.now());
            String filename = timestamp + "_" + operation + "_" + UUID.randomUUID().toString().substring(0, 8) + ".log";
            Path file = Path.of(storageProperties.resolvedLogsDir()).resolve(filename);

            Map<String, Object> log = new LinkedHashMap<>();
            log.put("timestamp", timestamp);
            log.put("operation", operation);
            log.put("url", redact(url));
            log.put("method", method);
            log.put("request_body_preview", preview(requestBody));
            log.put("response_body_preview", preview(responseBody));

            objectMapper.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), log);
        } catch (IOException ignored) {
            // Logging must never break the article workflow.
        }
    }

    private String redact(String url) {
        String redacted = ACCESS_TOKEN_QUERY_PATTERN.matcher(url).replaceAll("$1REDACTED");
        redacted = SECRET_QUERY_PATTERN.matcher(redacted).replaceAll("$1REDACTED");
        redacted = OSS_ACCESS_KEY_QUERY_PATTERN.matcher(redacted).replaceAll("$1REDACTED");
        return OSS_SIGNATURE_QUERY_PATTERN.matcher(redacted).replaceAll("$1REDACTED");
    }

    private String preview(Object value) {
        if (value == null) {
            return null;
        }
        try {
            String serialized = value instanceof String text ? text : objectMapper.writeValueAsString(value);
            String redacted = redactText(serialized);
            return redacted.length() > 20_000 ? redacted.substring(0, 20_000) : redacted;
        } catch (Exception ex) {
            String text = redactText(String.valueOf(value));
            return text.length() > 20_000 ? text.substring(0, 20_000) : text;
        }
    }

    private String redactText(String text) {
        String redacted = ACCESS_TOKEN_QUERY_PATTERN.matcher(text).replaceAll("$1REDACTED");
        redacted = SECRET_QUERY_PATTERN.matcher(redacted).replaceAll("$1REDACTED");
        redacted = OSS_ACCESS_KEY_QUERY_PATTERN.matcher(redacted).replaceAll("$1REDACTED");
        redacted = OSS_SIGNATURE_QUERY_PATTERN.matcher(redacted).replaceAll("$1REDACTED");
        redacted = JSON_ACCESS_TOKEN_PATTERN.matcher(redacted).replaceAll("$1REDACTED$2");
        redacted = JSON_SECRET_PATTERN.matcher(redacted).replaceAll("$1REDACTED$2");
        return BEARER_PATTERN.matcher(redacted).replaceAll("$1REDACTED");
    }
}
