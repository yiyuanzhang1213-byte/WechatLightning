package com.example.wechatlightning.service;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import com.example.wechatlightning.config.AppProperties;
import com.example.wechatlightning.config.DashscopeProperties;
import com.example.wechatlightning.config.WechatProperties;
import com.example.wechatlightning.config.WorkflowProperties;
import com.example.wechatlightning.domain.ArticleStatus;
import com.example.wechatlightning.domain.ArticleTask;
import com.example.wechatlightning.domain.GenerationMode;
import com.example.wechatlightning.repository.ArticleTaskRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 异步任务执行器。每个任务只在工作线程里被调用一次（由幂等键与有界线程池保证）。
 * 生命周期：PENDING → GENERATING → UPLOADING → SAVED；任何异常都落库为 FAILED + 真实错误信息。
 */
@Service
public class ArticleTaskRunner {

    private static final Logger log = LoggerFactory.getLogger(ArticleTaskRunner.class);
    private static final int ERROR_MESSAGE_LIMIT = 2048;

    private final ArticleTaskRepository repository;
    private final QwenService qwenService;
    private final WechatService wechatService;
    private final PlaceholderRenderer placeholderRenderer;
    private final DemoArticleGenerator demoArticleGenerator;
    private final AppProperties appProperties;
    private final WorkflowProperties workflowProperties;
    private final WechatProperties wechatProperties;
    private final DashscopeProperties dashscopeProperties;

    public ArticleTaskRunner(
            ArticleTaskRepository repository,
            QwenService qwenService,
            WechatService wechatService,
            PlaceholderRenderer placeholderRenderer,
            DemoArticleGenerator demoArticleGenerator,
            AppProperties appProperties,
            WorkflowProperties workflowProperties,
            WechatProperties wechatProperties,
            DashscopeProperties dashscopeProperties) {
        this.repository = repository;
        this.qwenService = qwenService;
        this.wechatService = wechatService;
        this.placeholderRenderer = placeholderRenderer;
        this.demoArticleGenerator = demoArticleGenerator;
        this.appProperties = appProperties;
        this.workflowProperties = workflowProperties;
        this.wechatProperties = wechatProperties;
        this.dashscopeProperties = dashscopeProperties;
    }

    public void run(Long taskId) {
        ArticleTask task = repository.findById(taskId).orElse(null);
        if (task == null) {
            log.warn("Article task {} no longer exists, skipping.", taskId);
            return;
        }
        if (task.getStatus() == null || task.getStatus().isTerminal()) {
            return;
        }
        try {
            GenerationMode mode = task.getGenerationMode() == null
                    ? (appProperties.demoMode() ? GenerationMode.DEMO : GenerationMode.LIVE)
                    : task.getGenerationMode();
            if (mode == GenerationMode.DEMO) {
                runDemo(task);
            } else {
                runLive(task);
            }
        } catch (Exception ex) {
            // 失败原因（含被中断）全部落库，前端轮询即可看到真实错误。
            markFailed(taskId, ex);
        }
    }

    private void runDemo(ArticleTask task) {
        task.setStatus(ArticleStatus.GENERATING);
        task = repository.save(task);
        pause(workflowProperties.resolvedDemoStageDelay());

        String html = demoArticleGenerator.buildArticleHtml(task.getTitle(), task.getTopic(), task.getDigest());
        String sanitized = HtmlSanitizer.sanitizeAndValidate(
                html, workflowProperties.resolvedMaxHtmlChars(), workflowProperties.resolvedMaxHtmlBytes());
        task.setContentHtml(sanitized);
        task.setStatus(ArticleStatus.UPLOADING);
        task = repository.save(task);
        pause(workflowProperties.resolvedDemoStageDelay());

        // 演示模式不生成、也不伪造任何微信 media_id 或 access_token。
        task.setLocalDraftId(String.format("DEMO-%06d", task.getId()));
        task.setStatus(ArticleStatus.SAVED);
        task.setErrorMessage(null);
        repository.save(task);
    }

    private void runLive(ArticleTask task) {
        requireLiveConfiguration();

        task.setStatus(ArticleStatus.GENERATING);
        task = repository.save(task);

        String accessToken = wechatService.getAccessToken();
        wechatService.verifyApiAccess(accessToken);

        String coverDescription = "关于《" + task.getTitle() + "》的公众号封面图，科技感，高清，适合中文内容平台";
        Path coverImage = qwenService.generateImage(coverDescription);
        String thumbMediaId = wechatService.uploadPermanentMaterial(accessToken, coverImage).mediaId();
        task.setThumbMediaId(thumbMediaId);

        String draftHtml = qwenService.generateArticleHtml(task.getTitle());
        String rendered = placeholderRenderer.renderImages(draftHtml, accessToken);
        // 发往微信之前必须完成清洗与长度校验，保存到数据库的也是清洗后的同一份 HTML。
        String sanitized = HtmlSanitizer.sanitizeAndValidate(
                rendered, workflowProperties.resolvedMaxHtmlChars(), workflowProperties.resolvedMaxHtmlBytes());
        task.setContentHtml(sanitized);
        task.setStatus(ArticleStatus.UPLOADING);
        task = repository.save(task);

        String draftMediaId = wechatService.saveDraftWithCover(
                accessToken, task.getTitle(), sanitized, thumbMediaId, task.getDigest());
        task.setDraftMediaId(draftMediaId);
        task.setStatus(ArticleStatus.SAVED);
        task.setErrorMessage(null);
        repository.save(task);
    }

    private void requireLiveConfiguration() {
        List<String> missing = new ArrayList<>();
        if (isBlank(wechatProperties.appId()) || isBlank(wechatProperties.secret())) {
            missing.add("WECHAT_APPID / WECHAT_SECRET");
        }
        if (isBlank(dashscopeProperties.apiKey())) {
            missing.add("DASHSCOPE_API_KEY");
        }
        if (!missing.isEmpty()) {
            throw new ExternalServiceException("【配置】LIVE 模式缺少必要凭据：" + String.join("、", missing)
                    + "。请在 .env 中配置后重试；或显式设置 APP_DEMO_MODE=true 使用离线演示模式（不会自动降级）。");
        }
    }

    private void pause(Duration duration) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            return;
        }
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("服务正在关闭或重启，任务被中断，请重新提交。", ex);
        }
    }

    private void markFailed(Long taskId, Exception ex) {
        String message = failureMessage(ex);
        try {
            repository.findById(taskId).ifPresent(task -> {
                if (task.getStatus() == null || task.getStatus().isTerminal()) {
                    return;
                }
                task.setStatus(ArticleStatus.FAILED);
                task.setErrorMessage(message);
                repository.save(task);
            });
        } catch (Exception persistenceError) {
            log.error("Failed to persist FAILED state for article task {}", taskId, persistenceError);
        }
        log.warn("Article task {} failed: {}", taskId, ex.getClass().getSimpleName());
    }

    private String failureMessage(Exception ex) {
        if (Thread.currentThread().isInterrupted()) {
            return "服务正在关闭或重启，任务被中断，请重新提交。";
        }
        String message = ex.getMessage();
        if (message == null || message.isBlank()) {
            message = "任务执行失败：" + ex.getClass().getSimpleName();
        }
        return message.length() > ERROR_MESSAGE_LIMIT ? message.substring(0, ERROR_MESSAGE_LIMIT) : message;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
