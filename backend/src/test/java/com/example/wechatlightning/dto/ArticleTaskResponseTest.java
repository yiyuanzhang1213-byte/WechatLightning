package com.example.wechatlightning.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.wechatlightning.domain.ArticleStatus;
import com.example.wechatlightning.domain.ArticleTask;

import org.junit.jupiter.api.Test;

class ArticleTaskResponseTest {

    @Test
    void summarizesLegacyOssSignatureErrors() {
        ArticleTask task = new ArticleTask();
        task.setTopic("AI");
        task.setStatus(ArticleStatus.FAILED);
        task.setErrorMessage("""
                403 Forbidden: "<?xml version="1.0" encoding="UTF-8"?>
                <Error><Code>SignatureDoesNotMatch</Code><OSSAccessKeyId>secret</OSSAccessKeyId></Error>"
                """);

        ArticleTaskResponse response = ArticleTaskResponse.from(task);

        assertThat(response.errorMessage())
                .contains("Qwen")
                .doesNotContain("<?xml")
                .doesNotContain("secret");
    }

    @Test
    void summarizesLegacyWechatNoHeaderIoErrors() {
        ArticleTask task = new ArticleTask();
        task.setTopic("AI");
        task.setStatus(ArticleStatus.FAILED);
        task.setErrorMessage("""
                I/O error on POST request for "https://api.weixin.qq.com/cgi-bin/material/add_material":
                HTTP/1.1 header parser received no bytes
                """);

        ArticleTaskResponse response = ArticleTaskResponse.from(task);

        assertThat(response.errorMessage())
                .contains("api.weixin.qq.com")
                .doesNotContain("I/O error on POST");
    }

    @Test
    void doesNotTreatWechatIoSuggestionAsWhitelistError() {
        ArticleTask task = new ArticleTask();
        task.setTopic("AI");
        task.setStatus(ArticleStatus.FAILED);
        task.setErrorMessage("""
                【微信公众平台 / 上传封面素材】网络 I/O 异常：Error writing request body to server。
                请检查当前出口网络是否能直连 api.weixin.qq.com；如果后续返回 errcode=40164，才是公众号 IP 白名单问题。
                """);

        ArticleTaskResponse response = ArticleTaskResponse.from(task);

        assertThat(response.errorMessage())
                .contains("网络连接异常")
                .doesNotContain("IP 白名单限制");
    }


    @Test
    void summarizesLegacyWechatHttp412Errors() {
        ArticleTask task = new ArticleTask();
        task.setTopic("AI");
        task.setStatus(ArticleStatus.FAILED);
        task.setErrorMessage("【微信公众平台 / 上传封面素材】请求失败：HTTP 412。");

        ArticleTaskResponse response = ArticleTaskResponse.from(task);

        assertThat(response.errorMessage())
                .contains("HTTP 412")
                .doesNotContain("请求失败");
    }

    @Test
    void keepsWechatInvalidIpInWhitelistErrors() {
        ArticleTask task = new ArticleTask();
        task.setTopic("AI");
        task.setStatus(ArticleStatus.FAILED);
        task.setErrorMessage("""
                【微信公众平台 / 上传封面素材】IP 白名单限制：错误码=40164，
                详情=invalid ip 38.182.101.80, not in whitelist
                """);

        ArticleTaskResponse response = ArticleTaskResponse.from(task);

        assertThat(response.errorMessage()).contains("38.182.101.80");
    }

    @Test
    void sanitizesLegacyStoredHtmlInResponses() {
        ArticleTask task = new ArticleTask();
        task.setTopic("AI");
        task.setStatus(ArticleStatus.SAVED);
        task.setGenerationMode(com.example.wechatlightning.domain.GenerationMode.LIVE);
        task.setContentHtml("""
                <p onclick="steal()">hello</p>
                <script>alert(1)</script>
                <img src="https://evil.example/x.png" onerror="alert(2)">
                <img src="https://mmbiz.qpic.cn/sz_mmbiz_jpg/demo/0">
                """);

        ArticleTaskResponse response = ArticleTaskResponse.from(task);

        assertThat(response.contentHtml()).doesNotContain("script", "onclick", "onerror", "evil.example");
        assertThat(response.contentPreviewHtml()).doesNotContain("script", "onclick", "onerror", "evil.example");
        assertThat(response.contentHtml()).contains("<p>hello</p>", "https://mmbiz.qpic.cn/sz_mmbiz_jpg/demo/0");
    }

    @Test
    void progressComesFromPersistedStatusOnly() {
        ArticleTask task = new ArticleTask();
        task.setTopic("AI");
        task.setStatus(ArticleStatus.PENDING);
        assertThat(ArticleTaskResponse.from(task).progress()).isEqualTo(10);
        task.setStatus(ArticleStatus.GENERATING);
        assertThat(ArticleTaskResponse.from(task).progress()).isEqualTo(40);
        task.setStatus(ArticleStatus.UPLOADING);
        assertThat(ArticleTaskResponse.from(task).progress()).isEqualTo(75);
        task.setStatus(ArticleStatus.SAVED);
        assertThat(ArticleTaskResponse.from(task).progress()).isEqualTo(100);
        task.setStatus(ArticleStatus.FAILED);
        assertThat(ArticleTaskResponse.from(task).progress()).isZero();
    }

    @Test
    void exposesDemoIdentifiersWithoutFakingWechatMediaIds() {
        ArticleTask task = new ArticleTask();
        task.setTopic("AI");
        task.setStatus(ArticleStatus.SAVED);
        task.setGenerationMode(com.example.wechatlightning.domain.GenerationMode.DEMO);
        task.setLocalDraftId("DEMO-000123");

        ArticleTaskResponse response = ArticleTaskResponse.from(task);

        assertThat(response.generationMode()).isEqualTo(com.example.wechatlightning.domain.GenerationMode.DEMO);
        assertThat(response.localDraftId()).isEqualTo("DEMO-000123");
        assertThat(response.thumbMediaId()).isNull();
        assertThat(response.draftMediaId()).isNull();
        assertThat(response.progress()).isEqualTo(100);
    }

    @Test
    void rewritesWechatImagesOnlyForLocalPreview() {
        ArticleTask task = new ArticleTask();
        task.setTopic("AI");
        task.setStatus(ArticleStatus.SAVED);
        task.setContentHtml("""
                <p>hello</p>
                <img src="http://mmbiz.qpic.cn/sz_mmbiz_jpg/demo/0?from=appmsg" alt="demo" />
                """);

        ArticleTaskResponse response = ArticleTaskResponse.from(task);

        assertThat(response.contentHtml()).contains("http://mmbiz.qpic.cn/sz_mmbiz_jpg/demo/0?from=appmsg");
        assertThat(response.contentPreviewHtml())
                .contains("/api/image-proxy?url=")
                .doesNotContain("src=\"http://mmbiz.qpic.cn");
    }
}
