package com.project.ragchat.model.entity;

import jakarta.persistence.*;
import lombok.*;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * User entity — implements UserDetails so Spring Security can use it directly.
 *
 * Design notes:
 * - UUID primary key instead of auto-increment long: avoids leaking user count
 *   via sequential IDs (a common interview question). Also safe to expose in URLs.
 * - passwordHash field is named explicitly to make it obvious it's never plaintext.
 * - email is the unique login identifier (not a separate username field).
 * - Role is a simple enum for now; can be extended to a join table for RBAC.
 */
@Entity
@Table(name = "users", indexes = {
        @Index(name = "idx_users_email", columnList = "email", unique = true)
})
@Data
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User implements UserDetails {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    private UUID id;

    @Column(nullable = false, unique = true, length = 255)
    private String email;

    /**
     * Stored as BCrypt hash — NEVER the plaintext password.
     * This field must never appear in any API response DTO.
     */
    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(nullable = false, length = 100)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private Role role = Role.USER;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    // ── UserDetails interface ────────────────────────────────────────────────

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role.name()));
    }

    /**
     * Returns the BCrypt hash — Spring Security uses this for password comparison
     * via PasswordEncoder.matches(rawPassword, hash).
     */
    @Override
    public String getPassword() {
        return passwordHash;
    }

    /**
     * Spring Security's username concept maps to our email field.
     */
    @Override
    public String getUsername() {
        return email;
    }

    @Override
    public boolean isAccountNonExpired() { return true; }

    @Override
    public boolean isAccountNonLocked() { return true; }

    @Override
    public boolean isCredentialsNonExpired() { return true; }

    @Override
    public boolean isEnabled() { return true; }

    public enum Role {
        USER, ADMIN
    }
}
