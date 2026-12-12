package com.project.ragchat.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** Thrown when the rate limit on the chat endpoint is exceeded. */
@ResponseStatus(HttpStatus.TOO_MANY_REQUESTS)
public class RateLimitExceededException extends RuntimeException {
    public RateLimitExceededException() {
        super("Rate limit exceeded. Please wait before sending another message.");
    }

    public RateLimitExceededException(String message) {
        super(message);
    }
}
