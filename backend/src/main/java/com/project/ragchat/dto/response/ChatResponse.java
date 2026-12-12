package com.project.ragchat.dto.response;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Data
@Builder
public class ChatResponse {
    private UUID messageId;
    private UUID sessionId;
    private String question;
    private String answer;
    private List<SourceCitation> sources;
    private LocalDateTime createdAt;
}
