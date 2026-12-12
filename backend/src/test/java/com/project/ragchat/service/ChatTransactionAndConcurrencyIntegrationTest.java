package com.project.ragchat.service;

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
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.net.http.HttpTimeoutException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Phase 3.2 integration tests proving:
 * 1. Database transactions and HikariCP connections are released BEFORE LLM generation
 *    (verified using a single-connection HikariCP pool: maximum-pool-size=1).
 * 2. Concurrent chat requests to the same session succeed without connection starvation,
 *    lost messages, or auto-title corruption.
 * 3. Session updatedAt advances monotonically through assistant-message persistence.
 * 4. LLM timeout and null-message exceptions persist deterministic HTTP 200 fallback answers.
 * 5. Database write failures on user-message or assistant-message saves maintain consistent DB state.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:chattxconcurrencydb;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.datasource.hikari.maximum-pool-size=1",
        "spring.datasource.hikari.minimum-idle=1",
        "spring.datasource.hikari.connection-timeout=2500",
        "app.embedding-store-path=target/chat-tx-concurrency-embeddings.json",
        "rate-limit.chat-per-minute=100"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ChatTransactionAndConcurrencyIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ChatSessionRepository chatSessionRepository;
    @Autowired private DocumentRepository documentRepository;
    @Autowired private UserRepository userRepository;

    @SpyBean
    private ChatMessageRepository chatMessageRepository;

    @MockBean
    private ChatLanguageModel chatLanguageModel;

    @AfterEach
    void cleanUp() {
        reset(chatMessageRepository, chatLanguageModel);
        chatMessageRepository.deleteAll();
        chatSessionRepository.deleteAll();
        documentRepository.deleteAll();
        userRepository.deleteAll();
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

    private UUID createSessionViaApi(String token) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/chat/sessions")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    @Test
    @DisplayName("Single-connection pool proof: no DB transaction or JDBC connection is held during Gemini generation, and updatedAt advances on assistant save")
    void processChat_releasesDatabaseConnectionBeforeLlmCallAndAdvancesSessionUpdatedAt() throws Exception {
        String token = registerAndGetToken("Pool Proof User", "pool-proof@example.com");
        UUID sessionId = createSessionViaApi(token);

        CountDownLatch llmEntered = new CountDownLatch(1);
        CountDownLatch allowLlmToFinish = new CountDownLatch(1);
        AtomicBoolean txActiveDuringLlm = new AtomicBoolean(true);

        when(chatLanguageModel.generate(anyString())).thenAnswer(invocation -> {
            txActiveDuringLlm.set(TransactionSynchronizationManager.isActualTransactionActive());
            llmEntered.countDown();
            if (!allowLlmToFinish.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for test latch");
            }
            return "Answer generated outside any DB transaction.";
        });

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> chatFuture = executor.submit(() ->
                    mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                                    .header("Authorization", "Bearer " + token)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"question\":\"Verify connection release during Gemini call\"}"))
                            .andExpect(status().isOk())
                            .andReturn()
            );

            // Wait until execution is paused inside chatLanguageModel.generate(...)
            assertThat(llmEntered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(txActiveDuringLlm.get()).isFalse();

            // With maximum-pool-size=1, these DB operations would time out if processChat() still held a connection!
            // They also prove the USER message transaction already committed before the LLM call began.
            mockMvc.perform(get("/api/chat/sessions/" + sessionId)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.title").value("Verify connection release during Gemini ..."))
                    .andExpect(jsonPath("$.messages.length()").value(1))
                    .andExpect(jsonPath("$.messages[0].role").value("USER"))
                    .andExpect(jsonPath("$.messages[0].content").value("Verify connection release during Gemini call"));

            LocalDateTime updatedAtAfterUserSave = chatSessionRepository.findById(sessionId)
                    .orElseThrow()
                    .getUpdatedAt();

            Thread.sleep(15);
            allowLlmToFinish.countDown();
            chatFuture.get(5, TimeUnit.SECONDS);

            List<ChatMessage> finalMessages = chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId);
            assertThat(finalMessages).hasSize(2);
            assertThat(finalMessages.get(0).getRole()).isEqualTo(ChatMessage.MessageRole.USER);
            assertThat(finalMessages.get(1).getRole()).isEqualTo(ChatMessage.MessageRole.ASSISTANT);
            assertThat(finalMessages.get(1).getCreatedAt()).isAfter(finalMessages.get(0).getCreatedAt());

            ChatSession finalSession = chatSessionRepository.findById(sessionId).orElseThrow();
            assertThat(finalSession.getUpdatedAt()).isAfter(updatedAtAfterUserSave);
            assertThat(finalSession.getUpdatedAt()).isEqualTo(finalMessages.get(1).getCreatedAt());
        } finally {
            allowLlmToFinish.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("4 concurrent chat requests to the same session complete on a 1-connection pool without message loss or title corruption")
    void concurrentMessagesToSameSession_allPersistCleanlyAndPreserveFirstAutoTitle() throws Exception {
        String token = registerAndGetToken("Concurrent User", "concurrent@example.com");
        UUID sessionId = createSessionViaApi(token);

        int concurrency = 4;
        CountDownLatch allInLlm = new CountDownLatch(concurrency);
        CountDownLatch releaseAll = new CountDownLatch(1);

        when(chatLanguageModel.generate(anyString())).thenAnswer(invocation -> {
            allInLlm.countDown();
            releaseAll.await(5, TimeUnit.SECONDS);
            return "Concurrent reply";
        });

        Set<String> candidateQuestions = Set.of(
                "Concurrent question 1",
                "Concurrent question 2",
                "Concurrent question 3",
                "Concurrent question 4"
        );

        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 1; i <= concurrency; i++) {
                final String q = "Concurrent question " + i;
                futures.add(pool.submit(() -> mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                                .header("Authorization", "Bearer " + token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"question\":\"" + q + "\"}"))
                        .andReturn()
                        .getResponse()
                        .getStatus()));
            }

            // All 4 requests concurrently enter chatLanguageModel.generate() despite maximum-pool-size=1!
            assertThat(allInLlm.await(5, TimeUnit.SECONDS)).isTrue();
            releaseAll.countDown();

            for (Future<Integer> f : futures) {
                assertThat(f.get(5, TimeUnit.SECONDS)).isEqualTo(200);
            }

            List<ChatMessage> persisted = chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId);
            assertThat(persisted).hasSize(concurrency * 2);
            assertThat(persisted.stream().filter(m -> m.getRole() == ChatMessage.MessageRole.USER).count())
                    .isEqualTo(concurrency);
            assertThat(persisted.stream().filter(m -> m.getRole() == ChatMessage.MessageRole.ASSISTANT).count())
                    .isEqualTo(concurrency);

            // Timestamps are strictly increasing across all 8 persisted rows
            for (int i = 1; i < persisted.size(); i++) {
                assertThat(persisted.get(i).getCreatedAt()).isAfter(persisted.get(i - 1).getCreatedAt());
            }

            ChatSession finalSession = chatSessionRepository.findById(sessionId).orElseThrow();
            assertThat(candidateQuestions).contains(finalSession.getTitle());
            assertThat(finalSession.getUpdatedAt())
                    .isEqualTo(persisted.get(persisted.size() - 1).getCreatedAt());
        } finally {
            releaseAll.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("LLM timeout and null-message exceptions return HTTP 200 sanitized fallback answers and persist both messages")
    void processChat_llmTimeoutAndNullMessageException_persistsDeterministicFallbackWithoutNullLiteral() throws Exception {
        String token = registerAndGetToken("Timeout User", "timeout-user@example.com");
        UUID sessionId = createSessionViaApi(token);

        // 1. Timeout exception wrapped like GeminiHttpChatModel
        when(chatLanguageModel.generate(anyString())).thenThrow(
                new RuntimeException(
                        "Gemini API request timed out after 90 seconds.",
                        new HttpTimeoutException("request timed out")
                )
        );

        mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"First timeout question\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer")
                        .value("Error calling AI generation service: Gemini API request timed out after 90 seconds."));

        // 2. Exception with null message falls back to class simple name rather than "null"
        doThrow(new RuntimeException()).when(chatLanguageModel).generate(anyString());

        mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Second null-message failure\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer")
                        .value("Error calling AI generation service: RuntimeException"));

        List<ChatMessage> persisted = chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId);
        assertThat(persisted).hasSize(4);
        assertThat(persisted.get(1).getContent())
                .isEqualTo("Error calling AI generation service: Gemini API request timed out after 90 seconds.");
        assertThat(persisted.get(3).getContent())
                .isEqualTo("Error calling AI generation service: RuntimeException");
    }

    @Test
    @DisplayName("DB write failure on user message aborts before LLM; DB write failure on assistant message preserves committed user message and returns 500")
    void processChat_databaseWriteFailures_maintainConsistentSessionAndMessageState() throws Exception {
        String token = registerAndGetToken("DB Failure User", "dbfail@example.com");
        UUID sessionId = createSessionViaApi(token);
        LocalDateTime initialUpdatedAt = chatSessionRepository.findById(sessionId).orElseThrow().getUpdatedAt();

        // Case A: User-message save fails -> entire recordUserQuestion transaction rolls back, LLM not called
        doThrow(new DataAccessResourceFailureException("Simulated user message write failure"))
                .when(chatMessageRepository)
                .save(argThat(m -> m != null && m.getRole() == ChatMessage.MessageRole.USER));

        mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Should roll back completely\"}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500));

        verifyNoInteractions(chatLanguageModel);
        assertThat(chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId)).isEmpty();
        ChatSession afterUserFail = chatSessionRepository.findById(sessionId).orElseThrow();
        assertThat(afterUserFail.getTitle()).isEqualTo("New Conversation");
        assertThat(afterUserFail.getUpdatedAt()).isEqualTo(initialUpdatedAt);

        // Case B: User-message save succeeds & commits, LLM succeeds, but Assistant-message save fails
        reset(chatMessageRepository);
        when(chatLanguageModel.generate(anyString())).thenReturn("Generated answer that fails to persist");
        doThrow(new DataAccessResourceFailureException("Simulated assistant message write failure"))
                .when(chatMessageRepository)
                .save(argThat(m -> m != null && m.getRole() == ChatMessage.MessageRole.ASSISTANT));

        mockMvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Question preserved despite assistant DB error\"}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.message").value("An unexpected error occurred. Please try again later."));

        // User message & auto-title remain durably committed; no partial assistant message exists
        List<ChatMessage> afterAssistantFail = chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId);
        assertThat(afterAssistantFail).hasSize(1);
        assertThat(afterAssistantFail.get(0).getRole()).isEqualTo(ChatMessage.MessageRole.USER);
        assertThat(afterAssistantFail.get(0).getContent()).isEqualTo("Question preserved despite assistant DB error");

        ChatSession sessionAfterAssistantFail = chatSessionRepository.findById(sessionId).orElseThrow();
        assertThat(sessionAfterAssistantFail.getTitle()).isEqualTo("Question preserved despite assistant DB ...");
        assertThat(sessionAfterAssistantFail.getUpdatedAt()).isEqualTo(afterAssistantFail.get(0).getCreatedAt());
    }
}
