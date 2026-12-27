package com.example.wechatlightning.dto;

import java.time.Instant;

public record EgressIpResponse(
        String outboundIp,
        String source,
        Instant checkedAt,
        String message) {
}
