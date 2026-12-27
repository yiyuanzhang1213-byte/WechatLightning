package com.example.wechatlightning.controller;

import java.net.URI;
import java.time.Duration;

import com.example.wechatlightning.service.ImageProxyPolicy;
import com.example.wechatlightning.service.ImageTypeDetector;
import com.example.wechatlightning.service.UpstreamImageFetcher;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 仅用于预览微信图床图片的同源代理：
 * 固定 host 白名单、独立禁重定向客户端、短超时、5MB 流式上限、校验 Content-Type 与 magic bytes，
 * 响应 Content-Type 取 magic bytes 结果并带 X-Content-Type-Options: nosniff。
 */
@RestController
@RequestMapping("/api/image-proxy")
public class ImageProxyController {

    private final UpstreamImageFetcher fetcher;

    public ImageProxyController(UpstreamImageFetcher fetcher) {
        this.fetcher = fetcher;
    }

    @GetMapping
    public ResponseEntity<byte[]> proxy(@RequestParam String url) {
        URI source = ImageProxyPolicy.validateSource(url);
        UpstreamImageFetcher.FetchedImage upstream = fetcher.fetch(source);
        ImageTypeDetector.DetectedImage detected =
                ImageProxyPolicy.validateDownload(upstream.body(), upstream.contentType());

        return ResponseEntity.ok()
                .contentType(detected.mediaType())
                .contentLength(upstream.body().length)
                .cacheControl(CacheControl.maxAge(Duration.ofHours(6)).cachePublic())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.VARY, "Accept")
                .body(upstream.body());
    }
}
