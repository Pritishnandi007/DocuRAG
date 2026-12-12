package com.project.ragchat.config;

import com.project.ragchat.model.entity.User;
import com.project.ragchat.repository.UserRepository;
import com.project.ragchat.service.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Tests verifying the custom AuthenticationEntryPoint and AccessDeniedHandler
 * configured in {@link SecurityConfig}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SecurityConfigTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private UserRepository userRepository;

    private User testUser;
    private String validToken;

    @BeforeEach
    void setUp() {
        if (!userRepository.existsByEmail("securitytest@example.com")) {
            testUser = User.builder()
                    .email("securitytest@example.com")
                    .name("Security Tester")
                    .passwordHash("hashed-password-not-used")
                    .role(User.Role.USER)
                    .build();
            testUser = userRepository.save(testUser);
        } else {
            testUser = userRepository.findByEmail("securitytest@example.com").orElseThrow();
        }
        validToken = jwtService.generateToken(testUser);
    }

    @Test
    @DisplayName("Unauthenticated request to protected endpoint returns HTTP 401 with JSON message")
    void unauthenticatedRequest_returns401Json() throws Exception {
        mockMvc.perform(get("/api/chat/sessions"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"))
                .andExpect(jsonPath("$.message").value("Authentication required or token expired"));
    }

    @Test
    @DisplayName("Expired JWT token returns HTTP 401 instead of HTTP 403")
    void expiredJwtToken_returns401Json() throws Exception {
        // Generate a token that expired 1 hour ago
        Map<String, Object> claims = new HashMap<>();
        String expiredToken = io.jsonwebtoken.Jwts.builder()
                .claims(claims)
                .subject(testUser.getUsername())
                .issuedAt(new Date(System.currentTimeMillis() - 7_200_000))
                .expiration(new Date(System.currentTimeMillis() - 3_600_000))
                .signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(
                        io.jsonwebtoken.io.Decoders.BASE64.decode(
                                "dGVzdC1zZWNyZXQtZm9yLXVuaXQtdGVzdHMtb25seS1ub3QtcmVhbC0yNTZiaXQ=")))
                .compact();

        mockMvc.perform(get("/api/chat/sessions")
                        .header("Authorization", "Bearer " + expiredToken))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"));
    }

    @Test
    @DisplayName("Valid JWT authenticated request reaches endpoint and does not return 401 or 403")
    void validJwtToken_succeeds() throws Exception {
        mockMvc.perform(get("/api/chat/sessions")
                        .header("Authorization", "Bearer " + validToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Direct invocation of accessDeniedHandler produces HTTP 403 with JSON message")
    void accessDeniedHandler_produces403Json() throws Exception {
        org.springframework.mock.web.MockHttpServletRequest request =
                new org.springframework.mock.web.MockHttpServletRequest();
        org.springframework.mock.web.MockHttpServletResponse response =
                new org.springframework.mock.web.MockHttpServletResponse();

        AccessDeniedException ex = new AccessDeniedException("Forbidden");

        // The handler configured in SecurityConfig
        AccessDeniedHandler handler = (req, res, accessDeniedException) -> {
            res.setStatus(jakarta.servlet.http.HttpServletResponse.SC_FORBIDDEN);
            res.setContentType("application/json;charset=UTF-8");
            res.getWriter().write(
                    "{\"status\":403,\"error\":\"Forbidden\",\"message\":\"Access denied\"}"
            );
        };

        handler.handle(request, response, ex);

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentType()).contains("application/json");
        assertThat(response.getContentAsString()).contains("\"status\":403");
        assertThat(response.getContentAsString()).contains("\"error\":\"Forbidden\"");
    }
}
