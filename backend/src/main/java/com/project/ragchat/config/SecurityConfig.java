package com.project.ragchat.config;

import com.project.ragchat.security.JwtAuthFilter;
import com.project.ragchat.security.UserDetailsServiceImpl;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.net.URI;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Spring Security configuration — the main entry point for all security rules.
 *
 * Key design decisions:
 *
 * 1. STATELESS sessions: We use JWT, so Spring Security never creates an HTTP session.
 *    This is the correct architecture for REST APIs consumed by SPAs.
 *
 * 2. CSRF disabled: CSRF protection is for browser-based form submissions that use
 *    session cookies. Since we're using JWT in Authorization headers (not cookies),
 *    CSRF attacks are not applicable.
 *
 * 3. CORS: Restricted to the React frontend origin only (configurable via env var).
 *    In production this would be your deployed frontend URL.
 *
 * 4. BCrypt with default strength (10 rounds): The OWASP-recommended minimum.
 *    Increasing rounds makes brute force harder but slows login — 10 is the
 *    industry-standard balance for a web app.
 */
@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
@Slf4j
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final UserDetailsServiceImpl userDetailsService;

    @Value("${cors.allowed-origin}")
    private String allowedOrigin;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)  // Safe: we use JWT, not session cookies
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, authException) -> {
                            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                            response.setContentType("application/json;charset=UTF-8");
                            response.getWriter().write(
                                    "{\"status\":401,\"error\":\"Unauthorized\",\"message\":\"Authentication required or token expired\"}"
                            );
                        })
                        .accessDeniedHandler((request, response, accessDeniedException) -> {
                            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                            response.setContentType("application/json;charset=UTF-8");
                            response.getWriter().write(
                                    "{\"status\":403,\"error\":\"Forbidden\",\"message\":\"Access denied\"}"
                            );
                        })
                )
                .authorizeHttpRequests(auth -> auth
                        // Public endpoints — no JWT required
                        .requestMatchers("/api/auth/**").permitAll()
                        // Actuator health endpoint — useful for Docker health checks
                        .requestMatchers("/actuator/health").permitAll()
                        // All other requests require a valid JWT
                        .anyRequest().authenticated()
                )
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)
                )
                .authenticationProvider(authenticationProvider())
                // Insert JWT filter BEFORE Spring's default username/password filter
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    /**
     * Configures CORS — only allows requests from the React frontend origin.
     * This prevents other websites from making API calls on behalf of a user.
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        List<String> origins = parseAllowedOrigins(allowedOrigin);
        log.info("CORS allowed origins configured: {}", origins);

        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(origins);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept"));
        config.setExposedHeaders(List.of("Authorization"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);  // Cache preflight for 1 hour

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }

    /**
     * Parses the {@code cors.allowed-origin} property into an explicit origin allow-list.
     *
     * <ul>
     *   <li>Accepts a single origin or a comma-separated list (as supplied by docker-compose).</li>
     *   <li>Trims whitespace, ignores empty entries, removes trailing slashes, and de-duplicates.</li>
     *   <li>Rejects wildcards because credentials are enabled (CORS spec forbids {@code *} with credentials).</li>
     *   <li>Rejects entries that are not absolute http/https origins (scheme + host [+ port], no path).</li>
     *   <li>Fails fast on empty configuration rather than silently blocking all browsers.</li>
     * </ul>
     */
    static List<String> parseAllowedOrigins(String rawOrigins) {
        if (rawOrigins == null || rawOrigins.isBlank()) {
            throw new IllegalStateException("cors.allowed-origin must contain at least one origin");
        }

        Set<String> origins = new LinkedHashSet<>();
        for (String candidate : rawOrigins.split(",")) {
            String origin = candidate.trim();
            if (origin.isEmpty()) {
                continue;
            }
            while (origin.endsWith("/")) {
                origin = origin.substring(0, origin.length() - 1);
            }
            if (origin.contains("*")) {
                throw new IllegalStateException(
                        "Wildcard CORS origins are not permitted when credentials are enabled");
            }
            URI uri;
            try {
                uri = URI.create(origin);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("Invalid CORS origin: " + origin);
            }
            String scheme = uri.getScheme();
            boolean validScheme = "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
            boolean hasPath = uri.getRawPath() != null && !uri.getRawPath().isEmpty();
            if (!validScheme || uri.getHost() == null || hasPath
                    || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getUserInfo() != null) {
                throw new IllegalStateException("Invalid CORS origin: " + origin);
            }
            origins.add(origin);
        }

        if (origins.isEmpty()) {
            throw new IllegalStateException("cors.allowed-origin must contain at least one origin");
        }
        return List.copyOf(origins);
    }

    /**
     * DaoAuthenticationProvider wires our UserDetailsService + PasswordEncoder together.
     * Spring Security calls this during AuthenticationManager.authenticate().
     */
    @Bean
    public AuthenticationProvider authenticationProvider() {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider();
        provider.setUserDetailsService(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder());
        return provider;
    }

    /**
     * BCrypt with cost factor 10 — OWASP recommended minimum.
     * This is a Spring bean so it can be injected wherever password hashing is needed.
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * AuthenticationManager is needed by AuthService to manually trigger authentication.
     * Spring Boot doesn't expose it as a bean by default — this getter does so.
     */
    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config)
            throws Exception {
        return config.getAuthenticationManager();
    }
}
