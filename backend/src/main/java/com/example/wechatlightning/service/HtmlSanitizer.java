package com.example.wechatlightning.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.example.wechatlightning.exception.ContentTooLargeException;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.nodes.Entities;

/**
 * 公众号正文服务端清洗器（白名单策略）。
 *
 * <p>模型输出、历史脏数据以及发往微信公众号之前的内容都会经过这里：
 * 只保留少量排版标签；移除所有属性后按白名单重建；style 仅接受受控声明；
 * img.src 只允许 mmbiz.qpic.cn 的 http(s) 图片或本地演示用的 /demo/*.svg|png|jpg。</p>
 */
public final class HtmlSanitizer {

    public static final int DEFAULT_MAX_CHARS = 100_000;
    public static final int DEFAULT_MAX_BYTES = 1_000_000;

    private static final String ALLOWED_IMAGE_HOST = "mmbiz.qpic.cn";
    private static final int MAX_IMAGE_URL_LENGTH = 2048;
    private static final int MAX_DEPTH = 64;

    private static final Set<String> ALLOWED_TAGS = Set.of(
            "h1", "h2", "h3", "h4", "p", "strong", "em", "b", "i", "br", "ul", "ol", "li",
            "blockquote", "section", "span", "img", "hr");

    private static final Set<String> DROP_WITH_CONTENT = Set.of(
            "script", "style", "iframe", "object", "embed", "svg", "math", "template", "noscript",
            "noembed", "noframes", "xmp", "plaintext", "textarea", "title", "select", "option",
            "optgroup", "button", "form", "input", "link", "meta", "base", "frame", "frameset",
            "applet", "audio", "video", "canvas", "source", "track", "picture", "portal", "marquee");

    private static final Set<String> VOID_TAGS = Set.of("br", "hr", "img");

    private static final Pattern DEMO_IMAGE_PATH = Pattern.compile(
            "^/demo/[A-Za-z0-9][A-Za-z0-9._-]*\\.(?:svg|png|jpg|jpeg|gif|webp)$");

    private static final Map<String, Set<String>> TEXT_STYLES = Map.of(
            "text-indent", Set.of("2em"),
            "text-align", Set.of("left", "center", "right", "justify"));

    private static final Map<String, Set<String>> IMAGE_STYLES = Map.of(
            "max-width", Set.of("100%"),
            "height", Set.of("auto"),
            "display", Set.of("block"));

    private HtmlSanitizer() {
    }

    /**
     * 仅清洗，不抛长度异常。用于响应层（历史任务可能为空或不符合新契约）。
     */
    public static String sanitize(String rawHtml) {
        if (rawHtml == null || rawHtml.isBlank()) {
            return rawHtml;
        }
        Document document = Jsoup.parseBodyFragment(rawHtml);
        document.outputSettings()
                .prettyPrint(false)
                .escapeMode(Entities.EscapeMode.base)
                .charset(StandardCharsets.UTF_8);
        Element body = document.body();
        cleanChildren(body, 0);
        return body.html().trim();
    }

    /**
     * 清洗并校验长度；超限抛出带明确说明的 ContentTooLargeException。
     */
    public static String sanitizeAndValidate(String rawHtml, int maxChars, int maxBytes) {
        if (rawHtml == null) {
            return null;
        }
        int charsLimit = maxChars > 0 ? maxChars : DEFAULT_MAX_CHARS;
        int bytesLimit = maxBytes > 0 ? maxBytes : DEFAULT_MAX_BYTES;
        enforceSize("模型生成的原始正文", rawHtml, charsLimit, bytesLimit);
        String sanitized = sanitize(rawHtml);
        enforceSize("清洗后的正文", sanitized, charsLimit, bytesLimit);
        return sanitized;
    }

    private static void enforceSize(String label, String html, int maxChars, int maxBytes) {
        String value = html == null ? "" : html;
        int chars = value.length();
        int bytes = value.getBytes(StandardCharsets.UTF_8).length;
        if (chars > maxChars || bytes > maxBytes) {
            throw new ContentTooLargeException("正文 HTML 过长：" + label + "为 " + chars + " 字符 / " + bytes
                    + " 字节，超过上限 " + maxChars + " 字符 / " + maxBytes
                    + " 字节。请缩短文章篇幅或调低图片数量后重试。");
        }
    }

    private static void cleanChildren(Element parent, int depth) {
        if (depth > MAX_DEPTH) {
            parent.empty();
            return;
        }
        List<Node> children = new ArrayList<>(parent.childNodes());
        for (Node node : children) {
            if (node instanceof TextNode) {
                continue;
            }
            if (!(node instanceof Element element)) {
                // 注释、DataNode、DOCTYPE、XML 声明等一律移除。
                node.remove();
                continue;
            }
            String tag = element.normalName();
            if (DROP_WITH_CONTENT.contains(tag)) {
                element.remove();
                continue;
            }
            if (!ALLOWED_TAGS.contains(tag)) {
                // 未知标签不保留标签本身，但其子节点仍需逐一清洗后再提升。
                cleanChildren(element, depth + 1);
                for (Node child : new ArrayList<>(element.childNodes())) {
                    element.before(child);
                }
                element.remove();
                continue;
            }
            if ("img".equals(tag)) {
                sanitizeImage(element);
                continue;
            }
            String style = sanitizeStyle(element.attr("style"), TEXT_STYLES);
            element.clearAttributes();
            if (style != null) {
                element.attr("style", style);
            }
            if (VOID_TAGS.contains(tag)) {
                element.empty();
            } else {
                cleanChildren(element, depth + 1);
            }
        }
    }

    private static void sanitizeImage(Element img) {
        String src = sanitizeImageSrc(img.attr("src"));
        if (src == null) {
            img.remove();
            return;
        }
        // alt 只用于无障碍描述：去掉尖括号等可能被安全扫描误判为标签的字符，并限制长度。
        // 主题文本可能进入演示图的 alt；HTML 属性虽已由序列化器转义，仍不保留原始标签形态。
        String alt = img.attr("alt")
                .replace("<", " ")
                .replace(">", " ")
                .replaceAll("\\s+", " ")
                .trim();
        if (alt.length() > 120) {
            alt = alt.substring(0, 120).trim();
        }
        String style = sanitizeStyle(img.attr("style"), IMAGE_STYLES);
        img.clearAttributes();
        img.attr("src", src);
        if (!alt.isBlank()) {
            img.attr("alt", alt);
        }
        if (style != null) {
            img.attr("style", style);
        }
        img.empty();
    }

    private static String sanitizeImageSrc(String rawSrc) {
        if (rawSrc == null) {
            return null;
        }
        String src = rawSrc.trim();
        if (src.isEmpty() || src.length() > MAX_IMAGE_URL_LENGTH) {
            return null;
        }
        if (src.startsWith("/demo/")) {
            return DEMO_IMAGE_PATH.matcher(src).matches() ? src : null;
        }
        try {
            URI uri = new URI(src);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null
                    || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                    || !ALLOWED_IMAGE_HOST.equalsIgnoreCase(host)
                    || uri.getRawUserInfo() != null) {
                return null;
            }
            int port = uri.getPort();
            if (port != -1 && port != 80 && port != 443) {
                return null;
            }
            return uri.toASCIIString();
        } catch (URISyntaxException ex) {
            return null;
        }
    }

    private static String sanitizeStyle(String rawStyle, Map<String, Set<String>> allowed) {
        if (rawStyle == null || rawStyle.isBlank()) {
            return null;
        }
        Map<String, String> kept = new LinkedHashMap<>();
        for (String declaration : rawStyle.split(";")) {
            int colon = declaration.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String property = declaration.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            Set<String> allowedValues = allowed.get(property);
            if (allowedValues == null) {
                continue;
            }
            String value = declaration.substring(colon + 1).trim().toLowerCase(Locale.ROOT);
            if (value.endsWith("!important")) {
                value = value.substring(0, value.length() - "!important".length()).trim();
            }
            if (allowedValues.contains(value)) {
                kept.put(property, value);
            }
        }
        if (kept.isEmpty()) {
            return null;
        }
        StringBuilder builder = new StringBuilder();
        kept.forEach((property, value) -> builder.append(property).append(':').append(value).append(';'));
        return builder.toString();
    }
}
