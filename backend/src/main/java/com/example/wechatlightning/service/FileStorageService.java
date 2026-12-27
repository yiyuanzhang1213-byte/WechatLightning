package com.example.wechatlightning.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import com.example.wechatlightning.config.StorageProperties;

import org.springframework.stereotype.Service;

@Service
public class FileStorageService {

    private final StorageProperties properties;

    public FileStorageService(StorageProperties properties) {
        this.properties = properties;
    }

    /**
     * 落盘文件名 = prompt 哈希 + 随机 UUID，避免并发同 prompt 互相覆盖；
     * 扩展名只取 magic bytes 检测结果，绝不使用不可信的 URL 后缀。
     */
    public Path storeGeneratedImage(String imageUrl, String prompt, byte[] bytes) {
        ImageTypeDetector.DetectedImage detected = ImageTypeDetector.detect(bytes);
        if (detected == null) {
            throw new ExternalServiceException("【图片存储】内容不是受支持的图片格式（仅 JPEG/PNG/GIF/WebP），已拒绝保存。");
        }
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String filename = "qwen_" + md5(prompt == null ? "" : prompt).substring(0, 12) + "_"
                + nonce.substring(0, 12) + detected.extension();
        try {
            Path directory = Path.of(properties.resolvedGeneratedImagesDir());
            Files.createDirectories(directory);
            Path target = directory.resolve(filename);
            Files.write(target, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return target;
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to store generated image", ex);
        }
    }

    private String md5(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("MD5 algorithm is unavailable", ex);
        }
    }
}
