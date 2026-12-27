package com.example.wechatlightning.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.example.wechatlightning.domain.ArticleStatus;
import com.example.wechatlightning.domain.GenerationMode;
import com.example.wechatlightning.dto.ArticleTaskResponse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * LIVE 模式缺凭据时的真实 HTTP + MySQL 行为：任务被受理后异步失败并落库真实错误，绝不静默回退 DEMO。
 * 通过测试属性强制清空凭据，避免机器上恰好配置了真实密钥时误触外部 API。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.demo-mode=false",
        "app.api-key=",
        "app.dashscope.api-key=",
        "app.wechat.app-id=",
        "app.wechat.secret=",
        "app.workflow.max-concurrent=1",
        "app.workflow.queue-capacity=2",
        "app.workflow.demo-stage-delay=50ms",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "logging.level.root=WARN"
})
@EnabledIfEnvironmentVariable(named = "WL_MYSQL_IT", matches = "(?i)true")
class LiveModeFailureIntegrationTest {

    @DynamicPropertySource
    static void guardTestDatabase(DynamicPropertyRegistry registry) {
        TestDatabaseGuard.register(registry);
    }

    @Autowired
    private TestRestTemplate rest;

    @Test
    void liveModeWithoutCredentialsFailsClearlyInsteadOfFallingBackToDemo() throws Exception {
        ResponseEntity<ArticleTaskResponse> accepted = rest.postForEntity("/api/articles/generate",
                Map.of("topic", "LIVE 缺凭据验证", "requestId", UUID.randomUUID().toString()),
                ArticleTaskResponse.class);
        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        ArticleTaskResponse acceptedBody = accepted.getBody();
        assertThat(acceptedBody.status()).isEqualTo(ArticleStatus.PENDING);
        assertThat(acceptedBody.generationMode()).isEqualTo(GenerationMode.LIVE);

        List<ArticleStatus> observed = new ArrayList<>();
        ArticleTaskResponse finished = awaitTerminal(acceptedBody.id(), observed);
        assertThat(finished.status()).isEqualTo(ArticleStatus.FAILED);
        assertThat(finished.progress()).isZero();
        assertThat(finished.generationMode()).isEqualTo(GenerationMode.LIVE);
        assertThat(finished.localDraftId()).isNull();
        assertThat(finished.thumbMediaId()).isNull();
        assertThat(finished.draftMediaId()).isNull();
        assertThat(finished.contentHtml()).isNull();
        assertThat(finished.errorMessage())
                .contains("LIVE 模式缺少必要凭据")
                .contains("WECHAT_APPID / WECHAT_SECRET")
                .contains("DASHSCOPE_API_KEY")
                .contains("不会自动降级");

        ResponseEntity<Map> health = rest.getForEntity("/api/system/health", Map.class);
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody()).containsEntry("mode", "LIVE").containsEntry("demo", false);

        ResponseEntity<Map> wechat = rest.getForEntity("/api/system/wechat", Map.class);
        assertThat(wechat.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(wechat.getBody()).containsEntry("ok", false).containsEntry("mode", "LIVE").containsEntry("enabled", true);
    }

    private ArticleTaskResponse awaitTerminal(long taskId, List<ArticleStatus> observed) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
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
        throw new AssertionError("Task " + taskId + " did not reach FAILED within timeout");
    }
}
