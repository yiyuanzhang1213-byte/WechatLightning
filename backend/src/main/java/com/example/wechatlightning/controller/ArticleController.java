package com.example.wechatlightning.controller;

import java.util.List;

import com.example.wechatlightning.dto.ArticleTaskResponse;
import com.example.wechatlightning.dto.GenerateArticleRequest;
import com.example.wechatlightning.service.ArticleWorkflowService;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/articles")
public class ArticleController {

    private final ArticleWorkflowService workflowService;

    public ArticleController(ArticleWorkflowService workflowService) {
        this.workflowService = workflowService;
    }

    @GetMapping
    public List<ArticleTaskResponse> list() {
        return workflowService.listTasks().stream()
                .map(ArticleTaskResponse::from)
                .toList();
    }

    @GetMapping("/{id}")
    public ArticleTaskResponse get(@PathVariable Long id) {
        return ArticleTaskResponse.from(workflowService.getTask(id));
    }

    /**
     * 只受理任务并立即返回：202 表示新建并已受理（异步执行中），200 表示相同 requestId 的幂等重放。
     * 成功与否以后续 GET /api/articles/{id} 的终态（SAVED / FAILED）为准。
     */
    @PostMapping("/generate")
    public ResponseEntity<ArticleTaskResponse> generate(@Valid @RequestBody GenerateArticleRequest request) {
        ArticleWorkflowService.SubmitResult result = workflowService.submit(request);
        HttpStatus status = result.created() ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return ResponseEntity.status(status).body(ArticleTaskResponse.from(result.task()));
    }
}
