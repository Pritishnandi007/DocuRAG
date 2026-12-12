package com.project.ragchat.dto.response;

import com.project.ragchat.model.entity.Document;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Response DTO for document metadata listings and upload confirmations.
 */
@Data
@Builder
public class DocumentResponse {
    private UUID id;
    private String filename;
    private String contentType;
    private Long fileSize;
    private Document.DocumentStatus status;
    private Integer chunkCount;
    private LocalDateTime createdAt;
    private String errorMessage;

    public static DocumentResponse fromEntity(Document doc) {
        return DocumentResponse.builder()
                .id(doc.getId())
                .filename(doc.getFilename())
                .contentType(doc.getContentType())
                .fileSize(doc.getFileSize())
                .status(doc.getStatus())
                .chunkCount(doc.getChunkCount())
                .createdAt(doc.getCreatedAt())
                .errorMessage(doc.getErrorMessage())
                .build();
    }
}
