package com.example.wechatlightning.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.example.wechatlightning.config.WorkflowProperties;

import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskRejectedException;

class WorkflowExecutorTest {

    @Test
    void enforcesConcurrencyPlusQueueCapacityAndRejectsOverflowWithoutRunningIt() throws Exception {
        WorkflowExecutor executor = new WorkflowExecutor(
                new WorkflowProperties(1, 1, Duration.ZERO, 100_000, 1_000_000));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(2);
        Runnable blocking = () -> {
            started.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } finally {
                finished.countDown();
            }
        };

        try {
            executor.execute(blocking);
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            executor.execute(blocking); // 占用唯一的排队槽位

            assertThat(executor.pendingCount()).isEqualTo(2);
            assertThat(executor.hasCapacity()).isFalse();

            AtomicInteger rejectedRuns = new AtomicInteger();
            assertThatThrownBy(() -> executor.execute(rejectedRuns::incrementAndGet))
                    .isInstanceOf(TaskRejectedException.class);

            release.countDown();
            assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!executor.hasCapacity() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertThat(executor.hasCapacity()).isTrue();
            assertThat(rejectedRuns).hasValue(0);
        } finally {
            executor.shutdown();
        }
    }

    @Test
    void exposesConfiguredCapacity() {
        WorkflowExecutor executor = new WorkflowExecutor(
                new WorkflowProperties(3, 5, Duration.ZERO, 100_000, 1_000_000));
        try {
            assertThat(executor.maxConcurrent()).isEqualTo(3);
            assertThat(executor.queueCapacity()).isEqualTo(5);
            assertThat(executor.capacity()).isEqualTo(8);
            assertThat(executor.hasCapacity()).isTrue();
            assertThat(executor.pendingCount()).isZero();
        } finally {
            executor.shutdown();
        }
    }
}
