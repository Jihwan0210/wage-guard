package com.yellowdolphin.wageback.common.llm;

public class LlmException extends RuntimeException {

    private final int status; // 공급사 HTTP 상태(429 등). 모르면 0

    public LlmException(String message) {
        this(message, 0);
    }

    public LlmException(String message, int status) {
        this(message, status, null);
    }

    public LlmException(String message, int status, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
