package com.project.ragchat.service;

import com.project.ragchat.dto.request.ChatRequest;
import com.project.ragchat.dto.response.ChatResponse;
import com.project.ragchat.dto.response.ChatSessionResponse;
import com.project.ragchat.dto.response.SourceCitation;
import com.project.ragchat.exception.RateLimitExceededException;
import com.project.ragchat.model.entity.ChatMessage;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Core RAG Orchestrator.
 *
 * <p>Intentionally non-transactional at the orchestration layer so database connections
 * are never held open during ONNX query embedding, vector-store search, or external
 * Gemini HTTP calls. Narrowly scoped database transactions are owned exclusively by
 * {@link ChatSessionService} and {@link RagRetrievalService#validateDocumentOwnership}.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RagService {

    private final ChatLanguageModel chatLanguageModel;
    private final RateLimitingService rateLimitingService;
    private final MarkdownMathNormalizer markdownMathNormalizer;
    private final RagPromptBuilder ragPromptBuilder;
    private final RagRetrievalService ragRetrievalService;
    private final ChatSessionService chatSessionService;

    public ChatSessionResponse createSession(UUID userId, String initialTitle) {
        return chatSessionService.createSession(userId, initialTitle);
    }

    public List<ChatSessionResponse> getUserSessions(UUID userId) {
        return chatSessionService.getUserSessions(userId);
    }

    public ChatSessionResponse getSessionHistory(UUID sessionId, UUID userId) {
        return chatSessionService.getSessionHistory(sessionId, userId);
    }

    public ChatResponse processChat(UUID sessionId, UUID userId, ChatRequest request) {
        if (request == null || request.getQuestion() == null || request.getQuestion().isBlank()) {
            throw new IllegalArgumentException("Question cannot be blank");
        }
        if (request.getQuestion().length() > ChatRequest.MAX_QUESTION_LENGTH) {
            throw new IllegalArgumentException("Question must not exceed 4000 characters");
        }

        // Rate limiting check (in-memory)
        if (!rateLimitingService.tryConsume(userId)) {
            throw new RateLimitExceededException();
        }

        String userQuestion = request.getQuestion().trim();

        // 1. When document-scoped retrieval is requested, validate session ownership first
        //    and document ownership second so invalid sessionId or documentId fails with 404
        //    in deterministic order before persisting a user message. When documentId is null,
        //    recordUserQuestion() performs the session ownership check in a single transaction,
        //    avoiding a duplicate chat_sessions lookup.
        if (request.getDocumentId() != null) {
            chatSessionService.verifySessionOwnership(sessionId, userId);
        }
        ragRetrievalService.validateDocumentOwnership(userId, request.getDocumentId());

        // 2. Verify session ownership (if unscoped), persist user message, and atomically auto-title
        chatSessionService.recordUserQuestion(sessionId, userId, userQuestion);

        // 3. Embed question and retrieve relevant vector chunks (runs outside any DB transaction)
        RagRetrievalService.RetrievalResult retrievalResult =
                ragRetrievalService.retrieveAfterValidation(userId, request.getDocumentId(), userQuestion);
        List<EmbeddingMatch<TextSegment>> finalMatches = retrievalResult.matches();
        int initialMatchCount = retrievalResult.initialMatchCount();

        // 4. Build context, citations, and augmented prompt
        RagPromptBuilder.BuiltPrompt builtPrompt = ragPromptBuilder.build(finalMatches, userQuestion);
        List<SourceCitation> citations = builtPrompt.citations();

        // 5. Generate answer via LLM (runs outside any DB transaction; zero JDBC connections held)
        log.info("Sending augmented prompt to Gemini LLM with {} context chunks ({} retrieved, {} expanded)...",
                citations.size(), initialMatchCount, citations.size() - initialMatchCount);
        String answer;
        try {
            answer = chatLanguageModel.generate(builtPrompt.promptText());
        } catch (Exception e) {
            // LangChain4j / GeminiHttpChatModel wraps upstream HTTP or timeout errors as RuntimeException.
            // Preserve the HTTP 200 persisted fallback contract expected by the React chat client.
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            String errorDetail = (e.getMessage() != null && !e.getMessage().isBlank())
                    ? e.getMessage()
                    : (cause.getMessage() != null && !cause.getMessage().isBlank()
                            ? cause.getMessage()
                            : e.getClass().getSimpleName());
            log.error("Gemini LLM call failed: {} | Cause: {}", errorDetail, cause.getMessage());
            answer = "Error calling AI generation service: " + errorDetail;
        }

        // 6. Defensive normalization: convert fenced math blocks and extract trapped citations
        answer = markdownMathNormalizer.normalizeAssistantAnswer(answer);

        // 7. Serialize citations, persist assistant message, and advance session updatedAt (short DB transaction)
        ChatMessage assistantMsg = chatSessionService.saveAssistantMessage(sessionId, answer, citations);

        return ChatResponse.builder()
                .messageId(assistantMsg.getId())
                .sessionId(sessionId)
                .question(userQuestion)
                .answer(answer)
                .sources(citations)
                .createdAt(assistantMsg.getCreatedAt())
                .build();
    }
}
