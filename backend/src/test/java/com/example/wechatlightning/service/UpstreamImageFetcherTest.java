package com.example.wechatlightning.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import com.example.wechatlightning.config.RestClientConfig;
import com.example.wechatlightning.exception.UpstreamImageException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;

/**
 * 使用本机回环 HTTP 服务验证：独立图片代理客户端不跟随重定向、流式限 5MB。
 * 不访问任何外部网络。
 */
class UpstreamImageFetcherTest {

    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};

    private UpstreamImageFetcher fetcher() {
        return new UpstreamImageFetcher(new RestClientConfig().imageProxyRestClient());
    }

    private HttpServer start(HttpServerHandler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> handler.handle(exchange));
        server.start();
        return server;
    }

    private interface HttpServerHandler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static void respond(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
        if (contentType != null) {
            exchange.getResponseHeaders().add("Content-Type", contentType);
        }
        exchange.sendResponseHeaders(status, body == null ? -1 : body.length);
        if (body != null) {
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        }
        exchange.close();
    }

    @Test
    void doesNotFollowRedirectsOnTheDedicatedImageProxyClient() throws Exception {
        AtomicInteger targetHits = new AtomicInteger();
        HttpServer server = start(exchange -> {
            if ("/redirect".equals(exchange.getRequestURI().getPath())) {
                exchange.getResponseHeaders().add("Location", "/target");
                respond(exchange, 302, null, null);
            } else {
                targetHits.incrementAndGet();
                respond(exchange, 200, "image/png", PNG);
            }
        });
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            UpstreamImageFetcher fetcher = fetcher();

            assertThatThrownBy(() -> fetcher.fetch(URI.create(base + "/redirect")))
                    .isInstanceOf(UpstreamImageException.class)
                    .hasMessageContaining("重定向")
                    .hasMessageContaining("302");
            assertThat(targetHits).hasValue(0);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void streamsBodyAndRejectsDeclaredOrActualOversizeResponses() throws Exception {
        byte[] oversized = new byte[ImageProxyPolicy.MAX_IMAGE_BYTES + 1];
        System.arraycopy(PNG, 0, oversized, 0, PNG.length);
        HttpServer server = start(exchange -> {
            String path = exchange.getRequestURI().getPath();
            if ("/image".equals(path)) {
                respond(exchange, 200, "image/png", PNG);
            } else if ("/large".equals(path)) {
                respond(exchange, 200, "image/png", oversized);
            } else if ("/large-chunked".equals(path)) {
                exchange.getResponseHeaders().add("Content-Type", "image/png");
                exchange.sendResponseHeaders(200, 0); // chunked：无 Content-Length
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(oversized);
                }
                exchange.close();
            } else {
                respond(exchange, 200, "text/html", "<html>not an image</html>".getBytes(StandardCharsets.UTF_8));
            }
        });
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            UpstreamImageFetcher fetcher = fetcher();

            UpstreamImageFetcher.FetchedImage image = fetcher.fetch(URI.create(base + "/image"));
            assertThat(image.body()).isEqualTo(PNG);
            assertThat(image.contentType()).isEqualTo("image/png");

            assertThatThrownBy(() -> fetcher.fetch(URI.create(base + "/large")))
                    .isInstanceOf(UpstreamImageException.class)
                    .hasMessageContaining("5MB");
            assertThatThrownBy(() -> fetcher.fetch(URI.create(base + "/large-chunked")))
                    .isInstanceOf(UpstreamImageException.class)
                    .hasMessageContaining("5MB");

            UpstreamImageFetcher.FetchedImage html = fetcher.fetch(URI.create(base + "/html"));
            assertThatThrownBy(() -> ImageProxyPolicy.validateDownload(html.body(), html.contentType()))
                    .isInstanceOf(UpstreamImageException.class)
                    .hasMessageContaining("不是图片");
        } finally {
            server.stop(0);
        }
    }
}
