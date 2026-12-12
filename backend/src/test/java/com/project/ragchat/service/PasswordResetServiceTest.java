package com.project.ragchat.service;

import com.project.ragchat.exception.RateLimitExceededException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;

@ExtendWith(OutputCaptureExtension.class)
class PasswordResetServiceTest {

    private PasswordResetService passwordResetService;

    @BeforeEach
    void setUp() {
        passwordResetService = new PasswordResetService();
        // Suppress console output during tests
        ReflectionTestUtils.setField(passwordResetService, "logCodeToConsole", false);
    }

    @Test
    @DisplayName("issueCode: generates a code that can be validated successfully")
    void issueCode_and_validateCode_success() {
        String email = "test@example.com";
        passwordResetService.issueCode(email);

        String issuedCode = getStoredCode(email);
        assertThat(issuedCode).isNotNull().hasSize(6);

        // Validating the issued code should succeed without exception
        assertThatCode(() -> passwordResetService.validateCode(email, issuedCode))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("validateCode: wrong code throws IllegalArgumentException and decrements attempts")
    void validateCode_wrongCode_throwsAndTracksAttempts() {
        String email = "test@example.com";
        passwordResetService.issueCode(email);
        String realCode = getStoredCode(email);
        String wrongCode = realCode.equals("123456") ? "654321" : "123456";

        assertThatThrownBy(() -> passwordResetService.validateCode(email, wrongCode))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid verification code")
                .hasMessageContaining("attempt(s) remaining");
    }

    @Test
    @DisplayName("validateCode: 5 failed attempts invalidates the code")
    void validateCode_exceedMaxAttempts_invalidatesCode() {
        String email = "test@example.com";
        passwordResetService.issueCode(email);
        String realCode = getStoredCode(email);
        String wrongCode = realCode.equals("999999") ? "888888" : "999999";

        // 5 wrong attempts
        for (int i = 0; i < 5; i++) {
            try {
                passwordResetService.validateCode(email, wrongCode);
            } catch (IllegalArgumentException ignored) {
            }
        }

        // 6th attempt should report excessive attempts
        assertThatThrownBy(() -> passwordResetService.validateCode(email, realCode))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Too many incorrect attempts");
    }

    @Test
    @DisplayName("validateCode: non-existent email throws without code")
    void validateCode_noActiveCode_throws() {
        assertThatThrownBy(() -> passwordResetService.validateCode("nobody@example.com", "123456"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No active verification code");
    }

    @Test
    @DisplayName("consumeCode: single-use enforcement prevents reuse")
    void consumeCode_preventsReuse() {
        String email = "test@example.com";
        passwordResetService.issueCode(email);
        String code = getStoredCode(email);

        // Validate succeeds
        passwordResetService.validateCode(email, code);

        // Consume code
        passwordResetService.consumeCode(email);

        // Second validation must fail
        assertThatThrownBy(() -> passwordResetService.validateCode(email, code))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already been used");
    }

    @Test
    @DisplayName("validateCode: expired code is rejected")
    void validateCode_expired_throws() throws Exception {
        String email = "test@example.com";
        passwordResetService.issueCode(email);

        // Expire the token by setting expiresAt in the past
        setExpiredToken(email);

        assertThatThrownBy(() -> passwordResetService.validateCode(email, "123456"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("expired");
    }

    @Test
    @DisplayName("issueCode: rate limit enforces max 3 requests per 10 minutes")
    void issueCode_rateLimitExceeded_throws() {
        String email = "ratelimit@example.com";

        // First 3 requests succeed
        passwordResetService.issueCode(email);
        passwordResetService.issueCode(email);
        passwordResetService.issueCode(email);

        // 4th request within window exceeds rate limit
        assertThatThrownBy(() -> passwordResetService.issueCode(email))
                .isInstanceOf(RateLimitExceededException.class)
                .hasMessageContaining("Too many password-reset requests");
    }

    @Test
    @DisplayName("issueCode: when logging disabled (default), never prints OTP or full email")
    void issueCode_whenLoggingDisabled_doesNotPrintOtpOrFullEmail(CapturedOutput output) {
        String email = "secret.user@example.com";
        ReflectionTestUtils.setField(passwordResetService, "logCodeToConsole", false);

        passwordResetService.issueCode(email);
        String issuedCode = getStoredCode(email);

        assertThat(output.getOut()).doesNotContain(issuedCode);
        assertThat(output.getOut()).doesNotContain(email);
        assertThat(output.getOut()).contains("se***@example.com");
    }

    @Test
    @DisplayName("issueCode: prod profile blocks OTP logging even if flag is overridden to true")
    void issueCode_whenProdProfileActive_neverPrintsOtpEvenIfFlagTrue(CapturedOutput output) {
        String email = "prod.user@example.com";
        ReflectionTestUtils.setField(passwordResetService, "logCodeToConsole", true);
        ReflectionTestUtils.setField(passwordResetService, "activeProfiles", "prod");

        passwordResetService.issueCode(email);
        String issuedCode = getStoredCode(email);

        assertThat(output.getOut()).doesNotContain(issuedCode);
        assertThat(output.getOut()).doesNotContain(email);
        assertThat(output.getOut()).doesNotContain("[DEV AUTH]");
        assertThat(output.getOut()).contains("pr***@example.com");
    }

    @Test
    @DisplayName("issueCode: local profile opt-in prints OTP to console with masked email")
    void issueCode_whenLocalProfileOptIn_printsOtpWithMaskedEmail(CapturedOutput output) {
        String email = "local.dev@example.com";
        ReflectionTestUtils.setField(passwordResetService, "logCodeToConsole", true);
        ReflectionTestUtils.setField(passwordResetService, "activeProfiles", "local");

        passwordResetService.issueCode(email);
        String issuedCode = getStoredCode(email);

        assertThat(output.getOut()).contains("[DEV AUTH]");
        assertThat(output.getOut()).contains(issuedCode);
        assertThat(output.getOut()).contains("lo***@example.com");
        assertThat(output.getOut()).doesNotContain(email);
    }

    @Test
    @DisplayName("validateCode: null or blank verification code throws IllegalArgumentException instead of NullPointerException")
    void validateCode_nullOrBlankCode_throwsIllegalArgument() {
        String email = "nullcheck@example.com";
        passwordResetService.issueCode(email);

        assertThatThrownBy(() -> passwordResetService.validateCode(email, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> passwordResetService.validateCode(email, "   "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("validateCode: concurrent brute-force attempts cannot bypass 5-attempt lockout")
    void validateCode_concurrentWrongAttempts_strictlyEnforcesFiveAttemptLimit() throws Exception {
        String email = "concurrent.otp@example.com";
        passwordResetService.issueCode(email);
        String realCode = getStoredCode(email);

        int threads = 16;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.concurrent.CountDownLatch startGate = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger remainingAttemptErrors = new java.util.concurrent.atomic.AtomicInteger(0);
        try {
            java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final String guess = String.format("%06d", (Integer.parseInt(realCode) + i + 1) % 1_000_000);
                futures.add(pool.submit(() -> {
                    try {
                        startGate.await();
                        passwordResetService.validateCode(email, guess);
                    } catch (IllegalArgumentException e) {
                        if (e.getMessage() != null && e.getMessage().contains("attempt(s) remaining")) {
                            remainingAttemptErrors.incrementAndGet();
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }));
            }
            startGate.countDown();
            for (java.util.concurrent.Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        // Exactly 5 threads were allowed to consume attempts; subsequent guesses and even the real code are locked out
        assertThat(remainingAttemptErrors.get()).isEqualTo(5);
        assertThatThrownBy(() -> passwordResetService.validateCode(email, realCode))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No active verification code");
    }

    // ── Test helpers ──────────────────────────────────────────────────────────

    @SuppressWarnings("unchecked")
    private String getStoredCode(String email) {
        try {
            Field field = PasswordResetService.class.getDeclaredField("activeTokens");
            field.setAccessible(true);
            Map<String, ?> tokens = (Map<String, ?>) field.get(passwordResetService);
            Object entry = tokens.get(email);
            if (entry == null) return null;
            return (String) entry.getClass().getMethod("code").invoke(entry);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private void setExpiredToken(String email) {
        try {
            Field field = PasswordResetService.class.getDeclaredField("activeTokens");
            field.setAccessible(true);
            Map<String, Object> tokens = (Map<String, Object>) field.get(passwordResetService);
            Object entry = tokens.get(email);
            if (entry != null) {
                String code = (String) entry.getClass().getMethod("code").invoke(entry);
                Class<?> recordClass = entry.getClass();
                Object expiredEntry = recordClass.getDeclaredConstructor(
                        String.class, Instant.class, int.class, boolean.class
                ).newInstance(code, Instant.now().minusSeconds(60), 0, false);
                tokens.put(email, expiredEntry);
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
