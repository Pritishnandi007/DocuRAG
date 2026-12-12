package com.project.ragchat.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.ragchat.dto.response.ChatSessionResponse;
import com.project.ragchat.dto.response.SourceCitation;
import com.project.ragchat.exception.ResourceNotFoundException;
import com.project.ragchat.model.entity.ChatMessage;
import com.project.ragchat.model.entity.ChatSession;
import com.project.ragchat.repository.ChatMessageRepository;
import com.project.ragchat.repository.ChatSessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ChatSessionServiceTest {

    @Mock private ChatSessionRepository chatSessionRepository;
    @Mock private ChatMessageRepository chatMessageRepository;

    private ObjectMapper objectMapper;
    private MarkdownMathNormalizer markdownMathNormalizer;
    private ChatSessionService chatSessionService;

    private UUID userId;
    private UUID sessionId;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        markdownMathNormalizer = new MarkdownMathNormalizer();
        chatSessionService = new ChatSessionService(
                chatSessionRepository,
                chatMessageRepository,
                objectMapper,
                markdownMathNormalizer
        );
        userId = UUID.randomUUID();
        sessionId = UUID.randomUUID();
    }

    @Test
    @DisplayName("createSession: preserves custom title and defaults null or blank titles to New Conversation")
    void createSession_customNullAndBlankTitles_handledProperly() {
        when(chatSessionRepository.save(any(ChatSession.class))).thenAnswer(i -> {
            ChatSession s = i.getArgument(0);
            s.setId(UUID.randomUUID());
            return s;
        });

        ChatSessionResponse custom = chatSessionService.createSession(userId, "Analog Communication");
        ChatSessionResponse fromNull = chatSessionService.createSession(userId, null);
        ChatSessionResponse fromBlank = chatSessionService.createSession(userId, "   ");

        assertThat(custom.getTitle()).isEqualTo("Analog Communication");
        assertThat(custom.getMessages()).isEmpty();
        assertThat(fromNull.getTitle()).isEqualTo("New Conversation");
        assertThat(fromNull.getMessages()).isEmpty();
        assertThat(fromBlank.getTitle()).isEqualTo("New Conversation");
        assertThat(fromBlank.getMessages()).isEmpty();
    }

    @Test
    @DisplayName("getUserSessions: returns sessions in repository updatedAt DESC order with empty message lists")
    void getUserSessions_preservesOrderingAndEmptyMessages() {
        ChatSession newer = ChatSession.builder()
                .id(UUID.randomUUID())
                .userId(userId)
                .title("Newer")
                .updatedAt(LocalDateTime.now())
                .build();
        ChatSession older = ChatSession.builder()
                .id(UUID.randomUUID())
                .userId(userId)
                .title("Older")
                .updatedAt(LocalDateTime.now().minusHours(2))
                .build();

        when(chatSessionRepository.findByUserIdOrderByUpdatedAtDesc(userId))
                .thenReturn(List.of(newer, older));

        List<ChatSessionResponse> result = chatSessionService.getUserSessions(userId);

        assertThat(result).hasSize(2);
        assertThat(result.get(0).getTitle()).isEqualTo("Newer");
        assertThat(result.get(0).getMessages()).isEmpty();
        assertThat(result.get(1).getTitle()).isEqualTo("Older");
        assertThat(result.get(1).getMessages()).isEmpty();
    }

    @Test
    @DisplayName("getSessionHistory: throws ResourceNotFoundException when session missing or belongs to another user")
    void getSessionHistory_missingOrForeignSession_throwsResourceNotFound() {
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> chatSessionService.getSessionHistory(sessionId, userId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("ChatSession not found with id: " + sessionId);

        verify(chatMessageRepository, never()).findBySessionIdOrderByCreatedAtAsc(any());
    }

    @Test
    @DisplayName("getSessionHistory: normalizes ASSISTANT content without mutating entity, preserves USER content and null content safely")
    void getSessionHistory_normalizesAssistantPreservesUserAndHandlesNulls() {
        ChatSession session = ChatSession.builder()
                .id(sessionId)
                .userId(userId)
                .title("FM Session")
                .createdAt(null)
                .updatedAt(null)
                .build();
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        String rawUserText = "Keep ```math \\beta = 1 ``` and `BW=2fm` untouched";
        ChatMessage userMsg = ChatMessage.builder()
                .id(UUID.randomUUID())
                .sessionId(sessionId)
                .role(ChatMessage.MessageRole.USER)
                .content(rawUserText)
                .createdAt(null)
                .build();

        String rawAssistantText = "Formula:\n```math\nBW = 2f_m\n```\nand `BW=2fm`";
        ChatMessage assistantMsg = ChatMessage.builder()
                .id(UUID.randomUUID())
                .sessionId(sessionId)
                .role(ChatMessage.MessageRole.ASSISTANT)
                .content(rawAssistantText)
                .sourcesJson("[{\"filename\":\"Analog.pdf\",\"chunkIndex\":4}]")
                .createdAt(null)
                .build();

        ChatMessage nullAssistantMsg = ChatMessage.builder()
                .id(null)
                .sessionId(sessionId)
                .role(ChatMessage.MessageRole.ASSISTANT)
                .content(null)
                .sourcesJson(null)
                .createdAt(null)
                .build();

        when(chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId))
                .thenReturn(List.of(userMsg, assistantMsg, nullAssistantMsg));

        ChatSessionResponse history = chatSessionService.getSessionHistory(sessionId, userId);

        assertThat(history.getMessages()).hasSize(3);
        // USER message untouched
        assertThat(history.getMessages().get(0).getContent()).isEqualTo(rawUserText);
        // ASSISTANT message normalized in DTO, but stored entity untouched and not re-saved
        assertThat(history.getMessages().get(1).getContent()).contains("$$\nBW = 2f_m\n$$");
        assertThat(history.getMessages().get(1).getContent()).contains("$BW=2fm$");
        assertThat(assistantMsg.getContent()).isEqualTo(rawAssistantText);
        assertThat(history.getMessages().get(1).getSources()).hasSize(1);
        assertThat(history.getMessages().get(1).getSources().get(0).getFilename()).isEqualTo("Analog.pdf");
        // Null ASSISTANT content and timestamps handled safely
        assertThat(history.getMessages().get(2).getContent()).isNull();
        assertThat(history.getMessages().get(2).getSources()).isEmpty();
        verify(chatMessageRepository, never()).save(any());
    }

    @Test
    @DisplayName("recordUserQuestion: saves USER message, auto-titles New Conversation with 40-char truncation, preserves custom title, and updates updatedAt")
    void recordUserQuestion_autoTitlesDefaultTruncatesLongAndPreservesCustomTitle() {
        LocalDateTime oldTime = LocalDateTime.now().minusDays(1);
        ChatSession defaultSession = ChatSession.builder()
                .id(sessionId)
                .userId(userId)
                .title("New Conversation")
                .updatedAt(oldTime)
                .build();
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(defaultSession));

        String longQuestion = "1234567890123456789012345678901234567890_EXTRA_TAIL";
        ChatSession updated = chatSessionService.recordUserQuestion(sessionId, userId, longQuestion);

        ArgumentCaptor<ChatMessage> msgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(chatMessageRepository).save(msgCaptor.capture());
        assertThat(msgCaptor.getValue().getRole()).isEqualTo(ChatMessage.MessageRole.USER);
        assertThat(msgCaptor.getValue().getContent()).isEqualTo(longQuestion);

        String expectedTruncatedTitle = "1234567890123456789012345678901234567890...";
        verify(chatSessionRepository).updateTitleIfDefaultAndTouchUpdatedAt(
                eq(sessionId),
                eq(userId),
                eq("New Conversation"),
                eq(expectedTruncatedTitle),
                any(LocalDateTime.class)
        );

        assertThat(updated.getTitle()).isEqualTo(expectedTruncatedTitle);
        assertThat(updated.getUpdatedAt()).isAfter(oldTime);

        // Custom title must NOT be overwritten on subsequent questions
        updated.setTitle("Custom Exam Prep");
        chatSessionService.recordUserQuestion(sessionId, userId, "Short follow-up?");
        assertThat(updated.getTitle()).isEqualTo("Custom Exam Prep");
    }

    @Test
    @DisplayName("verifySessionOwnership: succeeds for owner and throws ResourceNotFoundException for missing or foreign session")
    void verifySessionOwnership_enforcesUserOwnership() {
        ChatSession owned = ChatSession.builder().id(sessionId).userId(userId).build();
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(owned));

        assertThatCode(() -> chatSessionService.verifySessionOwnership(sessionId, userId))
                .doesNotThrowAnyException();

        UUID foreignUser = UUID.randomUUID();
        when(chatSessionRepository.findByIdAndUserId(sessionId, foreignUser)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> chatSessionService.verifySessionOwnership(sessionId, foreignUser))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("ChatSession not found with id: " + sessionId);
    }

    @Test
    @DisplayName("saveAssistantMessage and citation JSON helpers round-trip, touch session updatedAt, and handle null/malformed JSON")
    void citationsAndSaveAssistantMessage_roundTripAndFallbacks() throws Exception {
        UUID docId = UUID.randomUUID();
        SourceCitation citation = SourceCitation.builder()
                .documentId(docId)
                .filename("Signals.pdf")
                .chunkIndex(2)
                .excerpt("Sampling theorem")
                .relevanceScore(0.91)
                .build();

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatMessage saved = chatSessionService.saveAssistantMessage(sessionId, "Answer text", List.of(citation));
        assertThat(saved.getRole()).isEqualTo(ChatMessage.MessageRole.ASSISTANT);
        assertThat(saved.getContent()).isEqualTo("Answer text");
        assertThat(saved.getCreatedAt()).isNotNull();
        verify(chatSessionRepository).touchUpdatedAt(sessionId, saved.getCreatedAt());

        List<SourceCitation> roundTripped = chatSessionService.deserializeCitations(saved.getSourcesJson());
        assertThat(roundTripped).hasSize(1);
        assertThat(roundTripped.get(0).getDocumentId()).isEqualTo(docId);
        assertThat(roundTripped.get(0).getFilename()).isEqualTo("Signals.pdf");

        // Null, empty, blank, literal "null", and malformed JSON all return empty list (never null)
        assertThat(chatSessionService.serializeCitations(null)).isEqualTo("[]");
        assertThat(chatSessionService.serializeCitations(List.of())).isEqualTo("[]");
        assertThat(chatSessionService.deserializeCitations(null)).isEmpty();
        assertThat(chatSessionService.deserializeCitations("")).isEmpty();
        assertThat(chatSessionService.deserializeCitations("   ")).isEmpty();
        assertThat(chatSessionService.deserializeCitations("null")).isEmpty();
        assertThat(chatSessionService.deserializeCitations("{malformed-json")).isEmpty();

        // ObjectMapper write failure returns "[]" fallback safely
        ObjectMapper failingMapper = mock(ObjectMapper.class);
        when(failingMapper.writeValueAsString(any())).thenThrow(new JsonProcessingException("boom") {});
        ChatSessionService serviceWithFailingMapper = new ChatSessionService(
                chatSessionRepository, chatMessageRepository, failingMapper, markdownMathNormalizer
        );
        assertThat(serviceWithFailingMapper.serializeCitations(List.of(citation))).isEqualTo("[]");
    }
}
