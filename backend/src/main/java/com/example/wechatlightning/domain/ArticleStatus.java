package com.example.wechatlightning.domain;

public enum ArticleStatus {
    PENDING,
    GENERATING,
    UPLOADING,
    SAVED,
    FAILED;

    public boolean isTerminal() {
        return this == SAVED || this == FAILED;
    }

    public boolean isActive() {
        return this == PENDING || this == GENERATING || this == UPLOADING;
    }
}
