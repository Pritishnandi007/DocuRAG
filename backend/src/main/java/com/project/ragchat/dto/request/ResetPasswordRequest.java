package com.project.ragchat.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * Request DTO for POST /api/auth/reset-password
 * Now requires a verification code issued by POST /api/auth/forgot-password.
 */
@Data
public class ResetPasswordRequest {

    @NotBlank(message = "Email is required")
    @Email(message = "Email must be a valid email address")
    @Size(max = 255, message = "Email must not exceed 255 characters")
    private String email;

    /**
     * The 6-digit verification code previously issued to the backend console.
     */
    @NotBlank(message = "Verification code is required")
    @Size(max = 10, message = "Verification code must not exceed 10 characters")
    private String verificationCode;

    /**
     * Password rules align with registration requirements:
     * - Minimum 8 characters
     * - Maximum 72 characters (BCrypt limit)
     */
    @NotBlank(message = "New password is required")
    @Size(min = 8, max = 72, message = "Password must be between 8 and 72 characters")
    private String newPassword;
}
