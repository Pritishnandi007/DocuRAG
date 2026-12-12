package com.project.ragchat.service;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class EmbeddingStoreServiceTest {

    private EmbeddingStoreService embeddingStoreService;

    @TempDir
    Path tempDir;

    private Path storePath;

    @BeforeEach
    void setUp() {
        embeddingStoreService = new EmbeddingStoreService();
        storePath = tempDir.resolve("embeddings.json");
        ReflectionTestUtils.setField(embeddingStoreService, "embeddingStorePath", storePath.toString());
    }

    @AfterEach
    void tearDown() throws IOException {
        // cleanup if needed
    }

    @Test
    @DisplayName("loadStore: returns empty store when file does not exist")
    void loadStore_fileDoesNotExist_returnsEmptyStore() {
        InMemoryEmbeddingStore<TextSegment> store = embeddingStoreService.loadStore();
        assertThat(store).isNotNull();
        assertThat(embeddingStoreService.getStoreSize(store)).isZero();
    }

    @Test
    @DisplayName("persist and loadStore: round-trip persists and reloads embeddings with metadata")
    void persistAndLoad_roundTrip_preservesData() {
        InMemoryEmbeddingStore<TextSegment> store = new InMemoryEmbeddingStore<>();

        UUID docId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        Map<String, Object> metaMap = new HashMap<>();
        metaMap.put("userId", userId.toString());
        metaMap.put("documentId", docId.toString());
        metaMap.put("filename", "test.txt");
        metaMap.put("chunkIndex", 0);

        TextSegment segment = TextSegment.from("Sample text for embedding persistence test.", Metadata.from(metaMap));
        float[] vector = new float[384];
        vector[0] = 0.5f;
        vector[1] = -0.2f;
        Embedding embedding = new Embedding(vector);

        store.add(embedding, segment);

        // Persist
        embeddingStoreService.persist(store);
        assertThat(Files.exists(storePath)).isTrue();

        // Reload
        InMemoryEmbeddingStore<TextSegment> reloadedStore = embeddingStoreService.loadStore();
        assertThat(reloadedStore).isNotNull();
        assertThat(embeddingStoreService.getStoreSize(reloadedStore)).isEqualTo(1);
        assertThat(embeddingStoreService.hasChunksForDocument(reloadedStore, docId)).isTrue();
        assertThat(embeddingStoreService.hasChunksForDocument(reloadedStore, UUID.randomUUID())).isFalse();
    }

    @Test
    @DisplayName("loadStore: recovers gracefully when file is corrupted, creates backup and returns empty store")
    void loadStore_corruptedFile_createsBackupAndReturnsEmptyStore() throws IOException {
        Files.writeString(storePath, "{ this is not valid json content }");

        InMemoryEmbeddingStore<TextSegment> store = embeddingStoreService.loadStore();
        assertThat(store).isNotNull();
        assertThat(embeddingStoreService.getStoreSize(store)).isZero();

        // Verify corrupted file backup was created
        boolean backupFound = false;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(tempDir, "embeddings.json.corrupted.*")) {
            for (Path path : stream) {
                backupFound = true;
                break;
            }
        }
        assertThat(backupFound).isTrue();
    }

    @Test
    @DisplayName("hasChunksForDocument: returns false for empty store")
    void hasChunksForDocument_emptyStore_returnsFalse() {
        InMemoryEmbeddingStore<TextSegment> store = new InMemoryEmbeddingStore<>();
        assertThat(embeddingStoreService.hasChunksForDocument(store, UUID.randomUUID())).isFalse();
    }

    @Test
    @DisplayName("getStoreSize: handles null or non-InMemory store safely")
    void getStoreSize_handlesSafely() {
        assertThat(embeddingStoreService.getStoreSize(null)).isZero();
    }

    @Test
    @DisplayName("re-instantiation: fresh EmbeddingStoreService reloads persisted embeddings from nested data path")
    void persistAndReload_acrossServiceReinstantiation_preservesData() {
        Path nestedPath = tempDir.resolve("app").resolve("data").resolve("embeddings.json");
        ReflectionTestUtils.setField(embeddingStoreService, "embeddingStorePath", nestedPath.toString());

        InMemoryEmbeddingStore<TextSegment> originalStore = new InMemoryEmbeddingStore<>();
        UUID docId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        TextSegment segment = TextSegment.from(
                "Persisted chunk surviving container recreation.",
                Metadata.from(Map.of(
                        "userId", userId.toString(),
                        "documentId", docId.toString(),
                        "filename", "persisted.pdf",
                        "chunkIndex", 0
                ))
        );
        originalStore.add(new Embedding(new float[384]), segment);
        embeddingStoreService.persist(originalStore);

        // Simulate container/service restart with a fresh EmbeddingStoreService instance
        EmbeddingStoreService restartedService = new EmbeddingStoreService();
        ReflectionTestUtils.setField(restartedService, "embeddingStorePath", nestedPath.toString());

        InMemoryEmbeddingStore<TextSegment> reloadedStore = restartedService.loadStore();
        assertThat(reloadedStore).isNotNull();
        assertThat(restartedService.getStoreSize(reloadedStore)).isEqualTo(1);
        assertThat(restartedService.hasChunksForDocument(reloadedStore, docId)).isTrue();
    }

    @Test
    @DisplayName("persist: throws IllegalStateException and cleans up temporary .tmp file when target path cannot be written")
    void persist_whenTargetUnwritable_throwsIllegalStateException() throws IOException {
        // Point embeddingStorePath to a non-empty subdirectory inside tempDir so replacing it fails
        Path blockedTarget = tempDir.resolve("blocked-target");
        Files.createDirectories(blockedTarget);
        Files.writeString(blockedTarget.resolve("blocker.txt"), "keep-non-empty");
        ReflectionTestUtils.setField(embeddingStoreService, "embeddingStorePath", blockedTarget.toString());
        InMemoryEmbeddingStore<TextSegment> store = new InMemoryEmbeddingStore<>();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> embeddingStoreService.persist(store))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Failed to persist embedding store");

        Path expectedTempFile = tempDir.resolve("blocked-target.tmp");
        assertThat(Files.exists(expectedTempFile)).isFalse();
    }
}
