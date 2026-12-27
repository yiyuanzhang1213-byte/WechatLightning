package com.example.wechatlightning.exception;

public class QueueFullException extends RuntimeException {

    public QueueFullException(String message) {
        super(message);
    }
}
