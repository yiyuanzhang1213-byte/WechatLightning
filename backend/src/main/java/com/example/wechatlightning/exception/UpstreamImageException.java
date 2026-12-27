package com.example.wechatlightning.exception;

public class UpstreamImageException extends RuntimeException {

    public UpstreamImageException(String message) {
        super(message);
    }

    public UpstreamImageException(String message, Throwable cause) {
        super(message, cause);
    }
}
