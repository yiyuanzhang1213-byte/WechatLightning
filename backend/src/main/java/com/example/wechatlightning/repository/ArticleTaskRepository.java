package com.example.wechatlightning.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.example.wechatlightning.domain.ArticleStatus;
import com.example.wechatlightning.domain.ArticleTask;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ArticleTaskRepository extends JpaRepository<ArticleTask, Long> {

    Optional<ArticleTask> findByRequestId(String requestId);

    List<ArticleTask> findByStatusIn(Collection<ArticleStatus> statuses);
}
