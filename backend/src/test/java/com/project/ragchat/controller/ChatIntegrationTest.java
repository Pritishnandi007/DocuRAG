package com.project.ragchat.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.ragchat.model.entity.ChatMessage;
import com.project.ragchat.model.entity.ChatSession;
import com.project.ragchat.repository.ChatMessageRepository;
import com.project.ragchat.repository.ChatSessionRepository;
import com.project.ragchat.repository.DocumentRepository;
import com.project.ragchat.repository.UserRepository;
import dev.langchain4j.model.chat.ChatLanguageModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * End-to-end HTTP + real in-memory H2 integration tests for {@link ChatController},
 * {@link com.project.ragchat.service.RagService}, {@link com.project.ragchat.service.ChatSessionService},
 * document-scope ownership validation, transaction rollback behavior, rate limiting, and LLM failure handling.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:chatintdb;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "app.embedding-store-path=target/chat-int-test-embeddings.json",
        "rate-limit.chat-per-minute=3"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ChatIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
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
        reset(chatLanguageModel);
    }

    private String registerAndGetToken(String name, String email) throws Exception {
        String body = String.format("{\"name\":\"%s\",\"email\":\"%s\",\"password\":\"Password123\"}", name, email);
        MvcResult result = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("token").asText();
    }

    private UUID createSessionViaApi(String token, String titleJsonOrNull) throws Exception {
        var req = post("/api/chat/sessions")
                .header("Authorization", "Bearer " + token);
        if (titleJsonOrNull != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(titleJsonOrNull);
        }
        MvcResult res = mockMvc.perform(req)
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID uploadTextDocumentViaApi(String token, String filename, String content) throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", filename, "text/plain", content.getBytes(StandardCharsets.UTF_8)
        );
        MvcResult res = mockMvc.perform(multipart("/api/documents/upload")
                        .file(file)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    @Test
    @DisplayName("End-to-end chat: creates session, scopes retrieval to owned document, persists messages, and returns ordered history")
    void chatEndToEnd_persistsMessagesScopesToOwnedDocumentAndOrdersHistoryChronologically() throws Exception {
        String token = registerAndGetToken("Chat E2E User", "chat-e2e@example.com");

        UUID amDocId = uploadTextDocumentViaApi(
                token,
                "am-notes.txt",
                "Amplitude modulation transmission bandwidth equals twice the maximum modulating signal frequency."
        );
        uploadTextDocumentViaApi(
                token,
                "fm-notes.txt",
                "Frequency modulation Carson bandwidth rule depends on frequency deviation and modulating frequency."
        );

        UUID sessionId = createSessionViaApi(token, null);
        ChatSession initialSession = chatSessionRepository.findById(sessionId).orElseThrow();
        assertThat(initialSession.getTitle()).isEqualTo("New Conversation");

        // Turn 1: scoped to amDocId
        when(chatLanguageModel.generate(anyString()))
                .thenReturn("Amplitude modulation bandwidth is `BW=2fm` [Document: am-notes.txt | Chunk #0]");

        String turn1Payload = String.format(
                "{\"question\":\"What is amplitude modulation transmission bandwidth?\",\"documentId\":\"%s\"}",
                amDocId
        );
        mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(turn1Payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(sessionId.toString()))
                .andExpect(jsonPath("$.question").value("What is amplitude modulation transmission bandwidth?"))
                .andExpect(jsonPath("$.answer").value("Amplitude modulation bandwidth is $BW=2fm$ [Document: am-notes.txt | Chunk #0]"))
                .andExpect(jsonPath("$.sources.length()").value(1))
                .andExpect(jsonPath("$.sources[0].documentId").value(amDocId.toString()))
                .andExpect(jsonPath("$.sources[0].filename").value("am-notes.txt"));

        // Ensure strict timestamp progression before Turn 2
        Thread.sleep(15);

        // Turn 2: unscoped follow-up question in the same session
        when(chatLanguageModel.generate(anyString()))
                .thenReturn("Modulation index formula:\n```math\nm = A_m/A_c\n```");

        mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"What is the modulation index formula?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("Modulation index formula:\n\n\n$$\nm = A_m/A_c\n$$\n\n"));

        // Verify H2 persistence: auto-truncated session title (>40 chars) and 4 ordered messages
        ChatSession updatedSession = chatSessionRepository.findById(sessionId).orElseThrow();
        assertThat(updatedSession.getTitle()).isEqualTo("What is amplitude modulation transmissio...");

        List<ChatMessage> persisted = chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId);
        assertThat(persisted).hasSize(4);
        assertThat(persisted.get(0).getRole()).isEqualTo(ChatMessage.MessageRole.USER);
        assertThat(persisted.get(0).getContent()).isEqualTo("What is amplitude modulation transmission bandwidth?");
        assertThat(persisted.get(1).getRole()).isEqualTo(ChatMessage.MessageRole.ASSISTANT);
        assertThat(persisted.get(1).getContent()).contains("$BW=2fm$");
        assertThat(persisted.get(2).getRole()).isEqualTo(ChatMessage.MessageRole.USER);
        assertThat(persisted.get(2).getContent()).isEqualTo("What is the modulation index formula?");
        assertThat(persisted.get(3).getRole()).isEqualTo(ChatMessage.MessageRole.ASSISTANT);
        assertThat(persisted.get(3).getContent()).contains("$$\nm = A_m/A_c\n$$");

        // Verify GET /api/chat/sessions/{sessionId} history ordering and deserialized citations
        MvcResult historyRes = mockMvc.perform(get("/api/chat/sessions/" + sessionId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(sessionId.toString()))
                .andExpect(jsonPath("$.messages.length()").value(4))
                .andExpect(jsonPath("$.messages[0].role").value("USER"))
                .andExpect(jsonPath("$.messages[1].role").value("ASSISTANT"))
                .andExpect(jsonPath("$.messages[1].sources[0].filename").value("am-notes.txt"))
                .andExpect(jsonPath("$.messages[2].role").value("USER"))
                .andExpect(jsonPath("$.messages[3].role").value("ASSISTANT"))
                .andReturn();

        JsonNode messagesNode = objectMapper.readTree(historyRes.getResponse().getContentAsString()).get("messages");
        assertThat(messagesNode.get(0).get("content").asText())
                .isEqualTo("What is amplitude modulation transmission bandwidth?");
        assertThat(messagesNode.get(2).get("content").asText())
                .isEqualTo("What is the modulation index formula?");
    }

    @Test
    @DisplayName("POST /api/chat/sessions/{id}/messages returns 400 when question is missing or blank")
    void sendMessage_missingOrBlankQuestion_returns400ValidationError() throws Exception {
        String token = registerAndGetToken("Validation User", "chat-val@example.com");
        UUID sessionId = createSessionViaApi(token, null);

        mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Validation Failed"))
                .andExpect(jsonPath("$.errors.question").value("Question cannot be blank"));

        mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.errors.question").value("Question cannot be blank"));

        assertThat(chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId)).isEmpty();
        verifyNoInteractions(chatLanguageModel);
    }

    @Test
    @DisplayName("ChatController endpoints reject missing or invalid JWT authentication with 401")
    void chatEndpoints_missingOrInvalidAuthentication_returns401() throws Exception {
        UUID randomSessionId = UUID.randomUUID();

        mockMvc.perform(post("/api/chat/sessions/" + randomSessionId + "/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Hello?\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(post("/api/chat/sessions/" + randomSessionId + "/messages")
                        .header("Authorization", "Bearer invalid.token.signature")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Hello?\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(get("/api/chat/sessions/" + randomSessionId)
                        .header("Authorization", "Bearer invalid.token.signature"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        verifyNoInteractions(chatLanguageModel);
    }

    @Test
    @DisplayName("POST /api/chat/sessions/{id}/messages returns 404 for unknown session or another user's session")
    void sendMessage_sessionNotFoundOrBelongingToAnotherUser_returns404WithoutPersisting() throws Exception {
        String tokenOwner = registerAndGetToken("Session Owner", "owner@example.com");
        String tokenIntruder = registerAndGetToken("Session Intruder", "intruder@example.com");

        UUID ownerSessionId = createSessionViaApi(tokenOwner, "{\"title\":\"Owner Thread\"}");
        UUID missingSessionId = UUID.randomUUID();

        // Missing session returns 404
        mockMvc.perform(post("/api/chat/sessions/" + missingSessionId + "/messages")
                        .header("Authorization", "Bearer " + tokenOwner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Does this session exist?\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("ChatSession not found with id: " + missingSessionId));

        // Another user's session returns 404 and stores nothing
        mockMvc.perform(post("/api/chat/sessions/" + ownerSessionId + "/messages")
                        .header("Authorization", "Bearer " + tokenIntruder)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Can I hijack this session?\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("ChatSession not found with id: " + ownerSessionId));

        assertThat(chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(ownerSessionId)).isEmpty();
        verifyNoInteractions(chatLanguageModel);
    }

    @Test
    @DisplayName("Invalid or foreign documentId returns 404 and rolls back user message and session title update")
    void sendMessage_invalidOrForeignDocumentId_returns404AndRollsBackTransaction() throws Exception {
        String tokenA = registerAndGetToken("Rollback User A", "rollback-a@example.com");
        String tokenB = registerAndGetToken("Rollback User B", "rollback-b@example.com");

        UUID sessionA = createSessionViaApi(tokenA, null);
        UUID foreignDocB = uploadTextDocumentViaApi(tokenB, "foreign-b.txt", "Private document owned by User B.");
        UUID nonExistentDoc = UUID.randomUUID();

        // 1. Non-existent documentId triggers rollback of Step 1 user message + title change
        String badDocPayload = String.format(
                "{\"question\":\"Question with missing document scope\",\"documentId\":\"%s\"}",
                nonExistentDoc
        );
        mockMvc.perform(post("/api/chat/sessions/" + sessionA + "/messages")
                        .header("Authorization", "Bearer " + tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badDocPayload))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("Document not found with id: " + nonExistentDoc));

        assertThat(chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionA)).isEmpty();
        assertThat(chatSessionRepository.findById(sessionA).orElseThrow().getTitle()).isEqualTo("New Conversation");

        // 2. Foreign user's documentId also returns 404 and rolls back Step 1 user message + title change
        String foreignDocPayload = String.format(
                "{\"question\":\"Question targeting User B document\",\"documentId\":\"%s\"}",
                foreignDocB
        );
        mockMvc.perform(post("/api/chat/sessions/" + sessionA + "/messages")
                        .header("Authorization", "Bearer " + tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(foreignDocPayload))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("Document not found with id: " + foreignDocB));

        assertThat(chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionA)).isEmpty();
        assertThat(chatSessionRepository.findById(sessionA).orElseThrow().getTitle()).isEqualTo("New Conversation");
        verifyNoInteractions(chatLanguageModel);
    }

    @Test
    @DisplayName("Exceeding per-user chat rate limit returns HTTP 429 Too Many Requests")
    void sendMessage_exceedingPerMinuteQuota_returns429TooManyRequests() throws Exception {
        String token = registerAndGetToken("Rate Limited User", "ratelimit@example.com");
        UUID sessionId = createSessionViaApi(token, null);
        when(chatLanguageModel.generate(anyString())).thenReturn("Short answer.");

        // Quota configured on this test class is 3 requests per minute
        for (int i = 1; i <= 3; i++) {
            mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"question\":\"Allowed question " + i + "\"}"))
                    .andExpect(status().isOk());
        }

        // 4th request must fail fast with 429 before persisting any message
        mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Fourth question over quota\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.error").value("Too Many Requests"))
                .andExpect(jsonPath("$.message").value("Rate limit exceeded. Please wait before sending another message."));

        assertThat(chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId)).hasSize(6);
    }

    @Test
    @DisplayName("LLM generation exception returns HTTP 200 fallback answer and persists both user and fallback assistant messages")
    void sendMessage_whenLlmThrowsException_returnsFallbackAnswerAndPersistsBothMessages() throws Exception {
        String token = registerAndGetToken("LLM Failure User", "llm-fail@example.com");
        UUID sessionId = createSessionViaApi(token, null);

        when(chatLanguageModel.generate(anyString()))
                .thenThrow(new RuntimeException("Simulated Gemini upstream timeout"));

        mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Explain frequency modulation\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(sessionId.toString()))
                .andExpect(jsonPath("$.question").value("Explain frequency modulation"))
                .andExpect(jsonPath("$.answer").value("Error calling AI generation service: Simulated Gemini upstream timeout"));

        List<ChatMessage> messages = chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId);
        assertThat(messages).hasSize(2);
        assertThat(messages.get(0).getRole()).isEqualTo(ChatMessage.MessageRole.USER);
        assertThat(messages.get(0).getContent()).isEqualTo("Explain frequency modulation");
        assertThat(messages.get(1).getRole()).isEqualTo(ChatMessage.MessageRole.ASSISTANT);
        assertThat(messages.get(1).getContent()).isEqualTo("Error calling AI generation service: Simulated Gemini upstream timeout");
    }
}
