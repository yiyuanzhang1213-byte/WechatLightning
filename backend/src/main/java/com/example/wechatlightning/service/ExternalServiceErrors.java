package com.example.wechatlightning.service;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.ResourceAccessException;

final class ExternalServiceErrors {

    private static final int DETAIL_LIMIT = 500;

    private ExternalServiceErrors() {
    }

    static ExternalServiceException qwenHttp(String stage, RestClientResponseException ex, ObjectMapper objectMapper) {
        ServiceError error = parseResponseBody(ex.getResponseBodyAsString(), objectMapper);
        return new ExternalServiceException(formatHttpFailure("Qwen", stage, ex.getStatusCode().value(), error,
                "请检查 DashScope API Key、模型权限、账户余额、IP 白名单和当前服务器出口 IP。"), ex);
    }

    static ExternalServiceException qwenIo(String stage, ResourceAccessException ex) {
        return new ExternalServiceException(formatIoFailure("Qwen", stage, ex,
                "请检查当前出口网络是否能直连 dashscope.aliyuncs.com，以及代理/VPN/防火墙是否中断了 HTTPS 连接。"), ex);
    }

    static void throwIfDashscopeError(String stage, JsonNode response) {
        ServiceError error = parseDashscopeError(response);
        if (error == null) {
            return;
        }
        throw new ExternalServiceException(formatApiFailure("Qwen", stage, error,
                "请检查 DashScope API Key、模型权限、账户余额、IP 白名单和当前服务器出口 IP。"));
    }

    static ExternalServiceException qwenUnexpectedResponse(String stage, String expectedField, JsonNode response) {
        return new ExternalServiceException("【Qwen / " + stage + "】响应格式异常：缺少 " + expectedField
                + "。响应摘要：" + summarize(response));
    }

    static ExternalServiceException qwenTaskFailed(String stage, JsonNode response) {
        ServiceError error = parseJsonError(response);
        return new ExternalServiceException("【Qwen / " + stage + "】图片任务失败" + detailParts(error)
                + "。响应摘要：" + summarize(response));
    }

    static ExternalServiceException wechatHttp(String stage, RestClientResponseException ex, ObjectMapper objectMapper) {
        ServiceError error = parseResponseBody(ex.getResponseBodyAsString(), objectMapper);
        if (ex.getStatusCode().value() == 412 && error.isEmpty()) {
            return new ExternalServiceException("【微信公众平台 / " + stage
                    + "】微信网关返回 HTTP 412 且没有业务错误体。这不是 errcode/IP 白名单响应；在中国大陆出口上传素材时，多见于代理/VPN、运营商链路、网关策略或 multipart 上传连接被提前拒绝。已改用带文件长度的 multipart 并对上传做一次重试；如仍失败，请确认能直连 api.weixin.qq.com 后重试。",
                    ex);
        }
        return new ExternalServiceException(formatHttpFailure("微信公众平台", stage, ex.getStatusCode().value(), error,
                "请检查公众号 AppID/Secret、access_token 是否有效，以及当前服务器出口 IP 是否在公众号后台白名单中。"), ex);
    }

    static ExternalServiceException wechatIo(String stage, ResourceAccessException ex) {
        String message = rootMessage(ex);
        if (isNoHttpResponse(message)) {
            return new ExternalServiceException("【微信公众平台 / " + stage
                    + "】网络连接异常：微信服务器未返回 HTTP 响应头（" + summarize(message)
                    + "）。这不是微信 errcode/IP 白名单响应；在中国大陆出口运行时，请优先关闭代理或 VPN、确认能直连 api.weixin.qq.com，并稍后重试。", ex);
        }
        return new ExternalServiceException(formatIoFailure("微信公众平台", stage, ex,
                "请检查当前出口网络是否能直连 api.weixin.qq.com；如果后续返回 errcode=40164，才是公众号 IP 白名单问题。"), ex);
    }

    static void throwIfWechatError(String stage, JsonNode response) {
        JsonNode errcodeNode = response.get("errcode");
        if (errcodeNode == null || errcodeNode.asInt(0) == 0) {
            return;
        }

        ServiceError error = new ServiceError(errcodeNode.asText(), textAt(response, "/errmsg"),
                firstText(response, "/request_id", "/rid", "/RequestId"), summarize(response));
        if (isWechatIpRestriction(error)) {
            throw new ExternalServiceException("【微信公众平台 / " + stage
                    + "】IP 白名单限制：当前服务器出口 IP 不在公众号后台白名单中"
                    + detailParts(error)
                    + "。请到微信公众平台「开发 > 基本配置 > IP 白名单」添加该出口 IP 后重试。");
        }

        throw new ExternalServiceException(formatApiFailure("微信公众平台", stage, error,
                "请按 errcode 检查公众号配置、接口权限、access_token 和请求参数。"));
    }

    static ExternalServiceException wechatUnexpectedResponse(String stage, String expectedField, JsonNode response) {
        ServiceError error = parseJsonError(response);
        return new ExternalServiceException("【微信公众平台 / " + stage + "】响应格式异常：缺少 " + expectedField
                + detailParts(error) + "。响应摘要：" + summarize(response));
    }

    private static String formatHttpFailure(
            String service,
            String stage,
            int status,
            ServiceError error,
            String suggestion) {
        if (isIpRestriction(error)) {
            return "【" + service + " / " + stage + "】疑似 IP 白名单或访问策略限制：HTTP " + status
                    + detailParts(error) + "。" + suggestion;
        }
        return "【" + service + " / " + stage + "】请求失败：HTTP " + status
                + detailParts(error) + "。" + suggestion;
    }

    private static String formatIoFailure(String service, String stage, ResourceAccessException ex, String suggestion) {
        return "【" + service + " / " + stage + "】网络 I/O 异常："
                + summarize(rootMessage(ex)) + "。" + suggestion;
    }

    private static String formatApiFailure(String service, String stage, ServiceError error, String suggestion) {
        if (isIpRestriction(error)) {
            return "【" + service + " / " + stage + "】疑似 IP 白名单或访问策略限制"
                    + detailParts(error) + "。" + suggestion;
        }
        return "【" + service + " / " + stage + "】接口返回错误" + detailParts(error) + "。" + suggestion;
    }

    private static ServiceError parseResponseBody(String body, ObjectMapper objectMapper) {
        if (body == null || body.isBlank()) {
            return ServiceError.empty();
        }
        try {
            JsonNode node = objectMapper.readTree(body);
            return parseJsonError(node);
        } catch (Exception ignored) {
            return parseXmlError(body);
        }
    }

    private static ServiceError parseDashscopeError(JsonNode response) {
        if (response == null || response.isMissingNode() || response.isNull()) {
            return null;
        }
        JsonNode errorNode = response.path("error");
        if (errorNode.isObject()) {
            return parseJsonError(response);
        }
        if (response.hasNonNull("code") && response.hasNonNull("message")
                && !response.has("output") && !response.has("choices")) {
            return parseJsonError(response);
        }
        return null;
    }

    private static ServiceError parseJsonError(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return ServiceError.empty();
        }
        return new ServiceError(
                firstText(node, "/code", "/errcode", "/error/code", "/Code"),
                firstText(node, "/message", "/errmsg", "/error/message", "/Message"),
                firstText(node, "/request_id", "/requestId", "/RequestId", "/requestid"),
                summarize(node));
    }

    private static ServiceError parseXmlError(String body) {
        return new ServiceError(
                tagValue(body, "Code"),
                tagValue(body, "Message"),
                firstTagValue(body, "RequestId", "RequestID", "requestId"),
                summarize(body));
    }

    private static String tagValue(String body, String tag) {
        Pattern pattern = Pattern.compile("<" + Pattern.quote(tag) + ">(.*?)</" + Pattern.quote(tag) + ">",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
        Matcher matcher = pattern.matcher(body);
        return matcher.find() ? clean(matcher.group(1)) : null;
    }

    private static String firstTagValue(String body, String... tags) {
        for (String tag : tags) {
            String value = tagValue(body, tag);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static String firstText(JsonNode node, String... pointers) {
        for (String pointer : pointers) {
            String value = textAt(node, pointer);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static String textAt(JsonNode node, String pointer) {
        JsonNode value = node.at(pointer);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private static boolean isWechatIpRestriction(ServiceError error) {
        return "40164".equals(error.code()) || isIpRestriction(error);
    }

    private static boolean isIpRestriction(ServiceError error) {
        String text = ((error.code() == null ? "" : error.code()) + " "
                + (error.message() == null ? "" : error.message()) + " "
                + (error.rawSummary() == null ? "" : error.rawSummary())).toLowerCase(Locale.ROOT);
        boolean mentionsIp = text.contains("ip") || text.contains("白名单") || text.contains("whitelist")
                || text.contains("white list");
        boolean mentionsDeny = text.contains("whitelist") || text.contains("white list") || text.contains("not in")
                || text.contains("not allowed") || text.contains("forbidden") || text.contains("denied")
                || text.contains("deny") || text.contains("白名单");
        return mentionsIp && mentionsDeny;
    }

    static boolean isRetryableIo(ResourceAccessException ex) {
        String message = rootMessage(ex).toLowerCase(Locale.ROOT);
        return isNoHttpResponse(message)
                || message.contains("connection reset")
                || message.contains("connection closed")
                || message.contains("error writing request body")
                || message.contains("unexpected end of file")
                || message.contains("read timed out")
                || message.contains("timed out");
    }

    private static boolean isNoHttpResponse(String message) {
        String lower = message == null ? "" : message.toLowerCase(Locale.ROOT);
        return lower.contains("header parser received no bytes")
                || lower.contains("no bytes")
                || lower.contains("no http response");
    }

    private static String detailParts(ServiceError error) {
        if (error == null || error.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        if (error.code() != null && !error.code().isBlank()) {
            builder.append("，错误码=").append(error.code());
        }
        if (error.message() != null && !error.message().isBlank()) {
            builder.append("，详情=").append(summarize(error.message()));
        }
        if (error.requestId() != null && !error.requestId().isBlank()) {
            builder.append("，RequestId=").append(error.requestId());
        }
        if (builder.length() == 0 && error.rawSummary() != null && !error.rawSummary().isBlank()) {
            builder.append("，响应摘要=").append(error.rawSummary());
        }
        return builder.toString();
    }

    private static String summarize(JsonNode node) {
        return summarize(node == null ? null : node.toString());
    }

    private static String summarize(String value) {
        String cleaned = clean(value);
        if (cleaned == null) {
            return "";
        }
        return cleaned.length() > DETAIL_LIMIT ? cleaned.substring(0, DETAIL_LIMIT) + "..." : cleaned;
    }

    private static String clean(String value) {
        if (value == null) {
            return null;
        }
        return value.replace("<EOL>", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        String message = current.getMessage();
        if (message == null || message.isBlank()) {
            message = throwable.getMessage();
        }
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private record ServiceError(String code, String message, String requestId, String rawSummary) {

        static ServiceError empty() {
            return new ServiceError(null, null, null, null);
        }

        boolean isEmpty() {
            return (code == null || code.isBlank())
                    && (message == null || message.isBlank())
                    && (requestId == null || requestId.isBlank())
                    && (rawSummary == null || rawSummary.isBlank());
        }
    }
}
