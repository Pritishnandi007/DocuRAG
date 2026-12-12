package com.project.ragchat.dto.response;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Standard error response envelope returned by GlobalExceptionHandler.
 * Consistent shape means the frontend can always parse error responses the same way.
 */
@Data
@Builder
public class ErrorResponse {
    private int status;
    private String error;
    private String message;
    private String path;
    private LocalDateTime timestamp;
}
