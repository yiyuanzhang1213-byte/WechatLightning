package com.example.wechatlightning.service;

import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.example.wechatlightning.dto.EgressIpResponse;

import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class EgressIpService {

    private static final Pattern IP_PATTERN = Pattern.compile(
            "\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b|\\b(?:[0-9a-fA-F]{0,4}:){2,7}[0-9a-fA-F]{0,4}\\b");
    private static final List<String> IP_CHECK_ENDPOINTS = List.of(
            "https://api.ipify.org",
            "https://ifconfig.me/ip",
            "https://4.ipw.cn");

    private final RestClient restClient;

    public EgressIpService(RestClient.Builder restClientBuilder) {
        this.restClient = restClientBuilder.build();
    }

    public EgressIpResponse lookup() {
        String lastError = null;
        for (String endpoint : IP_CHECK_ENDPOINTS) {
            try {
                String body = restClient.get()
                        .uri(endpoint)
                        .retrieve()
                        .body(String.class);
                String ip = extractIp(body);
                if (ip != null) {
                    return new EgressIpResponse(ip, endpoint, Instant.now(),
                            "当前后端进程访问公网 IP 探测站时使用的出口 IP；微信白名单请优先以微信 API 检查返回的 invalid ip 为准。");
                }
                lastError = endpoint + " did not return an IP";
            } catch (Exception ex) {
                lastError = endpoint + " failed: " + rootMessage(ex);
            }
        }

        return new EgressIpResponse(null, null, Instant.now(),
                "无法自动查询后端出口 IP。" + (lastError == null ? "" : "最后一次错误：" + lastError));
    }

    private String extractIp(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Matcher matcher = IP_PATTERN.matcher(value.trim());
        return matcher.find() ? matcher.group() : null;
    }

    private String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }
}
