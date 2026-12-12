package com.project.ragchat.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatRequest {

    /**
     * Upper bound protects the embedding model, prompt budget, and Gemini token costs
     * from oversized payloads. 4000 characters comfortably exceeds any realistic
     * question typed into the chat input.
     */
    public static final int MAX_QUESTION_LENGTH = 4000;

    @NotBlank(message = "Question cannot be blank")
    @Size(max = MAX_QUESTION_LENGTH, message = "Question must not exceed 4000 characters")
    private String question;

    /**
     * Optional document ID to scope vector retrieval to a single document.
     * When null or omitted, retrieval searches across all documents belonging to the user.
     */
    private UUID documentId;
}