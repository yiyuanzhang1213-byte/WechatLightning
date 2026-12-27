package com.example.wechatlightning.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.nio.charset.StandardCharsets;

import com.example.wechatlightning.exception.InvalidProxyTargetException;
import com.example.wechatlightning.exception.UpstreamImageException;
import com.example.wechatlightning.service.UpstreamImageFetcher;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

class ImageProxyControllerTest {

    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2};
    private static final String URL = "https://mmbiz.qpic.cn/sz_mmbiz_jpg/demo/0?from=appmsg";

    private final UpstreamImageFetcher fetcher = mock(UpstreamImageFetcher.class);
    private final ImageProxyController controller = new ImageProxyController(fetcher);

    @Test
    void proxiesValidatedImageWithDetectedContentTypeAndNosniff() {
        when(fetcher.fetch(any(URI.class))).thenReturn(new UpstreamImageFetcher.FetchedImage(PNG, "image/png"));

        ResponseEntity<byte[]> response = controller.proxy(URL);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeaders().getCacheControl()).contains("max-age=21600");
        assertThat(response.getHeaders().getContentLength()).isEqualTo(PNG.length);
        assertThat(response.getBody()).isEqualTo(PNG);
        verify(fetcher).fetch(URI.create(URL));
    }

    @Test
    void returnsMagicDetectedTypeEvenIfUpstreamHeaderDisagrees() {
        when(fetcher.fetch(any(URI.class))).thenReturn(new UpstreamImageFetcher.FetchedImage(PNG, "image/jpeg"));

        ResponseEntity<byte[]> response = controller.proxy(URL);

        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);
    }

    @Test
    void rejectsUntrustedTargetBeforeCallingUpstream() {
        assertThatThrownBy(() -> controller.proxy("https://evil.example/a.png"))
                .isInstanceOf(InvalidProxyTargetException.class);

        verifyNoInteractions(fetcher);
    }

    @Test
    void rejectsHtmlDisguisedAsImage() {
        byte[] html = "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8);
        when(fetcher.fetch(any(URI.class))).thenReturn(new UpstreamImageFetcher.FetchedImage(html, "image/png"));

        assertThatThrownBy(() -> controller.proxy(URL))
                .isInstanceOf(UpstreamImageException.class)
                .hasMessageContaining("不是受支持的");
    }

    @Test
    void rejectsNonImageContentType() {
        when(fetcher.fetch(any(URI.class))).thenReturn(new UpstreamImageFetcher.FetchedImage(PNG, "text/html"));

        assertThatThrownBy(() -> controller.proxy(URL))
                .isInstanceOf(UpstreamImageException.class)
                .hasMessageContaining("不是图片");
    }
}
