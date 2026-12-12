package com.project.ragchat.service;

import com.project.ragchat.model.entity.Document;
import com.project.ragchat.model.entity.User;
import com.project.ragchat.repository.DocumentRepository;
import com.project.ragchat.repository.UserRepository;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Real H2 + MockMvc integration tests for document upload transactions,
 * client-facing HTTP status codes, vector cleanup, and tenant isolation.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DocumentUploadIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private EmbeddingStore<TextSegment> embeddingStore;

    @Autowired
    private EmbeddingStoreService embeddingStoreService;

    private User userA;
    private User userB;
    private String tokenA;
    private String tokenB;

    @BeforeEach
    void setUp() {
        userA = ensureUser("upload-user-a@example.com", "User A");
        userB = ensureUser("upload-user-b@example.com", "User B");
        tokenA = jwtService.generateToken(userA);
        tokenB = jwtService.generateToken(userB);
    }

    private User ensureUser(String email, String name) {
        return userRepository.findByEmail(email).orElseGet(() -> userRepository.save(
                User.builder()
                        .email(email)
                        .name(name)
                        .passwordHash("hashed-password-not-used")
                        .role(User.Role.USER)
                        .build()
        ));
    }

    @Test
    @DisplayName("Successful upload commits READY document and stores vectors")
    void uploadValidTxt_persistsReadyDocumentAndVectors() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "valid-notes.txt",
                "text/plain",
                "Amplitude modulation bandwidth equals twice the modulating frequency.".getBytes(StandardCharsets.UTF_8)
        );

        mockMvc.perform(multipart("/api/documents/upload")
                        .file(file)
                        .header("Authorization", "Bearer " + tokenA))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.filename").value("valid-notes.txt"));

        List<Document> docs = documentRepository.findByUserIdOrderByCreatedAtDesc(userA.getId());
        Document saved = docs.stream()
                .filter(d -> "valid-notes.txt".equals(d.getFilename()))
                .findFirst()
                .orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(Document.DocumentStatus.READY);
        assertThat(saved.getChunkCount()).isGreaterThan(0);
        assertThat(embeddingStoreService.hasChunksForDocument(embeddingStore, saved.getId())).isTrue();
    }

    @Test
    @DisplayName("Blank document returns HTTP 400 and persists FAILED record in H2")
    void uploadBlankTxt_returns400AndPersistsFailedRecord() throws Exception {
        MockMultipartFile blankFile = new MockMultipartFile(
                "file",
                "blank-doc.txt",
                "text/plain",
                "   \n\t   ".getBytes(StandardCharsets.UTF_8)
        );

        mockMvc.perform(multipart("/api/documents/upload")
                        .file(blankFile)
                        .header("Authorization", "Bearer " + tokenA))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Document contains no extractable text content."));

        List<Document> docs = documentRepository.findByUserIdOrderByCreatedAtDesc(userA.getId());
        Document failed = docs.stream()
                .filter(d -> "blank-doc.txt".equals(d.getFilename()))
                .findFirst()
                .orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(Document.DocumentStatus.FAILED);
        assertThat(failed.getErrorMessage()).contains("no extractable text content");
        assertThat(embeddingStoreService.hasChunksForDocument(embeddingStore, failed.getId())).isFalse();
    }

    @Test
    @DisplayName("Corrupt PDF returns HTTP 400, persists FAILED record, and preserves existing users' vectors")
    void uploadCorruptPdf_returns400PersistsFailedAndPreservesOtherUserVectors() throws Exception {
        // First upload a valid document for User B
        MockMultipartFile validB = new MockMultipartFile(
                "file",
                "user-b-notes.txt",
                "text/plain",
                "User B private engineering notes on superheterodyne receivers.".getBytes(StandardCharsets.UTF_8)
        );
        mockMvc.perform(multipart("/api/documents/upload")
                        .file(validB)
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isCreated());

        Document userBDoc = documentRepository.findByUserIdOrderByCreatedAtDesc(userB.getId()).stream()
                .filter(d -> "user-b-notes.txt".equals(d.getFilename()))
                .findFirst()
                .orElseThrow();
        assertThat(embeddingStoreService.hasChunksForDocument(embeddingStore, userBDoc.getId())).isTrue();

        // Now upload a corrupt PDF for User A
        MockMultipartFile corruptPdf = new MockMultipartFile(
                "file",
                "corrupt.pdf",
                "application/pdf",
                "NOT-A-VALID-PDF-HEADER".getBytes(StandardCharsets.UTF_8)
        );
        mockMvc.perform(multipart("/api/documents/upload")
                        .file(corruptPdf)
                        .header("Authorization", "Bearer " + tokenA))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        Document failedA = documentRepository.findByUserIdOrderByCreatedAtDesc(userA.getId()).stream()
                .filter(d -> "corrupt.pdf".equals(d.getFilename()))
                .findFirst()
                .orElseThrow();
        assertThat(failedA.getStatus()).isEqualTo(Document.DocumentStatus.FAILED);
        assertThat(failedA.getErrorMessage()).isNotBlank();
        assertThat(embeddingStoreService.hasChunksForDocument(embeddingStore, failedA.getId())).isFalse();

        // User B's existing document and vectors must remain intact
        assertThat(embeddingStoreService.hasChunksForDocument(embeddingStore, userBDoc.getId())).isTrue();

        // User A cannot delete User B's document (ownership isolation)
        mockMvc.perform(delete("/api/documents/" + userBDoc.getId())
                        .header("Authorization", "Bearer " + tokenA))
                .andExpect(status().isNotFound());
        assertThat(documentRepository.findByIdAndUserId(userBDoc.getId(), userB.getId())).isPresent();
    }
}
