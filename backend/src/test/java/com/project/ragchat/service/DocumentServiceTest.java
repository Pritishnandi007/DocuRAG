package com.project.ragchat.service;

import com.project.ragchat.dto.response.DocumentResponse;
import com.project.ragchat.model.entity.Document;
import com.project.ragchat.repository.DocumentRepository;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.store.embedding.EmbeddingStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DocumentServiceTest {

    @Mock
    private DocumentRepository documentRepository;

    @Mock
    private EmbeddingModel embeddingModel;

    @Mock
    private EmbeddingStore<TextSegment> embeddingStore;

    @Mock
    private EmbeddingStoreService embeddingStoreService;

    @InjectMocks
    private DocumentService documentService;

    private UUID userId;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
    }

    @Test
    @DisplayName("uploadAndProcessDocument: successfully parses, chunks and embeds txt file")
    void uploadAndProcess_success() {
        String content = "LangChain4j is an orchestration framework for Java applications. " +
                "It provides seamless integrations with vector databases, embeddings, and LLMs.";

        MockMultipartFile file = new MockMultipartFile(
                "file",
                "sample.txt",
                "text/plain",
                content.getBytes(StandardCharsets.UTF_8)
        );

        Document initialDoc = Document.builder()
                .id(UUID.randomUUID())
                .userId(userId)
                .filename("sample.txt")
                .contentType("text/plain")
                .fileSize(file.getSize())
                .status(Document.DocumentStatus.PROCESSING)
                .chunkCount(0)
                .build();

        when(documentRepository.save(any(Document.class))).thenReturn(initialDoc);

        float[] vector = new float[384];
        Embedding mockEmbedding = new Embedding(vector);
        when(embeddingModel.embedAll(anyList())).thenReturn(Response.from(List.of(mockEmbedding)));

        DocumentResponse response = documentService.uploadAndProcessDocument(file, userId);

        assertThat(response).isNotNull();
        assertThat(response.getFilename()).isEqualTo("sample.txt");
        verify(embeddingStore).addAll(anyList(), anyList());
        verify(embeddingStoreService).persist(embeddingStore);
        verify(documentRepository, atLeast(2)).save(any(Document.class));
    }

    @Test
    @DisplayName("uploadAndProcessDocument: rejects empty file")
    void uploadAndProcess_emptyFile() {
        MockMultipartFile emptyFile = new MockMultipartFile(
                "file", "empty.txt", "text/plain", new byte[0]
        );

        assertThatThrownBy(() -> documentService.uploadAndProcessDocument(emptyFile, userId))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("empty");
    }

    @Test
    @DisplayName("uploadAndProcessDocument: rejects unsupported file extension")
    void uploadAndProcess_unsupportedExtension() {
        MockMultipartFile invalidFile = new MockMultipartFile(
                "file", "script.exe", "application/octet-stream", "dummy".getBytes(StandardCharsets.UTF_8)
        );

        assertThatThrownBy(() -> documentService.uploadAndProcessDocument(invalidFile, userId))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported file type");
    }

    @Test
    @DisplayName("deleteDocument: removes document and cleans up embeddings")
    void deleteDocument_success() {
        UUID docId = UUID.randomUUID();
        Document document = Document.builder()
                .id(docId)
                .userId(userId)
                .filename("test.txt")
                .build();

        when(documentRepository.findByIdAndUserId(docId, userId)).thenReturn(Optional.of(document));

        documentService.deleteDocument(docId, userId);

        verify(documentRepository).delete(document);
        verify(embeddingStoreService).persist(embeddingStore);
    }

    @Test
    @DisplayName("uploadAndProcessDocument: embedding persistence failure cleans up scoped vectors and marks FAILED")
    void uploadAndProcess_persistFails_cleansUpScopedVectorsAndMarksFailed() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "persist-fail.txt", "text/plain",
                "Valid paragraph content for embedding persistence failure test.".getBytes(StandardCharsets.UTF_8)
        );
        UUID docId = UUID.randomUUID();
        Document initialDoc = Document.builder()
                .id(docId)
                .userId(userId)
                .filename("persist-fail.txt")
                .contentType("text/plain")
                .fileSize(file.getSize())
                .status(Document.DocumentStatus.PROCESSING)
                .chunkCount(0)
                .build();

        when(documentRepository.save(any(Document.class))).thenReturn(initialDoc);
        when(embeddingModel.embedAll(anyList())).thenReturn(Response.from(List.of(new Embedding(new float[384]))));
        doThrow(new IllegalStateException("Disk full")).when(embeddingStoreService).persist(embeddingStore);

        assertThatThrownBy(() -> documentService.uploadAndProcessDocument(file, userId))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("Disk full");

        verify(embeddingStore).addAll(anyList(), anyList());
        verify(embeddingStore).removeAll(any(dev.langchain4j.store.embedding.filter.Filter.class));
        assertThat(initialDoc.getStatus()).isEqualTo(Document.DocumentStatus.FAILED);
        assertThat(initialDoc.getErrorMessage()).contains("Disk full");
    }

    @Test
    @DisplayName("uploadAndProcessDocument: DB failure after vector insertion triggers scoped vector cleanup and re-persists")
    void uploadAndProcess_finalDbSaveFails_cleansUpScopedVectorsAndRepersists() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "db-fail.txt", "text/plain",
                "Valid paragraph content for DB failure cleanup test.".getBytes(StandardCharsets.UTF_8)
        );
        UUID docId = UUID.randomUUID();
        Document initialDoc = Document.builder()
                .id(docId)
                .userId(userId)
                .filename("db-fail.txt")
                .contentType("text/plain")
                .fileSize(file.getSize())
                .status(Document.DocumentStatus.PROCESSING)
                .chunkCount(0)
                .build();

        when(documentRepository.save(any(Document.class)))
                .thenReturn(initialDoc)
                .thenThrow(new RuntimeException("DB connection lost"))
                .thenReturn(initialDoc);
        when(embeddingModel.embedAll(anyList())).thenReturn(Response.from(List.of(new Embedding(new float[384]))));

        assertThatThrownBy(() -> documentService.uploadAndProcessDocument(file, userId))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("DB connection lost");

        verify(embeddingStore).removeAll(any(dev.langchain4j.store.embedding.filter.Filter.class));
        // Once during upload, once during compensating cleanup after DB save failure
        verify(embeddingStoreService, times(2)).persist(embeddingStore);
    }

    @Test
    @DisplayName("deleteDocument: when vector persistence fails, propagates exception and does NOT delete DB record")
    void deleteDocument_whenEmbeddingPersistenceFails_propagatesAndPreservesDbRecord() {
        UUID docId = UUID.randomUUID();
        Document document = Document.builder()
                .id(docId)
                .userId(userId)
                .filename("confidential.pdf")
                .build();

        when(documentRepository.findByIdAndUserId(docId, userId)).thenReturn(Optional.of(document));
        doThrow(new IllegalStateException("Disk write locked")).when(embeddingStoreService).persist(embeddingStore);

        assertThatThrownBy(() -> documentService.deleteDocument(docId, userId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Disk write locked");

        verify(documentRepository, never()).delete(any());
    }
}
