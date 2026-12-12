package com.project.ragchat.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for {@link SecurityConfig#parseAllowedOrigins(String)}.
 */
class CorsOriginParsingTest {

    @Test
    @DisplayName("Single origin is preserved exactly (local default)")
    void singleOrigin_preserved() {
        assertThat(SecurityConfig.parseAllowedOrigins("http://localhost:3000"))
                .containsExactly("http://localhost:3000");
    }

    @Test
    @DisplayName("Comma-separated docker-compose default is split into two origins")
    void dockerComposeDefault_splitIntoTwoOrigins() {
        assertThat(SecurityConfig.parseAllowedOrigins("http://localhost,http://localhost:3000"))
                .containsExactly("http://localhost", "http://localhost:3000");
    }

    @Test
    @DisplayName("Whitespace is trimmed, empty entries ignored, trailing slashes removed, duplicates collapsed")
    void whitespaceEmptyTrailingSlashAndDuplicates_normalized() {
        assertThat(SecurityConfig.parseAllowedOrigins(
                "  http://localhost:3000 , ,https://docurag.example.com/ ,http://localhost:3000,  "))
                .containsExactly("http://localhost:3000", "https://docurag.example.com");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", ",", " , , "})
    @DisplayName("Null, blank, or separator-only configuration fails fast")
    void emptyConfiguration_failsFast(String raw) {
        assertThatThrownBy(() -> SecurityConfig.parseAllowedOrigins(raw))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("at least one origin");
    }

    @ParameterizedTest
    @ValueSource(strings = {"*", "http://localhost:3000,*", "https://*.example.com"})
    @DisplayName("Wildcard origins are rejected because credentials are enabled")
    void wildcardOrigins_rejected(String raw) {
        assertThatThrownBy(() -> SecurityConfig.parseAllowedOrigins(raw))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Wildcard");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "localhost:3000",
            "ftp://localhost",
            "http://localhost:3000/app",
            "http://localhost:3000?x=1",
            "http://user@localhost:3000",
            "not a url"
    })
    @DisplayName("Non-origin values (missing scheme, non-http scheme, path, query, userinfo) are rejected")
    void invalidOrigins_rejected(String raw) {
        assertThatThrownBy(() -> SecurityConfig.parseAllowedOrigins(raw))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Invalid CORS origin");
    }
}
