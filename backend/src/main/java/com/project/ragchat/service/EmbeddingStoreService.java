package com.project.ragchat.service;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;

/**
 * Service managing persistence, atomic serialization, and health inspection
 * for the local LangChain4j vector store.
 */
@Service
@Slf4j
public class EmbeddingStoreService {

    @Value("${app.embedding-store-path:data/embeddings.json}")
    private String embeddingStorePath;

    private final Object writeLock = new Object();

    /**
     * Atomically serializes the in-memory embedding store to disk.
     * Uses a temporary file write followed by an atomic move to guard against
     * file corruption during power cuts or abrupt JVM shutdown.
     */
    public void persist(EmbeddingStore<TextSegment> store) {
        if (!(store instanceof InMemoryEmbeddingStore<TextSegment> inMemoryStore)) {
            return;
        }

        synchronized (writeLock) {
            Path targetPath = Paths.get(embeddingStorePath);
            Path tempPath = Paths.get(embeddingStorePath + ".tmp");
            try {
                Path parent = targetPath.getParent();
                if (parent != null && !Files.exists(parent)) {
                    Files.createDirectories(parent);
                }

                // Write to temp file first, then atomic replace
                inMemoryStore.serializeToFile(tempPath);

                try {
                    Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicEx) {
                    // Fallback to standard replace if atomic move is not supported on the target filesystem
                    Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
                }

                log.info("Persisted embedding store to {}", targetPath.toAbsolutePath());
            } catch (Exception e) {
                try {
                    Files.deleteIfExists(tempPath);
                } catch (IOException ignored) {
                }
                log.error("Failed to persist embedding store to {}: {}", targetPath.toAbsolutePath(), e.getMessage());
                throw new IllegalStateException("Failed to persist embedding store: " + e.getMessage(), e);
            }
        }
    }

    /**
     * Loads the embedding store from disk if the file exists and is valid.
     * If the file does not exist, returns a fresh empty store.
     * If the file is corrupted, creates a backup and starts an empty store safely.
     */
    public InMemoryEmbeddingStore<TextSegment> loadStore() {
        Path path = Paths.get(embeddingStorePath);
        if (!Files.exists(path)) {
            log.info("No persisted embedding store found at {}. Initializing empty store.", path.toAbsolutePath());
            return new InMemoryEmbeddingStore<>();
        }

        try {
            log.info("Loading persisted vector store from {}...", path.toAbsolutePath());
            InMemoryEmbeddingStore<TextSegment> store = InMemoryEmbeddingStore.fromFile(path);
            log.info("Successfully loaded embedding store from {} ({} entries).", path.toAbsolutePath(), getStoreSize(store));
            return store;
        } catch (Exception e) {
            log.error("Persisted embedding file at {} is corrupted or unreadable: {}", path.toAbsolutePath(), e.getMessage());
            // Create a diagnostic backup of the corrupted file before returning a fresh store
            try {
                Path backupPath = Paths.get(embeddingStorePath + ".corrupted." + System.currentTimeMillis());
                Files.copy(path, backupPath, StandardCopyOption.REPLACE_EXISTING);
                log.warn("Preserved corrupted embedding file to {}", backupPath.toAbsolutePath());
            } catch (Exception ignored) {
            }
            return new InMemoryEmbeddingStore<>();
        }
    }

    /**
     * Checks whether the vector store currently contains any chunks for the given document.
     */
    public boolean hasChunksForDocument(EmbeddingStore<TextSegment> store, UUID documentId) {
        if (!(store instanceof InMemoryEmbeddingStore<TextSegment> inMemoryStore)) {
            return false;
        }
        try {
            Field entriesField = InMemoryEmbeddingStore.class.getDeclaredField("entries");
            entriesField.setAccessible(true);
            List<?> entries = (List<?>) entriesField.get(inMemoryStore);
            if (entries == null || entries.isEmpty()) {
                return false;
            }
            String docIdStr = documentId.toString();
            for (Object entry : entries) {
                Field embeddedField = entry.getClass().getDeclaredField("embedded");
                embeddedField.setAccessible(true);
                Object embedded = embeddedField.get(entry);
                if (embedded instanceof TextSegment segment && segment.metadata() != null) {
                    if (docIdStr.equals(segment.metadata().getString("documentId"))) {
                        return true;
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Error inspecting embedding store entries for documentId {}: {}", documentId, e.getMessage());
        }
        return false;
    }

    /**
     * Returns total number of embedded vectors in the store.
     */
    public int getStoreSize(EmbeddingStore<TextSegment> store) {
        if (!(store instanceof InMemoryEmbeddingStore<TextSegment> inMemoryStore)) {
            return 0;
        }
        try {
            Field entriesField = InMemoryEmbeddingStore.class.getDeclaredField("entries");
            entriesField.setAccessible(true);
            List<?> entries = (List<?>) entriesField.get(inMemoryStore);
            return entries != null ? entries.size() : 0;
        } catch (Exception e) {
            return 0;
        }
    }
}
