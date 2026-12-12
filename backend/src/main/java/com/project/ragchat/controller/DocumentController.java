package com.project.ragchat.controller;

import com.project.ragchat.dto.response.DocumentResponse;
import com.project.ragchat.model.entity.User;
import com.project.ragchat.service.DocumentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * REST controller for document ingestion and management.
 * All endpoints require a valid JWT (enforced via SecurityConfig).
 */
@RestController
@RequestMapping("/api/documents")
@RequiredArgsConstructor
@Slf4j
public class DocumentController {

    private final DocumentService documentService;

    /**
     * POST /api/documents/upload
     * Accepts multipart/form-data with key 'file'.
     */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DocumentResponse> uploadDocument(
            @RequestParam("file") MultipartFile file,
            @AuthenticationPrincipal User user
    ) {
        log.info("User {} uploading file {}", user.getEmail(), file.getOriginalFilename());
        DocumentResponse response = documentService.uploadAndProcessDocument(file, user.getId());
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * GET /api/documents
     * Lists documents uploaded by the authenticated user.
     */
    @GetMapping
    public ResponseEntity<List<DocumentResponse>> getUserDocuments(
            @AuthenticationPrincipal User user
    ) {
        List<DocumentResponse> documents = documentService.getUserDocuments(user.getId());
        return ResponseEntity.ok(documents);
    }

    /**
     * DELETE /api/documents/{id}
     * Deletes a document and its embeddings.
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, Object>> deleteDocument(
            @PathVariable UUID id,
            @AuthenticationPrincipal User user
    ) {
        documentService.deleteDocument(id, user.getId());
        return ResponseEntity.ok(Map.of(
                "message", "Document deleted successfully",
                "documentId", id
        ));
    }
}
