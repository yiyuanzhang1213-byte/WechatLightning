package com.example.wechatlightning.config;

import java.time.Duration;

import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * HTTP 客户端按用途隔离：
 * - 默认客户端（微信/出口 IP）：不跟随重定向，较长读超时；
 * - Qwen 客户端：响应超时真正接入 QWEN_HTTP_TIMEOUT；
 * - 图片代理客户端：短超时、不跟随重定向、不共享 Cookie。
 */
@Configuration
public class RestClientConfig {

    @Bean
    public RestClient.Builder restClientBuilder() {
        return RestClient.builder().requestFactory(
                requestFactory(Duration.ofSeconds(15), Duration.ofMinutes(5), false));
    }

    @Bean("qwenRestClient")
    public RestClient qwenRestClient(DashscopeProperties properties) {
        return RestClient.builder().requestFactory(
                requestFactory(Duration.ofSeconds(15), properties.resolvedHttpTimeout(), false)).build();
    }

    @Bean("imageProxyRestClient")
    public RestClient imageProxyRestClient() {
        return RestClient.builder().requestFactory(
                requestFactory(Duration.ofSeconds(3), Duration.ofSeconds(10), false)).build();
    }

    public static HttpComponentsClientHttpRequestFactory requestFactory(
            Duration connectTimeout, Duration responseTimeout, boolean followRedirects) {
        ConnectionConfig connectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(connectTimeout))
                .setSocketTimeout(Timeout.of(responseTimeout))
                .build();
        PoolingHttpClientConnectionManager connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDefaultConnectionConfig(connectionConfig)
                .setMaxConnTotal(40)
                .setMaxConnPerRoute(20)
                .build();
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.of(connectTimeout))
                .setResponseTimeout(Timeout.of(responseTimeout))
                .setRedirectsEnabled(followRedirects)
                .build();
        HttpClientBuilder clientBuilder = HttpClients.custom()
                .setConnectionManager(connectionManager)
                .setDefaultRequestConfig(requestConfig)
                .disableCookieManagement();
        if (!followRedirects) {
            clientBuilder.disableRedirectHandling();
        }
        CloseableHttpClient httpClient = clientBuilder.build();
        return new HttpComponentsClientHttpRequestFactory(httpClient);
    }
}
