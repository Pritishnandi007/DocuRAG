package com.project.ragchat.service;

import com.project.ragchat.dto.response.DocumentResponse;
import com.project.ragchat.exception.ResourceNotFoundException;
import com.project.ragchat.model.entity.Document;
import com.project.ragchat.repository.DocumentRepository;
import dev.langchain4j.data.document.DocumentParser;
import dev.langchain4j.data.document.DocumentSplitter;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.document.parser.TextDocumentParser;
import dev.langchain4j.data.document.parser.apache.pdfbox.ApachePdfBoxDocumentParser;
import dev.langchain4j.data.document.parser.apache.poi.ApachePoiDocumentParser;
import dev.langchain4j.data.document.splitter.DocumentByParagraphSplitter;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.store.embedding.filter.comparison.IsEqualTo;
import dev.langchain4j.store.embedding.filter.logical.And;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.util.*;

/**
 * Service responsible for ingesting, parsing, chunking, and embedding documents.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DocumentService {

    private final DocumentRepository documentRepository;
    private final EmbeddingModel embeddingModel;
    private final EmbeddingStore<TextSegment> embeddingStore;
    private final EmbeddingStoreService embeddingStoreService;

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("pdf", "docx", "txt");
    private static final long MAX_FILE_SIZE_BYTES = 10 * 1024 * 1024; // 10MB

    private static final int MAX_ERROR_MESSAGE_LENGTH = 1000;
    /** Matches the {@code documents.filename} VARCHAR(255) column. */
    static final int MAX_FILENAME_LENGTH = 255;
    /** Matches the {@code documents.content_type} VARCHAR(100) column. */
    static final int MAX_CONTENT_TYPE_LENGTH = 100;
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    /**
     * Uploads, validates, parses, chunks, and stores document embeddings.
     *
     * <p>Intentionally NOT annotated with a single outer {@code @Transactional}:
     * parsing, ONNX embedding, and disk JSON serialization run outside a DB transaction
     * so that (a) DB connections are not held during CPU/disk work, and (b) a failure
     * during parsing, embedding, or vector persistence commits a {@code FAILED} document
     * record rather than silently rolling back the audit trail.
     */
    public DocumentResponse uploadAndProcessDocument(MultipartFile file, UUID userId) {
        String sanitizedFilename = validateAndExtractFilename(file);

        Document document = Document.builder()
                .userId(userId)
                .filename(sanitizedFilename)
                .contentType(resolveContentType(file.getContentType()))
                .fileSize(file.getSize())
                .status(Document.DocumentStatus.PROCESSING)
                .chunkCount(0)
                .build();

        document = documentRepository.save(document);
        log.info("Registered document {} (ID: {}) for user {}", sanitizedFilename, document.getId(), userId);

        boolean vectorsAdded = false;
        boolean vectorsPersisted = false;
        try {
            // 1. Parse text from uploaded file based on format
            String extension = getFileExtension(sanitizedFilename).toLowerCase();
            DocumentParser parser = resolveParser(extension);

            dev.langchain4j.data.document.Document parsedDoc;
            try (InputStream is = file.getInputStream()) {
                parsedDoc = parser.parse(is);
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (dev.langchain4j.data.document.BlankDocumentException e) {
                throw new IllegalArgumentException("Document contains no extractable text content.", e);
            } catch (Exception e) {
                throw new IllegalArgumentException(
                        "Unable to parse document content. Ensure the file is a valid, uncorrupted ." + extension + " document.",
                        e
                );
            }

            if (parsedDoc == null || parsedDoc.text() == null || parsedDoc.text().isBlank()) {
                throw new IllegalArgumentException("Document contains no extractable text content.");
            }

            // 2. Split document into manageable chunks (~500 tokens / paragraphs with overlap)
            DocumentSplitter splitter = new DocumentByParagraphSplitter(500, 50);
            List<TextSegment> rawSegments = splitter.split(parsedDoc);

            if (rawSegments.isEmpty()) {
                throw new IllegalArgumentException("No text segments could be created from document.");
            }

            // 3. Attach metadata to each segment (userId, documentId, filename, chunkIndex)
            List<TextSegment> segmentsWithMeta = new ArrayList<>(rawSegments.size());
            for (int i = 0; i < rawSegments.size(); i++) {
                TextSegment originalSegment = rawSegments.get(i);
                Map<String, Object> metaMap = new HashMap<>();
                metaMap.put("userId", userId.toString());
                metaMap.put("documentId", document.getId().toString());
                metaMap.put("filename", sanitizedFilename);
                metaMap.put("chunkIndex", i);

                Metadata metadata = Metadata.from(metaMap);
                segmentsWithMeta.add(TextSegment.from(originalSegment.text(), metadata));
            }

            // 4. Generate embeddings and ingest into the vector store
            log.info("Generating embeddings for {} segments from {}", segmentsWithMeta.size(), sanitizedFilename);
            List<Embedding> embeddings = embeddingModel.embedAll(segmentsWithMeta).content();

            // Check sample dimension for logging/verification
            if (!embeddings.isEmpty()) {
                log.info("Embedding generated successfully! Vector dimension: {}", embeddings.get(0).dimension());
            }

            embeddingStore.addAll(embeddings, segmentsWithMeta);
            vectorsAdded = true;

            // Persist updated vector store to disk so chunks survive backend restarts
            embeddingStoreService.persist(embeddingStore);
            vectorsPersisted = true;

            // 5. Update document status to READY
            document.setStatus(Document.DocumentStatus.READY);
            document.setChunkCount(segmentsWithMeta.size());
            documentRepository.save(document);

            log.info("Document {} successfully ingested with {} chunks", sanitizedFilename, segmentsWithMeta.size());
            return DocumentResponse.fromEntity(document);

        } catch (Exception e) {
            log.error("Failed to process document {}: {}", sanitizedFilename, e.getMessage(), e);

            if (vectorsAdded) {
                cleanupDocumentVectors(document.getId(), userId, vectorsPersisted);
            }

            markDocumentFailed(document, e.getMessage());

            if (e instanceof IllegalArgumentException illegalArg) {
                throw illegalArg;
            }
            throw new RuntimeException("Error processing document: " + e.getMessage(), e);
        }
    }

    private void cleanupDocumentVectors(UUID documentId, UUID userId, boolean rePersistDiskStore) {
        try {
            Filter docScopeFilter = new And(
                    new IsEqualTo("userId", userId.toString()),
                    new IsEqualTo("documentId", documentId.toString())
            );
            embeddingStore.removeAll(docScopeFilter);
            log.info("Cleaned up vectors for failed document {} (user {})", documentId, userId);
            if (rePersistDiskStore) {
                embeddingStoreService.persist(embeddingStore);
            }
        } catch (Exception cleanupEx) {
            log.warn("Failed to clean up vectors for failed document {}: {}", documentId, cleanupEx.getMessage());
        }
    }

    private void markDocumentFailed(Document document, String message) {
        try {
            document.setStatus(Document.DocumentStatus.FAILED);
            document.setChunkCount(0);
            document.setErrorMessage(truncateErrorMessage(message));
            documentRepository.save(document);
        } catch (Exception saveEx) {
            log.error("Failed to persist FAILED status for document {}: {}", document.getId(), saveEx.getMessage());
        }
    }

    private String truncateErrorMessage(String message) {
        if (message == null || message.isBlank()) {
            return "Document processing failed.";
        }
        return message.length() <= MAX_ERROR_MESSAGE_LENGTH
                ? message
                : message.substring(0, MAX_ERROR_MESSAGE_LENGTH);
    }

    /**
     * Lists all documents belonging to the authenticated user.
     */
    @Transactional(readOnly = true)
    public List<DocumentResponse> getUserDocuments(UUID userId) {
        return documentRepository.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(DocumentResponse::fromEntity)
                .toList();
    }

    /**
     * Deletes a document and purges its corresponding vector embeddings.
     *
     * <p>Vector removal and disk persistence execute before deleting the database record,
     * and persistence failures propagate so the database deletion is aborted/rolled back
     * rather than leaving resurrected orphaned vectors in {@code embeddings.json} on restart.
     */
    @Transactional
    public void deleteDocument(UUID documentId, UUID userId) {
        Document document = documentRepository.findByIdAndUserId(documentId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Document", documentId));

        Filter docFilter = new And(
                new IsEqualTo("userId", userId.toString()),
                new IsEqualTo("documentId", documentId.toString())
        );
        embeddingStore.removeAll(docFilter);
        embeddingStoreService.persist(embeddingStore);
        log.info("Removed and persisted embeddings cleanup for document {}", documentId);

        documentRepository.delete(document);
        log.info("Deleted document {} for user {}", documentId, userId);
    }

    private String validateAndExtractFilename(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded file cannot be empty.");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("File size exceeds 10MB limit.");
        }

        String rawFilename = file.getOriginalFilename();
        if (rawFilename == null || rawFilename.isBlank()) {
            throw new IllegalArgumentException("File must have a valid extension (.pdf, .docx, .txt).");
        }
        for (int i = 0; i < rawFilename.length(); i++) {
            char ch = rawFilename.charAt(i);
            if (ch < 32 || ch == 127) {
                throw new IllegalArgumentException("Filename contains invalid control characters.");
            }
        }

        // Strip any client-supplied directory path segments (/ or \)
        int lastSep = Math.max(rawFilename.lastIndexOf('/'), rawFilename.lastIndexOf('\\'));
        String filename = (lastSep >= 0 ? rawFilename.substring(lastSep + 1) : rawFilename).trim();

        int lastDot = filename.lastIndexOf('.');
        if (lastDot <= 0 || filename.substring(0, lastDot).isBlank()) {
            throw new IllegalArgumentException("File must have a valid extension (.pdf, .docx, .txt).");
        }

        if (filename.length() > MAX_FILENAME_LENGTH) {
            throw new IllegalArgumentException(
                    "Filename must not exceed " + MAX_FILENAME_LENGTH + " characters.");
        }

        String extension = getFileExtension(filename).toLowerCase();
        if (!ALLOWED_EXTENSIONS.contains(extension)) {
            throw new IllegalArgumentException("Unsupported file type '." + extension + "'. Allowed: " + ALLOWED_EXTENSIONS);
        }
        return filename;
    }

    /**
     * Client-supplied content types are informational only (parsing is driven by the
     * validated extension). Missing or oversized values fall back to a safe default
     * instead of overflowing the database column.
     */
    private String resolveContentType(String contentType) {
        if (contentType == null || contentType.isBlank() || contentType.length() > MAX_CONTENT_TYPE_LENGTH) {
            return DEFAULT_CONTENT_TYPE;
        }
        return contentType;
    }

    private String getFileExtension(String filename) {
        int lastDotIndex = filename.lastIndexOf('.');
        return (lastDotIndex == -1) ? "" : filename.substring(lastDotIndex + 1);
    }

    private DocumentParser resolveParser(String extension) {
        return switch (extension) {
            case "pdf" -> new ApachePdfBoxDocumentParser();
            case "docx" -> new ApachePoiDocumentParser();
            case "txt" -> new TextDocumentParser();
            default -> throw new IllegalArgumentException("Unsupported file format: " + extension);
        };
    }
}
