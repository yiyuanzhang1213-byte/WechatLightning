package com.example.wechatlightning.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.example.wechatlightning.config.AppProperties;
import com.example.wechatlightning.config.DashscopeProperties;
import com.example.wechatlightning.config.WechatProperties;
import com.example.wechatlightning.config.WorkflowProperties;
import com.example.wechatlightning.domain.ArticleStatus;
import com.example.wechatlightning.domain.ArticleTask;
import com.example.wechatlightning.domain.GenerationMode;
import com.example.wechatlightning.repository.ArticleTaskRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ArticleTaskRunnerTest {

    private static final long TASK_ID = 42L;

    private final ArticleTaskRepository repository = mock(ArticleTaskRepository.class);
    private final QwenService qwenService = mock(QwenService.class);
    private final WechatService wechatService = mock(WechatService.class);
    private final PlaceholderRenderer placeholderRenderer = mock(PlaceholderRenderer.class);
    private final List<ArticleStatus> savedStatuses = new ArrayList<>();
    private ArticleTask task;
    private ArticleTaskRunner runner;

    @BeforeEach
    void setUp() {
        task = new ArticleTask();
        task.setTopic("测试主题");
        task.setTitle("短标题");
        task.setDigest("摘要");
        task.setGenerationMode(GenerationMode.DEMO);
        setId(task, TASK_ID);

        when(repository.findById(TASK_ID)).thenReturn(Optional.of(task));
        when(repository.save(any(ArticleTask.class))).thenAnswer(invocation -> {
            ArticleTask saved = invocation.getArgument(0);
            savedStatuses.add(saved.getStatus());
            return saved;
        });
    }

    private ArticleTaskRunner runner(AppProperties app, WorkflowProperties workflow,
            WechatProperties wechat, DashscopeProperties dashscope) {
        return new ArticleTaskRunner(repository, qwenService, wechatService, placeholderRenderer,
                new DemoArticleGenerator(), app, workflow, wechat, dashscope);
    }

    private static WorkflowProperties workflow(Duration delay, int maxHtmlChars) {
        return new WorkflowProperties(2, 8, delay, maxHtmlChars, 1_000_000);
    }

    private static DashscopeProperties dashscope(String apiKey) {
        return new DashscopeProperties(apiKey, null, null, null, null, null, null, null);
    }

    @Test
    void demoModeRunsFullStateMachineWithoutAnyExternalCall() {
        runner = runner(new AppProperties(true, ""), workflow(Duration.ZERO, 100_000),
                new WechatProperties("", ""), dashscope(""));

        runner.run(TASK_ID);

        assertThat(task.getStatus()).isEqualTo(ArticleStatus.SAVED);
        assertThat(savedStatuses).containsExactly(
                ArticleStatus.GENERATING, ArticleStatus.UPLOADING, ArticleStatus.SAVED);
        assertThat(task.getLocalDraftId()).isEqualTo("DEMO-000042");
        assertThat(task.getGenerationMode()).isEqualTo(GenerationMode.DEMO);
        assertThat(task.getThumbMediaId()).isNull();
        assertThat(task.getDraftMediaId()).isNull();
        assertThat(task.getErrorMessage()).isNull();
        assertThat(task.getContentHtml())
                .contains("<h1>短标题</h1>", "<img src=\"/demo/cover.svg\"", "离线演示");
        assertThat(task.getContentHtml()).doesNotContain("<script");
        verifyNoInteractions(qwenService, wechatService, placeholderRenderer);
    }

    @Test
    void demoFailureMarksTaskFailedWithRealMessage() {
        DemoArticleGenerator failingGenerator = mock(DemoArticleGenerator.class);
        when(failingGenerator.buildArticleHtml(anyString(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("本地模板渲染失败"));
        runner = new ArticleTaskRunner(repository, qwenService, wechatService, placeholderRenderer,
                failingGenerator, new AppProperties(true, ""), workflow(Duration.ZERO, 100_000),
                new WechatProperties("", ""), dashscope(""));

        runner.run(TASK_ID);

        assertThat(task.getStatus()).isEqualTo(ArticleStatus.FAILED);
        assertThat(task.getErrorMessage()).isEqualTo("本地模板渲染失败");
        assertThat(savedStatuses).containsExactly(ArticleStatus.GENERATING, ArticleStatus.FAILED);
        assertThat(task.getLocalDraftId()).isNull();
        verifyNoInteractions(qwenService, wechatService, placeholderRenderer);
    }

    @Test
    void liveModeSanitizesHtmlBeforeSavingDraftAndPersisting() {
        task.setGenerationMode(GenerationMode.LIVE);
        task.setTitle("短标题");
        Path cover = Path.of("cover.png");
        String dirtyHtml = "<h1>短标题</h1><script>alert('xss')</script>"
                + "<p onclick=\"steal()\">正文</p><img src=\"https://evil.example/x.png\">"
                + "<img src=\"https://mmbiz.qpic.cn/sz_mmbiz_jpg/demo/0\" onerror=\"alert(1)\">";
        when(wechatService.getAccessToken()).thenReturn("token-1");
        when(qwenService.generateImage(anyString())).thenReturn(cover);
        when(wechatService.uploadPermanentMaterial("token-1", cover))
                .thenReturn(new WechatService.PermanentMaterial("thumb-1", null));
        when(qwenService.generateArticleHtml("短标题")).thenReturn(dirtyHtml);
        when(placeholderRenderer.renderImages(dirtyHtml, "token-1")).thenReturn(dirtyHtml);
        when(wechatService.saveDraftWithCover(eq("token-1"), eq("短标题"), anyString(), eq("thumb-1"), eq("摘要")))
                .thenReturn("draft-1");
        runner = runner(new AppProperties(false, ""), workflow(Duration.ZERO, 100_000),
                new WechatProperties("appid", "secret"), dashscope("api-key"));

        runner.run(TASK_ID);

        assertThat(task.getStatus()).isEqualTo(ArticleStatus.SAVED);
        assertThat(savedStatuses).containsExactly(
                ArticleStatus.GENERATING, ArticleStatus.UPLOADING, ArticleStatus.SAVED);
        assertThat(task.getThumbMediaId()).isEqualTo("thumb-1");
        assertThat(task.getDraftMediaId()).isEqualTo("draft-1");
        assertThat(task.getErrorMessage()).isNull();
        assertThat(task.getContentHtml())
                .contains("<h1>短标题</h1>", "<p>正文</p>", "https://mmbiz.qpic.cn/sz_mmbiz_jpg/demo/0")
                .doesNotContain("<script", "alert", "onclick", "onerror", "evil.example");
        assertThat(task.getContentHtml()).contains("<p>正文</p>");

        ArgumentCaptor<String> draftContent = ArgumentCaptor.forClass(String.class);
        verify(wechatService).saveDraftWithCover(eq("token-1"), eq("短标题"), draftContent.capture(),
                eq("thumb-1"), eq("摘要"));
        // 发往微信的 HTML 与落库 HTML 是同一份已清洗内容。
        assertThat(draftContent.getValue()).isEqualTo(task.getContentHtml());
        verify(wechatService).verifyApiAccess("token-1");
        verify(qwenService).generateImage(anyString());
        verify(qwenService).generateArticleHtml("短标题");
    }

    @Test
    void liveModeWithoutCredentialsFailsClearlyAndNeverFallsBackToDemo() {
        task.setGenerationMode(GenerationMode.LIVE);
        runner = runner(new AppProperties(false, ""), workflow(Duration.ZERO, 100_000),
                new WechatProperties("", ""), dashscope(""));

        runner.run(TASK_ID);

        assertThat(task.getStatus()).isEqualTo(ArticleStatus.FAILED);
        assertThat(task.getErrorMessage())
                .contains("LIVE 模式缺少必要凭据")
                .contains("WECHAT_APPID / WECHAT_SECRET")
                .contains("DASHSCOPE_API_KEY")
                .contains("不会自动降级");
        assertThat(savedStatuses).containsExactly(ArticleStatus.FAILED);
        assertThat(task.getLocalDraftId()).isNull();
        assertThat(task.getContentHtml()).isNull();
        verifyNoInteractions(qwenService, wechatService, placeholderRenderer);
    }

    @Test
    void liveModeExternalFailureIsPersistedAsFailed() {
        task.setGenerationMode(GenerationMode.LIVE);
        when(wechatService.getAccessToken())
                .thenThrow(new ExternalServiceException("【微信公众平台 / 获取 access_token】模拟网络失败"));
        runner = runner(new AppProperties(false, ""), workflow(Duration.ZERO, 100_000),
                new WechatProperties("appid", "secret"), dashscope("api-key"));

        runner.run(TASK_ID);

        assertThat(task.getStatus()).isEqualTo(ArticleStatus.FAILED);
        assertThat(task.getErrorMessage()).contains("模拟网络失败");
        assertThat(savedStatuses).containsExactly(ArticleStatus.GENERATING, ArticleStatus.FAILED);
        assertThat(task.getDraftMediaId()).isNull();
        verify(wechatService, never()).saveDraftWithCover(anyString(), anyString(), anyString(), anyString(), anyString());
        verify(qwenService, never()).generateImage(anyString());
    }

    @Test
    void oversizedArticleFailsBeforeBeingSentToWechat() {
        task.setGenerationMode(GenerationMode.LIVE);
        Path cover = Path.of("cover.png");
        when(wechatService.getAccessToken()).thenReturn("token-1");
        when(qwenService.generateImage(anyString())).thenReturn(cover);
        when(wechatService.uploadPermanentMaterial("token-1", cover))
                .thenReturn(new WechatService.PermanentMaterial("thumb-1", null));
        String oversizedHtml = "<p>" + "a".repeat(200) + "</p>";
        when(qwenService.generateArticleHtml("短标题")).thenReturn(oversizedHtml);
        when(placeholderRenderer.renderImages(oversizedHtml, "token-1")).thenReturn(oversizedHtml);
        runner = runner(new AppProperties(false, ""), workflow(Duration.ZERO, 100),
                new WechatProperties("appid", "secret"), dashscope("api-key"));

        runner.run(TASK_ID);

        assertThat(task.getStatus()).isEqualTo(ArticleStatus.FAILED);
        assertThat(task.getErrorMessage()).contains("正文 HTML 过长").contains("上限 100 字符");
        verify(wechatService, never()).saveDraftWithCover(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void terminalTaskIsNotExecutedAgain() {
        task.setStatus(ArticleStatus.SAVED);
        runner = runner(new AppProperties(true, ""), workflow(Duration.ZERO, 100_000),
                new WechatProperties("", ""), dashscope(""));
        when(repository.findById(TASK_ID)).thenReturn(Optional.of(task));

        runner.run(TASK_ID);

        assertThat(savedStatuses).isEmpty();
        verifyNoInteractions(qwenService, wechatService, placeholderRenderer);
    }

    private static void setId(ArticleTask task, long id) {
        try {
            Field field = ArticleTask.class.getDeclaredField("id");
            field.setAccessible(true);
            field.set(task, id);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
