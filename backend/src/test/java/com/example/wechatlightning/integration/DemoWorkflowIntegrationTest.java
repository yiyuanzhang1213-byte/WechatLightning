package com.example.wechatlightning.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.example.wechatlightning.domain.ArticleStatus;
import com.example.wechatlightning.domain.ArticleTask;
import com.example.wechatlightning.domain.GenerationMode;
import com.example.wechatlightning.dto.ArticleTaskResponse;
import com.example.wechatlightning.repository.ArticleTaskRepository;
import com.example.wechatlightning.service.ArticleWorkflowService;
import com.example.wechatlightning.service.StartupRecoveryRunner;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * 真实 MySQL + 真实 HTTP + 真实线程池的集成测试（离线演示模式，不访问外网）。
 *
 * <p>运行方式见根目录 README 的“测试”章节：设置 WL_MYSQL_IT=true 并提供测试库连接。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.demo-mode=true",
        "app.api-key=",
        "app.workflow.max-concurrent=1",
        "app.workflow.queue-capacity=1",
        // 让单个任务持续约 3.6s，避免“并发闸门”用例在前两个任务已完成时才提交第三个请求而产生时序抖动。
        "app.workflow.demo-stage-delay=1800ms",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "logging.level.root=WARN"
})
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
@EnabledIfEnvironmentVariable(named = "WL_MYSQL_IT", matches = "(?i)true")
class DemoWorkflowIntegrationTest {

    @DynamicPropertySource
    static void guardTestDatabase(DynamicPropertyRegistry registry) {
        TestDatabaseGuard.register(registry);
    }

    private static final Duration TERMINAL_TIMEOUT = Duration.ofSeconds(20);

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ArticleTaskRepository repository;

    @Autowired
    private ArticleWorkflowService workflowService;

    @Autowired
    private StartupRecoveryRunner startupRecoveryRunner;

    @Test
    void asyncDemoWorkflowCompletesAndReplaysIdempotently() throws Exception {
        awaitQueueIdle();
        String requestId = UUID.randomUUID().toString();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("topic", "AI 的发展");
        payload.put("digest", "集成测试摘要");
        payload.put("requestId", requestId);

        ResponseEntity<ArticleTaskResponse> created = postGenerate(payload);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        ArticleTaskResponse accepted = created.getBody();
        assertThat(accepted).isNotNull();
        assertThat(accepted.id()).isNotNull();
        assertThat(accepted.status()).isEqualTo(ArticleStatus.PENDING);
        assertThat(accepted.progress()).isEqualTo(10);
        assertThat(accepted.generationMode()).isEqualTo(GenerationMode.DEMO);
        assertThat(accepted.title()).isEqualTo("AI 的发展");
        assertThat(accepted.thumbMediaId()).isNull();
        assertThat(accepted.draftMediaId()).isNull();
        assertThat(accepted.localDraftId()).isNull();
        long taskId = accepted.id();

        // 相同 requestId 的重复请求：200 + 同一个任务，不新建、不重复入队。
        ResponseEntity<ArticleTaskResponse> replay = postGenerate(payload);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replay.getBody()).isNotNull();
        assertThat(replay.getBody().id()).isEqualTo(taskId);

        List<ArticleStatus> observed = new ArrayList<>();
        ArticleTaskResponse finished = awaitTerminal(taskId, observed);
        assertThat(finished.status()).isEqualTo(ArticleStatus.SAVED);
        assertThat(finished.progress()).isEqualTo(100);
        assertThat(finished.generationMode()).isEqualTo(GenerationMode.DEMO);
        assertThat(finished.localDraftId()).matches("DEMO-\\d{6}");
        assertThat(finished.thumbMediaId()).isNull();
        assertThat(finished.draftMediaId()).isNull();
        assertThat(finished.errorMessage()).isNull();
        assertThat(finished.contentHtml())
                .contains("<h1>AI 的发展</h1>", "/demo/cover.svg", "/demo/action.svg", "离线演示")
                .doesNotContain("<script");
        assertThat(finished.updatedAt()).isNotNull();
        assertThat(observed).anyMatch(status -> status == ArticleStatus.GENERATING || status == ArticleStatus.UPLOADING);

        // 终态之后重放仍然幂等：返回同一个已保存任务。
        ResponseEntity<ArticleTaskResponse> replayAfterDone = postGenerate(payload);
        assertThat(replayAfterDone.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replayAfterDone.getBody().id()).isEqualTo(taskId);
        assertThat(replayAfterDone.getBody().status()).isEqualTo(ArticleStatus.SAVED);

        // 列表接口按 id 读到的也是同一任务；整个过程中只存在一条该主题的任务。
        ResponseEntity<List<ArticleTaskResponse>> list = rest.exchange("/api/articles", HttpMethod.GET, null,
                new ParameterizedTypeReference<>() { });
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(list.getBody()).isNotNull();
        assertThat(list.getBody().stream().filter(task -> task.id() == taskId).count()).isEqualTo(1);
        assertThat(repository.findAll().stream().filter(task -> "AI 的发展".equals(task.getTopic())).count())
                .isEqualTo(1);

        awaitQueueIdle();
    }

    @Test
    void concurrentRequestsWithSameRequestIdCreateExactlyOneTask() throws Exception {
        awaitQueueIdle();
        String requestId = UUID.randomUUID().toString();
        String topic = "并发幂等-" + requestId.substring(0, 8);
        Map<String, Object> payload = Map.of("topic", topic, "requestId", requestId);
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<ArticleTaskResponse>>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    return postGenerate(payload);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int accepted = 0;
            int replayed = 0;
            Set<Long> ids = new HashSet<>();
            for (Future<ResponseEntity<ArticleTaskResponse>> future : futures) {
                ResponseEntity<ArticleTaskResponse> response = future.get(20, TimeUnit.SECONDS);
                if (response.getStatusCode() == HttpStatus.ACCEPTED) {
                    accepted++;
                } else if (response.getStatusCode() == HttpStatus.OK) {
                    replayed++;
                } else {
                    throw new AssertionError("Unexpected status: " + response.getStatusCode());
                }
                ids.add(response.getBody().id());
            }
            assertThat(accepted).isEqualTo(1);
            assertThat(replayed).isEqualTo(threads - 1);
            assertThat(ids).hasSize(1);

            long taskId = ids.iterator().next();
            ArticleTaskResponse finished = awaitTerminal(taskId, new ArrayList<>());
            assertThat(finished.status()).isEqualTo(ArticleStatus.SAVED);
            assertThat(repository.findAll().stream().filter(task -> topic.equals(task.getTopic())).count()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
            awaitQueueIdle();
        }
    }

    @Test
    void queueOverflowReturns429WithoutCreatingTaskAndKeyCanBeReusedLater() throws Exception {
        awaitQueueIdle();
        String topicA = "队列-A-" + shortId();
        String topicB = "队列-B-" + shortId();
        String topicC = "队列-C-" + shortId();
        String requestIdC = UUID.randomUUID().toString();

        assertThat(postGenerate(Map.of("topic", topicA, "requestId", UUID.randomUUID().toString())).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        assertThat(postGenerate(Map.of("topic", topicB, "requestId", UUID.randomUUID().toString())).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);

        // 并发上限 1 + 排队上限 1 → 第三个任务必须被拒绝，且不落库、不调用外部 API。
        ResponseEntity<Map> rejected = rest.postForEntity("/api/articles/generate",
                Map.of("topic", topicC, "requestId", requestIdC), Map.class);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(String.valueOf(rejected.getBody().get("message"))).contains("任务队列已满");
        assertThat(repository.findAll().stream().noneMatch(task -> topicC.equals(task.getTopic()))).isTrue();

        awaitQueueIdle();
        // 被拒绝的请求没有占用幂等键；容量恢复后可用同一个 requestId 重新提交并成功。
        ResponseEntity<ArticleTaskResponse> retried = postGenerate(
                Map.of("topic", topicC, "requestId", requestIdC));
        assertThat(retried.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        ArticleTaskResponse finished = awaitTerminal(retried.getBody().id(), new ArrayList<>());
        assertThat(finished.status()).isEqualTo(ArticleStatus.SAVED);
        awaitQueueIdle();
    }

    @Test
    void healthAndDemoSystemEndpointsReportModeWithoutCallingExternalServices() {
        ResponseEntity<Map> health = rest.getForEntity("/api/system/health", Map.class);
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody()).containsEntry("ok", true)
                .containsEntry("mode", "DEMO")
                .containsEntry("demo", true)
                .containsEntry("database", "UP")
                .containsEntry("apiKeyRequired", false);

        ResponseEntity<Map> wechat = rest.getForEntity("/api/system/wechat", Map.class);
        assertThat(wechat.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(wechat.getBody()).containsEntry("ok", false)
                .containsEntry("mode", "DEMO")
                .containsEntry("enabled", false);
        assertThat(String.valueOf(wechat.getBody().get("message"))).contains("离线演示模式");

        ResponseEntity<Map> egress = rest.getForEntity("/api/system/egress-ip", Map.class);
        assertThat(egress.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(egress.getBody().get("outboundIp")).isNull();
        assertThat(String.valueOf(egress.getBody().get("message"))).contains("离线演示模式");
    }

    @Test
    void startupRecoveryMarksLeftoverNonTerminalTasksFailedAndKeepsSavedTasks() {
        awaitQueueIdle();
        String token = shortId();
        ArticleTask pending = seedTask("遗留-PENDING-" + token, ArticleStatus.PENDING);
        ArticleTask uploading = seedTask("遗留-UPLOADING-" + token, ArticleStatus.UPLOADING);
        ArticleTask saved = seedTask("已完成-" + token, ArticleStatus.SAVED);

        startupRecoveryRunner.run(null);

        ArticleTask failedPending = repository.findById(pending.getId()).orElseThrow();
        ArticleTask failedUploading = repository.findById(uploading.getId()).orElseThrow();
        assertThat(failedPending.getStatus()).isEqualTo(ArticleStatus.FAILED);
        assertThat(failedPending.getErrorMessage()).contains("服务重启中断");
        assertThat(failedUploading.getStatus()).isEqualTo(ArticleStatus.FAILED);
        assertThat(failedUploading.getErrorMessage()).contains("服务重启中断");
        assertThat(repository.findById(saved.getId()).orElseThrow().getStatus()).isEqualTo(ArticleStatus.SAVED);

        ArticleTaskResponse response = rest.getForObject("/api/articles/" + pending.getId(), ArticleTaskResponse.class);
        assertThat(response.status()).isEqualTo(ArticleStatus.FAILED);
        assertThat(response.progress()).isZero();
        assertThat(response.errorMessage()).contains("服务重启中断");

        assertThat(workflowService.recoverInterruptedTasks()).isZero();
    }

    private ArticleTask seedTask(String topic, ArticleStatus status) {
        ArticleTask task = new ArticleTask();
        task.setTopic(topic);
        task.setTitle(topic);
        task.setDigest("seed");
        task.setStatus(status);
        task.setGenerationMode(GenerationMode.DEMO);
        task.setRequestId(UUID.randomUUID().toString());
        return repository.save(task);
    }

    private ResponseEntity<ArticleTaskResponse> postGenerate(Map<String, Object> payload) {
        return rest.postForEntity("/api/articles/generate", payload, ArticleTaskResponse.class);
    }

    private ArticleTaskResponse awaitTerminal(long taskId, List<ArticleStatus> observed) throws Exception {
        long deadline = System.nanoTime() + TERMINAL_TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            ResponseEntity<ArticleTaskResponse> response = rest.getForEntity(
                    "/api/articles/" + taskId, ArticleTaskResponse.class);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            ArticleTaskResponse body = response.getBody();
            if (body != null) {
                observed.add(body.status());
                if (body.status() != null && body.status().isTerminal()) {
                    return body;
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Task " + taskId + " did not reach a terminal state within " + TERMINAL_TIMEOUT);
    }

    private void awaitQueueIdle() {
        long deadline = System.nanoTime() + TERMINAL_TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            ResponseEntity<List<ArticleTaskResponse>> list = rest.exchange("/api/articles", HttpMethod.GET, null,
                    new ParameterizedTypeReference<>() { });
            List<ArticleTaskResponse> tasks = list.getBody();
            boolean idle = tasks == null || tasks.stream().noneMatch(task -> task.status() != null && task.status().isActive());
            if (idle) {
                return;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
        }
        throw new AssertionError("Workflow queue did not become idle within " + TERMINAL_TIMEOUT);
    }

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
