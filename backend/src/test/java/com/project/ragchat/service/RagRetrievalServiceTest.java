package com.project.ragchat.service;

import com.project.ragchat.exception.ResourceNotFoundException;
import com.project.ragchat.model.entity.Document;
import com.project.ragchat.repository.DocumentRepository;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.store.embedding.filter.comparison.IsEqualTo;
import dev.langchain4j.store.embedding.filter.logical.And;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class RagRetrievalServiceTest {

    @Mock private DocumentRepository documentRepository;
    @Mock private EmbeddingModel embeddingModel;
    @Mock private EmbeddingStore<TextSegment> embeddingStore;
    @Mock private EmbeddingStoreService embeddingStoreService;

    private RagRetrievalService retrievalService;
    private UUID userId;
    private Embedding queryEmbedding;

    @BeforeEach
    void setUp() {
        retrievalService = new RagRetrievalService(
                documentRepository,
                embeddingModel,
                embeddingStore,
                embeddingStoreService
        );
        userId = UUID.randomUUID();
        queryEmbedding = new Embedding(new float[384]);
    }

    private EmbeddingMatch<TextSegment> match(String docId, Integer chunkIdx, double score, String text) {
        Map<String, Object> meta = new HashMap<>();
        meta.put("userId", userId.toString());
        if (docId != null) {
            meta.put("documentId", docId);
        }
        meta.put("filename", "doc.pdf");
        if (chunkIdx != null) {
            meta.put("chunkIndex", chunkIdx);
        }
        TextSegment seg = TextSegment.from(text, Metadata.from(meta));
        return new EmbeddingMatch<>(score, "id-" + docId + "-" + chunkIdx, queryEmbedding, seg);
    }

    @Test
    @DisplayName("Global retrieval (null documentId) uses IsEqualTo(userId), maxResults=8, minScore=0.50")
    void retrieve_globalScope_usesUserFilterAndInitialSearchParams() {
        when(embeddingModel.embed("What is AM?")).thenReturn(Response.from(queryEmbedding));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));
        when(embeddingStoreService.getStoreSize(embeddingStore)).thenReturn(10);

        RagRetrievalService.RetrievalResult result = retrievalService.retrieve(userId, null, "What is AM?");

        assertThat(result.matches()).isEmpty();
        assertThat(result.initialMatchCount()).isZero();
        verify(documentRepository, never()).findByIdAndUserId(any(), any());

        ArgumentCaptor<EmbeddingSearchRequest> captor = ArgumentCaptor.forClass(EmbeddingSearchRequest.class);
        verify(embeddingStore).search(captor.capture());
        EmbeddingSearchRequest req = captor.getValue();
        assertThat(req.maxResults()).isEqualTo(8);
        assertThat(req.minScore()).isEqualTo(0.50);
        assertThat(req.queryEmbedding()).isEqualTo(queryEmbedding);
        assertThat(req.filter()).isInstanceOf(IsEqualTo.class);
        IsEqualTo f = (IsEqualTo) req.filter();
        assertThat(f.key()).isEqualTo("userId");
        assertThat(f.comparisonValue()).isEqualTo(userId.toString());
    }

    @Test
    @DisplayName("Valid documentId validates ownership and applies compound And(userId, documentId) filter")
    void retrieve_validDocumentScope_appliesCompoundFilter() {
        UUID docId = UUID.randomUUID();
        when(documentRepository.findByIdAndUserId(docId, userId))
                .thenReturn(Optional.of(Document.builder().id(docId).userId(userId).filename("doc.pdf").build()));
        when(embeddingModel.embed("Scoped query")).thenReturn(Response.from(queryEmbedding));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));
        when(embeddingStoreService.getStoreSize(embeddingStore)).thenReturn(5);

        retrievalService.retrieve(userId, docId, "Scoped query");

        verify(documentRepository).findByIdAndUserId(docId, userId);
        ArgumentCaptor<EmbeddingSearchRequest> captor = ArgumentCaptor.forClass(EmbeddingSearchRequest.class);
        verify(embeddingStore).search(captor.capture());

        EmbeddingSearchRequest req = captor.getValue();
        assertThat(req.maxResults()).isEqualTo(8);
        assertThat(req.minScore()).isEqualTo(0.50);
        assertThat(req.filter()).isInstanceOf(And.class);
        And and = (And) req.filter();
        assertThat(((IsEqualTo) and.left()).key()).isEqualTo("userId");
        assertThat(((IsEqualTo) and.left()).comparisonValue()).isEqualTo(userId.toString());
        assertThat(((IsEqualTo) and.right()).key()).isEqualTo("documentId");
        assertThat(((IsEqualTo) and.right()).comparisonValue()).isEqualTo(docId.toString());
    }

    @Test
    @DisplayName("Non-existent or another user's documentId throws ResourceNotFoundException before embedding or searching")
    void retrieve_invalidOrForeignDocumentId_throwsResourceNotFound() {
        UUID foreignDocId = UUID.randomUUID();
        when(documentRepository.findByIdAndUserId(foreignDocId, userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> retrievalService.retrieve(userId, foreignDocId, "Secret query"))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Document not found with id: " + foreignDocId);

        verify(embeddingModel, never()).embed(anyString());
        verify(embeddingStore, never()).search(any());
    }

    @Test
    @DisplayName("Adjacent expansion queries -1 then +1 in exact order with maxResults=1 and minScore=0.0")
    void retrieve_adjacentExpansion_queriesMinusOneThenPlusOneWithExactFilter() {
        String docId = UUID.randomUUID().toString();
        EmbeddingMatch<TextSegment> m2 = match(docId, 2, 0.88, "Chunk 2");
        EmbeddingMatch<TextSegment> m1 = match(docId, 1, 0.40, "Chunk 1");
        EmbeddingMatch<TextSegment> m3 = match(docId, 3, 0.35, "Chunk 3");

        when(embeddingModel.embed(anyString())).thenReturn(Response.from(queryEmbedding));
        ArgumentCaptor<EmbeddingSearchRequest> captor = ArgumentCaptor.forClass(EmbeddingSearchRequest.class);
        when(embeddingStore.search(captor.capture()))
                .thenReturn(new EmbeddingSearchResult<>(List.of(m2)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(m1)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(m3)));
        when(embeddingStoreService.getStoreSize(embeddingStore)).thenReturn(10);

        RagRetrievalService.RetrievalResult result = retrievalService.retrieve(userId, null, "Query");

        assertThat(result.initialMatchCount()).isEqualTo(1);
        assertThat(result.matches()).extracting(m -> m.embedded().metadata().getInteger("chunkIndex"))
                .containsExactly(1, 2, 3);

        List<EmbeddingSearchRequest> reqs = captor.getAllValues();
        assertThat(reqs).hasSize(3);

        // Second request: delta -1 -> chunkIndex = 1
        EmbeddingSearchRequest minusReq = reqs.get(1);
        assertThat(minusReq.maxResults()).isEqualTo(1);
        assertThat(minusReq.minScore()).isEqualTo(0.0);
        And minusOuter = (And) minusReq.filter();
        assertThat(((IsEqualTo) minusOuter.left()).comparisonValue()).isEqualTo(userId.toString());
        And minusInner = (And) minusOuter.right();
        assertThat(((IsEqualTo) minusInner.left()).comparisonValue()).isEqualTo(docId);
        assertThat(((IsEqualTo) minusInner.right()).comparisonValue()).isEqualTo(1);

        // Third request: delta +1 -> chunkIndex = 3
        EmbeddingSearchRequest plusReq = reqs.get(2);
        And plusInner = (And) ((And) plusReq.filter()).right();
        assertThat(((IsEqualTo) plusInner.right()).comparisonValue()).isEqualTo(3);
    }

    @Test
    @DisplayName("Boundary chunkIndex=0 skips negative index -1 and only queries +1")
    void retrieve_chunkIndexZero_skipsNegativeNeighbor() {
        String docId = UUID.randomUUID().toString();
        EmbeddingMatch<TextSegment> m0 = match(docId, 0, 0.90, "Chunk 0");

        when(embeddingModel.embed(anyString())).thenReturn(Response.from(queryEmbedding));
        ArgumentCaptor<EmbeddingSearchRequest> captor = ArgumentCaptor.forClass(EmbeddingSearchRequest.class);
        when(embeddingStore.search(captor.capture()))
                .thenReturn(new EmbeddingSearchResult<>(List.of(m0)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));
        when(embeddingStoreService.getStoreSize(embeddingStore)).thenReturn(3);

        RagRetrievalService.RetrievalResult result = retrievalService.retrieve(userId, null, "Boundary");

        assertThat(result.matches()).hasSize(1);
        assertThat(captor.getAllValues()).hasSize(2);
        And inner = (And) ((And) captor.getAllValues().get(1).filter()).right();
        assertThat(((IsEqualTo) inner.right()).comparisonValue()).isEqualTo(1);
    }

    @Test
    @DisplayName("Expansion cap stops strictly at MAX_EXPANDED_CHUNKS = 12")
    void retrieve_expansionCap_neverExceedsTwelveChunks() {
        String docId = UUID.randomUUID().toString();
        // 8 non-adjacent initial matches: indices 1, 4, 7, 10, 13, 16, 19, 22
        List<EmbeddingMatch<TextSegment>> initial = List.of(
                match(docId, 1, 0.95, "c1"),
                match(docId, 4, 0.94, "c4"),
                match(docId, 7, 0.93, "c7"),
                match(docId, 10, 0.92, "c10"),
                match(docId, 13, 0.91, "c13"),
                match(docId, 16, 0.90, "c16"),
                match(docId, 19, 0.89, "c19"),
                match(docId, 22, 0.88, "c22")
        );

        when(embeddingModel.embed(anyString())).thenReturn(Response.from(queryEmbedding));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(initial))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match(docId, 0, 0.50, "c0"))))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match(docId, 2, 0.50, "c2"))))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match(docId, 3, 0.50, "c3"))))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match(docId, 5, 0.50, "c5"))));
        when(embeddingStoreService.getStoreSize(embeddingStore)).thenReturn(30);

        RagRetrievalService.RetrievalResult result = retrievalService.retrieve(userId, null, "Cap test");

        assertThat(result.initialMatchCount()).isEqualTo(8);
        assertThat(result.matches()).hasSize(12);
        // 1 initial search + exactly 4 neighbor searches before hitting cap 12
        verify(embeddingStore, times(5)).search(any(EmbeddingSearchRequest.class));
    }

    @Test
    @DisplayName("Deduplicates overlapping neighbors and re-keys using actual returned metadata")
    void retrieve_deduplicatesOverlappingNeighborsAndActualReturnedMetadata() {
        String docId = UUID.randomUUID().toString();
        EmbeddingMatch<TextSegment> m3 = match(docId, 3, 0.85, "c3");
        EmbeddingMatch<TextSegment> m5 = match(docId, 5, 0.82, "c5");
        EmbeddingMatch<TextSegment> m4 = match(docId, 4, 0.60, "c4");

        when(embeddingModel.embed(anyString())).thenReturn(Response.from(queryEmbedding));
        // For m3: query idx 2 returns m3 (mismatched actual metadata already in expandedMap!), query idx 4 returns m4.
        // For m5: idx 4 is already in expandedMap (skipped without search!), query idx 6 returns m4 again (actual metadata deduped!).
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(m3, m5)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(m3))) // idx 2 returns m3 -> actual key docId:3 already present
                .thenReturn(new EmbeddingSearchResult<>(List.of(m4))) // idx 4 -> adds docId:4
                .thenReturn(new EmbeddingSearchResult<>(List.of(m4))); // idx 6 returns m4 -> actual key docId:4 already present
        when(embeddingStoreService.getStoreSize(embeddingStore)).thenReturn(10);

        RagRetrievalService.RetrievalResult result = retrievalService.retrieve(userId, null, "Dedup");

        assertThat(result.matches()).extracting(m -> m.embedded().metadata().getInteger("chunkIndex"))
                .containsExactly(3, 4, 5);
        // 1 initial + 3 neighbor searches (idx 4 from m5 was skipped via neighborKey pre-check)
        verify(embeddingStore, times(4)).search(any(EmbeddingSearchRequest.class));
    }

    @Test
    @DisplayName("Sorts multi-document results by documentId then chunkIndex without cross-document leakage")
    void retrieve_sortsByDocumentIdThenChunkIndexWithoutCrossDocumentLeakage() {
        String docA = "00000000-0000-0000-0000-000000000001";
        String docB = "00000000-0000-0000-0000-000000000002";

        EmbeddingMatch<TextSegment> b2 = match(docB, 2, 0.92, "B2");
        EmbeddingMatch<TextSegment> a5 = match(docA, 5, 0.85, "A5");
        EmbeddingMatch<TextSegment> b1 = match(docB, 1, 0.50, "B1");
        EmbeddingMatch<TextSegment> a4 = match(docA, 4, 0.50, "A4");

        when(embeddingModel.embed(anyString())).thenReturn(Response.from(queryEmbedding));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(b2, a5)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(b1)))      // docB idx 1
                .thenReturn(new EmbeddingSearchResult<>(List.of()))        // docB idx 3
                .thenReturn(new EmbeddingSearchResult<>(List.of(a4)))      // docA idx 4
                .thenReturn(new EmbeddingSearchResult<>(List.of()));       // docA idx 6
        when(embeddingStoreService.getStoreSize(embeddingStore)).thenReturn(20);

        RagRetrievalService.RetrievalResult result = retrievalService.retrieve(userId, null, "Sort test");

        assertThat(result.matches()).extracting(m -> m.embedded().text())
                .containsExactly("A4", "A5", "B1", "B2");
    }

    @Test
    @DisplayName("Null documentId or chunkIndex metadata is excluded from expandedMap without throwing")
    void retrieve_nullMetadataMatches_excludedSafely() {
        EmbeddingMatch<TextSegment> missingDocId = match(null, 0, 0.80, "No docId");
        EmbeddingMatch<TextSegment> missingChunkIdx = match(UUID.randomUUID().toString(), null, 0.79, "No idx");

        when(embeddingModel.embed(anyString())).thenReturn(Response.from(queryEmbedding));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(missingDocId, missingChunkIdx)));
        when(embeddingStoreService.getStoreSize(embeddingStore)).thenReturn(2);

        RagRetrievalService.RetrievalResult result = retrievalService.retrieve(userId, null, "Null meta");

        assertThat(result.initialMatchCount()).isEqualTo(2);
        assertThat(result.matches()).isEmpty();
        verify(embeddingStore, times(1)).search(any(EmbeddingSearchRequest.class));
    }

    @Test
    @DisplayName("Store-size diagnostics distinguish empty store from zero above-threshold matches")
    void retrieve_storeSizeDiagnostics_logsEmptyVsBelowThreshold(CapturedOutput output) {
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(queryEmbedding));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        when(embeddingStoreService.getStoreSize(embeddingStore)).thenReturn(0);
        retrievalService.retrieve(userId, null, "Q1");
        assertThat(output.getOut()).contains("Vector store is empty");

        when(embeddingStoreService.getStoreSize(embeddingStore)).thenReturn(24);
        retrievalService.retrieve(userId, null, "Q2");
        assertThat(output.getOut()).contains("Vector search returned 0 results above minScore=0.5 threshold out of 24 total indexed chunks");
    }
}
