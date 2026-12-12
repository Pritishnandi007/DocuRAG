package com.project.ragchat.dto.response;

import com.project.ragchat.model.entity.ChatMessage;
import com.project.ragchat.model.entity.ChatSession;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Data
@Builder
public class ChatSessionResponse {
    private UUID id;
    private String title;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private List<MessageItem> messages;

    @Data
    @Builder
    public static class MessageItem {
        private UUID id;
        private ChatMessage.MessageRole role;
        private String content;
        private List<SourceCitation> sources;
        private LocalDateTime createdAt;
    }

    public static ChatSessionResponse fromEntity(ChatSession session, List<MessageItem> messages) {
        return ChatSessionResponse.builder()
                .id(session.getId())
                .title(session.getTitle())
                .createdAt(session.getCreatedAt())
                .updatedAt(session.getUpdatedAt())
                .messages(messages)
                .build();
    }
}
