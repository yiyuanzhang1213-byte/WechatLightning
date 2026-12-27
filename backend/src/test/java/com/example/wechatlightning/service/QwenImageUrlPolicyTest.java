package com.example.wechatlightning.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class QwenImageUrlPolicyTest {

    @Test
    void acceptsTrustedAliyunAndDashscopeHttpsUrls() {
        assertThat(QwenImageUrlPolicy.validate(
                "https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/abc/image.png?Expires=1&Signature=x").getHost())
                .isEqualTo("dashscope-result-bj.oss-cn-beijing.aliyuncs.com");
        assertThat(QwenImageUrlPolicy.validate("https://dashscope.aliyuncs.com/api/v1/x.jpg").getHost())
                .isEqualTo("dashscope.aliyuncs.com");
        assertThat(QwenImageUrlPolicy.validate("https://aliyuncs.com/x.png").getHost()).isEqualTo("aliyuncs.com");
        assertThat(QwenImageUrlPolicy.validate("https://DASHSCOPE.ALIYUNCS.COM/x.png").getHost())
                .isEqualToIgnoringCase("dashscope.aliyuncs.com");
    }

    @Test
    void rejectsHttpAndUntrustedOrLookalikeHosts() {
        String[] rejected = {
                "http://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/a.png",
                "https://evil.example/a.png",
                "https://evilaliyuncs.com/a.png",
                "https://aliyuncs.com.evil.example/a.png",
                "https://evil.example/aliyuncs.com/a.png",
                "https://aliyuncs.com@evil.example/a.png",
                "https://user@dashscope.aliyuncs.com/a.png",
                "https://dashscope.aliyuncs.com:8443/a.png",
                "https://127.0.0.1/a.png",
                "http://169.254.169.254/latest/meta-data/",
                "file:///etc/passwd",
                "//dashscope.aliyuncs.com/a.png",
                "https://dashscope.aliyuncs.com/" + "a".repeat(4100)
        };
        for (String url : rejected) {
            assertThatThrownBy(() -> QwenImageUrlPolicy.validate(url))
                    .as("URL should be rejected: %s", url)
                    .isInstanceOf(ExternalServiceException.class)
                    .hasMessageContaining("Qwen 图片下载");
        }
    }

    @Test
    void rejectsBlankAndMalformedUrls() {
        assertThatThrownBy(() -> QwenImageUrlPolicy.validate(null))
                .isInstanceOf(ExternalServiceException.class);
        assertThatThrownBy(() -> QwenImageUrlPolicy.validate("   "))
                .isInstanceOf(ExternalServiceException.class);
        assertThatThrownBy(() -> QwenImageUrlPolicy.validate("https://dashscope.aliyuncs.com/a b.png"))
                .isInstanceOf(ExternalServiceException.class)
                .hasMessageContaining("不是合法 URI");
    }
}
