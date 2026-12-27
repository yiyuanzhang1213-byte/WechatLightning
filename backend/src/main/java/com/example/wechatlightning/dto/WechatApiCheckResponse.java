package com.example.wechatlightning.dto;

import java.time.Instant;

public record WechatApiCheckResponse(
        boolean ok,
        String message,
        Instant checkedAt,
        String mode,
        boolean enabled) {
}
