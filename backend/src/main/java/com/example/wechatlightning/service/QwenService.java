package com.example.wechatlightning.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;

import com.example.wechatlightning.config.DashscopeProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Service
public class QwenService {

    private static final Set<String> ASYNC_IMAGE_MODELS = Set.of("qwen-image", "qwen-image-plus");
    /** 单张生成图片下载的体积上限，防止被超大响应耗尽内存/磁盘。 */
    private static final int MAX_IMAGE_BYTES = 20 * 1024 * 1024;
    private static final int MAX_ERROR_BYTES = 64 * 1024;

    private final DashscopeProperties properties;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final FileStorageService fileStorageService;
    private final HttpLogService httpLogService;

    public QwenService(
            DashscopeProperties properties,
            @Qualifier("qwenRestClient") RestClient qwenRestClient,
            ObjectMapper objectMapper,
            FileStorageService fileStorageService,
            HttpLogService httpLogService) {
        this.properties = properties;
        this.restClient = qwenRestClient;
        this.objectMapper = objectMapper;
        this.fileStorageService = fileStorageService;
        this.httpLogService = httpLogService;
    }

    public String generateArticleHtml(String topic) {
        String url = properties.resolvedBaseUrl() + "/compatible-mode/v1/chat/completions";
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("model", properties.resolvedTextModel());
        payload.put("temperature", 0.7);

        ArrayNode messages = payload.putArray("messages");
        messages.addObject()
                .put("role", "system")
                .put("content", "你是一个擅长写中文公众号内容和设计配图提示词的助手。");
        messages.addObject()
                .put("role", "user")
                .put("content", articlePrompt(topic));

        JsonNode response = postJson("qwen_chat_response", "生成正文", url, payload, false);
        return normalizeMessageContent(response);
    }

    public Path generateImage(String description) {
        if (ASYNC_IMAGE_MODELS.contains(properties.resolvedImageModel())) {
            return generateImageAsync(description);
        }
        return generateImageSync(description);
    }

    private Path generateImageSync(String description) {
        String url = properties.resolvedBaseUrl() + "/api/v1/services/aigc/multimodal-generation/generation";
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("model", properties.resolvedImageModel());

        ArrayNode messages = payload.putObject("input").putArray("messages");
        ArrayNode content = messages.addObject().put("role", "user").putArray("content");
        content.addObject().put("text", description);

        ObjectNode parameters = payload.putObject("parameters");
        parameters.put("size", properties.resolvedImageSize());
        parameters.put("prompt_extend", true);
        parameters.put("watermark", false);

        JsonNode response = postJson("qwen_image_sync_response", "生成图片", url, payload, false);

        String imageUrl = extractSyncImageUrl(response);
        return downloadImage(imageUrl, description);
    }

    private Path generateImageAsync(String description) {
        String url = properties.resolvedBaseUrl() + "/api/v1/services/aigc/text2image/image-synthesis";
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("model", properties.resolvedImageModel());
        payload.putObject("input").put("prompt", description);

        ObjectNode parameters = payload.putObject("parameters");
        parameters.put("size", properties.resolvedImageSize());
        parameters.put("n", 1);

        JsonNode response = postJson("qwen_image_async_request_response", "创建图片任务", url, payload, true);

        String taskId = textAt(response, "/output/task_id");
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalStateException("Qwen image task id is missing: " + response);
        }

        JsonNode taskResult = pollImageTask(taskId);
        String imageUrl = extractFirstImageUrl(taskResult);
        return downloadImage(imageUrl, description);
    }

    private JsonNode pollImageTask(String taskId) {
        String url = properties.resolvedBaseUrl() + "/api/v1/tasks/" + taskId;
        Instant deadline = Instant.now().plus(properties.resolvedImagePollTimeout());

        while (Instant.now().isBefore(deadline)) {
            JsonNode response = getJson("qwen_image_task_response", "查询图片任务", url);

            String status = textAt(response, "/output/task_status");
            if ("SUCCEEDED".equals(status)) {
                httpLogService.save("qwen_image_task_succeeded", url, "GET", null, response);
                return response;
            }
            if ("FAILED".equals(status) || "CANCELED".equals(status)) {
                throw ExternalServiceErrors.qwenTaskFailed("查询图片任务", response);
            }
            sleep(properties.resolvedImagePollInterval());
        }

        throw new ExternalServiceException("【Qwen / 查询图片任务】图片生成超时：task_id=" + taskId
                + "。请稍后重试，或调大 QWEN_IMAGE_POLL_TIMEOUT。");
    }

    private Path downloadImage(String imageUrl, String prompt) {
        // 先校验域名/协议，再发起请求；不可信的 imageUrl 不会产生任何网络访问。
        URI source = QwenImageUrlPolicy.validate(imageUrl);
        byte[] bytes;
        try {
            bytes = restClient.get()
                    .uri(source)
                    .exchange((request, response) -> {
                        HttpStatusCode status = response.getStatusCode();
                        if (!status.is2xxSuccessful()) {
                            byte[] errorBody = readLimited(response.getBody(), MAX_ERROR_BYTES);
                            String detail = new String(errorBody, StandardCharsets.UTF_8);
                            httpLogService.save("qwen_image_download_error", imageUrl, "GET", null,
                                    "HTTP " + status.value() + "\n" + detail);
                            throw new ExternalServiceException("【Qwen 图片下载 / OSS 临时链接】下载失败：HTTP "
                                    + status.value() + "，请重新生成。");
                        }
                        return readLimited(response.getBody(), MAX_IMAGE_BYTES);
                    });
        } catch (ResourceAccessException ex) {
            httpLogService.save("qwen_image_download_io_error", imageUrl, "GET", null, ex.getMessage());
            throw ExternalServiceErrors.qwenIo("下载 OSS 临时图片", ex);
        } catch (ExternalServiceException ex) {
            throw ex;
        } catch (RestClientException ex) {
            throw new ExternalServiceException("【Qwen 图片下载 / OSS 临时链接】下载失败：" + ex.getMessage(), ex);
        }
        if (bytes == null || bytes.length == 0) {
            throw new ExternalServiceException("【Qwen 图片下载 / OSS 临时链接】下载到的图片为空，请重新生成。");
        }
        if (ImageTypeDetector.detect(bytes) == null) {
            throw new ExternalServiceException(
                    "【Qwen 图片下载】返回内容不是受支持的图片（仅 JPEG/PNG/GIF/WebP），已拒绝保存。");
        }
        return fileStorageService.storeGeneratedImage(imageUrl, prompt, bytes);
    }

    /**
     * 流式读取并在超过上限时立即中止，避免将任意大的响应整体缓冲进内存。
     */
    private byte[] readLimited(InputStream input, int maxBytes) throws IOException {
        if (input == null) {
            return new byte[0];
        }
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = stream.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new ExternalServiceException("【Qwen 图片下载】响应内容超过 "
                            + (maxBytes / (1024 * 1024)) + "MB 上限，已中止下载。");
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    private JsonNode postJson(String operation, String stage, String url, ObjectNode payload, boolean asyncImage) {
        try {
            JsonNode response = restClient.post()
                    .uri(url)
                    .headers(headers -> applyJsonAuthHeaders(headers, asyncImage))
                    .body(payload)
                    .retrieve()
                    .body(JsonNode.class);
            httpLogService.save(operation, url, "POST", payload, response);
            ExternalServiceErrors.throwIfDashscopeError(stage, response);
            return response;
        } catch (RestClientResponseException ex) {
            httpLogService.save(operation + "_error", url, "POST", payload, ex.getResponseBodyAsString());
            throw ExternalServiceErrors.qwenHttp(stage, ex, objectMapper);
        } catch (ResourceAccessException ex) {
            httpLogService.save(operation + "_io_error", url, "POST", payload, ex.getMessage());
            throw ExternalServiceErrors.qwenIo(stage, ex);
        }
    }

    private JsonNode getJson(String operation, String stage, String url) {
        try {
            JsonNode response = restClient.get()
                    .uri(url)
                    .headers(headers -> applyJsonAuthHeaders(headers, false))
                    .retrieve()
                    .body(JsonNode.class);
            httpLogService.save(operation, url, "GET", null, response);
            ExternalServiceErrors.throwIfDashscopeError(stage, response);
            return response;
        } catch (RestClientResponseException ex) {
            httpLogService.save(operation + "_error", url, "GET", null, ex.getResponseBodyAsString());
            throw ExternalServiceErrors.qwenHttp(stage, ex, objectMapper);
        } catch (ResourceAccessException ex) {
            httpLogService.save(operation + "_io_error", url, "GET", null, ex.getMessage());
            throw ExternalServiceErrors.qwenIo(stage, ex);
        }
    }

    private void applyJsonAuthHeaders(HttpHeaders headers, boolean asyncImage) {
        String apiKey = requireApiKey();
        headers.setBearerAuth(apiKey);
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (asyncImage) {
            headers.set("X-DashScope-Async", "enable");
        }
    }

    private String requireApiKey() {
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            throw new ExternalServiceException("【Qwen / 配置】DASHSCOPE_API_KEY 未配置，请在 .env 中填写 DashScope API Key。");
        }
        return properties.apiKey().trim();
    }

    private String articlePrompt(String topic) {
        return """
                你是一名微信公众号写作助手。请围绕主题《%s》输出一篇适合公众号草稿箱的 HTML 正文，要求：
                1. 只输出 HTML，不要使用 Markdown 代码块。
                2. 第一行必须是 <h1>%s</h1>，不要改写标题。
                3. 全文必须紧扣主题，不能扩展成其他无关主题。
                4. 正文约 800 个中文汉字，不含 HTML 标签和图片描述；不要写得过短。
                5. 文章结构必须清晰：第一段介绍主题背景和现实意义；中间使用 2 到 3 个 <h2> 小标题展开关键阶段、现状、趋势或挑战；最后一段做总结和展望。
                6. 每个正文段落都使用 <p style="text-indent:2em;">...</p>，实现段首空两格；不要用空格字符硬凑缩进。
                7. 正文使用 <p>、<h2>、<strong> 等常见 HTML 标签，不要加入外层 <html>、<head>、<body>。
                8. 在中间段落之间按需要插入 1 到 2 个图片占位符，格式必须严格为 {"image_description":"这里写图片描述"}，占位符单独成行，不要放在第一段之前或最后总结之后。
                9. 图片描述要具体，并且服务于主题，适合中文文生图模型理解。
                10. 不要输出任何解释、前言或结尾说明。
                """.formatted(topic, topic).trim();
    }

    private String normalizeMessageContent(JsonNode response) {
        JsonNode content = response.at("/choices/0/message/content");
        if (content.isTextual()) {
            return content.asText().trim();
        }
        if (content.isArray()) {
            StringBuilder builder = new StringBuilder();
            for (JsonNode item : content) {
                if ("text".equals(item.path("type").asText())) {
                    builder.append(item.path("text").asText()).append('\n');
                }
            }
            return builder.toString().trim();
        }
        throw ExternalServiceErrors.qwenUnexpectedResponse("生成正文", "choices[0].message.content", response);
    }

    private String extractSyncImageUrl(JsonNode response) {
        JsonNode choices = response.at("/output/choices");
        if (choices.isArray()) {
            for (JsonNode choice : choices) {
                JsonNode content = choice.at("/message/content");
                if (content.isArray()) {
                    for (JsonNode item : content) {
                        String image = item.path("image").asText(null);
                        if (image != null && !image.isBlank()) {
                            return image;
                        }
                    }
                }
            }
        }
        throw ExternalServiceErrors.qwenUnexpectedResponse("生成图片", "output.choices[].message.content[].image", response);
    }

    private String extractFirstImageUrl(JsonNode taskResult) {
        for (String pointer : new String[] {"/output/results", "/output/output_images"}) {
            JsonNode results = taskResult.at(pointer);
            if (results.isArray()) {
                for (JsonNode item : results) {
                    String imageUrl = item.path("url").asText(null);
                    if (imageUrl == null) {
                        imageUrl = item.path("image_url").asText(null);
                    }
                    if (imageUrl != null && !imageUrl.isBlank()) {
                        return imageUrl;
                    }
                }
            }
        }
        throw ExternalServiceErrors.qwenUnexpectedResponse("查询图片任务", "output.results[].url", taskResult);
    }

    private String textAt(JsonNode node, String pointer) {
        JsonNode value = node.at(pointer);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ExternalServiceException("【Qwen / 查询图片任务】轮询图片任务被中断，请重试。", ex);
        }
    }
}
