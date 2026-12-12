package com.project.ragchat.exception;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Verifies every existing exception-to-HTTP mapping in {@link GlobalExceptionHandler}.
 */
class GlobalExceptionHandlerTest {

    private MockMvc mockMvc;
    private static final UUID SAMPLE_ID = UUID.fromString("00000000-0000-0000-0000-000000000099");

    @Data
    static class SampleRequest {
        @NotBlank(message = "Question cannot be blank")
        private String question;
    }

    @RestController
    @RequestMapping("/test-errors")
    static class ErrorThrowingController {

        @PostMapping("/validation")
        public void validation(@Valid @RequestBody SampleRequest req) {
        }

        @GetMapping("/illegal-arg")
        public void illegalArgument() {
            throw new IllegalArgumentException("Invalid input parameter");
        }

        @GetMapping("/bad-credentials")
        public void badCredentials() {
            throw new BadCredentialsException("Detailed internal auth failure");
        }

        @GetMapping("/access-denied")
        public void accessDenied() {
            throw new AccessDeniedException("You do not have permission to access this resource");
        }

        @GetMapping("/not-found")
        public void notFound() {
            throw new ResourceNotFoundException("ChatSession", SAMPLE_ID);
        }

        @GetMapping("/email-conflict")
        public void emailConflict() {
            throw new EmailAlreadyExistsException("dup@example.com");
        }

        @GetMapping("/payload-too-large")
        public void payloadTooLarge() {
            throw new MaxUploadSizeExceededException(10 * 1024 * 1024L);
        }

        @GetMapping("/rate-limit")
        public void rateLimit() {
            throw new RateLimitExceededException();
        }

        @GetMapping("/unexpected")
        public void unexpected() {
            throw new RuntimeException("Sensitive internal SQL details");
        }

        @GetMapping("/type-mismatch/{id}")
        public void typeMismatch(@PathVariable UUID id) {
        }

        @GetMapping("/missing-param")
        public void missingParam(@RequestParam("docId") String docId) {
        }

        @GetMapping("/spring-security-denied")
        public void springSecurityAccessDenied() {
            throw new org.springframework.security.access.AccessDeniedException("Internal voter detail");
        }
    }

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ErrorThrowingController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("400 Bad Request: @Valid MethodArgumentNotValidException returns field-level errors map")
    void handleValidationErrors_returns400WithFieldErrors() throws Exception {
        mockMvc.perform(post("/test-errors/validation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Validation Failed"))
                .andExpect(jsonPath("$.errors.question").value("Question cannot be blank"))
                .andExpect(jsonPath("$.path").value("/test-errors/validation"))
                .andExpect(jsonPath("$.timestamp").exists());
    }

    @Test
    @DisplayName("400 Bad Request: IllegalArgumentException returns ErrorResponse")
    void handleIllegalArgument_returns400ErrorResponse() throws Exception {
        mockMvc.perform(get("/test-errors/illegal-arg"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("Invalid input parameter"))
                .andExpect(jsonPath("$.path").value("/test-errors/illegal-arg"));
    }

    @Test
    @DisplayName("401 Unauthorized: BadCredentialsException returns sanitized message")
    void handleBadCredentials_returns401Sanitized() throws Exception {
        mockMvc.perform(get("/test-errors/bad-credentials"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));
    }

    @Test
    @DisplayName("403 Forbidden: custom AccessDeniedException returns ErrorResponse")
    void handleAccessDenied_returns403() throws Exception {
        mockMvc.perform(get("/test-errors/access-denied"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.message").value("You do not have permission to access this resource"));
    }

    @Test
    @DisplayName("404 Not Found: ResourceNotFoundException returns entity name and ID")
    void handleNotFound_returns404() throws Exception {
        mockMvc.perform(get("/test-errors/not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("Not Found"))
                .andExpect(jsonPath("$.message").value("ChatSession not found with id: " + SAMPLE_ID));
    }

    @Test
    @DisplayName("409 Conflict: EmailAlreadyExistsException returns conflict message")
    void handleEmailConflict_returns409() throws Exception {
        mockMvc.perform(get("/test-errors/email-conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.message").value("An account with email 'dup@example.com' already exists"));
    }

    @Test
    @DisplayName("413 Payload Too Large: MaxUploadSizeExceededException returns 413")
    void handleFileTooLarge_returns413() throws Exception {
        mockMvc.perform(get("/test-errors/payload-too-large"))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.status").value(413))
                .andExpect(jsonPath("$.error").value("Payload Too Large"))
                .andExpect(jsonPath("$.message").value("File exceeds the maximum allowed size"));
    }

    @Test
    @DisplayName("429 Too Many Requests: RateLimitExceededException returns 429")
    void handleRateLimit_returns429() throws Exception {
        mockMvc.perform(get("/test-errors/rate-limit"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.error").value("Too Many Requests"))
                .andExpect(jsonPath("$.message").value("Rate limit exceeded. Please wait before sending another message."));
    }

    @Test
    @DisplayName("500 Internal Server Error: generic Exception hides internal details")
    void handleGeneric_returns500WithoutLeakingInternalMessage() throws Exception {
        mockMvc.perform(get("/test-errors/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.error").value("Internal Server Error"))
                .andExpect(jsonPath("$.message").value("An unexpected error occurred. Please try again later."));
    }

    @Test
    @DisplayName("400 Bad Request: malformed JSON body maps to 400 instead of 500 without leaking Jackson details")
    void handleUnreadableMessage_returns400Sanitized() throws Exception {
        mockMvc.perform(post("/test-errors/validation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{malformed-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("Malformed or unreadable request body"));
    }

    @Test
    @DisplayName("400 Bad Request: invalid UUID path variable maps to 400 instead of 500")
    void handleTypeMismatch_returns400WithParamName() throws Exception {
        mockMvc.perform(get("/test-errors/type-mismatch/not-a-valid-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("Invalid value for parameter 'id'"));
    }

    @Test
    @DisplayName("400 Bad Request: missing required query parameter maps to 400 instead of 500")
    void handleMissingParam_returns400() throws Exception {
        mockMvc.perform(get("/test-errors/missing-param"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Required request part or parameter is missing"));
    }

    @Test
    @DisplayName("403 Forbidden: Spring Security AccessDeniedException maps to 403 sanitized instead of 500")
    void handleSpringSecurityAccessDenied_returns403Sanitized() throws Exception {
        mockMvc.perform(get("/test-errors/spring-security-denied"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.message").value("Access denied"));
    }

    @Test
    @DisplayName("405 Method Not Allowed & 415 Unsupported Media Type map to 4xx instead of 500")
    void handleMethodAndMediaTypeErrors_return405And415() throws Exception {
        mockMvc.perform(get("/test-errors/validation"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.status").value(405));

        mockMvc.perform(post("/test-errors/validation")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("plain text"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415));
    }
}
