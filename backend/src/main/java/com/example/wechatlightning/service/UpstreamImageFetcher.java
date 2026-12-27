package com.example.wechatlightning.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;

import com.example.wechatlightning.exception.UpstreamImageException;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * 使用独立的短超时、禁重定向客户端抓取远程图片，流式读取并在 5MB 处硬截断。
 */
@Component
public class UpstreamImageFetcher {

    public record FetchedImage(byte[] body, String contentType) {
    }

    private final RestClient restClient;

    public UpstreamImageFetcher(@Qualifier("imageProxyRestClient") RestClient imageProxyRestClient) {
        this.restClient = imageProxyRestClient;
    }

    public FetchedImage fetch(URI source) {
        try {
            FetchedImage image = restClient.get()
                    .uri(source)
                    .accept(MediaType.IMAGE_JPEG, MediaType.IMAGE_PNG, MediaType.IMAGE_GIF,
                            ImageTypeDetector.IMAGE_WEBP)
                    .exchange((request, response) -> {
                        HttpStatusCode status = response.getStatusCode();
                        if (status.is3xxRedirection()) {
                            throw new UpstreamImageException("上游返回重定向（HTTP " + status.value()
                                    + "），为防 SSRF 已禁用重定向跟随");
                        }
                        if (!status.is2xxSuccessful()) {
                            throw new UpstreamImageException("上游图片请求失败：HTTP " + status.value());
                        }
                        HttpHeaders headers = response.getHeaders();
                        long declaredLength = headers.getContentLength();
                        if (declaredLength > ImageProxyPolicy.MAX_IMAGE_BYTES) {
                            throw new UpstreamImageException("远程图片超过 5MB 大小上限，已拒绝代理");
                        }
                        byte[] body = readLimited(response.getBody(), ImageProxyPolicy.MAX_IMAGE_BYTES);
                        return new FetchedImage(body, headers.getFirst(HttpHeaders.CONTENT_TYPE));
                    });
            if (image == null || image.body() == null) {
                throw new UpstreamImageException("上游图片请求未返回内容");
            }
            return image;
        } catch (UpstreamImageException ex) {
            throw ex;
        } catch (ResourceAccessException ex) {
            throw new UpstreamImageException("获取远程图片超时或网络失败，请稍后重试", ex);
        } catch (RestClientException ex) {
            throw new UpstreamImageException("获取远程图片失败，请稍后重试", ex);
        }
    }

    private byte[] readLimited(InputStream input, int maxBytes) throws IOException {
        if (input == null) {
            return new byte[0];
        }
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = stream.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new UpstreamImageException("远程图片超过 5MB 大小上限，已拒绝代理");
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }
}
