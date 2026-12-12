package com.project.ragchat.service;

import com.project.ragchat.exception.RateLimitExceededException;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.Refill;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages one-time verification codes for local-development password recovery.
 *
 * Security properties:
 * - Codes are generated via SecureRandom (cryptographically secure).
 * - Codes expire after 15 minutes.
 * - Each code may only be used once (single-use flag).
 * - A maximum of 5 incorrect attempts is allowed before the code is invalidated.
 * - A per-email Bucket4j token bucket limits forgot-password requests to
 *   3 per 10 minutes, preventing brute-force code generation.
 * - Codes are printed ONLY to the local console and ONLY when
 *   password-reset.log-code-to-console=true (never in production).
 * - Stored entries are cleaned up lazily on access (no background scheduler needed).
 */
@Service
@Slf4j
public class PasswordResetService {

    @Value("${password-reset.log-code-to-console:false}")
    private boolean logCodeToConsole;

    @Value("${spring.profiles.active:}")
    private String activeProfiles = "";

    // How long a code stays valid
    private static final Duration CODE_TTL = Duration.ofMinutes(15);

    // Max wrong-code attempts before invalidation
    private static final int MAX_ATTEMPTS = 5;

    // Rate limit: 3 requests per 10 minutes per email
    private static final int RATE_LIMIT_REQUESTS = 3;
    private static final Duration RATE_LIMIT_WINDOW = Duration.ofMinutes(10);

    private final SecureRandom secureRandom = new SecureRandom();

    // Active reset tokens keyed by email (lowercase)
    private final Map<String, ResetEntry> activeTokens = new ConcurrentHashMap<>();

    // Per-email rate-limit buckets
    private final Map<String, Bucket> rateBuckets = new ConcurrentHashMap<>();

    /**
     * Generates a new 6-digit verification code for the given email.
     * Enforces per-email rate limiting. Always returns the same generic message
     * regardless of whether the email exists — callers handle user-existence checks.
     *
     * @param email the (already-normalised) lowercase email
     * @throws RateLimitExceededException if the email has exceeded the request rate
     */
    public void issueCode(String email) {
        Bucket bucket = rateBuckets.computeIfAbsent(email, this::newRateBucket);
        if (!bucket.tryConsume(1)) {
            log.warn("Password-reset rate limit exceeded for account: {}", maskEmail(email));
            throw new RateLimitExceededException(
                    "Too many password-reset requests. Please wait a few minutes before trying again.");
        }

        String code = generateCode();
        Instant expiresAt = Instant.now().plus(CODE_TTL);
        activeTokens.put(email, new ResetEntry(code, expiresAt));

        // LOCAL DEVELOPMENT ONLY: never emit raw OTPs or full emails in production
        if (logCodeToConsole && !isProdProfileActive()) {
            System.out.printf("%n===========================================================%n");
            System.out.printf("[DEV AUTH] Password reset code for account: %s%n", maskEmail(email));
            System.out.printf("[DEV AUTH] Verification code: %s%n", code);
            System.out.printf("[DEV AUTH] Expires: %s (15 minutes)%n", expiresAt);
            System.out.printf("===========================================================%n%n");
        } else {
            log.info("Password reset initiated for account {} (OTP logging disabled).", maskEmail(email));
        }
    }

    /**
     * Validates the supplied code for the given email.
     *
     * @param email normalised email
     * @param code  the 6-digit code entered by the user
     * @throws IllegalArgumentException if the code is invalid, expired, already used,
     *                                  or the attempt limit is exceeded
     */
    public void validateCode(String email, String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("Verification code is required.");
        }
        String trimmedCode = code.trim();
        Instant now = Instant.now();
        String[] failureMessage = new String[1];

        activeTokens.compute(email, (k, entry) -> {
            if (entry == null) {
                failureMessage[0] =
                        "No active verification code for this account. Please request a new code.";
                return null;
            }
            if (entry.used()) {
                failureMessage[0] =
                        "This verification code has already been used. Please request a new code.";
                return null;
            }
            if (now.isAfter(entry.expiresAt())) {
                failureMessage[0] =
                        "This verification code has expired. Please request a new code.";
                return null;
            }
            if (entry.attempts() >= MAX_ATTEMPTS) {
                failureMessage[0] =
                        "Too many incorrect attempts. Please request a new verification code.";
                return null;
            }
            if (!entry.code().equals(trimmedCode)) {
                ResetEntry updated = entry.withAttempt();
                int remaining = MAX_ATTEMPTS - updated.attempts();
                failureMessage[0] =
                        "Invalid verification code. " + remaining + " attempt(s) remaining.";
                return updated;
            }
            return entry;
        });

        if (failureMessage[0] != null) {
            throw new IllegalArgumentException(failureMessage[0]);
        }
    }

    /**
     * Marks the code for the given email as consumed so it cannot be reused.
     * Must be called atomically after the password has been successfully changed.
     *
     * @param email normalised email
     */
    public void consumeCode(String email) {
        activeTokens.compute(email, (k, v) -> v == null ? null : v.asUsed());
        log.info("Password reset code consumed for account.");
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    private boolean isProdProfileActive() {
        if (activeProfiles == null || activeProfiles.isBlank()) {
            return false;
        }
        for (String profile : activeProfiles.split(",")) {
            if ("prod".equalsIgnoreCase(profile.trim())) {
                return true;
            }
        }
        return false;
    }

    private String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return "***";
        }
        int atIdx = email.indexOf('@');
        if (atIdx <= 0) {
            return email.substring(0, Math.min(2, email.length())) + "***";
        }
        String local = email.substring(0, atIdx);
        String domain = email.substring(atIdx);
        String prefix = local.substring(0, Math.min(2, local.length()));
        return prefix + "***" + domain;
    }

    private String generateCode() {
        // 6-digit code: 000000 – 999999
        int code = secureRandom.nextInt(1_000_000);
        return String.format("%06d", code);
    }

    private Bucket newRateBucket(String email) {
        Bandwidth limit = Bandwidth.classic(
                RATE_LIMIT_REQUESTS,
                Refill.intervally(RATE_LIMIT_REQUESTS, RATE_LIMIT_WINDOW)
        );
        return Bucket.builder().addLimit(limit).build();
    }

    // ── Immutable token record ────────────────────────────────────────────────

    /**
     * Immutable snapshot of a reset-code entry.
     * Using a plain record keeps concurrency straightforward: reads and writes
     * both go through the ConcurrentHashMap's compute methods.
     */
    record ResetEntry(String code, Instant expiresAt, int attempts, boolean used) {
        ResetEntry(String code, Instant expiresAt) {
            this(code, expiresAt, 0, false);
        }

        ResetEntry withAttempt() {
            return new ResetEntry(code, expiresAt, attempts + 1, used);
        }

        ResetEntry asUsed() {
            return new ResetEntry(code, expiresAt, attempts, true);
        }
    }
}
