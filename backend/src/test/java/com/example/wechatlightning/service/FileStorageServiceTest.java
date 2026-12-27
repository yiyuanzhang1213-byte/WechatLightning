package com.example.wechatlightning.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.example.wechatlightning.config.StorageProperties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileStorageServiceTest {

    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};

    @TempDir
    Path tempDir;

    @Test
    void storesWithMagicDerivedExtensionAndUniqueNames() throws Exception {
        FileStorageService service = new FileStorageService(new StorageProperties(tempDir.toString(), tempDir.toString()));

        Path first = service.storeGeneratedImage("https://oss.example.com/x.exe", "同一个 prompt", PNG);
        Path second = service.storeGeneratedImage("https://oss.example.com/x.svg", "同一个 prompt", PNG);

        assertThat(first).isNotEqualTo(second);
        assertThat(first.getFileName().toString()).endsWith(".png").doesNotContain("exe");
        assertThat(second.getFileName().toString()).endsWith(".png").doesNotContain("svg");
        assertThat(Files.exists(first)).isTrue();
        assertThat(Files.exists(second)).isTrue();
        assertThat(Files.readAllBytes(first)).isEqualTo(PNG);
    }

    @Test
    void rejectsNonImageBytes() {
        FileStorageService service = new FileStorageService(new StorageProperties(tempDir.toString(), tempDir.toString()));

        assertThatThrownBy(() -> service.storeGeneratedImage("x.png", "p",
                "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(ExternalServiceException.class)
                .hasMessageContaining("不是受支持的图片格式");
    }
}
