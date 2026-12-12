package com.project.ragchat.controller;

import com.project.ragchat.dto.request.ForgotPasswordRequest;
import com.project.ragchat.dto.request.LoginRequest;
import com.project.ragchat.dto.request.RegisterRequest;
import com.project.ragchat.dto.request.ResetPasswordRequest;
import com.project.ragchat.dto.response.AuthResponse;
import com.project.ragchat.service.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * REST controller for authentication endpoints.
 *
 * All /api/auth/** endpoints are publicly accessible (configured in SecurityConfig).
 * All other endpoints require a valid JWT in the Authorization header.
 *
 * @Valid triggers Bean Validation on request bodies — invalid input is
 * rejected by GlobalExceptionHandler before reaching the service layer.
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    /**
     * POST /api/auth/register
     * Body: {"name": "...", "email": "...", "password": "..."}
     * Returns: 201 Created + {token, userId, email, name, role}
     */
    @PostMapping("/register")
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
        AuthResponse response = authService.register(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * POST /api/auth/login
     * Body: {"email": "...", "password": "..."}
     * Returns: 200 OK + {token, userId, email, name, role}
     */
    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        AuthResponse response = authService.login(request);
        return ResponseEntity.ok(response);
    }

    /**
     * POST /api/auth/forgot-password
     * Step 1 of password recovery. Issues a verification code to the backend console
     * (local-development only). Always returns a generic 200 response to prevent
     * account enumeration — the caller cannot tell whether the email exists.
     * Body: {"email": "..."}
     * Returns: 200 OK + {"message": "..."}
     */
    @PostMapping({"/forgot-password", "/forgot-password/"})
    public ResponseEntity<Map<String, String>> forgotPassword(
            @Valid @RequestBody ForgotPasswordRequest request
    ) {
        authService.initiateForgotPassword(request);
        return ResponseEntity.ok(Map.of(
                "message",
                "If an account exists with this email, a 6-digit verification code has been printed to the backend console. It expires in 15 minutes."
        ));
    }

    /**
     * POST /api/auth/reset-password
     * Step 2 of password recovery. Requires the verification code issued in step 1.
     * Body: {"email": "...", "verificationCode": "...", "newPassword": "..."}
     * Returns: 200 OK + {"message": "..."}
     */
    @PostMapping({"/reset-password", "/reset-password/"})
    public ResponseEntity<Map<String, String>> resetPassword(
            @Valid @RequestBody ResetPasswordRequest request
    ) {
        authService.resetPassword(request);
        return ResponseEntity.ok(Map.of(
                "message", "Password reset successfully. You can now log in with your new password."
        ));
    }
}
