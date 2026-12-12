package com.project.ragchat.dto.response;

import lombok.Builder;
import lombok.Data;

import java.util.UUID;

/**
 * Response DTO for both /register and /login.
 *
 * Security note: passwordHash is intentionally excluded — this DTO
 * contains ONLY what the frontend legitimately needs.
 */
@Data
@Builder
public class AuthResponse {
    private String token;
    private String tokenType;       // Always "Bearer"
    private long expiresIn;         // Milliseconds until expiry
    private UUID userId;
    private String email;
    private String name;
    private String role;
}
