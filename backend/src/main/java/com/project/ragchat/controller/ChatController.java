package com.project.ragchat.controller;

import com.project.ragchat.dto.request.ChatRequest;
import com.project.ragchat.dto.response.ChatResponse;
import com.project.ragchat.dto.response.ChatSessionResponse;
import com.project.ragchat.model.entity.User;
import com.project.ragchat.service.RagService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Controller for RAG conversation threads and prompt processing.
 * All endpoints require valid JWT authentication.
 */
@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
@Slf4j
public class ChatController {

    private final RagService ragService;

    /**
     * POST /api/chat/sessions
     * Creates a new chat thread for the authenticated user.
     */
    @PostMapping("/sessions")
    public ResponseEntity<ChatSessionResponse> createSession(
            @RequestBody(required = false) Map<String, String> body,
            @AuthenticationPrincipal User user
    ) {
        String title = body != null ? body.get("title") : null;
        ChatSessionResponse session = ragService.createSession(user.getId(), title);
        return ResponseEntity.status(HttpStatus.CREATED).body(session);
    }

    /**
     * GET /api/chat/sessions
     * Lists all conversation sessions belonging to the user.
     */
    @GetMapping("/sessions")
    public ResponseEntity<List<ChatSessionResponse>> getUserSessions(
            @AuthenticationPrincipal User user
    ) {
        List<ChatSessionResponse> sessions = ragService.getUserSessions(user.getId());
        return ResponseEntity.ok(sessions);
    }

    /**
     * GET /api/chat/sessions/{sessionId}
     * Retrieves full conversation history with source citations for a session.
     */
    @GetMapping("/sessions/{sessionId}")
    public ResponseEntity<ChatSessionResponse> getSessionHistory(
            @PathVariable UUID sessionId,
            @AuthenticationPrincipal User user
    ) {
        ChatSessionResponse history = ragService.getSessionHistory(sessionId, user.getId());
        return ResponseEntity.ok(history);
    }

    /**
     * POST /api/chat/sessions/{sessionId}/messages
     * Sends a question, retrieves contextual chunks from the user's vector store,
     * queries the LLM, and returns cited answers.
     */
    @PostMapping("/sessions/{sessionId}/messages")
    public ResponseEntity<ChatResponse> sendMessage(
            @PathVariable UUID sessionId,
            @Valid @RequestBody ChatRequest request,
            @AuthenticationPrincipal User user
    ) {
        log.info("Processing question for user {} in session {}", user.getEmail(), sessionId);
        ChatResponse response = ragService.processChat(sessionId, user.getId(), request);
        return ResponseEntity.ok(response);
    }
}
