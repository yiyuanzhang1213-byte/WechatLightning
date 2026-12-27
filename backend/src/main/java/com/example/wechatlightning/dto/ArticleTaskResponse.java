package com.example.wechatlightning.dto;

import java.time.Instant;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

import com.example.wechatlightning.domain.ArticleStatus;
import com.example.wechatlightning.domain.ArticleTask;
import com.example.wechatlightning.domain.GenerationMode;
import com.example.wechatlightning.service.HtmlSanitizer;

import org.springframework.web.util.HtmlUtils;

public record ArticleTaskResponse(
        Long id,
        String topic,
        String title,
        String digest,
        ArticleStatus status,
        int progress,
        GenerationMode generationMode,
        String contentHtml,
        String contentPreviewHtml,
        String thumbMediaId,
        String draftMediaId,
        String localDraftId,
        String errorMessage,
        Instant createdAt,
        Instant updatedAt) {

    public static ArticleTaskResponse from(ArticleTask task) {
        // 响应层再清洗一次：历史任务里可能存有旧版本未清洗的 HTML，不能直接交给前端 v-html。
        String sanitizedHtml = HtmlSanitizer.sanitize(task.getContentHtml());
        return new ArticleTaskResponse(
                task.getId(),
                task.getTopic(),
                task.getTitle(),
                task.getDigest(),
                task.getStatus(),
                progressFor(task.getStatus()),
                task.getGenerationMode() == null ? GenerationMode.LIVE : task.getGenerationMode(),
                sanitizedHtml,
                previewHtml(sanitizedHtml),
                task.getThumbMediaId(),
                task.getDraftMediaId(),
                task.getLocalDraftId(),
                displayErrorMessage(task.getErrorMessage()),
                task.getCreatedAt(),
                task.getUpdatedAt());
    }

    /**
     * 真实进度只由持久化的任务状态映射，不使用定时器假进度；SAVED 才是 100。
     */
    public static int progressFor(ArticleStatus status) {
        if (status == null) {
            return 0;
        }
        return switch (status) {
            case PENDING -> 10;
            case GENERATING -> 40;
            case UPLOADING -> 75;
            case SAVED -> 100;
            case FAILED -> 0;
        };
    }

    private static String displayErrorMessage(String message) {
        if (message == null || message.isBlank()) {
            return message;
        }
        String cleaned = redact(message).replace("<EOL>", " ").replaceAll("\\s+", " ").trim();
        String lower = cleaned.toLowerCase(Locale.ROOT);
        String invalidIp = extractInvalidIp(cleaned);

        if (cleaned.contains("SignatureDoesNotMatch")) {
            return "【Qwen 图片下载 / OSS 临时链接】签名校验失败：通常是预签名图片 URL 被二次编码、链接过期或服务器时间异常导致。已修复下载时的二次编码问题，请重新生成。";
        }
        if (isWechatNetworkIo(cleaned, lower)) {
            return "【微信公众平台】网络连接异常：上传素材时 HTTPS 连接被提前中断。这不是微信 errcode/IP 白名单响应；在中国大陆出口运行时，请优先关闭代理或 VPN、确认能直连 api.weixin.qq.com，并重新生成。";
        }
        if (lower.contains("http 412") && lower.contains("微信公众平台")) {
            return "【微信公众平台】微信网关返回 HTTP 412 且没有业务错误体。这不是 errcode/IP 白名单响应；在中国大陆出口上传素材时，多见于代理/VPN、运营商链路、网关策略或 multipart 上传连接被提前拒绝。已改用带文件长度的 multipart 并对上传做一次重试，请重新生成。";
        }
        if (isWechatIpWhitelistError(cleaned, lower)) {
            return "【微信公众平台】IP 白名单限制："
                    + (invalidIp == null ? "当前服务器出口 IP" : "微信识别到的出口 IP " + invalidIp)
                    + " 不在公众号后台白名单中。请到微信公众平台「开发 > 基本配置 > IP 白名单」添加该出口 IP 后重试。";
        }
        return cleaned.length() > 2048 ? cleaned.substring(0, 2048) : cleaned;
    }

    private static String previewHtml(String contentHtml) {
        if (contentHtml == null || contentHtml.isBlank()) {
            return contentHtml;
        }
        // 仅把微信图床图片重写到同源代理，其余（/demo/*.svg 等）保持不变。
        return Pattern.compile("(?i)(<img\\b[^>]*\\bsrc\\s*=\\s*[\"'])(https?://mmbiz\\.qpic\\.cn/[^\"']+)([\"'])")
                .matcher(contentHtml)
                .replaceAll(match -> match.group(1)
                        + "/api/image-proxy?url="
                        + URLEncoder.encode(HtmlUtils.htmlUnescape(match.group(2)), StandardCharsets.UTF_8)
                        + match.group(3));
    }

    private static boolean isWechatNetworkIo(String cleaned, String lower) {
        boolean wechat = cleaned.contains("微信公众平台") || lower.contains("api.weixin.qq.com");
        boolean network = lower.contains("网络 i/o 异常")
                || lower.contains("i/o error")
                || lower.contains("error writing request body")
                || lower.contains("header parser received no bytes")
                || lower.contains("no http response");
        return wechat && network;
    }

    private static boolean isWechatIpWhitelistError(String cleaned, String lower) {
        boolean invalidIp = lower.contains("invalid ip")
                && (lower.contains("whitelist") || lower.contains("white list") || lower.contains("白名单"));
        boolean explicitWechat40164 = cleaned.contains("微信公众平台")
                && lower.contains("ip 白名单限制")
                && (cleaned.contains("40164") || lower.contains("invalid ip"));
        return invalidIp || explicitWechat40164;
    }

    private static String extractInvalidIp(String value) {
        var matcher = Pattern.compile("(?i)invalid\\s+ip\\s+((?:\\d{1,3}\\.){3}\\d{1,3})").matcher(value);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String redact(String value) {
        String redacted = Pattern.compile("(?i)(access_token=)[^&\\s]+").matcher(value).replaceAll("$1REDACTED");
        redacted = Pattern.compile("(?i)(secret=)[^&\\s]+").matcher(redacted).replaceAll("$1REDACTED");
        redacted = Pattern.compile("(?i)(OSSAccessKeyId>)[^<]+").matcher(redacted).replaceAll("$1REDACTED");
        redacted = Pattern.compile("(?i)(SignatureProvided>)[^<]+").matcher(redacted).replaceAll("$1REDACTED");
        return Pattern.compile("(?i)(Signature=)[^&\\s]+").matcher(redacted).replaceAll("$1REDACTED");
    }
}
