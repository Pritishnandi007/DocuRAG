package com.project.ragchat.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SourceCitation {
    private UUID documentId;
    private String filename;
    private Integer chunkIndex;
    private String excerpt;
    private Double relevanceScore;
}
