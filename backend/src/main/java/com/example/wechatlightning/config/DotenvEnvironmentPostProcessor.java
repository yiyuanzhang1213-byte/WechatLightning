package com.example.wechatlightning.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

public class DotenvEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (Path path : dotenvCandidates()) {
            readDotenv(path, values);
        }
        if (!values.isEmpty()) {
            environment.getPropertySources().addLast(new MapPropertySource("wechat-lightning-dotenv", values));
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    private List<Path> dotenvCandidates() {
        Path userDir = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        return List.of(
                userDir.resolve(".env"),
                userDir.resolve("../.env").normalize());
    }

    private void readDotenv(Path path, Map<String, Object> values) {
        if (!Files.isRegularFile(path)) {
            return;
        }
        try {
            for (String line : Files.readAllLines(path)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                int equalsIndex = trimmed.indexOf('=');
                if (equalsIndex <= 0) {
                    continue;
                }
                String key = trimmed.substring(0, equalsIndex).trim();
                String value = unquote(trimmed.substring(equalsIndex + 1).trim());
                values.putIfAbsent(key, value);
            }
        } catch (IOException ignored) {
            // Local .env loading is best-effort only.
        }
    }

    private String unquote(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }
}
