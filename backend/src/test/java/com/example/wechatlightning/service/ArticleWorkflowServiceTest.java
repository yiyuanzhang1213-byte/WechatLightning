package com.example.wechatlightning.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import com.example.wechatlightning.config.AppProperties;
import com.example.wechatlightning.domain.ArticleStatus;
import com.example.wechatlightning.domain.ArticleTask;
import com.example.wechatlightning.domain.GenerationMode;
import com.example.wechatlightning.dto.GenerateArticleRequest;
import com.example.wechatlightning.exception.IdempotencyConflictException;
import com.example.wechatlightning.exception.QueueFullException;
import com.example.wechatlightning.repository.ArticleTaskRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ArticleWorkflowServiceTest {

    private final ArticleTaskRepository repository = mock(ArticleTaskRepository.class);
    private final WorkflowExecutor executor = mock(WorkflowExecutor.class);
    private final ArticleTaskRunner runner = mock(ArticleTaskRunner.class);
    private final Map<String, ArticleTask> storedByRequestId = new HashMap<>();
    private final AtomicLong idSequence = new AtomicLong(0);
    private ArticleWorkflowService service;

    @BeforeEach
    void setUp() {
        service = new ArticleWorkflowService(repository, executor, runner, new AppProperties(true, ""));
        when(executor.hasCapacity()).thenReturn(true);
        when(repository.save(any(ArticleTask.class))).thenAnswer(invocation -> {
            ArticleTask task = invocation.getArgument(0);
            if (task.getId() == null) {
                setId(task, idSequence.incrementAndGet());
            }
            if (task.getRequestId() != null) {
                storedByRequestId.put(task.getRequestId(), task);
            }
            return task;
        });
        when(repository.findByRequestId(anyString()))
                .thenAnswer(invocation -> Optional.ofNullable(storedByRequestId.get(invocation.getArgument(0))));
    }

    private GenerateArticleRequest request(String topic, String digest, String requestId) {
        GenerateArticleRequest request = new GenerateArticleRequest();
        request.setTopic(topic);
        request.setDigest(digest);
        request.setRequestId(requestId);
        return request;
    }

    @Test
    void sameRequestIdReplaysExistingTaskAndEnqueuesOnlyOnce() {
        String requestId = UUID.randomUUID().toString();

        ArticleWorkflowService.SubmitResult first = service.submit(request("AI 的发展", "摘要", requestId));
        ArticleWorkflowService.SubmitResult second = service.submit(request("AI 的发展", "摘要", requestId));

        assertThat(first.created()).isTrue();
        assertThat(second.created()).isFalse();
        assertThat(second.task().getId()).isEqualTo(first.task().getId());
        verify(repository, times(1)).save(any(ArticleTask.class));
        ArgumentCaptor<Runnable> runnable = ArgumentCaptor.forClass(Runnable.class);
        verify(executor, times(1)).execute(runnable.capture());
        runnable.getValue().run();
        verify(runner, times(1)).run(first.task().getId());
    }

    @Test
    void sameRequestIdWithDifferentPayloadIsRejectedAsConflict() {
        String requestId = UUID.randomUUID().toString();
        service.submit(request("主题一", "摘要", requestId));

        assertThatThrownBy(() -> service.submit(request("主题二", "摘要", requestId)))
                .isInstanceOf(IdempotencyConflictException.class)
                .hasMessageContaining("requestId");
        verify(executor, times(1)).execute(any(Runnable.class));
    }

    @Test
    void differentRequestIdsCreateSeparateTasks() {
        service.submit(request("主题一", null, UUID.randomUUID().toString()));
        service.submit(request("主题二", null, UUID.randomUUID().toString()));

        verify(repository, times(2)).save(any(ArticleTask.class));
        verify(executor, times(2)).execute(any(Runnable.class));
    }

    @Test
    void requestWithoutRequestIdIsAcceptedWithoutIdempotency() {
        ArticleWorkflowService.SubmitResult first = service.submit(request("无幂等键", null, null));
        ArticleWorkflowService.SubmitResult second = service.submit(request("无幂等键", null, null));

        assertThat(first.created()).isTrue();
        assertThat(second.created()).isTrue();
        assertThat(first.task().getRequestId()).isNull();
        verify(executor, times(2)).execute(any(Runnable.class));
    }

    @Test
    void queueFullRejectsBeforePersistingOrEnqueueing() {
        when(executor.hasCapacity()).thenReturn(false);

        assertThatThrownBy(() -> service.submit(request("AI", null, UUID.randomUUID().toString())))
                .isInstanceOf(QueueFullException.class)
                .hasMessageContaining("任务队列已满");
        verify(repository, never()).save(any(ArticleTask.class));
        verify(executor, never()).execute(any(Runnable.class));
    }

    @Test
    void invalidRequestIdIsRejectedBeforePersisting() {
        assertThatThrownBy(() -> service.submit(request("AI", null, "not-a-uuid")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("UUID");
        verify(repository, never()).save(any(ArticleTask.class));
        verify(executor, never()).execute(any(Runnable.class));
    }

    @Test
    void newTaskIsTruncatedNormalizedAndTaggedWithCurrentMode() {
        ArticleWorkflowService.SubmitResult result = service.submit(request("A".repeat(40), "   ", null));

        ArticleTask task = result.task();
        assertThat(task.getTitle()).hasSize(32).endsWith("…");
        assertThat(task.getDigest()).isEqualTo("AI Agent automatically generated article content");
        assertThat(task.getGenerationMode()).isEqualTo(GenerationMode.DEMO);
        assertThat(task.getStatus()).isEqualTo(ArticleStatus.PENDING);
        assertThat(task.getErrorMessage()).isNull();
        assertThat(task.getLocalDraftId()).isNull();
    }

    @Test
    void liveModeMarksNewTasksAsLive() {
        ArticleWorkflowService liveService = new ArticleWorkflowService(
                repository, executor, runner, new AppProperties(false, ""));

        ArticleWorkflowService.SubmitResult result = liveService.submit(request("AI", null, null));

        assertThat(result.task().getGenerationMode()).isEqualTo(GenerationMode.LIVE);
    }

    @Test
    void recoveryMarksAllNonTerminalTasksFailed() {
        ArticleTask pending = new ArticleTask();
        pending.setTopic("pending");
        pending.setStatus(ArticleStatus.PENDING);
        ArticleTask generating = new ArticleTask();
        generating.setTopic("generating");
        generating.setStatus(ArticleStatus.GENERATING);
        when(repository.findByStatusIn(anyList())).thenReturn(List.of(pending, generating));

        int recovered = service.recoverInterruptedTasks();

        assertThat(recovered).isEqualTo(2);
        assertThat(pending.getStatus()).isEqualTo(ArticleStatus.FAILED);
        assertThat(generating.getStatus()).isEqualTo(ArticleStatus.FAILED);
        assertThat(pending.getErrorMessage()).contains("服务重启中断").contains("请重新提交");
        assertThat(generating.getErrorMessage()).contains("服务重启中断");
        verify(repository).saveAll(List.of(pending, generating));
    }

    @Test
    void recoveryDoesNothingWhenNoLeftoverTasks() {
        when(repository.findByStatusIn(anyList())).thenReturn(List.of());

        assertThat(service.recoverInterruptedTasks()).isZero();
        verify(repository, never()).saveAll(anyList());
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
