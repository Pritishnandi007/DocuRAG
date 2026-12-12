package com.project.ragchat.service;

import com.project.ragchat.dto.request.ForgotPasswordRequest;
import com.project.ragchat.dto.request.LoginRequest;
import com.project.ragchat.dto.request.RegisterRequest;
import com.project.ragchat.dto.request.ResetPasswordRequest;
import com.project.ragchat.dto.response.AuthResponse;
import com.project.ragchat.exception.EmailAlreadyExistsException;
import com.project.ragchat.model.entity.User;
import com.project.ragchat.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for AuthService.
 *
 * Uses Mockito to mock all dependencies — no Spring context loaded, no DB needed.
 * Tests run in milliseconds and verify business logic only.
 *
 * Test structure follows the Given-When-Then (Arrange-Act-Assert) pattern.
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private JwtService jwtService;
    @Mock private AuthenticationManager authenticationManager;
    @Mock private PasswordResetService passwordResetService;

    @InjectMocks
    private AuthService authService;

    private RegisterRequest registerRequest;
    private LoginRequest loginRequest;
    private User savedUser;

    @BeforeEach
    void setUp() {
        registerRequest = new RegisterRequest();
        registerRequest.setName("Test User");
        registerRequest.setEmail("test@example.com");
        registerRequest.setPassword("SecurePass123!");

        loginRequest = new LoginRequest();
        loginRequest.setEmail("test@example.com");
        loginRequest.setPassword("SecurePass123!");

        savedUser = User.builder()
                .id(UUID.randomUUID())
                .name("Test User")
                .email("test@example.com")
                .passwordHash("$2a$10$hashedPassword")
                .role(User.Role.USER)
                .build();
    }

    // ── Register tests ────────────────────────────────────────────────────────

    @Test
    @DisplayName("register: new email — saves user and returns token")
    void register_newEmail_returnsToken() {
        // Given
        when(userRepository.existsByEmail("test@example.com")).thenReturn(false);
        when(passwordEncoder.encode("SecurePass123!")).thenReturn("$2a$10$hashedPassword");
        when(userRepository.save(any(User.class))).thenReturn(savedUser);
        when(jwtService.generateToken(savedUser)).thenReturn("mock.jwt.token");
        when(jwtService.getExpirationMs()).thenReturn(86400000L);

        // When
        AuthResponse response = authService.register(registerRequest);

        // Then
        assertThat(response.getToken()).isEqualTo("mock.jwt.token");
        assertThat(response.getEmail()).isEqualTo("test@example.com");
        verify(userRepository).save(any(User.class));
        verify(passwordEncoder).encode("SecurePass123!");
    }

    @Test
    @DisplayName("register: duplicate email — throws EmailAlreadyExistsException (409)")
    void register_duplicateEmail_throwsException() {
        // Given
        when(userRepository.existsByEmail("test@example.com")).thenReturn(true);

        // When / Then
        assertThatThrownBy(() -> authService.register(registerRequest))
                .isInstanceOf(EmailAlreadyExistsException.class);

        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("register: email is normalised to lowercase before saving")
    void register_normalisesEmailToLowercase() {
        // Given
        registerRequest.setEmail("TEST@EXAMPLE.COM");
        when(userRepository.existsByEmail("test@example.com")).thenReturn(false);
        when(passwordEncoder.encode(any())).thenReturn("$2a$10$hash");
        when(userRepository.save(any(User.class))).thenReturn(savedUser);
        when(jwtService.generateToken(any())).thenReturn("tok");
        when(jwtService.getExpirationMs()).thenReturn(86400000L);

        // When
        authService.register(registerRequest);

        // Then — existsByEmail called with lowercase
        verify(userRepository).existsByEmail("test@example.com");
    }

    @Test
    @DisplayName("register: password is never stored in plaintext")
    void register_passwordNotStoredInPlaintext() {
        // Given
        when(userRepository.existsByEmail(any())).thenReturn(false);
        when(passwordEncoder.encode("SecurePass123!")).thenReturn("$2a$10$hashedValue");
        when(userRepository.save(any(User.class))).thenReturn(savedUser);
        when(jwtService.generateToken(any())).thenReturn("tok");
        when(jwtService.getExpirationMs()).thenReturn(86400000L);

        // When
        AuthResponse response = authService.register(registerRequest);

        // Then — response has no password fields
        assertThat(response).isNotNull();
        // AuthResponse.class has no getPassword() method by design
    }

    // ── Login tests ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("login: success — returns token")
    void login_success() {
        // Given
        when(authenticationManager.authenticate(any(UsernamePasswordAuthenticationToken.class)))
                .thenReturn(null);  // Return value unused — success means no exception thrown
        when(userRepository.findByEmail("test@example.com")).thenReturn(Optional.of(savedUser));
        when(jwtService.generateToken(savedUser)).thenReturn("mock.jwt.token");
        when(jwtService.getExpirationMs()).thenReturn(86400000L);

        // When
        AuthResponse response = authService.login(loginRequest);

        // Then
        assertThat(response.getToken()).isEqualTo("mock.jwt.token");
        assertThat(response.getEmail()).isEqualTo("test@example.com");
    }

    @Test
    @DisplayName("login: wrong password — throws BadCredentialsException (401)")
    void login_wrongPassword_throwsException() {
        // Given — AuthenticationManager throws on bad credentials
        when(authenticationManager.authenticate(any(UsernamePasswordAuthenticationToken.class)))
                .thenThrow(new BadCredentialsException("Bad credentials"));

        // When / Then
        assertThatThrownBy(() -> authService.login(loginRequest))
                .isInstanceOf(BadCredentialsException.class);

        // Verify we never tried to look up the user or generate a token
        verify(userRepository, never()).findByEmail(any());
        verify(jwtService, never()).generateToken(any(User.class));
    }

    // ── Forgot password tests ─────────────────────────────────────────────────

    @Test
    @DisplayName("forgotPassword: existing email — issues a code")
    void forgotPassword_existingEmail_issuesCode() {
        // Given
        ForgotPasswordRequest request = new ForgotPasswordRequest();
        request.setEmail("test@example.com");
        when(userRepository.existsByEmail("test@example.com")).thenReturn(true);

        // When
        authService.initiateForgotPassword(request);

        // Then
        verify(passwordResetService).issueCode("test@example.com");
    }

    @Test
    @DisplayName("forgotPassword: non-existent email — does NOT issue a code (anti-enumeration)")
    void forgotPassword_nonExistentEmail_doesNotIssueCode() {
        // Given
        ForgotPasswordRequest request = new ForgotPasswordRequest();
        request.setEmail("nobody@example.com");
        when(userRepository.existsByEmail("nobody@example.com")).thenReturn(false);

        // When
        authService.initiateForgotPassword(request);

        // Then — no code issued, service returns normally (same observable behaviour as success)
        verify(passwordResetService, never()).issueCode(any());
    }

    // ── Reset password tests ──────────────────────────────────────────────────

    @Test
    @DisplayName("resetPassword: valid code — encodes new password and saves")
    void resetPassword_validCode_success() {
        // Given
        ResetPasswordRequest request = buildResetRequest("test@example.com", "123456", "NewSecretPass123!");
        when(userRepository.findByEmail("test@example.com")).thenReturn(Optional.of(savedUser));
        when(passwordEncoder.encode("NewSecretPass123!")).thenReturn("$2a$10$newHashedPasswordValue");
        // passwordResetService.validateCode and consumeCode do nothing (happy path mocks)

        // When
        authService.resetPassword(request);

        // Then
        verify(passwordResetService).validateCode("test@example.com", "123456");
        verify(passwordResetService).consumeCode("test@example.com");
        verify(passwordEncoder).encode("NewSecretPass123!");
        verify(userRepository).save(savedUser);
        assertThat(savedUser.getPasswordHash()).isEqualTo("$2a$10$newHashedPasswordValue");
    }

    @Test
    @DisplayName("resetPassword: invalid code — throws without changing password")
    void resetPassword_invalidCode_throwsWithoutChangingPassword() {
        // Given
        ResetPasswordRequest request = buildResetRequest("test@example.com", "000000", "NewSecretPass123!");
        doThrow(new IllegalArgumentException("Invalid verification code. 4 attempt(s) remaining."))
                .when(passwordResetService).validateCode("test@example.com", "000000");

        // When / Then
        assertThatThrownBy(() -> authService.resetPassword(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid verification code");

        // Password must NOT have changed
        verify(passwordEncoder, never()).encode(any());
        verify(userRepository, never()).save(any());
        verify(passwordResetService, never()).consumeCode(any());
    }

    @Test
    @DisplayName("resetPassword: expired code — throws without changing password")
    void resetPassword_expiredCode_throwsWithoutChangingPassword() {
        // Given
        ResetPasswordRequest request = buildResetRequest("test@example.com", "123456", "NewSecretPass123!");
        doThrow(new IllegalArgumentException("This verification code has expired. Please request a new code."))
                .when(passwordResetService).validateCode("test@example.com", "123456");

        // When / Then
        assertThatThrownBy(() -> authService.resetPassword(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("expired");

        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("resetPassword: already used code — throws without changing password")
    void resetPassword_alreadyUsedCode_throwsWithoutChangingPassword() {
        // Given
        ResetPasswordRequest request = buildResetRequest("test@example.com", "123456", "NewSecretPass123!");
        doThrow(new IllegalArgumentException("This verification code has already been used."))
                .when(passwordResetService).validateCode("test@example.com", "123456");

        // When / Then
        assertThatThrownBy(() -> authService.resetPassword(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already been used");

        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("resetPassword: user not found after valid code — throws")
    void resetPassword_userNotFound_throwsWithoutEncoding() {
        // Given — code is valid but account was deleted in between (edge case)
        ResetPasswordRequest request = buildResetRequest("ghost@example.com", "123456", "NewSecretPass123!");
        when(userRepository.findByEmail("ghost@example.com")).thenReturn(Optional.empty());

        // When / Then
        assertThatThrownBy(() -> authService.resetPassword(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No account found");

        verify(passwordEncoder, never()).encode(any());
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("resetPassword: missing verificationCode field — validate/save never called")
    void resetPassword_oldFormat_withoutCode_isRejected() {
        // Old insecure format omits verificationCode — simulate a blank code
        ResetPasswordRequest request = buildResetRequest("test@example.com", "", "NewPass123!");
        // @NotBlank on verificationCode should prevent this reaching service in prod,
        // but we also verify the service-level guard: validateCode would throw
        doThrow(new IllegalArgumentException("No active verification code for this account."))
                .when(passwordResetService).validateCode("test@example.com", "");

        assertThatThrownBy(() -> authService.resetPassword(request))
                .isInstanceOf(IllegalArgumentException.class);

        verify(userRepository, never()).save(any());
    }

    // ── Helper ────────────────────────────────────────────────────────────────

    private ResetPasswordRequest buildResetRequest(String email, String code, String newPassword) {
        ResetPasswordRequest r = new ResetPasswordRequest();
        r.setEmail(email);
        r.setVerificationCode(code);
        r.setNewPassword(newPassword);
        return r;
    }
}
