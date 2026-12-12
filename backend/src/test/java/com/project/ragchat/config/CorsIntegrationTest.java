package com.project.ragchat.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end CORS preflight tests using the same comma-separated, whitespace-padded
 * format that docker-compose.yml supplies through CORS_ORIGIN.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:corsintdb;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "app.embedding-store-path=target/cors-int-test-embeddings.json",
        "cors.allowed-origin= http://localhost , http://localhost:3000/ ,"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CorsIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("Preflight from each configured origin to backend port 8080 is allowed with credentials and exact origin echo")
    void preflight_fromEachConfiguredOrigin_isAllowed() throws Exception {
        for (String origin : new String[]{"http://localhost", "http://localhost:3000"}) {
            mockMvc.perform(options("http://localhost:8080/api/chat/sessions")
                            .header(HttpHeaders.ORIGIN, origin)
                            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization,Content-Type"))
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin))
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));
        }
    }

    @Test
    @DisplayName("Preflight from an unlisted origin is rejected with 403 and no allow-origin header")
    void preflight_fromUnlistedOrigin_isRejected() throws Exception {
        mockMvc.perform(options("/api/chat/sessions")
                        .header(HttpHeaders.ORIGIN, "https://evil.example.com")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    @Test
    @DisplayName("The raw unsplit comma-separated string is never treated as a single allowed origin")
    void preflight_withRawUnsplitString_isRejected() throws Exception {
        mockMvc.perform(options("/api/chat/sessions")
                        .header(HttpHeaders.ORIGIN, "http://localhost,http://localhost:3000")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }
}
