package com.example.wechatlightning.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.file.Path;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PlaceholderRendererTest {

    private final QwenService qwenService = mock(QwenService.class);
    private final WechatService wechatService = mock(WechatService.class);
    private final PlaceholderRenderer renderer = new PlaceholderRenderer(new ObjectMapper(), qwenService, wechatService);

    @BeforeEach
    void defaultStub() {
        try {
            when(qwenService.generateImage(anyString())).thenReturn(Path.of("generated.png"));
            when(wechatService.uploadImageForArticle(eq("token"), any(Path.class)))
                    .thenReturn("https://mmbiz.qpic.cn/sz_mmbiz_jpg/demo/0");
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void replacesValidPlaceholderWithUploadedImage() {
        String html = "<p>前文</p>\n{\"image_description\":\"一只猫在窗边晒太阳\"}\n<p>后文</p>";

        String rendered = renderer.renderImages(html, "token");

        assertThat(rendered).contains("<p>前文</p>", "<p>后文</p>");
        assertThat(rendered).contains("<img src=\"https://mmbiz.qpic.cn/sz_mmbiz_jpg/demo/0\"");
        assertThat(rendered).contains("alt=\"一只猫在窗边晒太阳\"");
        assertThat(rendered).doesNotContain("image_description");
        verify(qwenService).generateImage("一只猫在窗边晒太阳");
        verify(wechatService).uploadImageForArticle(eq("token"), any(Path.class));
    }

    @Test
    void replacesMultiplePlaceholdersInOrder() {
        String html = "{\"image_description\":\"第一张\"}<p>x</p>{\"image_description\":\"第二张\"}";

        String rendered = renderer.renderImages(html, "token");

        assertThat(rendered).contains("alt=\"第一张\"", "alt=\"第二张\"", "<p>x</p>");
        assertThat(rendered.indexOf("第一张")).isLessThan(rendered.indexOf("<p>x</p>"));
        verify(qwenService, times(2)).generateImage(anyString());
    }

    @Test
    void escapesDescriptionInAltAttribute() {
        String rendered = renderer.renderImages(
                "{\"image_description\":\"<script>alert(1)</script>\"}", "token");

        assertThat(rendered).contains("alt=\"&lt;script&gt;alert(1)&lt;/script&gt;\"");
        assertThat(rendered).doesNotContain("<script>");
    }

    @Test
    void rejectsPlaceholderWithMissingDescription() {
        assertThatThrownBy(() -> renderer.renderImages("{\"image_url\":\"https://evil.example/x.png\"}", "token"))
                .isInstanceOf(ExternalServiceException.class)
                .hasMessageContaining("无效的图片占位符")
                .hasMessageContaining("image_description");
        verifyNoInteractions(qwenService, wechatService);
    }

    @Test
    void rejectsPlaceholderWithBlankDescription() {
        assertThatThrownBy(() -> renderer.renderImages("{\"image_description\":\"   \"}", "token"))
                .isInstanceOf(ExternalServiceException.class)
                .hasMessageContaining("无效的图片占位符")
                .hasMessageContaining("image_description");
        verifyNoInteractions(qwenService, wechatService);
    }

    @Test
    void rejectsPlaceholderWithUnexpectedExtraFields() {
        assertThatThrownBy(() -> renderer.renderImages(
                "{\"image_description\":\"图\",\"download_url\":\"https://evil.example/x.png\"}", "token"))
                .isInstanceOf(ExternalServiceException.class)
                .hasMessageContaining("只能包含 image_description");
        verifyNoInteractions(qwenService, wechatService);
    }

    @Test
    void rejectsMalformedJsonPlaceholderInsteadOfLeavingRawJson() {
        assertThatThrownBy(() -> renderer.renderImages(
                "<p>x</p>{\"image_description\":\"缺少右花括号\"", "token"))
                .isInstanceOf(ExternalServiceException.class)
                .hasMessageContaining("无法解析的图片占位符");
        assertThatThrownBy(() -> renderer.renderImages("{image_description: \"无引号\"}", "token"))
                .isInstanceOf(ExternalServiceException.class)
                .hasMessageContaining("无效的图片占位符");
        verifyNoInteractions(qwenService, wechatService);
    }

    @Test
    void generationFailurePropagatesWithPlaceholderContext() {
        when(qwenService.generateImage(anyString())).thenThrow(new ExternalServiceException("【Qwen / 生成图片】模拟失败"));

        assertThatThrownBy(() -> renderer.renderImages("{\"image_description\":\"插图\"}", "token"))
                .isInstanceOf(ExternalServiceException.class)
                .hasMessageContaining("配图占位符 #1")
                .hasMessageContaining("生成配图失败")
                .hasMessageContaining("模拟失败");
        verify(wechatService, never()).uploadImageForArticle(anyString(), any());
    }

    @Test
    void uploadFailurePropagatesInsteadOfReturningRawPlaceholder() {
        when(wechatService.uploadImageForArticle(anyString(), any(Path.class)))
                .thenThrow(new ExternalServiceException("【微信公众平台 / 上传正文图片】模拟失败"));

        assertThatThrownBy(() -> renderer.renderImages("{\"image_description\":\"插图\"}", "token"))
                .isInstanceOf(ExternalServiceException.class)
                .hasMessageContaining("上传配图失败")
                .hasMessageContaining("模拟失败");
    }

    @Test
    void leavesNonImageJsonAndPlainBracesUntouched() {
        String html = "<p>示例 { color: red; } 与 {\"foo\":\"bar\"}</p>";

        String rendered = renderer.renderImages(html, "token");

        assertThat(rendered).isEqualTo(html);
        verifyNoInteractions(qwenService, wechatService);
    }

    @Test
    void rejectsMoreThanFiveImagesBeforeGeneratingTheSixth() {
        String placeholder = "{\"image_description\":\"图\"}";
        String html = placeholder.repeat(PlaceholderRenderer.MAX_IMAGE_PLACEHOLDERS + 1);

        assertThatThrownBy(() -> renderer.renderImages(html, "token"))
                .isInstanceOf(ExternalServiceException.class)
                .hasMessageContaining("超过上限");
        verify(qwenService, times(PlaceholderRenderer.MAX_IMAGE_PLACEHOLDERS)).generateImage(anyString());
        verify(wechatService, times(PlaceholderRenderer.MAX_IMAGE_PLACEHOLDERS)).uploadImageForArticle(anyString(), any());
    }

    @Test
    void returnsEmptyInputAsIs() {
        assertThat(renderer.renderImages(null, "token")).isNull();
        assertThat(renderer.renderImages("  ", "token")).isEqualTo("  ");
    }
}
