package com.example.wechatlightning.service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

/**
 * 将模型输出中的配图占位符替换为微信正文图片。
 *
 * <p>设计约定（显式失败，不静默保留原始 JSON）：
 * - 合法占位符严格为 {"image_description":"..."}，仅允许这一个字段；
 * - 看起来像配图但格式不合法、数量超过上限、图片生成或上传失败，均抛出异常让任务进入 FAILED；
 * - 与配图无关的花括号内容（例如普通代码片段 JSON）原样保留，后续仍会经过 HTML 清洗。</p>
 */
@Service
public class PlaceholderRenderer {

    public static final int MAX_IMAGE_PLACEHOLDERS = 5;

    private static final Pattern BLOCK_PATTERN =
            Pattern.compile("\\{(?:[^{}\"]+|\"[^\"\\\\]*(?:\\\\.[^\"\\\\]*)*\")*\\}");

    private static final Pattern IMAGE_FIELD_HINT = Pattern.compile(
            "(?i)\"?(?:image_description|image_desc|image_prompt|image_url|image|caption|description|prompt)\"?\\s*:");

    private static final Pattern LEFTOVER_IMAGE_DESCRIPTION = Pattern.compile(
            "(?i)(?:\"image_description\"|image_description)\\s*:");

    private final ObjectMapper objectMapper;
    private final QwenService qwenService;
    private final WechatService wechatService;

    public PlaceholderRenderer(ObjectMapper objectMapper, QwenService qwenService, WechatService wechatService) {
        this.objectMapper = objectMapper;
        this.qwenService = qwenService;
        this.wechatService = wechatService;
    }

    public String renderImages(String htmlWithPlaceholders, String accessToken) {
        if (htmlWithPlaceholders == null || htmlWithPlaceholders.isBlank()) {
            return htmlWithPlaceholders;
        }
        Matcher matcher = BLOCK_PATTERN.matcher(htmlWithPlaceholders);
        StringBuilder output = new StringBuilder();
        int cursor = 0;
        int imageIndex = 0;

        while (matcher.find()) {
            String rawBlock = matcher.group();
            JsonNode node = tryParseObject(rawBlock);
            boolean hint = IMAGE_FIELD_HINT.matcher(rawBlock).find();
            if (node == null) {
                if (hint) {
                    throw invalidPlaceholder(rawBlock, "不是合法的 JSON 对象");
                }
                continue;
            }
            JsonNode descriptionNode = node.get("image_description");
            if (descriptionNode == null && !looksLikeImagePlaceholder(node)) {
                continue;
            }
            if (descriptionNode == null || !descriptionNode.isTextual() || descriptionNode.asText().isBlank()) {
                throw invalidPlaceholder(rawBlock, "缺少非空字符串字段 image_description");
            }
            if (node.size() != 1) {
                throw invalidPlaceholder(rawBlock, "只能包含 image_description 一个字段");
            }

            imageIndex++;
            if (imageIndex > MAX_IMAGE_PLACEHOLDERS) {
                throw new ExternalServiceException("【配图占位符】图片数量超过上限（最多 "
                        + MAX_IMAGE_PLACEHOLDERS + " 张），请减少配图后重试。");
            }
            String replacement = renderImage(descriptionNode.asText().trim(), imageIndex, accessToken);
            output.append(htmlWithPlaceholders, cursor, matcher.start()).append(replacement);
            cursor = matcher.end();
        }

        output.append(htmlWithPlaceholders, cursor, htmlWithPlaceholders.length());
        String result = output.toString();
        if (LEFTOVER_IMAGE_DESCRIPTION.matcher(result).find()) {
            throw new ExternalServiceException(
                    "【配图占位符】检测到无法解析的图片占位符（可能缺少右花括号或引号不匹配）。"
                            + "占位符必须严格为 {\"image_description\":\"...\"}，请重新生成。");
        }
        return result;
    }

    private JsonNode tryParseObject(String rawBlock) {
        try {
            JsonNode node = objectMapper.readTree(rawBlock);
            return node != null && node.isObject() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private boolean looksLikeImagePlaceholder(JsonNode node) {
        Iterator<String> names = node.fieldNames();
        while (names.hasNext()) {
            String name = names.next().toLowerCase(Locale.ROOT);
            if (name.contains("image") || name.contains("description") || name.contains("caption")
                    || name.equals("prompt")) {
                return true;
            }
        }
        return false;
    }

    private String renderImage(String description, int imageIndex, String accessToken) {
        Path imagePath;
        try {
            imagePath = qwenService.generateImage(description);
        } catch (ExternalServiceException ex) {
            throw new ExternalServiceException("【配图占位符 #" + imageIndex + "】生成配图失败：" + ex.getMessage(), ex);
        } catch (RuntimeException ex) {
            throw new ExternalServiceException("【配图占位符 #" + imageIndex + "】生成配图异常：" + describe(ex), ex);
        }

        String imageUrl;
        try {
            imageUrl = wechatService.uploadImageForArticle(accessToken, imagePath);
        } catch (ExternalServiceException ex) {
            throw new ExternalServiceException("【配图占位符 #" + imageIndex + "】上传配图失败：" + ex.getMessage(), ex);
        } catch (RuntimeException ex) {
            throw new ExternalServiceException("【配图占位符 #" + imageIndex + "】上传配图异常：" + describe(ex), ex);
        }
        if (imageUrl == null || imageUrl.isBlank()) {
            throw new ExternalServiceException("【配图占位符 #" + imageIndex + "】上传配图失败：微信未返回图片 URL。");
        }

        StringBuilder img = new StringBuilder(160);
        img.append("<img src=\"")
                .append(HtmlUtils.htmlEscape(imageUrl, StandardCharsets.UTF_8.name()))
                .append("\" alt=\"")
                .append(HtmlUtils.htmlEscape(description, StandardCharsets.UTF_8.name()))
                .append("\" style=\"max-width:100%;height:auto;\" />");
        return img.toString();
    }

    private ExternalServiceException invalidPlaceholder(String rawBlock, String reason) {
        String preview = rawBlock.length() > 120 ? rawBlock.substring(0, 120) + "…" : rawBlock;
        return new ExternalServiceException("【配图占位符】无效的图片占位符（" + reason + "）：" + preview
                + "。占位符必须严格为 {\"image_description\":\"...\"}。");
    }

    private String describe(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message;
    }
}
