package com.project.ragchat.security;

import com.project.ragchat.service.JwtService;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * JWT Authentication Filter — runs once per HTTP request (guaranteed by OncePerRequestFilter).
 *
 * Processing flow:
 * 1. Extract "Authorization: Bearer <token>" header
 * 2. Validate the JWT signature and expiry
 * 3. Load the user from DB (ensures the user still exists and isn't locked)
 * 4. Set the authentication in the SecurityContext so downstream code
 *    (controllers, services) can call SecurityContextHolder.getContext().getAuthentication()
 *
 * Design: We explicitly skip setting auth if SecurityContext already has one.
 * This prevents re-authentication on every filter invocation in a filter chain.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtService jwtService;
    private final UserDetailsService userDetailsService;

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain
    ) throws ServletException, IOException {

        final String authHeader = request.getHeader("Authorization");

        // Skip filter if no Bearer token present — request will fail Spring Security's
        // authorization check if the endpoint requires authentication
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            filterChain.doFilter(request, response);
            return;
        }

        final String jwt = authHeader.substring(7);  // Strip "Bearer " prefix

        try {
            final String userEmail = jwtService.extractUsername(jwt);

            // Only proceed if we got a username AND no auth is already set in context
            if (userEmail != null && SecurityContextHolder.getContext().getAuthentication() == null) {
                UserDetails userDetails = userDetailsService.loadUserByUsername(userEmail);

                if (jwtService.isTokenValid(jwt, userDetails)) {
                    // Create auth token with granted authorities from UserDetails
                    UsernamePasswordAuthenticationToken authToken =
                            new UsernamePasswordAuthenticationToken(
                                    userDetails,
                                    null,                           // Credentials null — already validated
                                    userDetails.getAuthorities()
                            );
                    authToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));

                    // Set in SecurityContext — this is what makes the request "authenticated"
                    SecurityContextHolder.getContext().setAuthentication(authToken);
                }
            }
        } catch (ExpiredJwtException e) {
            // Don't set auth — request will be rejected as 401 by Spring Security
            log.debug("Rejected expired JWT.");
        } catch (JwtException | IllegalArgumentException e) {
            // Covers signature, malformed, unsupported, and empty-claims tokens.
            // Token contents and parser messages are never logged.
            log.debug("Rejected invalid JWT ({}).", e.getClass().getSimpleName());
        } catch (UsernameNotFoundException e) {
            // Valid signature but the account no longer exists. Never log the email (PII).
            log.debug("Rejected JWT for a user account that no longer exists.");
        } catch (Exception e) {
            log.warn("Unexpected JWT processing error ({}).", e.getClass().getSimpleName());
        }

        filterChain.doFilter(request, response);
    }
}
