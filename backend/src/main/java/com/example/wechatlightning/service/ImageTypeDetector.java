package com.example.wechatlightning.service;

import java.nio.charset.StandardCharsets;

import org.springframework.http.MediaType;

/**
 * 只信任文件头（magic bytes），不信任 URL 后缀或上游 Content-Type。
 * 不支持 SVG：SVG 可携带脚本，不适合作为下载落盘或代理的图片类型。
 */
public final class ImageTypeDetector {

    public static final MediaType IMAGE_WEBP = MediaType.parseMediaType("image/webp");

    private ImageTypeDetector() {
    }

    public record DetectedImage(MediaType mediaType, String extension) {
    }

    public static DetectedImage detect(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        if (startsWith(bytes, new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A})) {
            return new DetectedImage(MediaType.IMAGE_PNG, ".png");
        }
        if (startsWith(bytes, new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF})) {
            return new DetectedImage(MediaType.IMAGE_JPEG, ".jpg");
        }
        if (bytes.length >= 6
                && (startsWith(bytes, "GIF87a".getBytes(StandardCharsets.US_ASCII))
                        || startsWith(bytes, "GIF89a".getBytes(StandardCharsets.US_ASCII)))) {
            return new DetectedImage(MediaType.IMAGE_GIF, ".gif");
        }
        if (bytes.length >= 12
                && startsWith(bytes, "RIFF".getBytes(StandardCharsets.US_ASCII))
                && matchesAt(bytes, 8, "WEBP".getBytes(StandardCharsets.US_ASCII))) {
            return new DetectedImage(IMAGE_WEBP, ".webp");
        }
        return null;
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        return matchesAt(bytes, 0, prefix);
    }

    private static boolean matchesAt(byte[] bytes, int offset, byte[] expected) {
        if (bytes.length < offset + expected.length) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if (bytes[offset + i] != expected[i]) {
                return false;
            }
        }
        return true;
    }
}
