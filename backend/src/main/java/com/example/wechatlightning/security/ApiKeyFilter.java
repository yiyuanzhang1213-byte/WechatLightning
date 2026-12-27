package com.example.wechatlightning.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import com.example.wechatlightning.config.AppProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 可选的最小访问网关 + 通用安全响应头。
 *
 * <p>仅当配置了 APP_API_KEY 才启用校验；校验使用常量时间比较。放行的匿名端点：
 * GET /api/system/health（readiness）与 GET /api/image-proxy（浏览器 img 标签不能带自定义请求头，
 * 该端点自身只允许 mmbiz.qpic.cn、禁重定向、限 5MB 并校验图片类型）。</p>
 */
@Component
public class ApiKeyFilter extends OncePerRequestFilter {

    public static final String API_KEY_HEADER = "X-API-Key";

    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;

    public ApiKeyFilter(AppProperties appProperties, ObjectMapper objectMapper) {
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");

        String path = request.getRequestURI();
        if (!path.startsWith("/api/") || !appProperties.apiKeyEnabled() || isAnonymous(request, path)) {
            filterChain.doFilter(request, response);
            return;
        }

        String provided = request.getHeader(API_KEY_HEADER);
        if (provided == null || !constantTimeEquals(appProperties.resolvedApiKey(), provided.trim())) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "ApiKey realm=\"wechat-lightning\"");
            objectMapper.writeValue(response.getWriter(), java.util.Map.of(
                    "status", 401,
                    "error", "Unauthorized",
                    "message", "需要有效的 " + API_KEY_HEADER + " 访问密钥（服务端已启用 APP_API_KEY）。"));
            return;
        }
        filterChain.doFilter(request, response);
    }

    private boolean isAnonymous(HttpServletRequest request, String path) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        if ("/api/system/health".equals(path)) {
            return true;
        }
        return "/api/image-proxy".equals(path) && "GET".equalsIgnoreCase(request.getMethod());
    }

    private boolean constantTimeEquals(String expected, String provided) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }
}
