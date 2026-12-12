package com.project.ragchat.service;

import com.project.ragchat.dto.request.ForgotPasswordRequest;
import com.project.ragchat.dto.request.LoginRequest;
import com.project.ragchat.dto.request.RegisterRequest;
import com.project.ragchat.dto.request.ResetPasswordRequest;
import com.project.ragchat.dto.response.AuthResponse;
import com.project.ragchat.exception.EmailAlreadyExistsException;
import com.project.ragchat.model.entity.User;
import com.project.ragchat.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Business logic for user registration and authentication.
 *
 * Why use AuthenticationManager for login instead of manual password comparison?
 * AuthenticationManager.authenticate() does the password check AND fires all
 * Spring Security events (like account-locked checks). It's the correct abstraction
 * and also throws BadCredentialsException automatically on wrong credentials,
 * which our GlobalExceptionHandler converts to a consistent 401 response.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuthenticationManager authenticationManager;
    private final PasswordResetService passwordResetService;

    /**
     * Registers a new user.
     *
     * @throws EmailAlreadyExistsException if the email is already taken (maps to 409)
     */
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String normalizedEmail = request.getEmail().trim().toLowerCase();
        String trimmedName = request.getName().trim();
        if (trimmedName.length() < 2) {
            throw new IllegalArgumentException("Name must be between 2 and 100 characters");
        }

        // Check for duplicate email before attempting to save
        if (userRepository.existsByEmail(normalizedEmail)) {
            throw new EmailAlreadyExistsException(normalizedEmail);
        }

        User user = User.builder()
                .name(trimmedName)
                .email(normalizedEmail)   // Normalize email to lowercase
                .passwordHash(passwordEncoder.encode(request.getPassword()))  // BCrypt hash
                .role(User.Role.USER)
                .build();

        User savedUser = userRepository.save(user);
        log.info("New user registered: {}", savedUser.getEmail());

        String token = jwtService.generateToken(savedUser);
        return buildAuthResponse(token, savedUser);
    }

    /**
     * Authenticates an existing user.
     * Throws BadCredentialsException (→ 401) if credentials don't match.
     */
    public AuthResponse login(LoginRequest request) {
        String normalizedEmail = request.getEmail().trim().toLowerCase();

        // This call will throw BadCredentialsException if wrong — handled globally
        authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(
                        normalizedEmail,
                        request.getPassword()
                )
        );

        User user = userRepository.findByEmail(normalizedEmail)
                .orElseThrow();  // Can't happen — authentication above would have thrown

        String token = jwtService.generateToken(user);
        log.info("User logged in: {}", user.getEmail());
        return buildAuthResponse(token, user);
    }

    /**
     * Step 1 of password recovery: issue a verification code.
     *
     * Always returns a generic response to avoid revealing whether an email is registered
     * (prevents account enumeration). The code is emitted only to the local console.
     */
    public void initiateForgotPassword(ForgotPasswordRequest request) {
        String email = request.getEmail().toLowerCase().trim();

        // Check existence but do NOT reveal the result in the API response
        if (userRepository.existsByEmail(email)) {
            // Only issue a code when the account actually exists
            passwordResetService.issueCode(email);
        } else {
            log.debug("Forgot-password requested for non-existent email — no code issued.");
        }
        // Response is the same generic message either way (handled in controller)
    }

    /**
     * Step 2 of password recovery: validate code and update password atomically.
     *
     * Preserves User ID, email, role, created_at, and all document ownership links.
     * Hashes the new password with the exact same BCryptPasswordEncoder.
     *
     * NOTE on session invalidation: existing JWTs remain valid until their natural
     * expiry (default 24 h). For local-dev this is acceptable. In production, add a
     * passwordChangedAt timestamp to User and reject JWTs issued before that timestamp
     * in JwtAuthFilter.
     */
    @Transactional
    public void resetPassword(ResetPasswordRequest request) {
        String email = request.getEmail().toLowerCase().trim();

        // Validate code BEFORE touching the DB; throws IllegalArgumentException on failure
        passwordResetService.validateCode(email, request.getVerificationCode());

        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException(
                        "No account found for this email address."));

        // Atomically consume the code so it cannot be replayed
        passwordResetService.consumeCode(email);

        user.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        userRepository.save(user);
        log.info("Password successfully updated for user: {}", email);
    }

    // ── Helper ────────────────────────────────────────────────────────────────

    private AuthResponse buildAuthResponse(String token, User user) {
        return AuthResponse.builder()
                .token(token)
                .tokenType("Bearer")
                .expiresIn(jwtService.getExpirationMs())
                .userId(user.getId())
                .email(user.getEmail())
                .name(user.getName())
                .role(user.getRole().name())
                .build();
        // NOTE: passwordHash is intentionally NOT included in the DTO
    }
}
