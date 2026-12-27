package com.example.wechatlightning.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.charset.StandardCharsets;

import com.example.wechatlightning.exception.InvalidProxyTargetException;
import com.example.wechatlightning.exception.UpstreamImageException;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class ImageProxyPolicyTest {

    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0};
    private static final byte[] GIF = "GIF89a".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] WEBP = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P', 0};

    @Test
    void acceptsWechatImageHostOverHttpAndHttps() {
        URI https = ImageProxyPolicy.validateSource(
                "https://mmbiz.qpic.cn/sz_mmbiz_jpg/abc/0?wx_fmt=jpeg&from=appmsg");
        URI http = ImageProxyPolicy.validateSource("http://mmbiz.qpic.cn/x.jpg");

        assertThat(https.getHost()).isEqualTo("mmbiz.qpic.cn");
        assertThat(http.getHost()).isEqualTo("mmbiz.qpic.cn");
    }

    @Test
    void rejectsHostsOutsideTheAllowlist() {
        String[] rejected = {
                "https://evil.example/x.jpg",
                "https://sub.mmbiz.qpic.cn/x.jpg",
                "https://mmbiz.qpic.cn.evil.example/x.jpg",
                "https://mmbiz.qpic.cn@evil.example/x.jpg",
                "https://user@mmbiz.qpic.cn/x.jpg",
                "https://mmbiz.qpic.cn:8443/x.jpg",
                "http://127.0.0.1/x.jpg",
                "http://localhost:8080/x.jpg",
                "file:///etc/passwd",
                "javascript:alert(1)",
                "ftp://mmbiz.qpic.cn/x.jpg",
                "//mmbiz.qpic.cn/x.jpg",
                "https://mmbiz.qpic.cn/" + "a".repeat(2100)
        };
        for (String url : rejected) {
            assertThatThrownBy(() -> ImageProxyPolicy.validateSource(url))
                    .as("URL should be rejected: %s", url)
                    .isInstanceOf(InvalidProxyTargetException.class);
        }
    }

    @Test
    void rejectsBlankAndMalformedUrls() {
        assertThatThrownBy(() -> ImageProxyPolicy.validateSource(null)).isInstanceOf(InvalidProxyTargetException.class);
        assertThatThrownBy(() -> ImageProxyPolicy.validateSource("https://mmbiz.qpic.cn/a b.jpg"))
                .isInstanceOf(InvalidProxyTargetException.class);
    }

    @Test
    void detectsSupportedImageTypesByMagicBytes() {
        assertThat(ImageTypeDetector.detect(PNG))
                .isNotNull()
                .satisfies(type -> {
                    assertThat(type.mediaType()).isEqualTo(MediaType.IMAGE_PNG);
                    assertThat(type.extension()).isEqualTo(".png");
                });
        assertThat(ImageTypeDetector.detect(JPEG).mediaType()).isEqualTo(MediaType.IMAGE_JPEG);
        assertThat(ImageTypeDetector.detect(GIF).mediaType()).isEqualTo(MediaType.IMAGE_GIF);
        assertThat(ImageTypeDetector.detect(WEBP).mediaType()).isEqualTo(ImageTypeDetector.IMAGE_WEBP);
        assertThat(ImageTypeDetector.detect("<svg onload=alert(1)>".getBytes(StandardCharsets.UTF_8))).isNull();
        assertThat(ImageTypeDetector.detect(null)).isNull();
    }

    @Test
    void validateDownloadAcceptsImageContentTypeWithRealImageBytes() {
        ImageTypeDetector.DetectedImage detected = ImageProxyPolicy.validateDownload(PNG, "image/png");

        assertThat(detected.mediaType()).isEqualTo(MediaType.IMAGE_PNG);
        assertThat(ImageProxyPolicy.validateDownload(JPEG, "image/jpeg").mediaType())
                .isEqualTo(MediaType.IMAGE_JPEG);
    }

    @Test
    void validateDownloadRejectsMissingOrNonImageContentType() {
        assertThatThrownBy(() -> ImageProxyPolicy.validateDownload(PNG, null))
                .isInstanceOf(UpstreamImageException.class)
                .hasMessageContaining("Content-Type");
        assertThatThrownBy(() -> ImageProxyPolicy.validateDownload(PNG, "text/html"))
                .isInstanceOf(UpstreamImageException.class)
                .hasMessageContaining("不是图片");
        assertThatThrownBy(() -> ImageProxyPolicy.validateDownload(PNG, "not a media type"))
                .isInstanceOf(UpstreamImageException.class)
                .hasMessageContaining("Content-Type");
    }

    @Test
    void validateDownloadRejectsHtmlDisguisedAsImage() {
        byte[] html = "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> ImageProxyPolicy.validateDownload(html, "image/png"))
                .isInstanceOf(UpstreamImageException.class)
                .hasMessageContaining("不是受支持的 JPEG/PNG/GIF/WebP");
    }

    @Test
    void validateDownloadRejectsSvgEvenWhenDeclaredAsImage() {
        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"alert(1)\"/>"
                .getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> ImageProxyPolicy.validateDownload(svg, "image/svg+xml"))
                .isInstanceOf(UpstreamImageException.class)
                .hasMessageContaining("不是受支持的");
    }

    @Test
    void validateDownloadRejectsEmptyAndOversizedBodies() {
        assertThatThrownBy(() -> ImageProxyPolicy.validateDownload(new byte[0], "image/png"))
                .isInstanceOf(UpstreamImageException.class)
                .hasMessageContaining("为空");

        byte[] oversized = new byte[ImageProxyPolicy.MAX_IMAGE_BYTES + 1];
        System.arraycopy(PNG, 0, oversized, 0, PNG.length);
        assertThatThrownBy(() -> ImageProxyPolicy.validateDownload(oversized, "image/png"))
                .isInstanceOf(UpstreamImageException.class)
                .hasMessageContaining("5MB");
    }
}
