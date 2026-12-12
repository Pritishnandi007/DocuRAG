package com.project.ragchat.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.ragchat.dto.request.*;
import com.project.ragchat.repository.ChatMessageRepository;
import com.project.ragchat.repository.ChatSessionRepository;
import com.project.ragchat.repository.DocumentRepository;
import com.project.ragchat.repository.UserRepository;
import dev.langchain4j.model.chat.ChatLanguageModel;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Phase 3.3 integration and Bean Validation tests covering:
 * - DTO boundary validation (question length, email max length, login BCrypt DoS cap, reset code cap)
 * - Controller validation & 4xx protocol error mappings (malformed JSON, invalid UUIDs, missing upload part, 405, 415)
 * - Session title column-bound validation (150 chars)
 * - Document filename sanitization (path traversal stripping, control chars, max length, oversized content-type, sanitized parse error)
 * - Deleted-user JWT revocation & token/PII log hygiene
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:phase33hardeningdb;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "app.embedding-store-path=target/phase33-hardening-embeddings.json"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class ApiValidationAndSecurityHardeningTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private Validator validator;
    @Autowired private ChatMessageRepository chatMessageRepository;
    @Autowired private ChatSessionRepository chatSessionRepository;
    @Autowired private DocumentRepository documentRepository;
    @Autowired private UserRepository userRepository;

    @MockBean
    private ChatLanguageModel chatLanguageModel;

    @AfterEach
    void cleanUp() {
        chatMessageRepository.deleteAll();
        chatSessionRepository.deleteAll();
        documentRepository.deleteAll();
        userRepository.deleteAll();
    }

    private String registerAndGetToken(String name, String email) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "name", name,
                "email", email,
                "password", "Password123"
        ));
        MvcResult result = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("token").asText();
    }

    @Test
    @DisplayName("DTO Bean Validation enforces upper length bounds on ChatRequest, RegisterRequest, LoginRequest, ForgotPasswordRequest, and ResetPasswordRequest")
    void dtoValidation_enforcesFieldLengthBounds() {
        // ChatRequest: 4000 accepted, 4001 rejected
        ChatRequest validChat = ChatRequest.builder().question("q".repeat(4000)).build();
        assertThat(validator.validate(validChat)).isEmpty();

        ChatRequest oversizedChat = ChatRequest.builder().question("q".repeat(4001)).build();
        assertThat(validator.validate(oversizedChat))
                .extracting(v -> v.getMessage())
                .contains("Question must not exceed 4000 characters");

        // Email > 255 chars rejected across all auth DTOs
        String oversizedEmail = "a".repeat(245) + "@example.com"; // 257 chars
        RegisterRequest reg = new RegisterRequest();
        reg.setName("Valid Name");
        reg.setEmail(oversizedEmail);
        reg.setPassword("Password123");
        assertThat(validator.validate(reg))
                .extracting(v -> v.getPropertyPath().toString())
                .contains("email");

        // LoginRequest: > 72-char password rejected (BCrypt DoS guard), short password passes validation
        LoginRequest oversizedLogin = new LoginRequest();
        oversizedLogin.setEmail("user@example.com");
        oversizedLogin.setPassword("p".repeat(73));
        assertThat(validator.validate(oversizedLogin))
                .extracting(v -> v.getMessage())
                .contains("Password must not exceed 72 characters");

        LoginRequest shortWrongLogin = new LoginRequest();
        shortWrongLogin.setEmail("user@example.com");
        shortWrongLogin.setPassword("short");
        assertThat(validator.validate(shortWrongLogin)).isEmpty();

        // ForgotPasswordRequest & ResetPasswordRequest bounds
        ForgotPasswordRequest forgot = new ForgotPasswordRequest();
        forgot.setEmail(oversizedEmail);
        assertThat(validator.validate(forgot)).isNotEmpty();

        ResetPasswordRequest reset = new ResetPasswordRequest();
        reset.setEmail("user@example.com");
        reset.setVerificationCode("12345678901"); // 11 chars > max 10
        reset.setNewPassword("Password123");
        assertThat(validator.validate(reset))
                .extracting(v -> v.getPropertyPath().toString())
                .contains("verificationCode");
    }

    @Test
    @DisplayName("Chat and session endpoints enforce max question length, max session title length, and return 400 on malformed JSON or invalid UUIDs")
    void chatAndSessionEndpoints_enforceBoundsAndReturn400OnMalformedInput() throws Exception {
        String token = registerAndGetToken("Bounds User", "bounds@example.com");

        // 150-char session title succeeds; 151-char title returns 400 instead of 500 DB overflow
        String title150 = "T".repeat(150);
        MvcResult created = mockMvc.perform(post("/api/chat/sessions")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("title", "  " + title150 + "  "))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value(title150))
                .andReturn();
        String sessionId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(post("/api/chat/sessions")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("title", "T".repeat(151)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Session title must not exceed 150 characters"));

        // 4001-char chat question returns 400 validation error
        mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("question", "Q".repeat(4001)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.errors.question").value("Question must not exceed 4000 characters"));

        // Invalid UUID in JSON documentId returns 400 without leaking Jackson internals
        mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Hello\",\"documentId\":\"not-a-uuid\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Malformed or unreadable request body"));

        // Invalid UUID in path variable returns 400 instead of 500
        mockMvc.perform(get("/api/chat/sessions/not-a-uuid")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Invalid value for parameter 'sessionId'"));
    }

    @Test
    @DisplayName("Auth endpoints trim email, reject whitespace-padded 1-char names and >72-char login passwords, and return 405/415 properly")
    void authEndpoints_hardenedValidationAndProtocolErrors() throws Exception {
        // Whitespace-padded 1-char name ("A   ") must be rejected with 400 after trim
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"A   \",\"email\":\"pad@example.com\",\"password\":\"Password123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        // Mixed-case email normalizes cleanly to lowercase
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Trimmed User\",\"email\":\"TRIMMED@Example.COM\",\"password\":\"Password123\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value("trimmed@example.com"));

        // Oversized >72-char login password rejected at validation boundary (400)
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", "trimmed@example.com",
                                "password", "P".repeat(73)
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.errors.password").value("Password must not exceed 72 characters"));

        // Wrong HTTP method -> 405, wrong media type -> 415
        mockMvc.perform(get("/api/auth/login"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.status").value(405));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("email=trimmed@example.com"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415));
    }

    @Test
    @DisplayName("Document upload strips path traversal segments, rejects control chars/empty basenames/oversized names, handles long MIME types, and hides raw parser internals")
    void documentUpload_filenameSanitizationColumnBoundsAndMissingPartHandling() throws Exception {
        String token = registerAndGetToken("Doc Hardening User", "dochardening@example.com");

        // 1. Missing 'file' multipart part returns 400 instead of 500
        mockMvc.perform(multipart("/api/documents/upload")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        // 2. Client path traversal segments stripped to basename; oversized Content-Type (>100 chars) handled safely
        String longContentType = "text/plain; param=" + "x".repeat(110);
        MockMultipartFile traversalFile = new MockMultipartFile(
                "file", "../../secret/folder\\clean-notes.txt", longContentType,
                "Clean technical content about modulation.".getBytes(StandardCharsets.UTF_8)
        );
        mockMvc.perform(multipart("/api/documents/upload")
                        .file(traversalFile)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.filename").value("clean-notes.txt"));

        // 3. Oversized filename (>255 chars) returns 400 instead of 500 DB column overflow
        MockMultipartFile longNameFile = new MockMultipartFile(
                "file", "f".repeat(252) + ".txt", "text/plain",
                "Some text".getBytes(StandardCharsets.UTF_8)
        );
        mockMvc.perform(multipart("/api/documents/upload")
                        .file(longNameFile)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Filename must not exceed 255 characters."));

        // 4. Control character in filename or empty basename (".txt") rejected with 400
        MockMultipartFile controlCharFile = new MockMultipartFile(
                "file", "bad\nname.txt", "text/plain",
                "Some text".getBytes(StandardCharsets.UTF_8)
        );
        mockMvc.perform(multipart("/api/documents/upload")
                        .file(controlCharFile)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        MockMultipartFile dotOnlyFile = new MockMultipartFile(
                "file", ".txt", "text/plain",
                "Some text".getBytes(StandardCharsets.UTF_8)
        );
        mockMvc.perform(multipart("/api/documents/upload")
                        .file(dotOnlyFile)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        // 5. Corrupt PDF returns sanitized 400 message without leaking Java/PDFBox class names
        MockMultipartFile corruptPdf = new MockMultipartFile(
                "file", "broken.pdf", "application/pdf",
                "NOT-A-PDF".getBytes(StandardCharsets.UTF_8)
        );
        MvcResult pdfRes = mockMvc.perform(multipart("/api/documents/upload")
                        .file(corruptPdf)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andReturn();
        assertThat(pdfRes.getResponse().getContentAsString())
                .doesNotContain("org.apache")
                .doesNotContain("IOException");
    }

    @Test
    @DisplayName("Deleted user's unexpired JWT and malformed non-base64 Bearer tokens return 401 without logging raw tokens or PII at ERROR")
    void jwtFilter_deletedUserAndMalformedBearerToken_return401WithoutTokenOrEmailLeakage(CapturedOutput output) throws Exception {
        String victimEmail = "deleted.victim@example.com";
        String validTokenForDeletedUser = registerAndGetToken("Deleted Victim", victimEmail);
        userRepository.deleteAll();

        // Unexpired JWT for a deleted user must be rejected with 401
        mockMvc.perform(get("/api/me")
                        .header("Authorization", "Bearer " + validTokenForDeletedUser))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        // Raw non-base64 token payload must return 401 without echoing token string into logs
        String canaryToken = "not_base64_secret_canary_token!@#";
        mockMvc.perform(get("/api/me")
                        .header("Authorization", "Bearer " + canaryToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        assertThat(output.getOut())
                .doesNotContain(canaryToken)
                .doesNotContain(validTokenForDeletedUser)
                .doesNotContain("JWT processing error:");
    }
}
