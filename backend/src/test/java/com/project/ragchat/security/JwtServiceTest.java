package com.project.ragchat.security;

import com.project.ragchat.service.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.context.ActiveProfiles;

import java.util.Collections;
import java.util.Date;

import static org.assertj.core.api.Assertions.*;

/**
 * Integration-style tests for JwtService — loads the Spring context with
 * test config (H2 + dummy secrets from test/resources/application.yml).
 *
 * We use @SpringBootTest here instead of plain Mockito because JwtService
 * reads the jwt.secret via @Value, which needs the Spring context to inject.
 */
@SpringBootTest
@ActiveProfiles("test")
class JwtServiceTest {

    @Autowired
    private JwtService jwtService;

    private UserDetails userDetails;

    @BeforeEach
    void setUp() {
        userDetails = User.builder()
                .username("test@example.com")
                .password("hashedpassword")
                .authorities(Collections.emptyList())
                .build();
    }

    @Test
    @DisplayName("generateToken: produces a non-blank token")
    void generateToken_producesToken() {
        String token = jwtService.generateToken(userDetails);
        assertThat(token).isNotBlank();
        // JWT format: header.payload.signature
        assertThat(token.split("\\.")).hasSize(3);
    }

    @Test
    @DisplayName("extractUsername: returns the correct email from token")
    void extractUsername_returnsEmail() {
        String token = jwtService.generateToken(userDetails);
        String username = jwtService.extractUsername(token);
        assertThat(username).isEqualTo("test@example.com");
    }

    @Test
    @DisplayName("isTokenValid: returns true for a freshly generated token")
    void isTokenValid_freshToken_returnsTrue() {
        String token = jwtService.generateToken(userDetails);
        assertThat(jwtService.isTokenValid(token, userDetails)).isTrue();
    }

    @Test
    @DisplayName("isTokenValid: returns false for wrong user")
    void isTokenValid_wrongUser_returnsFalse() {
        String token = jwtService.generateToken(userDetails);

        UserDetails differentUser = User.builder()
                .username("other@example.com")
                .password("other")
                .authorities(Collections.emptyList())
                .build();

        assertThat(jwtService.isTokenValid(token, differentUser)).isFalse();
    }

    @Test
    @DisplayName("extractExpiration: expiry is in the future for a new token")
    void extractExpiration_isInFuture() {
        String token = jwtService.generateToken(userDetails);
        Date expiration = jwtService.extractExpiration(token);
        assertThat(expiration).isAfter(new Date());
    }

    @Test
    @DisplayName("generateToken: two tokens for the same user are different (due to timestamp)")
    void generateToken_differentTimestamps_differentTokens() throws InterruptedException {
        String token1 = jwtService.generateToken(userDetails);
        Thread.sleep(1000);  // 1s gap ensures different iat claim
        String token2 = jwtService.generateToken(userDetails);
        assertThat(token1).isNotEqualTo(token2);
    }
}
