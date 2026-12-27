package com.example.wechatlightning.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 应用启动时执行一次恢复：把上次进程遗留的 PENDING/GENERATING/UPLOADING 任务标记 FAILED，
 * 避免它们永久卡在非终态，也避免重启后重复执行外部链路。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class StartupRecoveryRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupRecoveryRunner.class);

    private final ArticleWorkflowService workflowService;

    public StartupRecoveryRunner(ArticleWorkflowService workflowService) {
        this.workflowService = workflowService;
    }

    @Override
    public void run(ApplicationArguments args) {
        int recovered = workflowService.recoverInterruptedTasks();
        if (recovered > 0) {
            log.warn("Startup recovery marked {} interrupted task(s) as FAILED.", recovered);
        }
    }
}
