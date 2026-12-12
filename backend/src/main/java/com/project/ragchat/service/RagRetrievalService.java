package com.project.ragchat.service;

import com.project.ragchat.exception.ResourceNotFoundException;
import com.project.ragchat.repository.DocumentRepository;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.store.embedding.filter.comparison.IsEqualTo;
import dev.langchain4j.store.embedding.filter.logical.And;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Dedicated vector retrieval service encapsulating tenant/document ownership validation,
 * top-K semantic vector search, adjacent-chunk (±1) context expansion, deduplication,
 * and deterministic (documentId, chunkIndex) ordering.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RagRetrievalService {

    static final int TOP_K_CHUNKS = 8;
    static final double MIN_RELEVANCE_SCORE = 0.50;
    /**
     * Maximum total chunks (retrieved + adjacent-expanded) sent to the LLM.
     * Prevents prompt explosion while still providing richer context window.
     */
    static final int MAX_EXPANDED_CHUNKS = 12;

    private final DocumentRepository documentRepository;
    private final EmbeddingModel embeddingModel;
    private final EmbeddingStore<TextSegment> embeddingStore;
    private final EmbeddingStoreService embeddingStoreService;

    public record RetrievalResult(List<EmbeddingMatch<TextSegment>> matches, int initialMatchCount) {}

    @Transactional(readOnly = true)
    public void validateDocumentOwnership(UUID userId, UUID documentId) {
        if (documentId != null) {
            documentRepository.findByIdAndUserId(documentId, userId)
                    .orElseThrow(() -> new ResourceNotFoundException("Document", documentId));
            log.info("Scoped chat retrieval to document {} for user {}", documentId, userId);
        } else {
            log.info("Performing global multi-document retrieval for user {}", userId);
        }
    }

    public RetrievalResult retrieve(UUID userId, UUID documentId, String query) {
        validateDocumentOwnership(userId, documentId);
        return retrieveAfterValidation(userId, documentId, query);
    }

    RetrievalResult retrieveAfterValidation(UUID userId, UUID documentId, String query) {
        // Embed user question using local BGE model (runs outside any DB transaction)
        Embedding queryEmbedding = embeddingModel.embed(query).content();

        // Search vector store with strict tenant filter (and optional document scope)
        Filter searchFilter;
        if (documentId != null) {
            searchFilter = new And(
                    new IsEqualTo("userId", userId.toString()),
                    new IsEqualTo("documentId", documentId.toString())
            );
        } else {
            searchFilter = new IsEqualTo("userId", userId.toString());
        }

        EmbeddingSearchRequest searchRequest = EmbeddingSearchRequest.builder()
                .queryEmbedding(queryEmbedding)
                .filter(searchFilter)
                .maxResults(TOP_K_CHUNKS)
                .minScore(MIN_RELEVANCE_SCORE)
                .build();

        EmbeddingSearchResult<TextSegment> searchResult = embeddingStore.search(searchRequest);
        List<EmbeddingMatch<TextSegment>> matches = searchResult.matches();

        // Diagnostic: distinguish an empty store from below-threshold filtering
        int storeSize = embeddingStoreService.getStoreSize(embeddingStore);
        if (storeSize == 0) {
            log.warn("Vector store is empty — documents may not have been indexed or the store was not persisted before the last restart.");
        } else if (matches.isEmpty()) {
            log.info("Vector search returned 0 results above minScore={} threshold out of {} total indexed chunks. Query may not be relevant to uploaded documents.",
                    MIN_RELEVANCE_SCORE, storeSize);
        } else {
            log.info("Vector search returned {} matching chunks (store total: {}).", matches.size(), storeSize);
        }

        // Adjacent-chunk expansion: for each top-K match, fetch its immediate
        // neighbours (chunkIndex ± 1) within the same document and tenant.
        // Deduplication prevents double-counting. Bounded to MAX_EXPANDED_CHUNKS.
        Map<String, EmbeddingMatch<TextSegment>> expandedMap = new LinkedHashMap<>();
        for (EmbeddingMatch<TextSegment> m : matches) {
            String docId = m.embedded().metadata().getString("documentId");
            Integer idx  = m.embedded().metadata().getInteger("chunkIndex");
            if (docId != null && idx != null) {
                expandedMap.put(docId + ":" + idx, m);
            }
        }

        // Expand neighbours only if we have room
        for (EmbeddingMatch<TextSegment> m : matches) {
            if (expandedMap.size() >= MAX_EXPANDED_CHUNKS) break;

            String docId = m.embedded().metadata().getString("documentId");
            Integer idx  = m.embedded().metadata().getInteger("chunkIndex");
            if (docId == null || idx == null) continue;

            for (int delta : new int[]{-1, 1}) {
                if (expandedMap.size() >= MAX_EXPANDED_CHUNKS) break;
                int neighborIdx = idx + delta;
                if (neighborIdx < 0) continue;
                String neighborKey = docId + ":" + neighborIdx;
                if (expandedMap.containsKey(neighborKey)) continue;

                // Exact filter: same user + same document + exact chunkIndex
                Filter neighborFilter = new And(
                        new IsEqualTo("userId", userId.toString()),
                        new And(
                                new IsEqualTo("documentId", docId),
                                new IsEqualTo("chunkIndex", neighborIdx)
                        )
                );
                EmbeddingSearchResult<TextSegment> neighborResult = embeddingStore.search(
                        EmbeddingSearchRequest.builder()
                                .queryEmbedding(queryEmbedding)
                                .filter(neighborFilter)
                                .maxResults(1)
                                .minScore(0.0)
                                .build()
                );
                if (!neighborResult.matches().isEmpty()) {
                    EmbeddingMatch<TextSegment> neighbor = neighborResult.matches().get(0);
                    // Key by the returned chunk's ACTUAL metadata to guarantee deduplication
                    // even if the store returns a chunk at a different index than requested.
                    String actualDocId = neighbor.embedded().metadata().getString("documentId");
                    Integer actualIdx  = neighbor.embedded().metadata().getInteger("chunkIndex");
                    if (actualDocId != null && actualIdx != null) {
                        String actualKey = actualDocId + ":" + actualIdx;
                        if (!expandedMap.containsKey(actualKey)) {
                            expandedMap.put(actualKey, neighbor);
                            log.info("Adjacent expansion: added Chunk #{} (neighbor of Chunk #{}) from document {}",
                                    actualIdx, idx, actualDocId);
                        }
                    }
                }
            }
        }

        // Sort final chunk list by documentId then chunkIndex for coherent LLM context
        List<EmbeddingMatch<TextSegment>> finalMatches = new ArrayList<>(expandedMap.values());
        finalMatches.sort(Comparator
                .comparing((EmbeddingMatch<TextSegment> em) -> {
                    String d = em.embedded().metadata().getString("documentId");
                    return d != null ? d : "";
                })
                .thenComparingInt(em -> {
                    Integer ci = em.embedded().metadata().getInteger("chunkIndex");
                    return ci != null ? ci : 0;
                })
        );

        log.info("Context window: {} retrieved + {} expanded = {} total chunks (cap: {}).",
                matches.size(), finalMatches.size() - matches.size(), finalMatches.size(), MAX_EXPANDED_CHUNKS);

        return new RetrievalResult(finalMatches, matches.size());
    }
}
