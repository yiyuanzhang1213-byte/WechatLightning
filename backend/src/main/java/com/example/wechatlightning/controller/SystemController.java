package com.example.wechatlightning.controller;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import com.example.wechatlightning.config.AppProperties;
import com.example.wechatlightning.dto.EgressIpResponse;
import com.example.wechatlightning.dto.WechatApiCheckResponse;
import com.example.wechatlightning.service.EgressIpService;
import com.example.wechatlightning.service.WechatService;

import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/system")
public class SystemController {

    private static final String VERSION = "0.2.0";

    private final EgressIpService egressIpService;
    private final WechatService wechatService;
    private final AppProperties appProperties;
    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;

    public SystemController(
            EgressIpService egressIpService,
            WechatService wechatService,
            AppProperties appProperties,
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate) {
        this.egressIpService = egressIpService;
        this.wechatService = wechatService;
        this.appProperties = appProperties;
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
    }

    @GetMapping("/egress-ip")
    public EgressIpResponse egressIp() {
        if (appProperties.demoMode()) {
            // demo 模式保证零外网请求：连出口 IP 探测也跳过。
            return new EgressIpResponse(null, null, Instant.now(),
                    "离线演示模式：已跳过公网出口 IP 查询，不会发起任何外网请求。");
        }
        return egressIpService.lookup();
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        boolean databaseUp = databaseUp();
        boolean redisUp = redisUp();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", databaseUp);
        body.put("service", "wechat-lightning");
        body.put("version", VERSION);
        body.put("mode", appProperties.demoMode() ? "DEMO" : "LIVE");
        body.put("demo", appProperties.demoMode());
        body.put("database", databaseUp ? "UP" : "DOWN");
        body.put("redis", redisUp ? "UP" : "DOWN");
        body.put("apiKeyRequired", appProperties.apiKeyEnabled());
        body.put("checkedAt", Instant.now().toString());
        return ResponseEntity.status(databaseUp ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE).body(body);
    }

    @GetMapping("/wechat")
    public WechatApiCheckResponse wechat() {
        if (appProperties.demoMode()) {
            return new WechatApiCheckResponse(false,
                    "离线演示模式：未启用微信接口，不会获取 access_token，也不会调用任何外网接口。",
                    Instant.now(), "DEMO", false);
        }
        return wechatService.checkApiAccess();
    }

    private boolean databaseUp() {
        try {
            Integer one = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return one != null && one == 1;
        } catch (Exception ex) {
            return false;
        }
    }

    private boolean redisUp() {
        try {
            String pong = redisTemplate.execute((RedisCallback<String>) RedisConnection::ping);
            return "PONG".equalsIgnoreCase(pong);
        } catch (Exception ex) {
            return false;
        }
    }
}
