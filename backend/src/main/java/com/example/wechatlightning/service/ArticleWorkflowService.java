package com.example.wechatlightning.service;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

import com.example.wechatlightning.config.AppProperties;
import com.example.wechatlightning.domain.ArticleStatus;
import com.example.wechatlightning.domain.ArticleTask;
import com.example.wechatlightning.domain.GenerationMode;
import com.example.wechatlightning.dto.GenerateArticleRequest;
import com.example.wechatlightning.exception.IdempotencyConflictException;
import com.example.wechatlightning.exception.QueueFullException;
import com.example.wechatlightning.repository.ArticleTaskRepository;

import jakarta.persistence.EntityNotFoundException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

/**
 * 任务受理、查询与启动恢复。
 *
 * <p>POST /generate 只负责“受理”，不等待任何外部调用；真正的生成由 {@link ArticleTaskRunner} 在
 * 有界线程池中异步执行。submit 使用进程内互斥 + 数据库唯一键（request_id）双保险：相同 key 的
 * 并发/重复请求只会创建一个任务，也只会入队一次。</p>
 */
@Service
public class ArticleWorkflowService {

    private static final Logger log = LoggerFactory.getLogger(ArticleWorkflowService.class);
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final String DEFAULT_DIGEST = "AI Agent automatically generated article content";
    private static final String QUEUE_FULL_MESSAGE =
            "任务队列已满：当前已有任务在执行或排队，请稍后重试（不会调用任何外部 API）。";
    private static final String INTERRUPTED_MESSAGE =
            "服务重启中断：任务在服务停止时尚未完成，已标记为失败，请重新提交。";

    private final ArticleTaskRepository repository;
    private final WorkflowExecutor executor;
    private final ArticleTaskRunner runner;
    private final AppProperties appProperties;

    public ArticleWorkflowService(
            ArticleTaskRepository repository,
            WorkflowExecutor executor,
            ArticleTaskRunner runner,
            AppProperties appProperties) {
        this.repository = repository;
        this.executor = executor;
        this.runner = runner;
        this.appProperties = appProperties;
    }

    public record SubmitResult(ArticleTask task, boolean created) {
    }

    public List<ArticleTask> listTasks() {
        return repository.findAll(Sort.by(Sort.Direction.DESC, "createdAt"));
    }

    public ArticleTask getTask(Long id) {
        return repository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Article task not found: " + id));
    }

    /**
     * 受理一个生成任务。created=true 表示新建（HTTP 202），false 表示幂等重放（HTTP 200）。
     */
    public synchronized SubmitResult submit(GenerateArticleRequest request) {
        String topic = request.getTopic() == null ? "" : request.getTopic().trim();
        if (topic.isEmpty()) {
            throw new IllegalArgumentException("文章主题不能为空");
        }
        String digest = normalizeDigest(request.getDigest());
        String requestId = normalizeRequestId(request.getRequestId());

        if (requestId != null) {
            Optional<ArticleTask> existing = repository.findByRequestId(requestId);
            if (existing.isPresent()) {
                return replay(existing.get(), topic, digest);
            }
        }

        if (!executor.hasCapacity()) {
            throw new QueueFullException(QUEUE_FULL_MESSAGE);
        }

        ArticleTask task = new ArticleTask();
        task.setTopic(topic);
        task.setTitle(TitleService.truncateForWechat(topic));
        task.setDigest(digest);
        task.setStatus(ArticleStatus.PENDING);
        task.setRequestId(requestId);
        task.setGenerationMode(appProperties.demoMode() ? GenerationMode.DEMO : GenerationMode.LIVE);
        try {
            task = repository.save(task);
        } catch (DataIntegrityViolationException ex) {
            // 多实例/极端竞争下由数据库唯一键兜底：同一 requestId 只允许一条记录。
            if (requestId == null) {
                throw ex;
            }
            ArticleTask winner = repository.findByRequestId(requestId).orElseThrow(() -> ex);
            return replay(winner, topic, digest);
        }

        Long taskId = task.getId();
        try {
            executor.execute(() -> runner.run(taskId));
        } catch (TaskRejectedException ex) {
            // hasCapacity 预检之后仍被线程池拒绝（极小概率竞争）：明确失败并返回 429，不调用外部 API。
            task.setStatus(ArticleStatus.FAILED);
            task.setErrorMessage(QUEUE_FULL_MESSAGE);
            repository.save(task);
            throw new QueueFullException(QUEUE_FULL_MESSAGE);
        }
        return new SubmitResult(task, true);
    }

    /**
     * 启动恢复：上次进程退出时仍处于非终态的任务没有工作线程会继续执行，统一标记 FAILED。
     */
    public int recoverInterruptedTasks() {
        List<ArticleTask> leftovers = repository.findByStatusIn(
                List.of(ArticleStatus.PENDING, ArticleStatus.GENERATING, ArticleStatus.UPLOADING));
        if (leftovers.isEmpty()) {
            return 0;
        }
        for (ArticleTask task : leftovers) {
            task.setStatus(ArticleStatus.FAILED);
            task.setErrorMessage(INTERRUPTED_MESSAGE);
        }
        repository.saveAll(leftovers);
        log.warn("Recovered {} interrupted article task(s) as FAILED on startup.", leftovers.size());
        return leftovers.size();
    }

    private SubmitResult replay(ArticleTask existing, String topic, String digest) {
        if (!Objects.equals(existing.getTopic(), topic) || !Objects.equals(existing.getDigest(), digest)) {
            throw new IdempotencyConflictException(
                    "requestId 已被另一组主题/摘要使用；同一 requestId 只能重放相同请求，如需生成新文章请使用新的 requestId。");
        }
        return new SubmitResult(existing, false);
    }

    private String normalizeDigest(String digest) {
        if (digest == null || digest.isBlank()) {
            return DEFAULT_DIGEST;
        }
        String trimmed = digest.trim();
        return trimmed.length() > 120 ? trimmed.substring(0, 120) : trimmed;
    }

    private String normalizeRequestId(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return null;
        }
        String trimmed = requestId.trim();
        if (!UUID_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("requestId 必须是 UUID 格式（8-4-4-4-12 的十六进制）");
        }
        return trimmed;
    }
}
