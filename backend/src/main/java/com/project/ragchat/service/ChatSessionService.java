package com.project.ragchat.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.ragchat.dto.response.ChatSessionResponse;
import com.project.ragchat.dto.response.SourceCitation;
import com.project.ragchat.exception.ResourceNotFoundException;
import com.project.ragchat.model.entity.ChatMessage;
import com.project.ragchat.model.entity.ChatSession;
import com.project.ragchat.repository.ChatMessageRepository;
import com.project.ragchat.repository.ChatSessionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Dedicated service managing chat session lifecycle, user/assistant message persistence,
 * session history conversion, and citation JSON serialization/deserialization.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ChatSessionService {

    private static final String DEFAULT_SESSION_TITLE = "New Conversation";
    private static final int AUTO_TITLE_MAX_LENGTH = 40;
    /** Matches the {@code chat_sessions.title} VARCHAR(150) column. */
    static final int MAX_SESSION_TITLE_LENGTH = 150;

    private final ChatSessionRepository chatSessionRepository;
    private final ChatMessageRepository chatMessageRepository;
    private final ObjectMapper objectMapper;
    private final MarkdownMathNormalizer markdownMathNormalizer;

    private final AtomicReference<LocalDateTime> lastTimestamp =
            new AtomicReference<>(LocalDateTime.MIN);

    @Transactional(readOnly = true)
    public void verifySessionOwnership(UUID sessionId, UUID userId) {
        chatSessionRepository.findByIdAndUserId(sessionId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("ChatSession", sessionId));
    }

    @Transactional
    public ChatSessionResponse createSession(UUID userId, String initialTitle) {
        String title = (initialTitle != null && !initialTitle.isBlank()) ? initialTitle.trim() : DEFAULT_SESSION_TITLE;
        if (title.length() > MAX_SESSION_TITLE_LENGTH) {
            throw new IllegalArgumentException(
                    "Session title must not exceed " + MAX_SESSION_TITLE_LENGTH + " characters");
        }
        LocalDateTime now = nextMonotonicTimestamp();
        ChatSession session = ChatSession.builder()
                .userId(userId)
                .title(title)
                .createdAt(now)
                .updatedAt(now)
                .build();
        session = chatSessionRepository.save(session);
        log.info("Created chat session {} for user {}", session.getId(), userId);
        return ChatSessionResponse.fromEntity(session, Collections.emptyList());
    }

    @Transactional(readOnly = true)
    public List<ChatSessionResponse> getUserSessions(UUID userId) {
        return chatSessionRepository.findByUserIdOrderByUpdatedAtDesc(userId).stream()
                .map(session -> ChatSessionResponse.fromEntity(session, Collections.emptyList()))
                .toList();
    }

    @Transactional(readOnly = true)
    public ChatSessionResponse getSessionHistory(UUID sessionId, UUID userId) {
        ChatSession session = chatSessionRepository.findByIdAndUserId(sessionId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("ChatSession", sessionId));

        List<ChatMessage> messages = chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId);
        List<ChatSessionResponse.MessageItem> messageItems = messages.stream()
                .map(this::toMessageItem)
                .toList();

        return ChatSessionResponse.fromEntity(session, messageItems);
    }

    @Transactional
    public ChatSession recordUserQuestion(UUID sessionId, UUID userId, String trimmedQuestion) {
        ChatSession session = chatSessionRepository.findByIdAndUserId(sessionId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("ChatSession", sessionId));

        LocalDateTime timestamp = nextMonotonicTimestamp();
        ChatMessage userMsg = ChatMessage.builder()
                .sessionId(sessionId)
                .role(ChatMessage.MessageRole.USER)
                .content(trimmedQuestion)
                .createdAt(timestamp)
                .build();
        chatMessageRepository.save(userMsg);

        String candidateTitle = trimmedQuestion.length() > AUTO_TITLE_MAX_LENGTH
                ? trimmedQuestion.substring(0, AUTO_TITLE_MAX_LENGTH) + "..."
                : trimmedQuestion;

        chatSessionRepository.updateTitleIfDefaultAndTouchUpdatedAt(
                sessionId,
                userId,
                DEFAULT_SESSION_TITLE,
                candidateTitle,
                timestamp
        );

        // Update detached snapshot returned to callers (clearAutomatically=true detached 'session')
        if (DEFAULT_SESSION_TITLE.equals(session.getTitle())) {
            session.setTitle(candidateTitle);
        }
        session.setUpdatedAt(timestamp);
        return session;
    }

    @Transactional
    public ChatMessage saveAssistantMessage(UUID sessionId, String normalizedAnswer, List<SourceCitation> citations) {
        String sourcesJson = serializeCitations(citations);
        LocalDateTime timestamp = nextMonotonicTimestamp();
        ChatMessage assistantMsg = ChatMessage.builder()
                .sessionId(sessionId)
                .role(ChatMessage.MessageRole.ASSISTANT)
                .content(normalizedAnswer)
                .sourcesJson(sourcesJson)
                .createdAt(timestamp)
                .build();
        ChatMessage saved = chatMessageRepository.save(assistantMsg);
        LocalDateTime effectiveUpdatedAt = (saved != null && saved.getCreatedAt() != null)
                ? saved.getCreatedAt()
                : timestamp;
        chatSessionRepository.touchUpdatedAt(sessionId, effectiveUpdatedAt);
        return saved;
    }

    String serializeCitations(List<SourceCitation> citations) {
        if (citations == null || citations.isEmpty()) {
            return "[]";
        }
        try {
            return objectMapper.writeValueAsString(citations);
        } catch (Exception e) {
            log.warn("Failed to serialize citations: {}", e.getMessage());
            return "[]";
        }
    }

    List<SourceCitation> deserializeCitations(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyList();
        }
        try {
            List<SourceCitation> parsed = objectMapper.readValue(json, new TypeReference<List<SourceCitation>>() {});
            return parsed != null ? parsed : Collections.emptyList();
        } catch (Exception e) {
            log.warn("Failed to deserialize citations: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    private LocalDateTime nextMonotonicTimestamp() {
        LocalDateTime now = LocalDateTime.now();
        return lastTimestamp.updateAndGet(prev ->
                now.isAfter(prev) ? now : prev.plusNanos(1_000));
    }

    private ChatSessionResponse.MessageItem toMessageItem(ChatMessage msg) {
        String content = msg.getContent();
        if (msg.getRole() == ChatMessage.MessageRole.ASSISTANT && content != null) {
            content = markdownMathNormalizer.normalizeAssistantAnswer(content);
        }
        return ChatSessionResponse.MessageItem.builder()
                .id(msg.getId())
                .role(msg.getRole())
                .content(content)
                .sources(deserializeCitations(msg.getSourcesJson()))
                .createdAt(msg.getCreatedAt())
                .build();
    }
}
