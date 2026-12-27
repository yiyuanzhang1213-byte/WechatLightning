package com.example.wechatlightning.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

import com.example.wechatlightning.exception.InvalidProxyTargetException;
import com.example.wechatlightning.exception.UpstreamImageException;

import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;

/**
 * 微信图片预览代理的校验策略：仅允许 mmbiz.qpic.cn、URL 长度受限、响应必须是真实图片。
 */
public final class ImageProxyPolicy {

    public static final int MAX_URL_LENGTH = 2048;
    public static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    private static final String ALLOWED_HOST = "mmbiz.qpic.cn";

    private ImageProxyPolicy() {
    }

    public static URI validateSource(String url) {
        if (url == null || url.isBlank()) {
            throw new InvalidProxyTargetException("缺少 url 参数");
        }
        String trimmed = url.trim();
        if (trimmed.length() > MAX_URL_LENGTH) {
            throw new InvalidProxyTargetException("图片 URL 过长（上限 " + MAX_URL_LENGTH + " 字符）");
        }
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException ex) {
            throw new InvalidProxyTargetException("图片 URL 不合法");
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if ((!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                || host == null
                || !ALLOWED_HOST.equalsIgnoreCase(host)
                || uri.getRawUserInfo() != null) {
            throw new InvalidProxyTargetException("仅允许代理 mmbiz.qpic.cn 的 http(s) 图片");
        }
        int port = uri.getPort();
        if (port != -1 && port != 80 && port != 443) {
            throw new InvalidProxyTargetException("仅允许 mmbiz.qpic.cn 的标准 HTTP(S) 端口");
        }
        return uri;
    }

    /**
     * 同时校验上游 Content-Type 与图片 magic bytes；返回的媒体类型只取 magic bytes 检测结果。
     */
    public static ImageTypeDetector.DetectedImage validateDownload(byte[] body, String contentTypeHeader) {
        if (contentTypeHeader == null || contentTypeHeader.isBlank()) {
            throw new UpstreamImageException("上游未返回 Content-Type，已拒绝代理该资源");
        }
        MediaType contentType;
        try {
            contentType = MediaType.parseMediaType(contentTypeHeader);
        } catch (InvalidMediaTypeException ex) {
            throw new UpstreamImageException("上游 Content-Type 不合法，已拒绝代理该资源");
        }
        if (!"image".equalsIgnoreCase(contentType.getType())) {
            throw new UpstreamImageException("上游返回的不是图片（Content-Type: "
                    + contentType.getType() + "/" + contentType.getSubtype() + "），已拒绝代理");
        }
        if (body == null || body.length == 0) {
            throw new UpstreamImageException("上游返回的图片内容为空，已拒绝代理");
        }
        if (body.length > MAX_IMAGE_BYTES) {
            throw new UpstreamImageException("远程图片超过 5MB 大小上限，已拒绝代理");
        }
        ImageTypeDetector.DetectedImage detected = ImageTypeDetector.detect(body);
        if (detected == null) {
            String declared = (contentType.getType() + "/" + contentType.getSubtype()).toLowerCase(Locale.ROOT);
            throw new UpstreamImageException("上游图片内容不是受支持的 JPEG/PNG/GIF/WebP（声明为 " + declared + "），已拒绝代理");
        }
        return detected;
    }
}
