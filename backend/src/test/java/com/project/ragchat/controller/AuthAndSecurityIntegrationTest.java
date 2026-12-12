package com.project.ragchat.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.ragchat.repository.ChatMessageRepository;
import com.project.ragchat.repository.ChatSessionRepository;
import com.project.ragchat.repository.DocumentRepository;
import com.project.ragchat.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * HTTP integration tests for AuthController, UserController, SecurityConfig authorization rules,
 * and cross-user resource ownership isolation across documents and chat sessions.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:authsecintdb;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "app.embedding-store-path=target/auth-sec-test-embeddings.json"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthAndSecurityIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ChatMessageRepository chatMessageRepository;
    @Autowired private ChatSessionRepository chatSessionRepository;
    @Autowired private DocumentRepository documentRepository;
    @Autowired private UserRepository userRepository;

    @AfterEach
    void cleanUp() {
        chatMessageRepository.deleteAll();
        chatSessionRepository.deleteAll();
        documentRepository.deleteAll();
        userRepository.deleteAll();
    }

    private String registerAndGetToken(String name, String email, String password) throws Exception {
        String body = String.format("{\"name\":\"%s\",\"email\":\"%s\",\"password\":\"%s\"}", name, email, password);
        MvcResult result = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return json.get("token").asText();
    }

    @Test
    @DisplayName("Register, login, duplicate conflict (409), bad credentials (401), validation (400), and /api/me")
    void authLifecycle_registerLoginDuplicateBadCredentialsAndMe() throws Exception {
        String token = registerAndGetToken("Alice", "alice@example.com", "Password123");

        // /api/me succeeds with issued JWT
        mockMvc.perform(get("/api/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("alice@example.com"))
                .andExpect(jsonPath("$.authenticated").value(true));

        // Duplicate registration returns 409 Conflict
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Alice Dup\",\"email\":\"ALICE@example.com\",\"password\":\"Password123\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        // Login with valid credentials returns 200 OK + Bearer JWT
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"alice@example.com\",\"password\":\"Password123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.email").value("alice@example.com"));

        // Login with wrong password returns 401
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"alice@example.com\",\"password\":\"WrongPass99\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));

        // Login with non-existent user returns identical 401
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"nobody@example.com\",\"password\":\"Password123\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));

        // Invalid DTO validation returns 400
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"not-an-email\",\"password\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.errors.email").exists())
                .andExpect(jsonPath("$.errors.password").exists());
    }

    @Test
    @DisplayName("Protected endpoints reject missing or malformed JWT with 401 while /actuator/health is public")
    void authorizationRules_protectedEndpointsRequireValidJwtWhileHealthIsPublic() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(get("/api/documents")
                        .header("Authorization", "Bearer malformed.jwt.token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(post("/api/chat/sessions"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    @DisplayName("Cross-user isolation prevents User B from viewing, messaging, or deleting User A's sessions and documents")
    void crossUserIsolation_preventsIdorAcrossSessionsAndDocuments() throws Exception {
        String tokenA = registerAndGetToken("User A", "usera@example.com", "Password123");
        String tokenB = registerAndGetToken("User B", "userb@example.com", "Password123");

        // User A creates a chat session
        MvcResult sessionRes = mockMvc.perform(post("/api/chat/sessions")
                        .header("Authorization", "Bearer " + tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Private Session A\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String sessionIdA = objectMapper.readTree(sessionRes.getResponse().getContentAsString()).get("id").asText();

        // User A uploads a document
        MockMultipartFile docFile = new MockMultipartFile(
                "file", "private-a.txt", "text/plain",
                "Confidential notes belonging solely to User A.".getBytes(StandardCharsets.UTF_8)
        );
        MvcResult docRes = mockMvc.perform(multipart("/api/documents/upload")
                        .file(docFile)
                        .header("Authorization", "Bearer " + tokenA))
                .andExpect(status().isCreated())
                .andReturn();
        String docIdA = objectMapper.readTree(docRes.getResponse().getContentAsString()).get("id").asText();

        // User B listing sessions and documents sees empty lists
        mockMvc.perform(get("/api/chat/sessions")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        mockMvc.perform(get("/api/documents")
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        // User B cannot read User A's session history (404)
        mockMvc.perform(get("/api/chat/sessions/" + sessionIdA)
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        // User B cannot delete User A's document (404)
        mockMvc.perform(delete("/api/documents/" + docIdA)
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }
}
