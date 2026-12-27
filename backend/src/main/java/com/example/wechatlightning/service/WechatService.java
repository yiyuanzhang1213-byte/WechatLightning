package com.example.wechatlightning.service;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import javax.imageio.ImageIO;

import com.example.wechatlightning.config.WechatProperties;
import com.example.wechatlightning.dto.WechatApiCheckResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Service
public class WechatService {

    private static final String TOKEN_CACHE_KEY_PREFIX = "wechat:access_token";
    private static final String UPLOAD_CHECK_CACHE_KEY_PREFIX = "wechat:upload_check";

    private final WechatProperties properties;
    private final RestClient restClient;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final HttpLogService httpLogService;
    private final WechatImageService wechatImageService;
    /** Redis 不可用时的进程内兜底缓存，以及换取 token 的单飞锁。 */
    private final Map<String, CachedToken> localTokenCache = new ConcurrentHashMap<>();
    private final Object tokenFetchLock = new Object();

    public WechatService(
            WechatProperties properties,
            RestClient.Builder restClientBuilder,
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            HttpLogService httpLogService,
            WechatImageService wechatImageService) {
        this.properties = properties;
        this.restClient = restClientBuilder.build();
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.httpLogService = httpLogService;
        this.wechatImageService = wechatImageService;
    }

    public String getAccessToken() {
        String cacheKey = tokenCacheKey();
        CachedToken local = localTokenCache.get(cacheKey);
        if (local != null && local.expiresAt().isAfter(Instant.now())) {
            return local.value();
        }

        String cached = readCachedToken();
        if (cached != null) {
            return cached;
        }

        // 单飞：同一实例内并发任务只允许一个线程真正去微信换取 access_token。
        synchronized (tokenFetchLock) {
            local = localTokenCache.get(cacheKey);
            if (local != null && local.expiresAt().isAfter(Instant.now())) {
                return local.value();
            }
            cached = readCachedToken();
            if (cached != null) {
                return cached;
            }

            requireWechatCredentials();
            String url = "https://api.weixin.qq.com/cgi-bin/token?grant_type=client_credential&appid="
                    + properties.appId().trim()
                    + "&secret="
                    + properties.secret().trim();

            JsonNode response;
            try {
                String responseBody = restClient.get()
                        .uri(url)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_PLAIN, MediaType.ALL)
                        .retrieve()
                        .body(String.class);
                httpLogService.save("wechat_access_token_response", url, "GET", null, responseBody);
                response = parseWechatJson("获取 access_token", responseBody);
                ExternalServiceErrors.throwIfWechatError("获取 access_token", response);
            } catch (RestClientResponseException ex) {
                httpLogService.save("wechat_access_token_response_error", url, "GET", null, responseBodyForLog(ex));
                throw ExternalServiceErrors.wechatHttp("获取 access_token", ex, objectMapper);
            } catch (ResourceAccessException ex) {
                httpLogService.save("wechat_access_token_response_io_error", url, "GET", null, ex.getMessage());
                throw ExternalServiceErrors.wechatIo("获取 access_token", ex);
            }

            String accessToken = response.path("access_token").asText(null);
            if (accessToken == null || accessToken.isBlank()) {
                throw ExternalServiceErrors.wechatUnexpectedResponse("获取 access_token", "access_token", response);
            }

            int expiresIn = response.path("expires_in").asInt(7200);
            int ttlSeconds = Math.max(60, expiresIn - 300);
            writeCachedToken(accessToken, ttlSeconds);
            // 即使 Redis 不可用，本实例仍可用进程内缓存继续工作，避免缓存故障放大为业务失败。
            localTokenCache.put(cacheKey, new CachedToken(accessToken, Instant.now().plusSeconds(ttlSeconds)));
            return accessToken;
        }
    }

    private record CachedToken(String value, Instant expiresAt) {
    }

    public void verifyApiAccess(String accessToken) {
        JsonNode response = getWechatJson(
                "wechat_api_access_check_response",
                "校验素材接口 IP 白名单",
                "https://api.weixin.qq.com/cgi-bin/material/get_materialcount?access_token=" + accessToken);
        if (!response.has("image_count") && !response.has("voice_count")
                && !response.has("video_count") && !response.has("news_count")) {
            throw ExternalServiceErrors.wechatUnexpectedResponse("校验素材接口 IP 白名单", "material counts", response);
        }
        verifyMaterialUploadAccess(accessToken);
    }

    public WechatApiCheckResponse checkApiAccess() {
        try {
            verifyApiAccess(getAccessToken());
            return new WechatApiCheckResponse(true, "微信素材接口和上传网关检查通过，当前后端出口 IP 已被该公众号接受。",
                    Instant.now(), "LIVE", true);
        } catch (Exception ex) {
            return new WechatApiCheckResponse(false, ex.getMessage() == null ? "微信 API 检查失败" : ex.getMessage(),
                    Instant.now(), "LIVE", true);
        }
    }

    public String uploadImageForArticle(String accessToken, Path imagePath) {
        String url = "https://api.weixin.qq.com/cgi-bin/media/uploadimg?access_token=" + accessToken;
        Path preparedImage = wechatImageService.prepareArticleImage(imagePath);
        JsonNode response = postMultipart("wechat_upload_image_response", "上传正文图片", url, preparedImage);

        String imageUrl = response.path("url").asText(null);
        if (imageUrl == null || imageUrl.isBlank()) {
            throw ExternalServiceErrors.wechatUnexpectedResponse("上传正文图片", "url", response);
        }
        return imageUrl;
    }

    public PermanentMaterial uploadPermanentMaterial(String accessToken, Path imagePath) {
        String url = "https://api.weixin.qq.com/cgi-bin/material/add_material?access_token=" + accessToken + "&type=image";
        Path preparedImage = wechatImageService.prepareCoverMaterial(imagePath);
        JsonNode response = postMultipart("wechat_upload_permanent_material_response", "上传封面素材", url, preparedImage);

        String mediaId = response.path("media_id").asText(null);
        if (mediaId == null || mediaId.isBlank()) {
            throw ExternalServiceErrors.wechatUnexpectedResponse("上传封面素材", "media_id", response);
        }
        return new PermanentMaterial(mediaId, response.path("url").asText(null));
    }

    public String saveDraftWithCover(String accessToken, String title, String content, String thumbMediaId, String digest) {
        String url = "https://api.weixin.qq.com/cgi-bin/draft/add?access_token=" + accessToken;
        Map<String, Object> article = Map.of(
                "title", title,
                "thumb_media_id", thumbMediaId,
                "author", "",
                "digest", digest == null ? "" : digest.substring(0, Math.min(digest.length(), 120)),
                "show_cover_pic", 1,
                "content", content,
                "content_source_url", "");
        Map<String, Object> payload = Map.of("articles", new Object[] {article});
        byte[] payloadBytes = jsonBody("保存草稿", payload);

        JsonNode response;
        try {
            String responseBody = restClient.post()
                    .uri(url)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_PLAIN, MediaType.ALL)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payloadBytes)
                    .retrieve()
                    .body(String.class);
            httpLogService.save("wechat_save_draft_response", url, "POST", payload, responseBody);
            response = parseWechatJson("保存草稿", responseBody);
            ExternalServiceErrors.throwIfWechatError("保存草稿", response);
        } catch (RestClientResponseException ex) {
            httpLogService.save("wechat_save_draft_response_error", url, "POST", payload, responseBodyForLog(ex));
            throw ExternalServiceErrors.wechatHttp("保存草稿", ex, objectMapper);
        } catch (ResourceAccessException ex) {
            httpLogService.save("wechat_save_draft_response_io_error", url, "POST", payload, ex.getMessage());
            throw ExternalServiceErrors.wechatIo("保存草稿", ex);
        }

        String mediaId = response.path("media_id").asText(null);
        if (mediaId == null || mediaId.isBlank()) {
            throw ExternalServiceErrors.wechatUnexpectedResponse("保存草稿", "media_id", response);
        }
        return mediaId;
    }

    private byte[] jsonBody(String stage, Object payload) {
        try {
            return objectMapper.writeValueAsBytes(payload);
        } catch (Exception ex) {
            throw new ExternalServiceException("【微信公众平台 / " + stage + "】请求 JSON 序列化失败：" + ex.getMessage(), ex);
        }
    }

    private JsonNode getWechatJson(String operation, String stage, String url) {
        try {
            String responseBody = restClient.get()
                    .uri(url)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_PLAIN, MediaType.ALL)
                    .retrieve()
                    .body(String.class);
            httpLogService.save(operation, url, "GET", null, responseBody);
            JsonNode response = parseWechatJson(stage, responseBody);
            ExternalServiceErrors.throwIfWechatError(stage, response);
            return response;
        } catch (RestClientResponseException ex) {
            httpLogService.save(operation + "_error", url, "GET", null, responseBodyForLog(ex));
            throw ExternalServiceErrors.wechatHttp(stage, ex, objectMapper);
        } catch (ResourceAccessException ex) {
            httpLogService.save(operation + "_io_error", url, "GET", null, ex.getMessage());
            throw ExternalServiceErrors.wechatIo(stage, ex);
        }
    }

    private JsonNode postMultipart(String operation, String stage, String url, Path imagePath) {
        MultipartPayload payload = multipartBody(imagePath);
        Map<String, String> logBody = Map.of(
                "file", imagePath.getFileName().toString(),
                "bytes", sizeForLog(imagePath));

        JsonNode response = postMultipartJson(operation, stage, url, payload, logBody, 2);
        ExternalServiceErrors.throwIfWechatError(stage, response);
        return response;
    }

    private JsonNode postMultipartJson(
            String operation,
            String stage,
            String url,
            MultipartPayload payload,
            Map<String, String> logBody,
            int maxAttempts) {
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                String responseBody = restClient.post()
                        .uri(url)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_PLAIN, MediaType.ALL)
                        .contentType(payload.contentType())
                        .body(payload.body())
                        .retrieve()
                        .body(String.class);
                httpLogService.save(operation, url, "POST", logBodyWithAttempt(logBody, attempt), responseBody);
                return parseWechatJson(stage, responseBody);
            } catch (RestClientResponseException ex) {
                httpLogService.save(operation + "_error", url, "POST", logBodyWithAttempt(logBody, attempt),
                        responseBodyForLog(ex));
                throw ExternalServiceErrors.wechatHttp(stage, ex, objectMapper);
            } catch (ResourceAccessException ex) {
                httpLogService.save(operation + "_io_error", url, "POST", logBodyWithAttempt(logBody, attempt),
                        ex.getMessage());
                if (attempt < maxAttempts && ExternalServiceErrors.isRetryableIo(ex)) {
                    sleepBeforeRetry();
                    continue;
                }
                throw ExternalServiceErrors.wechatIo(stage, ex);
            }
        }
        throw new ExternalServiceException("【微信公众平台 / " + stage + "】上传失败：重试次数已用尽。");
    }

    private void verifyMaterialUploadAccess(String accessToken) {
        if (readCachedUploadCheck()) {
            return;
        }

        String url = "https://api.weixin.qq.com/cgi-bin/media/upload?access_token=" + accessToken + "&type=image";
        String filename = "wechat-upload-check.jpg";
        byte[] imageBytes = uploadCheckImage();
        MultipartPayload payload = multipartBody(filename, imageBytes, MediaType.IMAGE_JPEG);
        Map<String, String> logBody = Map.of(
                "file", filename,
                "bytes", String.valueOf(imageBytes.length),
                "purpose", "connectivity-check");

        JsonNode response = postMultipartJson(
                "wechat_upload_access_check_response",
                "校验临时素材上传接口",
                url,
                payload,
                logBody,
                1);
        ExternalServiceErrors.throwIfWechatError("校验临时素材上传接口", response);
        if (response.hasNonNull("media_id") && "image".equals(response.path("type").asText())) {
            writeCachedUploadCheck();
            return;
        }
        throw ExternalServiceErrors.wechatUnexpectedResponse("校验临时素材上传接口", "media_id", response);
    }

    private byte[] uploadCheckImage() {
        BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(new Color(0xF7FAF8));
            graphics.fillRect(0, 0, 64, 64);
            graphics.setColor(new Color(0x1F7A5C));
            graphics.fillRect(10, 10, 44, 44);
        } finally {
            graphics.dispose();
        }

        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "jpg", output);
            return output.toByteArray();
        } catch (IOException ex) {
            throw new ExternalServiceException("【微信公众平台 / 校验临时素材上传接口】生成预检图片失败：" + ex.getMessage(), ex);
        }
    }

    private JsonNode parseWechatJson(String stage, String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            throw new ExternalServiceException("【微信公众平台 / " + stage + "】响应为空。");
        }
        try {
            return objectMapper.readTree(responseBody);
        } catch (Exception ex) {
            throw new ExternalServiceException("【微信公众平台 / " + stage + "】响应不是 JSON："
                    + summarize(responseBody), ex);
        }
    }

    private MultipartPayload multipartBody(Path imagePath) {
        String filename = imagePath.getFileName().toString();
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(imagePath);
        } catch (IOException ex) {
            throw new ExternalServiceException("【微信公众平台 / 上传素材】读取待上传图片失败：" + ex.getMessage(), ex);
        }

        return multipartBody(filename, bytes, mediaTypeFor(imagePath));
    }

    private MultipartPayload multipartBody(String filename, byte[] bytes, MediaType mediaType) {
        String boundary = "----WechatLightning" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.writeBytes(("--" + boundary + "\r\n").getBytes(StandardCharsets.US_ASCII));
        output.writeBytes(("Content-Disposition: form-data; name=\"media\"; filename=\""
                + multipartFilename(filename) + "\"\r\n").getBytes(StandardCharsets.US_ASCII));
        output.writeBytes(("Content-Type: " + mediaType + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        output.writeBytes(bytes);
        output.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
        MediaType contentType = MediaType.parseMediaType("multipart/form-data; boundary=" + boundary);
        return new MultipartPayload(output.toByteArray(), contentType);
    }

    private String multipartFilename(String filename) {
        return filename.replace('\\', '_')
                .replace('"', '_')
                .replace('\r', '_')
                .replace('\n', '_');
    }

    private MediaType mediaTypeFor(Path imagePath) {
        try {
            String contentType = Files.probeContentType(imagePath);
            if (contentType != null && !contentType.isBlank()) {
                return MediaType.parseMediaType(contentType);
            }
        } catch (Exception ignored) {
            // Fall back by extension.
        }

        String filename = imagePath.getFileName().toString().toLowerCase();
        if (filename.endsWith(".jpg") || filename.endsWith(".jpeg")) {
            return MediaType.IMAGE_JPEG;
        }
        if (filename.endsWith(".gif")) {
            return MediaType.IMAGE_GIF;
        }
        return MediaType.IMAGE_PNG;
    }

    private Map<String, String> logBodyWithAttempt(Map<String, String> logBody, int attempt) {
        return Map.of(
                "file", logBody.get("file"),
                "bytes", logBody.get("bytes"),
                "attempt", String.valueOf(attempt));
    }

    private String sizeForLog(Path imagePath) {
        try {
            return String.valueOf(Files.size(imagePath));
        } catch (IOException ignored) {
            return "unknown";
        }
    }

    private void sleepBeforeRetry() {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ExternalServiceException("【微信公众平台】上传重试被中断。", ex);
        }
    }

    private String responseBodyForLog(RestClientResponseException ex) {
        String body = ex.getResponseBodyAsString();
        if (body == null || body.isBlank()) {
            return "HTTP " + ex.getStatusCode().value() + " " + ex.getStatusText();
        }
        return "HTTP " + ex.getStatusCode().value() + " " + ex.getStatusText() + "\n" + body;
    }

    private String summarize(String value) {
        String cleaned = value == null ? "" : value.replaceAll("\\s+", " ").trim();
        return cleaned.length() > 500 ? cleaned.substring(0, 500) + "..." : cleaned;
    }

    private String readCachedToken() {
        try {
            String token = redisTemplate.opsForValue().get(tokenCacheKey());
            return token == null || token.isBlank() ? null : token;
        } catch (Exception ignored) {
            return null;
        }
    }

    private void writeCachedToken(String token, int ttlSeconds) {
        try {
            redisTemplate.opsForValue().set(tokenCacheKey(), token, Duration.ofSeconds(ttlSeconds));
        } catch (Exception ignored) {
            // Redis is an optimization for token caching; the workflow can still continue.
        }
    }

    private boolean readCachedUploadCheck() {
        try {
            return "ok".equals(redisTemplate.opsForValue().get(uploadCheckCacheKey()));
        } catch (Exception ignored) {
            return false;
        }
    }

    private void writeCachedUploadCheck() {
        try {
            redisTemplate.opsForValue().set(uploadCheckCacheKey(), "ok", Duration.ofMinutes(5));
        } catch (Exception ignored) {
            // Upload preflight caching is only an optimization.
        }
    }

    private String tokenCacheKey() {
        String appId = properties.appId() == null ? "missing" : properties.appId().trim();
        return TOKEN_CACHE_KEY_PREFIX + ":" + sha256(appId).substring(0, 16);
    }

    private String uploadCheckCacheKey() {
        String appId = properties.appId() == null ? "missing" : properties.appId().trim();
        return UPLOAD_CHECK_CACHE_KEY_PREFIX + ":" + sha256(appId).substring(0, 16);
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new ExternalServiceException("SHA-256 algorithm is unavailable", ex);
        }
    }

    private void requireWechatCredentials() {
        if (properties.appId() == null || properties.appId().isBlank()
                || properties.secret() == null || properties.secret().isBlank()) {
            throw new ExternalServiceException("【微信公众平台 / 配置】WECHAT_APPID 和 WECHAT_SECRET 未配置，请在 .env 中填写公众号凭据。");
        }
    }

    public record PermanentMaterial(String mediaId, String url) {
    }

    private record MultipartPayload(byte[] body, MediaType contentType) {
    }
}
