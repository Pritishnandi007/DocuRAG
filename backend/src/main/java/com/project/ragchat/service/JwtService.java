package com.project.ragchat.service;

import io.jsonwebtoken.*;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * JWT generation and validation service.
 *
 * Design decisions (worth explaining in interviews):
 *
 * 1. Algorithm: HS256 (HMAC-SHA256) — symmetric signing using a secret key.
 *    Adequate for a monolithic app where token is both issued and verified by us.
 *    Use RS256 (asymmetric) if you ever need external services to verify tokens
 *    without sharing the secret.
 *
 * 2. Secret key: Decoded from a Base64-encoded env var. We require at least
 *    256 bits (32 bytes) to meet HS256 security requirements.
 *
 * 3. Claims: We only store the email (subject) + expiry. We don't store the userId
 *    in the token — we do a DB lookup from email on each request. This adds one DB
 *    round-trip but means a deleted user's token immediately stops working
 *    without needing a token blacklist.
 *
 * 4. Expiry: Configurable via env var, default 24 hours. No refresh tokens in
 *    this version (acceptable for a portfolio project); can be added later.
 */
@Service
@Slf4j
public class JwtService {

    @Value("${jwt.secret}")
    private String secretKey;

    @Value("${jwt.expiration-ms}")
    private long expirationMs;

    // ── Token generation ──────────────────────────────────────────────────────

    public String generateToken(UserDetails userDetails) {
        return generateToken(new HashMap<>(), userDetails);
    }

    public String generateToken(Map<String, Object> extraClaims, UserDetails userDetails) {
        return Jwts.builder()
                .claims(extraClaims)
                .subject(userDetails.getUsername())   // username = email in our User entity
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + expirationMs))
                .signWith(getSigningKey())
                .compact();
    }

    public long getExpirationMs() {
        return expirationMs;
    }

    // ── Token validation ──────────────────────────────────────────────────────

    public boolean isTokenValid(String token, UserDetails userDetails) {
        final String username = extractUsername(token);
        return username.equals(userDetails.getUsername()) && !isTokenExpired(token);
    }

    // ── Claim extraction ──────────────────────────────────────────────────────

    public String extractUsername(String token) {
        return extractClaim(token, Claims::getSubject);
    }

    public Date extractExpiration(String token) {
        return extractClaim(token, Claims::getExpiration);
    }

    public <T> T extractClaim(String token, Function<Claims, T> claimsResolver) {
        final Claims claims = extractAllClaims(token);
        return claimsResolver.apply(claims);
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    private boolean isTokenExpired(String token) {
        return extractExpiration(token).before(new Date());
    }

    private Claims extractAllClaims(String token) {
        return Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    /**
     * Derives a javax.crypto.SecretKey from the Base64-encoded secret string.
     * JJWT 0.12.x requires using Keys.hmacShaKeyFor() — the old Keys.secretKeyFor()
     * API was removed. This is called once per request validation, which is cheap.
     */
    private SecretKey getSigningKey() {
        byte[] keyBytes = Decoders.BASE64.decode(secretKey);
        return Keys.hmacShaKeyFor(keyBytes);
    }
}
