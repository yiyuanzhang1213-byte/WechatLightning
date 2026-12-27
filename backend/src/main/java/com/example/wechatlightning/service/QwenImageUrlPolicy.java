package com.example.wechatlightning.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * Qwen 返回的图片地址（DashScope / 阿里云 OSS 临时签名链接）下载前校验：
 * 仅允许 https + 受信的 aliyuncs.com 域名（含其子域），禁止 userinfo、非 443 端口与超长 URL。
 */
public final class QwenImageUrlPolicy {

    public static final int MAX_URL_LENGTH = 4096;
    private static final String TRUSTED_ROOT_DOMAIN = "aliyuncs.com";

    private QwenImageUrlPolicy() {
    }

    public static URI validate(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new ExternalServiceException("【Qwen 图片下载】模型返回的图片 URL 为空，已拒绝下载。");
        }
        String trimmed = rawUrl.trim();
        if (trimmed.length() > MAX_URL_LENGTH) {
            throw new ExternalServiceException("【Qwen 图片下载】图片 URL 过长（超过 " + MAX_URL_LENGTH + " 字符），已拒绝下载。");
        }
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException ex) {
            throw new ExternalServiceException("【Qwen 图片下载】图片 URL 不是合法 URI，已拒绝下载。", ex);
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null || !"https".equalsIgnoreCase(scheme)) {
            throw new ExternalServiceException("【Qwen 图片下载】仅允许通过 HTTPS 从受信的阿里云域名下载图片，已拒绝该 URL。");
        }
        if (uri.getRawUserInfo() != null) {
            throw new ExternalServiceException("【Qwen 图片下载】图片 URL 不允许携带 userinfo，已拒绝下载。");
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            throw new ExternalServiceException("【Qwen 图片下载】图片 URL 使用了非 443 端口，已拒绝下载。");
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        boolean trusted = normalizedHost.equals(TRUSTED_ROOT_DOMAIN) || normalizedHost.endsWith("." + TRUSTED_ROOT_DOMAIN);
        if (!trusted) {
            throw new ExternalServiceException("【Qwen 图片下载】图片 URL 的域名不在受信名单（*.aliyuncs.com）内，已拒绝下载。");
        }
        return uri;
    }
}
