package com.example.wechatlightning.domain;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

@Entity
@Table(name = "article_tasks")
public class ArticleTask {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 255)
    private String topic;

    @Column(length = 64)
    private String title;

    @Column(length = 160)
    private String digest;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ArticleStatus status = ArticleStatus.PENDING;

    @Lob
    @Column(name = "content_html", columnDefinition = "longtext")
    private String contentHtml;

    @Column(name = "thumb_media_id", length = 255)
    private String thumbMediaId;

    @Column(name = "draft_media_id", length = 255)
    private String draftMediaId;

    @Column(name = "error_message", length = 2048)
    private String errorMessage;

    /** 幂等键：客户端生成的 UUID；同一 key 只创建一个任务、只执行一次外部链路。 */
    @Column(name = "request_id", length = 64, unique = true)
    private String requestId;

    /** 任务受理时的运行模式（LIVE / DEMO）；DEMO 任务不会调用任何外部接口。 */
    @Enumerated(EnumType.STRING)
    @Column(name = "generation_mode", length = 16)
    private GenerationMode generationMode;

    /** 离线演示模式专用编号（DEMO-000123），与微信 media_id 字段严格分离。 */
    @Column(name = "local_draft_id", length = 64)
    private String localDraftId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void prePersist() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getTopic() {
        return topic;
    }

    public void setTopic(String topic) {
        this.topic = topic;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getDigest() {
        return digest;
    }

    public void setDigest(String digest) {
        this.digest = digest;
    }

    public ArticleStatus getStatus() {
        return status;
    }

    public void setStatus(ArticleStatus status) {
        this.status = status;
    }

    public String getContentHtml() {
        return contentHtml;
    }

    public void setContentHtml(String contentHtml) {
        this.contentHtml = contentHtml;
    }

    public String getThumbMediaId() {
        return thumbMediaId;
    }

    public void setThumbMediaId(String thumbMediaId) {
        this.thumbMediaId = thumbMediaId;
    }

    public String getDraftMediaId() {
        return draftMediaId;
    }

    public void setDraftMediaId(String draftMediaId) {
        this.draftMediaId = draftMediaId;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }

    public GenerationMode getGenerationMode() {
        return generationMode;
    }

    public void setGenerationMode(GenerationMode generationMode) {
        this.generationMode = generationMode;
    }

    public String getLocalDraftId() {
        return localDraftId;
    }

    public void setLocalDraftId(String localDraftId) {
        this.localDraftId = localDraftId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
