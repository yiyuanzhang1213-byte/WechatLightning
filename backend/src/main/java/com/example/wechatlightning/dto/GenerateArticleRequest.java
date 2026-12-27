package com.example.wechatlightning.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public class GenerateArticleRequest {

    @NotBlank(message = "文章主题不能为空")
    @Size(max = 255, message = "文章主题不能超过 255 个字符")
    private String topic;

    @Size(max = 160, message = "摘要不能超过 160 个字符")
    private String digest;

    /**
     * 可选幂等键（UUID）。相同 key + 相同 topic/digest 的并发或重复请求只会创建并执行一个任务。
     */
    @Pattern(
            regexp = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
            message = "必须是 UUID 格式（8-4-4-4-12 的十六进制）")
    private String requestId;

    public String getTopic() {
        return topic;
    }

    public void setTopic(String topic) {
        this.topic = topic;
    }

    public String getDigest() {
        return digest;
    }

    public void setDigest(String digest) {
        this.digest = digest;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }
}
