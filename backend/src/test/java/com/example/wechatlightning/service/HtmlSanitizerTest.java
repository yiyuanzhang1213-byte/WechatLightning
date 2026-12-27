package com.example.wechatlightning.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.wechatlightning.exception.ContentTooLargeException;

import org.junit.jupiter.api.Test;

class HtmlSanitizerTest {

    @Test
    void removesScriptTagsWithTheirContent() {
        String cleaned = HtmlSanitizer.sanitize("<p>before</p><script>alert('xss')</script><p>after</p>");

        assertThat(cleaned).contains("<p>before</p>", "<p>after</p>");
        assertThat(cleaned).doesNotContain("script", "alert");
    }

    @Test
    void removesEventHandlersFromImagesButKeepsTrustedImage() {
        String cleaned = HtmlSanitizer.sanitize(
                "<img src=\"https://mmbiz.qpic.cn/demo/a.jpg\" onerror=\"alert(1)\" onload=\"x()\" alt=\"图\">");

        assertThat(cleaned).contains("<img", "https://mmbiz.qpic.cn/demo/a.jpg");
        assertThat(cleaned).doesNotContain("onerror", "onload", "alert");
    }

    @Test
    void dropsSvgOnloadPayloads() {
        String cleaned = HtmlSanitizer.sanitize(
                "<svg onload=\"alert(1)\"><circle r=\"10\" /></svg><p>safe</p><svg><script>alert(2)</script></svg>");

        assertThat(cleaned).isEqualTo("<p>safe</p>");
        assertThat(cleaned).doesNotContain("svg", "onload", "script");
    }

    @Test
    void unwrapsJavascriptLinksAndDropsTheirHref() {
        String cleaned = HtmlSanitizer.sanitize("<p><a href=\"javascript:alert(1)\">click me</a></p>");

        assertThat(cleaned).isEqualTo("<p>click me</p>");
        assertThat(cleaned).doesNotContain("javascript", "href", "<a");
    }

    @Test
    void dropsIframesObjectsEmbedsAndStyleTags() {
        String raw = """
                <p>ok</p>
                <iframe src="https://evil.example/frame"></iframe>
                <object data="https://evil.example/x.swf"><param name="a" value="b"></object>
                <embed src="https://evil.example/y.swf">
                <style>p { background: url(javascript:alert(1)); }</style>
                <p>tail</p>
                """;

        String cleaned = HtmlSanitizer.sanitize(raw);

        assertThat(cleaned).contains("<p>ok</p>", "<p>tail</p>");
        assertThat(cleaned).doesNotContain("iframe", "object", "embed", "style", "javascript", "evil.example");
    }

    @Test
    void keepsSafeWechatFormattingAndTrustedImages() {
        String raw = """
                <h1>标题</h1>
                <p style="text-indent:2em;">第一段 <strong>加粗</strong> <em>斜体</em><br />换行</p>
                <h2>小标题</h2>
                <ul><li>一</li><li>二</li></ul>
                <ol><li>三</li></ol>
                <blockquote><p>引用</p></blockquote>
                <section><span>分区</span></section>
                <img src="https://mmbiz.qpic.cn/sz_mmbiz_jpg/abc/0?from=appmsg" alt="配图" style="max-width:100%;height:auto;" />
                <hr />
                """;

        String cleaned = HtmlSanitizer.sanitize(raw);

        assertThat(cleaned).contains(
                "<h1>标题</h1>",
                "<p style=\"text-indent:2em;\">",
                "<strong>加粗</strong>",
                "<em>斜体</em>",
                "<ul>",
                "<ol>",
                "<blockquote>",
                "<section>",
                "<hr>",
                "https://mmbiz.qpic.cn/sz_mmbiz_jpg/abc/0?from=appmsg",
                "alt=\"配图\"",
                "style=\"max-width:100%;height:auto;\"");
    }

    @Test
    void allowsOnlyLocalDemoImagesUnderDemoDirectory() {
        String cleaned = HtmlSanitizer.sanitize("""
                <img src="/demo/cover.svg" alt="a">
                <img src="/demo/chart-01.png" alt="b">
                <img src="/demo/../secret.svg" alt="c">
                <img src="/demo/sub/cover.svg" alt="d">
                <img src="//evil.example/demo/cover.svg" alt="e">
                <img src="https://evil.example/demo/cover.svg" alt="f">
                <img src="/demo/cover.svg?x=1" alt="g">
                """);

        assertThat(cleaned).contains("src=\"/demo/cover.svg\"", "src=\"/demo/chart-01.png\"");
        assertThat(cleaned).doesNotContain("secret", "sub/cover", "evil.example", "?x=1");
    }

    @Test
    void removesUntrustedOrTrickyImageHosts() {
        String cleaned = HtmlSanitizer.sanitize("""
                <img src="https://evil.example/a.jpg">
                <img src="https://mmbiz.qpic.cn.evil.example/a.jpg">
                <img src="https://mmbiz.qpic.cn@evil.example/a.jpg">
                <img src="http://mmbiz.qpic.cn:8080/a.jpg">
                <img src="https://mmbiz.qpic.cn/a.jpg">
                <img src="data:image/svg+xml;base64,PHN2Zy8+">
                <img src="javascript:alert(1)">
                <img src="http://mmbiz.qpic.cn/b.jpg">
                """);

        assertThat(cleaned).contains("https://mmbiz.qpic.cn/a.jpg", "http://mmbiz.qpic.cn/b.jpg");
        assertThat(cleaned).doesNotContain("evil.example", "8080", "data:", "javascript", "PHN2Zy");
    }

    @Test
    void keepsOnlyControlledStyleDeclarations() {
        String cleaned = HtmlSanitizer.sanitize("""
                <p style="text-indent: 2em; background:url(javascript:alert(1)); color:red; position:fixed">x</p>
                <p style="text-align:center; text-indent:4em;">y</p>
                <span style="font-size:999px; text-align:right">z</span>
                """);

        assertThat(cleaned).contains("<p style=\"text-indent:2em;\">x</p>");
        assertThat(cleaned).contains("<p style=\"text-align:center;\">y</p>");
        assertThat(cleaned).contains("<span style=\"text-align:right;\">z</span>");
        assertThat(cleaned).doesNotContain("background", "javascript", "color", "position", "font-size", "4em");
    }

    @Test
    void stripsUnknownAttributesAndComments() {
        String cleaned = HtmlSanitizer.sanitize(
                "<!-- comment --><p id=\"x\" class=\"y\" data-x=\"1\" onclick=\"steal()\">text</p><div class=\"wrap\">inner</div>");

        assertThat(cleaned).isEqualTo("<p>text</p>inner");
        assertThat(cleaned).doesNotContain("id=", "class=", "data-x", "onclick", "comment", "<div");
    }

    @Test
    void escapesTextAndBlocksCommonMutationXssPayloads() {
        String raw = """
                <p>1 &lt; 2 &amp; 3</p>
                <noscript><p title="</noscript><img src=x onerror=alert(1)>">x</p></noscript>
                <math><mtext><table><mglyph><style><img src=x onerror=alert(2)>
                <p>literal &lt;script&gt;alert(3)&lt;/script&gt;</p>
                """;

        String cleaned = HtmlSanitizer.sanitize(raw);

        assertThat(cleaned).doesNotContain("<script", "onerror", "<img src=\"x\"", "<svg", "<math", "<noscript");
        // 单独验证：被转义的 script 文本仍作为普通文本保留，且不会变成可执行标签。
        String escapedText = HtmlSanitizer.sanitize(
                "<p>literal &lt;script&gt;alert(3)&lt;/script&gt;</p>");
        assertThat(escapedText).contains("&lt;script&gt;alert(3)&lt;/script&gt;");
        assertThat(escapedText).doesNotContain("<script");
    }

    @Test
    void handlesNullAndBlankInput() {
        assertThat(HtmlSanitizer.sanitize(null)).isNull();
        assertThat(HtmlSanitizer.sanitize("   ")).isEqualTo("   ");
    }

    @Test
    void sanitizeAndValidateAcceptsContentWithinLimits() {
        String cleaned = HtmlSanitizer.sanitizeAndValidate(
                "<p>" + "a".repeat(100) + "</p><script>alert(1)</script>", 1000, 10_000);

        assertThat(cleaned).isEqualTo("<p>" + "a".repeat(100) + "</p>");
    }

    @Test
    void stripsTagLikeMarkupFromImageAltTextSoTopicEchoesCannotLookLikeRawHtml() {
        String cleaned = HtmlSanitizer.sanitize(
                "<img src=\"/demo/cover.svg\" alt=\"<script>alert(1)</script><img src=x onerror=alert(2)>\">");

        assertThat(cleaned).startsWith("<img src=\"/demo/cover.svg\"");
        assertThat(cleaned).doesNotContain("<script", "<img src=x");
        assertThat(cleaned).contains("alt=\"script alert(1) /script img src=x onerror=alert(2)\"");
    }

    @Test
    void sanitizeAndValidateRejectsContentOverCharacterLimitWithClearError() {
        String oversized = "<p>" + "a".repeat(1001) + "</p>";

        assertThatThrownBy(() -> HtmlSanitizer.sanitizeAndValidate(oversized, 1000, 10_000))
                .isInstanceOf(ContentTooLargeException.class)
                .hasMessageContaining("正文 HTML 过长")
                .hasMessageContaining("上限 1000 字符")
                .hasMessageContaining("超过");
    }

    @Test
    void sanitizeAndValidateRejectsContentOverByteLimit() {
        String oversized = "<p>" + "中".repeat(400) + "</p>"; // 1200+ UTF-8 bytes

        assertThatThrownBy(() -> HtmlSanitizer.sanitizeAndValidate(oversized, 100_000, 1000))
                .isInstanceOf(ContentTooLargeException.class)
                .hasMessageContaining("上限 100000 字符 / 1000 字节");
    }
}
