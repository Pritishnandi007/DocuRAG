package com.project.ragchat.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.ragchat.dto.request.ChatRequest;
import com.project.ragchat.dto.response.ChatResponse;
import com.project.ragchat.dto.response.ChatSessionResponse;
import com.project.ragchat.exception.RateLimitExceededException;
import com.project.ragchat.exception.ResourceNotFoundException;
import com.project.ragchat.model.entity.ChatMessage;
import com.project.ragchat.model.entity.ChatSession;
import com.project.ragchat.model.entity.Document;
import com.project.ragchat.repository.ChatMessageRepository;
import com.project.ragchat.repository.ChatSessionRepository;
import com.project.ragchat.repository.DocumentRepository;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.ChatLanguageModel;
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
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RagServiceTest {

    @Mock private ChatSessionRepository chatSessionRepository;
    @Mock private ChatMessageRepository chatMessageRepository;
    @Mock private DocumentRepository documentRepository;
    @Mock private EmbeddingModel embeddingModel;
    @Mock private EmbeddingStore<TextSegment> embeddingStore;
    @Mock private ChatLanguageModel chatLanguageModel;
    @Mock private RateLimitingService rateLimitingService;
    @Mock private EmbeddingStoreService embeddingStoreService;
    @Spy private ObjectMapper objectMapper = new ObjectMapper();
    @Spy private MarkdownMathNormalizer markdownMathNormalizer = new MarkdownMathNormalizer();
    @Spy private RagPromptBuilder ragPromptBuilder = new RagPromptBuilder();

    private RagRetrievalService ragRetrievalService;
    private ChatSessionService chatSessionService;
    private RagService ragService;

    private UUID userId;
    private UUID sessionId;
    private ChatSession session;

    @BeforeEach
    void setUp() {
        ragRetrievalService = new RagRetrievalService(
                documentRepository,
                embeddingModel,
                embeddingStore,
                embeddingStoreService
        );
        chatSessionService = new ChatSessionService(
                chatSessionRepository,
                chatMessageRepository,
                objectMapper,
                markdownMathNormalizer
        );
        ragService = new RagService(
                chatLanguageModel,
                rateLimitingService,
                markdownMathNormalizer,
                ragPromptBuilder,
                ragRetrievalService,
                chatSessionService
        );

        userId = UUID.randomUUID();
        sessionId = UUID.randomUUID();
        session = ChatSession.builder()
                .id(sessionId)
                .userId(userId)
                .title("New Conversation")
                .build();
    }

    @Test
    @DisplayName("createSession: saves and returns session response")
    void createSession_success() {
        when(chatSessionRepository.save(any(ChatSession.class))).thenReturn(session);

        ChatSessionResponse resp = ragService.createSession(userId, "Project RAG Q&A");

        assertThat(resp).isNotNull();
        assertThat(resp.getId()).isEqualTo(sessionId);
        verify(chatSessionRepository).save(any(ChatSession.class));
    }

    @Test
    @DisplayName("processChat: rejects when rate limit is exceeded")
    void processChat_rateLimitExceeded() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(false);

        ChatRequest req = new ChatRequest();
        req.setQuestion("What is LangChain4j?");

        assertThatThrownBy(() -> ragService.processChat(sessionId, userId, req))
                .isInstanceOf(RateLimitExceededException.class);
    }

    @Test
    @DisplayName("processChat: retrieves relevant chunks, calls LLM and returns cited answer")
    void processChat_successWithCitations() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("What is RAG?");

        // Mock Question Embedding
        float[] vector = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vector)));

        // Mock Vector Store Match
        Map<String, Object> meta = new HashMap<>();
        meta.put("userId", userId.toString());
        meta.put("documentId", UUID.randomUUID().toString());
        meta.put("filename", "rag_guide.txt");
        meta.put("chunkIndex", 0);

        TextSegment chunk = TextSegment.from("RAG fetches facts from external sources before generating.", Metadata.from(meta));
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(0.85, "match-id", new Embedding(vector), chunk);

        EmbeddingSearchResult<TextSegment> searchResult = new EmbeddingSearchResult<>(List.of(match));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class))).thenReturn(searchResult);

        // Mock LLM answer
        when(chatLanguageModel.generate(anyString()))
                .thenReturn("RAG enhances accuracy by fetching authoritative facts prior to response generation.");

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        assertThat(response.getAnswer()).contains("RAG enhances accuracy");
        assertThat(response.getSources()).hasSize(1);
        assertThat(response.getSources().get(0).getFilename()).isEqualTo("rag_guide.txt");
        assertThat(response.getSources().get(0).getExcerpt()).contains("RAG fetches facts");
    }

    // -----------------------------------------------------------------------
    // Adjacent-chunk expansion tests
    // -----------------------------------------------------------------------

    /**
     * When a top-K match returns chunk #2, the expansion step should fetch chunk #1 and
     * chunk #3 (the immediate neighbours), so the final context contains 3 chunks total.
     */
    @Test
    @DisplayName("processChat: adjacent-chunk expansion adds neighbours around retrieved chunk")
    void processChat_adjacentExpansion_addsNeighbours() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Explain Unit 3 topics");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        String docId = UUID.randomUUID().toString();

        // Top-K search returns only chunk #2
        TextSegment chunk2 = TextSegment.from("Chunk 2 content",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId, "filename", "doc.pdf", "chunkIndex", 2)));
        EmbeddingMatch<TextSegment> match2 = new EmbeddingMatch<>(0.85, "id2", new Embedding(vec), chunk2);

        // Expansion call for chunk #1 returns a result
        TextSegment chunk1 = TextSegment.from("Chunk 1 content",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId, "filename", "doc.pdf", "chunkIndex", 1)));
        EmbeddingMatch<TextSegment> match1 = new EmbeddingMatch<>(0.60, "id1", new Embedding(vec), chunk1);

        // Expansion call for chunk #3 returns a result
        TextSegment chunk3 = TextSegment.from("Chunk 3 content",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId, "filename", "doc.pdf", "chunkIndex", 3)));
        EmbeddingMatch<TextSegment> match3 = new EmbeddingMatch<>(0.55, "id3", new Embedding(vec), chunk3);

        // First call = top-K search; subsequent calls = neighbour lookups
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match2)))  // top-K
                .thenReturn(new EmbeddingSearchResult<>(List.of(match1)))  // expand chunk #1
                .thenReturn(new EmbeddingSearchResult<>(List.of(match3))); // expand chunk #3

        when(embeddingStoreService.getStoreSize(any())).thenReturn(10);
        when(chatLanguageModel.generate(anyString())).thenReturn("Answer based on context.");
        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        // Should contain 3 sources: chunks #1, #2, #3
        assertThat(response.getSources()).hasSize(3);
        List<Integer> indices = response.getSources().stream()
                .map(c -> c.getChunkIndex())
                .sorted()
                .toList();
        assertThat(indices).containsExactly(1, 2, 3);
    }

    /**
     * If the expansion lookup returns empty (no chunk exists at the neighbour index),
     * the service should not add it and should not throw.
     */
    @Test
    @DisplayName("processChat: adjacent expansion is skipped when neighbour chunk does not exist")
    void processChat_adjacentExpansion_skipsWhenNeighbourAbsent() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("What is FM modulation?");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        String docId = UUID.randomUUID().toString();

        // Only chunk #0 exists (no chunk #-1, and no chunk #1)
        TextSegment chunk0 = TextSegment.from("Chunk 0 content",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId, "filename", "doc.pdf", "chunkIndex", 0)));
        EmbeddingMatch<TextSegment> match0 = new EmbeddingMatch<>(0.80, "id0", new Embedding(vec), chunk0);

        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match0)))  // top-K
                .thenReturn(new EmbeddingSearchResult<>(List.of()))        // expand idx=-1 (skipped by guard)
                .thenReturn(new EmbeddingSearchResult<>(List.of()));       // expand idx=1 — absent

        when(embeddingStoreService.getStoreSize(any())).thenReturn(5);
        when(chatLanguageModel.generate(anyString())).thenReturn("FM answer.");
        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        // Only chunk #0 — no phantom neighbours
        assertThat(response.getSources()).hasSize(1);
        assertThat(response.getSources().get(0).getChunkIndex()).isEqualTo(0);
    }

    /**
     * When the same neighbouring chunk would be added twice (e.g., both chunk #3 and
     * chunk #5 want to expand to chunk #4), it should appear only once in the citations.
     */
    @Test
    @DisplayName("processChat: deduplication prevents duplicate chunks in final context")
    void processChat_adjacentExpansion_deduplicatesSharedNeighbour() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Explain deduplication test");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        String docId = UUID.randomUUID().toString();

        // Top-K returns chunks #3 and #5
        TextSegment seg3 = TextSegment.from("Chunk 3",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId, "filename", "doc.pdf", "chunkIndex", 3)));
        TextSegment seg5 = TextSegment.from("Chunk 5",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId, "filename", "doc.pdf", "chunkIndex", 5)));
        EmbeddingMatch<TextSegment> m3 = new EmbeddingMatch<>(0.82, "id3", new Embedding(vec), seg3);
        EmbeddingMatch<TextSegment> m5 = new EmbeddingMatch<>(0.80, "id5", new Embedding(vec), seg5);

        // Chunk #4 (shared neighbour)
        TextSegment seg4 = TextSegment.from("Chunk 4",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId, "filename", "doc.pdf", "chunkIndex", 4)));
        EmbeddingMatch<TextSegment> m4 = new EmbeddingMatch<>(0.50, "id4", new Embedding(vec), seg4);

        // Top-K → both chunks, then expansions
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(m3, m5)))   // top-K
                .thenReturn(new EmbeddingSearchResult<>(List.of()))          // chunk #2 (not exist)
                .thenReturn(new EmbeddingSearchResult<>(List.of(m4)))        // chunk #4 from chunk #3
                .thenReturn(new EmbeddingSearchResult<>(List.of(m4)))        // chunk #4 from chunk #5 (duplicate)
                .thenReturn(new EmbeddingSearchResult<>(List.of()));         // chunk #6 (not exist)

        when(embeddingStoreService.getStoreSize(any())).thenReturn(10);
        when(chatLanguageModel.generate(anyString())).thenReturn("Dedup answer.");
        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        // Should have exactly 3 chunks: #3, #4, #5 — no duplicate #4
        assertThat(response.getSources()).hasSize(3);
        List<Integer> indices = response.getSources().stream()
                .map(c -> c.getChunkIndex())
                .sorted()
                .toList();
        assertThat(indices).containsExactly(3, 4, 5);
    }

    /**
     * Chunks from different documents must never appear in each other's expansion context.
     * The search filter includes documentId, so a neighbour lookup for docA chunk #3 must
     * not return a chunk that belongs to docB.
     */
    @Test
    @DisplayName("processChat: adjacent expansion never crosses document boundaries")
    void processChat_adjacentExpansion_doesNotCrossDocumentBoundary() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Multi-doc boundary test");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        String docA = UUID.randomUUID().toString();
        String docB = UUID.randomUUID().toString();

        // Top-K returns one chunk from docA and one from docB
        TextSegment segA2 = TextSegment.from("DocA Chunk 2",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docA, "filename", "docA.pdf", "chunkIndex", 2)));
        TextSegment segB0 = TextSegment.from("DocB Chunk 0",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docB, "filename", "docB.pdf", "chunkIndex", 0)));
        EmbeddingMatch<TextSegment> mA2 = new EmbeddingMatch<>(0.85, "idA2", new Embedding(vec), segA2);
        EmbeddingMatch<TextSegment> mB0 = new EmbeddingMatch<>(0.75, "idB0", new Embedding(vec), segB0);

        // Expansion results: each doc's neighbour belongs to that doc only
        TextSegment segA1 = TextSegment.from("DocA Chunk 1",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docA, "filename", "docA.pdf", "chunkIndex", 1)));
        EmbeddingMatch<TextSegment> mA1 = new EmbeddingMatch<>(0.60, "idA1", new Embedding(vec), segA1);

        TextSegment segA3 = TextSegment.from("DocA Chunk 3",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docA, "filename", "docA.pdf", "chunkIndex", 3)));
        EmbeddingMatch<TextSegment> mA3 = new EmbeddingMatch<>(0.58, "idA3", new Embedding(vec), segA3);

        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(mA2, mB0)))  // top-K
                .thenReturn(new EmbeddingSearchResult<>(List.of(mA1)))        // docA chunk#1
                .thenReturn(new EmbeddingSearchResult<>(List.of(mA3)))        // docA chunk#3
                .thenReturn(new EmbeddingSearchResult<>(List.of()));          // docB chunk#1 (absent)

        when(embeddingStoreService.getStoreSize(any())).thenReturn(10);
        when(chatLanguageModel.generate(anyString())).thenReturn("Cross-doc answer.");
        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        // Verify no chunk from docB accidentally sneaks into docA's neighbour slots
        List<String> docIds = response.getSources().stream()
                .map(c -> c.getDocumentId() != null ? c.getDocumentId().toString() : "")
                .toList();
        // All chunks must belong to either docA or docB — none cross-pollinated
        assertThat(docIds).allMatch(id -> id.equals(docA) || id.equals(docB));

        // docB should still only have its original chunk #0 (no fake neighbours)
        long docBCount = response.getSources().stream()
                .filter(c -> c.getDocumentId() != null && c.getDocumentId().toString().equals(docB))
                .count();
        assertThat(docBCount).isEqualTo(1L);
    }

    // -----------------------------------------------------------------------
    // Document-scoped retrieval tests
    // -----------------------------------------------------------------------

    @Test
    @DisplayName("processChat: when documentId is null, uses global user-only filter")
    void processChat_withNullDocumentId_usesUserOnlyFilter() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Global search question");
        req.setDocumentId(null);

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        TextSegment chunk = TextSegment.from("Global content",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", UUID.randomUUID().toString(), "chunkIndex", 0)));
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(0.85, "match-1", new Embedding(vec), chunk);

        ArgumentCaptor<EmbeddingSearchRequest> captor = ArgumentCaptor.forClass(EmbeddingSearchRequest.class);
        when(embeddingStore.search(captor.capture()))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match)))
                .thenReturn(new EmbeddingSearchResult<>(List.of())); // expand neighbor

        when(chatLanguageModel.generate(anyString())).thenReturn("Global answer");
        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        verify(documentRepository, never()).findByIdAndUserId(any(), any());

        // First search request (initial retrieval) must have IsEqualTo("userId", ...)
        Filter initialFilter = captor.getAllValues().get(0).filter();
        assertThat(initialFilter).isInstanceOf(IsEqualTo.class);
        IsEqualTo userFilter = (IsEqualTo) initialFilter;
        assertThat(userFilter.key()).isEqualTo("userId");
        assertThat(userFilter.comparisonValue()).isEqualTo(userId.toString());
    }

    @Test
    @DisplayName("processChat: when valid documentId is provided, applies compound userId + documentId filter")
    void processChat_withValidDocumentId_appliesCompoundFilter() {
        UUID docId = UUID.randomUUID();
        Document mockDoc = Document.builder()
                .id(docId)
                .userId(userId)
                .filename("Analog_Communication.pdf")
                .build();
        when(documentRepository.findByIdAndUserId(docId, userId)).thenReturn(Optional.of(mockDoc));

        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Explain Unit 3");
        req.setDocumentId(docId);

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        TextSegment chunk = TextSegment.from("Unit 3 content",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId.toString(), "filename", "Analog_Communication.pdf", "chunkIndex", 7)));
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(0.92, "match-doc", new Embedding(vec), chunk);

        ArgumentCaptor<EmbeddingSearchRequest> captor = ArgumentCaptor.forClass(EmbeddingSearchRequest.class);
        when(embeddingStore.search(captor.capture()))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match)))
                .thenReturn(new EmbeddingSearchResult<>(List.of())); // expand neighbor

        when(chatLanguageModel.generate(anyString())).thenReturn("Unit 3 answer");
        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        verify(documentRepository).findByIdAndUserId(docId, userId);

        // First search request (initial retrieval) must be an And filter scoping both userId and documentId
        Filter initialFilter = captor.getAllValues().get(0).filter();
        assertThat(initialFilter).isInstanceOf(And.class);
        And compoundFilter = (And) initialFilter;

        Filter left = compoundFilter.left();
        Filter right = compoundFilter.right();
        assertThat(left).isInstanceOf(IsEqualTo.class);
        assertThat(right).isInstanceOf(IsEqualTo.class);

        IsEqualTo leftEqual = (IsEqualTo) left;
        IsEqualTo rightEqual = (IsEqualTo) right;
        assertThat(leftEqual.key()).isEqualTo("userId");
        assertThat(leftEqual.comparisonValue()).isEqualTo(userId.toString());
        assertThat(rightEqual.key()).isEqualTo("documentId");
        assertThat(rightEqual.comparisonValue()).isEqualTo(docId.toString());
    }

    @Test
    @DisplayName("processChat: when documentId does not exist, throws ResourceNotFoundException (404)")
    void processChat_withNonExistentDocumentId_throwsResourceNotFound() {
        UUID nonExistentDocId = UUID.randomUUID();
        when(documentRepository.findByIdAndUserId(nonExistentDocId, userId)).thenReturn(Optional.empty());

        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Explain Unit 3");
        req.setDocumentId(nonExistentDocId);

        assertThatThrownBy(() -> ragService.processChat(sessionId, userId, req))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Document not found with id: " + nonExistentDocId);

        // Vector store and LLM must never be invoked for invalid document
        verify(embeddingStore, never()).search(any());
        verify(chatLanguageModel, never()).generate(anyString());
    }

    @Test
    @DisplayName("processChat: when documentId belongs to another user, throws ResourceNotFoundException (no leakage)")
    void processChat_withAnotherUsersDocumentId_throwsResourceNotFound() {
        UUID anotherUserDocId = UUID.randomUUID();
        // findByIdAndUserId with the current user returns empty because it belongs to someone else
        when(documentRepository.findByIdAndUserId(anotherUserDocId, userId)).thenReturn(Optional.empty());

        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Explain Unit 3");
        req.setDocumentId(anotherUserDocId);

        assertThatThrownBy(() -> ragService.processChat(sessionId, userId, req))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Document not found with id: " + anotherUserDocId);

        // Vector store and LLM must never be invoked
        verify(embeddingStore, never()).search(any());
        verify(chatLanguageModel, never()).generate(anyString());
    }

    @Test
    @DisplayName("processChat: document-scoped retrieval with adjacent expansion stays strictly within the selected document")
    void processChat_withDocumentId_adjacentExpansionStaysWithinSelectedDocument() {
        UUID docId = UUID.randomUUID();
        Document mockDoc = Document.builder()
                .id(docId)
                .userId(userId)
                .filename("Analog_Communication.pdf")
                .build();
        when(documentRepository.findByIdAndUserId(docId, userId)).thenReturn(Optional.of(mockDoc));

        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Explain Unit 3 formulas");
        req.setDocumentId(docId);

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        // Initial match is chunk #8 from docId
        TextSegment chunk8 = TextSegment.from("Chunk 8 content",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId.toString(), "filename", "Analog_Communication.pdf", "chunkIndex", 8)));
        EmbeddingMatch<TextSegment> match8 = new EmbeddingMatch<>(0.92, "id-8", new Embedding(vec), chunk8);

        // Expansion returns chunk #7 from docId
        TextSegment chunk7 = TextSegment.from("Chunk 7 content",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId.toString(), "filename", "Analog_Communication.pdf", "chunkIndex", 7)));
        EmbeddingMatch<TextSegment> match7 = new EmbeddingMatch<>(0.90, "id-7", new Embedding(vec), chunk7);

        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match8)))  // initial scoped search
                .thenReturn(new EmbeddingSearchResult<>(List.of(match7)))  // expand 8-1 = 7
                .thenReturn(new EmbeddingSearchResult<>(List.of()));        // expand 8+1 = 9 (absent)

        when(chatLanguageModel.generate(anyString())).thenReturn("Scoped answer");
        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        assertThat(response.getSources()).hasSize(2);
        // All returned chunks must strictly have the requested docId
        assertThat(response.getSources()).allMatch(s -> docId.equals(s.getDocumentId()));
        assertThat(response.getSources().get(0).getChunkIndex()).isEqualTo(7);
        assertThat(response.getSources().get(1).getChunkIndex()).isEqualTo(8);
    }

    // -----------------------------------------------------------------------
    // Document-First + General Knowledge Supplementation tests
    // -----------------------------------------------------------------------

    @Test
    @DisplayName("processChat: complete document coverage grounds answer in document with citations")
    void processChat_completeDocumentCoverage_groundsInDocumentWithCitations() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("What is a Superheterodyne Receiver?");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        UUID docId = UUID.randomUUID();
        TextSegment chunk = TextSegment.from(
                "Superheterodyne receiver mixes incoming RF signal with local oscillator to produce fixed intermediate frequency (IF).",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId.toString(), "filename", "Receiver_Guide.pdf", "chunkIndex", 2))
        );
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(0.94, "match-superhet", new Embedding(vec), chunk);

        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match)))
                .thenReturn(new EmbeddingSearchResult<>(List.of())); // expand neighbor

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        String expectedAnswer = "According to [Document: Receiver_Guide.pdf | Chunk #2], a superheterodyne receiver mixes the incoming RF signal with a local oscillator to produce a fixed intermediate frequency.";
        when(chatLanguageModel.generate(promptCaptor.capture())).thenReturn(expectedAnswer);

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        assertThat(response.getAnswer()).isEqualTo(expectedAnswer);
        assertThat(response.getSources()).hasSize(1);
        assertThat(response.getSources().get(0).getFilename()).isEqualTo("Receiver_Guide.pdf");
        assertThat(response.getSources().get(0).getChunkIndex()).isEqualTo(2);

        // Verify the prompt contains Document-First guidelines and the document excerpt
        String promptSent = promptCaptor.getValue();
        assertThat(promptSent).contains("DOCUMENT-FIRST GROUND TRUTH");
        assertThat(promptSent).contains("Receiver_Guide.pdf");
        assertThat(promptSent).contains("Superheterodyne receiver mixes incoming RF signal");
        assertThat(promptSent).contains("What is a Superheterodyne Receiver?");
    }

    @Test
    @DisplayName("processChat: partial document coverage supplements with exact general knowledge heading")
    void processChat_partialDocumentCoverage_supplementsWithGeneralKnowledgeHeading() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Explain Unit 3 FM demodulation and provide the formula for FM modulation index.");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        UUID docId = UUID.randomUUID();
        TextSegment chunk = TextSegment.from(
                "Unit 3: Angle Modulation - FM, PM, FM Demodulators, PLL, Carson's Rule.",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId.toString(), "filename", "Analog_Communication.pdf", "chunkIndex", 6))
        );
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(0.91, "match-ac", new Embedding(vec), chunk);

        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match)))
                .thenReturn(new EmbeddingSearchResult<>(List.of())); // expand neighbor

        String answerWithSupplement = """
                Based on your uploaded document [Document: Analog_Communication.pdf | Chunk #6], Unit 3 covers Angle Modulation including FM, PM, FM Demodulators, PLL, and Carson's Rule. However, the specific formulas are not detailed in the document.

                ### Additional Explanation (General Knowledge — Not directly available in your uploaded documents)
                The FM modulation index is given by:
                $$\\beta = \\frac{\\Delta f}{f_m}$$
                where $\\Delta f$ is the frequency deviation and $f_m$ is the modulating frequency.
                """;
        when(chatLanguageModel.generate(anyString())).thenReturn(answerWithSupplement);

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        // Answer contains the exact required supplementary heading
        assertThat(response.getAnswer()).contains("### Additional Explanation (General Knowledge — Not directly available in your uploaded documents)");
        assertThat(response.getAnswer()).contains("Based on your uploaded document [Document: Analog_Communication.pdf | Chunk #6]");
        assertThat(response.getAnswer()).contains("\\beta = \\frac{\\Delta f}{f_m}");

        // Citations strictly belong to the retrieved chunk, never to the general knowledge part
        assertThat(response.getSources()).hasSize(1);
        assertThat(response.getSources().get(0).getFilename()).isEqualTo("Analog_Communication.pdf");
        assertThat(response.getSources().get(0).getChunkIndex()).isEqualTo(6);
    }

    @Test
    @DisplayName("processChat: zero retrieved chunks discloses missing document content and provides general knowledge")
    void processChat_zeroRetrievedChunks_disclosesAndProvidesGeneralKnowledge() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Explain Quantum Entanglement in Physics");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        // Empty matches from vector store
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        String answerZeroChunks = """
                I could not find information addressing this question in your uploaded documents.

                ### Additional Explanation (General Knowledge — Not directly available in your uploaded documents)
                Quantum entanglement is a physical phenomenon occurring when a group of particles interact such that the quantum state of each particle cannot be described independently of the state of the others.
                """;
        when(chatLanguageModel.generate(promptCaptor.capture())).thenReturn(answerZeroChunks);

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        assertThat(response.getAnswer()).contains("I could not find information addressing this question in your uploaded documents.");
        assertThat(response.getAnswer()).contains("### Additional Explanation (General Knowledge — Not directly available in your uploaded documents)");

        // Citations must be strictly empty
        assertThat(response.getSources()).isEmpty();

        // Prompt sent to LLM informed it that no relevant excerpts were found
        String promptSent = promptCaptor.getValue();
        assertThat(promptSent).contains("No relevant document content found in the user's uploaded documents.");
        assertThat(promptSent).contains("Explain Quantum Entanglement in Physics");
    }

    @Test
    @DisplayName("processChat: citation integrity ensures sources strictly match retrieved vector chunks")
    void processChat_citationIntegrity_strictlyMatchesRetrievedChunks() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Compare DSB-SC and SSB");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        UUID docId = UUID.randomUUID();
        TextSegment seg0 = TextSegment.from("DSB-SC suppresses carrier, bandwidth is 2fm.",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId.toString(), "filename", "Modulation.pdf", "chunkIndex", 0)));
        TextSegment seg1 = TextSegment.from("SSB suppresses carrier and one sideband, bandwidth is fm.",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId.toString(), "filename", "Modulation.pdf", "chunkIndex", 1)));

        EmbeddingMatch<TextSegment> m0 = new EmbeddingMatch<>(0.93, "m0", new Embedding(vec), seg0);
        EmbeddingMatch<TextSegment> m1 = new EmbeddingMatch<>(0.91, "m1", new Embedding(vec), seg1);

        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(m0, m1)))
                .thenReturn(new EmbeddingSearchResult<>(List.of())); // expansion lookup

        String answer = """
                Based on [Document: Modulation.pdf | Chunk #0] and [Document: Modulation.pdf | Chunk #1]:
                - DSB-SC has bandwidth 2fm.
                - SSB has bandwidth fm.

                ### Additional Explanation (General Knowledge — Not directly available in your uploaded documents)
                Power saving calculation in SSB compared to AM:
                $$P_{total} = P_c (1 + \\frac{\\mu^2}{2})$$
                """;
        when(chatLanguageModel.generate(anyString())).thenReturn(answer);

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        // Exactly 2 sources matching the 2 retrieved segments
        assertThat(response.getSources()).hasSize(2);
        assertThat(response.getSources().get(0).getChunkIndex()).isEqualTo(0);
        assertThat(response.getSources().get(0).getExcerpt()).isEqualTo("DSB-SC suppresses carrier, bandwidth is 2fm.");
        assertThat(response.getSources().get(0).getRelevanceScore()).isEqualTo(0.93);

        assertThat(response.getSources().get(1).getChunkIndex()).isEqualTo(1);
        assertThat(response.getSources().get(1).getExcerpt()).isEqualTo("SSB suppresses carrier and one sideband, bandwidth is fm.");
        assertThat(response.getSources().get(1).getRelevanceScore()).isEqualTo(0.91);
    }

    @Test
    @DisplayName("processChat: no fabricated document references in sources even when LLM cites external standards")
    void processChat_noFabricatedDocumentReferences_sourcesNeverContainUnretrievedEntities() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Explain IEEE 802.11 standards");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        UUID legitimateDocId = UUID.randomUUID();
        TextSegment validChunk = TextSegment.from("Brief mention of Wi-Fi protocols.",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", legitimateDocId.toString(), "filename", "Networking.pdf", "chunkIndex", 4)));
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(0.88, "m-legit", new Embedding(vec), validChunk);

        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        // LLM generates a detailed response mentioning external standards
        String llmText = """
                [Document: Networking.pdf | Chunk #4] mentions Wi-Fi protocols.

                ### Additional Explanation (General Knowledge — Not directly available in your uploaded documents)
                IEEE 802.11a operates at 5 GHz up to 54 Mbps.
                IEEE 802.11b operates at 2.4 GHz up to 11 Mbps.
                IEEE 802.11g operates at 2.4 GHz up to 54 Mbps.
                IEEE 802.11n supports MIMO and operates at both 2.4 and 5 GHz.
                """;
        when(chatLanguageModel.generate(anyString())).thenReturn(llmText);

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        // Sources must ONLY contain the single legitimate chunk #4 from Networking.pdf
        assertThat(response.getSources()).hasSize(1);
        assertThat(response.getSources().get(0).getDocumentId()).isEqualTo(legitimateDocId);
        assertThat(response.getSources().get(0).getFilename()).isEqualTo("Networking.pdf");
        assertThat(response.getSources().get(0).getChunkIndex()).isEqualTo(4);

        // Confirm no fake sources were generated for IEEE documents or chunks
        assertThat(response.getSources()).noneMatch(s -> "IEEE 802.11".equals(s.getFilename()));
    }

    @Test
    @DisplayName("processChat: prompt contains mathematical formatting instructions enforcing LaTeX and prohibiting backticks")
    void processChat_promptContainsMathematicalFormattingInstructions_enforcesLatexAndProhibitsBackticks() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Calculate modulation index when frequency deviation is 75 kHz and modulating frequency is 15 kHz");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        UUID docId = UUID.randomUUID();
        TextSegment segment = TextSegment.from("FM modulation index beta = delta_f / f_m.",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId.toString(), "filename", "Analog_Communication.pdf", "chunkIndex", 7)));
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(0.92, "m-fm", new Embedding(vec), segment);

        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        String mockAnswer = """
                Based on [Document: Analog_Communication.pdf | Chunk #7], the modulation index is:
                $$\\beta = \\frac{\\Delta f}{f_m} = \\frac{75}{15} = 5$$
                """;
        when(chatLanguageModel.generate(promptCaptor.capture())).thenReturn(mockAnswer);

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        assertThat(response.getSources()).hasSize(1);

        String promptSent = promptCaptor.getValue();
        // Verify section 5 header exists
        assertThat(promptSent).contains("5. MATHEMATICAL FORMULA & EQUATION FORMATTING:");
        // Verify prohibition on wrapping mathematical expressions in backticks
        assertThat(promptSent).contains("NEVER wrap mathematical expressions, equations, mathematical symbols, or variables in inline Markdown code backticks");
        // Verify prohibition on fenced math and latex blocks
        assertThat(promptSent).contains("NEVER use fenced `math`, `latex`, or other code blocks for mathematical expressions.");
        assertThat(promptSent).contains("```math ... ```");
        assertThat(promptSent).contains("```latex ... ```");
        // Verify inline math delimiter instruction
        assertThat(promptSent).contains("Use $...$ for inline mathematical expressions.");
        // Verify display math delimiter instruction
        assertThat(promptSent).contains("Use $$...$$ on separate lines for important standalone equations and derivations.");
        // Verify LaTeX fraction syntax instruction
        assertThat(promptSent).contains("\\frac{\\Delta f}{f_m}");
        // Verify KaTeX compatibility and notation guidelines
        assertThat(promptSent).contains("valid LaTeX syntax compatible with KaTeX");

        // Verify document-first section clarifies math conversion requirement
        assertThat(promptSent).contains("MATHEMATICAL CONVERSION & CITATION SEPARATION REQUIREMENT:");
        assertThat(promptSent).contains("Preserving document meaning does NOT require preserving the original mathematical text formatting.");
        assertThat(promptSent).contains("Convert document-sourced mathematical expressions into valid LaTeX notation");
        assertThat(promptSent).contains("NEVER reproduce mathematical expressions using Markdown code backticks");

        // Verify citation separation rule
        assertThat(promptSent).contains("CITATION SEPARATION RULE:");
        assertThat(promptSent).contains("Document citations must ALWAYS remain outside mathematical delimiters.");
        assertThat(promptSent).contains("Never include filenames, square-bracketed document citations, or chunk identifiers inside $...$ or $$...$$.");
        assertThat(promptSent).contains("$\\beta = \\frac{\\Delta f}{f_m}$ [Document: Analog_Communication_Important_Topics.pdf | Chunk #7]");

        // Verify immediate instruction reminder appears right before the Answer: generation point
        assertThat(promptSent).contains("Mathematical formatting requirement: Format ALL mathematical expressions");
        assertThat(promptSent).contains("Document citations like [Document: ... | Chunk #N] must ALWAYS remain OUTSIDE mathematical delimiters");
        int questionIdx = promptSent.indexOf("User Question:");
        int reminderIdx = promptSent.indexOf("Mathematical formatting requirement: Format ALL mathematical expressions");
        int answerIdx = promptSent.indexOf("Answer:");
        assertThat(reminderIdx).isGreaterThan(questionIdx);
        assertThat(answerIdx).isGreaterThan(reminderIdx);
    }

    @Test
    @DisplayName("processChat: defensive normalization converts fenced math block to KaTeX display math")
    void processChat_fencedMathBlock_normalizedToKatexDisplayMath() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("State the formula for modulation index");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        UUID docId = UUID.randomUUID();
        TextSegment segment = TextSegment.from("FM modulation index beta = delta_f / f_m.",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId.toString(), "filename", "Analog_Communication.pdf", "chunkIndex", 7)));
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(0.92, "m-fm", new Embedding(vec), segment);

        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        // LLM improperly outputs a fenced ```math block
        String rawLlmAnswer = """
                Based on [Document: Analog_Communication.pdf | Chunk #7], the formula is:
                ```math
                \\beta = \\frac{\\Delta f}{f_m}
                ```
                Where delta_f is frequency deviation and f_m is modulating frequency.
                """;
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        // Fenced ```math block must be normalized to KaTeX $$...$$
        assertThat(response.getAnswer()).doesNotContain("```math");
        assertThat(response.getAnswer()).contains("$$\n\\beta = \\frac{\\Delta f}{f_m}\n$$");
        // Surrounding text preserved
        assertThat(response.getAnswer()).contains("Based on [Document: Analog_Communication.pdf | Chunk #7], the formula is:");
        assertThat(response.getAnswer()).contains("Where delta_f is frequency deviation and f_m is modulating frequency.");
    }

    @Test
    @DisplayName("processChat: defensive normalization converts fenced latex block to KaTeX display math")
    void processChat_fencedLatexBlock_normalizedToKatexDisplayMath() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("What is Carson's rule for FM bandwidth?");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        UUID docId = UUID.randomUUID();
        TextSegment segment = TextSegment.from("Carson's rule: BW = 2(delta_f + f_m)",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId.toString(), "filename", "Analog_Communication.pdf", "chunkIndex", 7)));
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(0.90, "m-carson", new Embedding(vec), segment);

        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        // LLM improperly outputs a fenced ```latex block
        String rawLlmAnswer = """
                According to [Document: Analog_Communication.pdf | Chunk #7]:
                ```latex
                BW = 2(\\Delta f + f_m)
                ```
                This gives the approximate 98% power bandwidth.
                """;
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        // Fenced ```latex block must be normalized to KaTeX $$...$$
        assertThat(response.getAnswer()).doesNotContain("```latex");
        assertThat(response.getAnswer()).contains("$$\nBW = 2(\\Delta f + f_m)\n$$");
        assertThat(response.getAnswer()).contains("This gives the approximate 98% power bandwidth.");
    }

    @Test
    @DisplayName("processChat: multiple fenced math blocks converted while programming code blocks and citations remain intact")
    void processChat_multipleFencedMathBlocks_preservesProgrammingCodeBlocksAndCitations() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Show FM equations and sample implementation");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        UUID docId = UUID.randomUUID();
        TextSegment segment = TextSegment.from("FM bandwidth and modulation index.",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId.toString(), "filename", "Analog_Communication.pdf", "chunkIndex", 7)));
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(0.89, "m-multi", new Embedding(vec), segment);

        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        // LLM outputs math blocks, latex blocks, AND programming code blocks (java, python, json)
        String rawLlmAnswer = """
                Formulas from [Document: Analog_Communication.pdf | Chunk #7]:
                ```math
                \\beta = \\frac{\\Delta f}{f_m}
                ```
                Bandwidth:
                ```latex
                BW = 2(\\Delta f + f_m)
                ```
                Here is a Java calculation example:
                ```java
                double beta = deltaF / fm;
                System.out.println("Beta: " + beta);
                ```
                And in Python:
                ```python
                def carson_bw(delta_f, f_m):
                    return 2 * (delta_f + f_m)
                ```
                Config format:
                ```json
                {"modulation": "FM", "index": 5}
                ```
                """;
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        String answer = response.getAnswer();

        // Both math blocks normalized to $$...$$
        assertThat(answer).doesNotContain("```math");
        assertThat(answer).doesNotContain("```latex");
        assertThat(answer).contains("$$\n\\beta = \\frac{\\Delta f}{f_m}\n$$");
        assertThat(answer).contains("$$\nBW = 2(\\Delta f + f_m)\n$$");

        // Programming code blocks MUST remain completely untouched
        assertThat(answer).contains("```java\ndouble beta = deltaF / fm;\nSystem.out.println(\"Beta: \" + beta);\n```");
        assertThat(answer).contains("```python\ndef carson_bw(delta_f, f_m):\n    return 2 * (delta_f + f_m)\n```");
        assertThat(answer).contains("```json\n{\"modulation\": \"FM\", \"index\": 5}\n```");

        // Citations and filenames preserved intact
        assertThat(response.getSources()).hasSize(1);
        assertThat(response.getSources().get(0).getFilename()).isEqualTo("Analog_Communication.pdf");
        assertThat(response.getSources().get(0).getChunkIndex()).isEqualTo(7);
    }

    @Test
    @DisplayName("processChat: answer without fenced math blocks or with empty/malformed blocks handled safely")
    void processChat_answerWithoutFencedMath_orMalformedBlocks_handledSafely() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Explain modulation index");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        UUID docId = UUID.randomUUID();
        TextSegment segment = TextSegment.from("FM modulation.",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId.toString(), "filename", "Mod.pdf", "chunkIndex", 1)));
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(0.85, "m-safe", new Embedding(vec), segment);

        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        // Answer already using standard KaTeX $ and $$ delimiters and an empty math block
        String standardAnswer = """
                The modulation index is $\\beta = \\frac{\\Delta f}{f_m}$.
                $$BW = 2(\\Delta f + f_m)$$
                ```math
                ```
                That is the complete answer.
                """;
        when(chatLanguageModel.generate(anyString())).thenReturn(standardAnswer);

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        String answer = response.getAnswer();
        // Existing KaTeX math intact
        assertThat(answer).contains("$\\beta = \\frac{\\Delta f}{f_m}$");
        // normalizeLoneSingleLineDisplayMath() expands lone-line $$expr$$ → multiline
        assertThat(answer).contains("$$\nBW = 2(\\Delta f + f_m)\n$$");
        // Empty math block stripped safely without error
        assertThat(answer).doesNotContain("```math");
        assertThat(answer).contains("That is the complete answer.");
    }

    @Test
    @DisplayName("processChat: extracts document citations trapped inside inline and display math delimiters")
    void processChat_trappedCitations_extractedOutsideMathDelimiters() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("What are the FM formulas?");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        UUID docId = UUID.randomUUID();
        TextSegment segment = TextSegment.from("FM formulas in Unit 3.",
                Metadata.from(Map.of("userId", userId.toString(), "documentId", docId.toString(), "filename", "Analog_Communication_Important_Topics.pdf", "chunkIndex", 7)));
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(0.92, "m-trap", new Embedding(vec), segment);

        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of(match)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        // LLM generates answers with citations trapped inside inline ($...$) and display ($$...$$) delimiters,
        // plus an ordinary math expression with brackets ($f[n] = x[n]$) and citation already outside.
        String rawLlmAnswer = """
                Trapped inline citation:
                $\\beta = \\frac{\\Delta f}{f_m} [Document: Analog_Communication_Important_Topics.pdf | Chunk #7]$
                Trapped display citation:
                $$BW = 2(\\Delta f + f_m) [Document: Analog_Communication_Important_Topics.pdf | Chunk #7]$$
                Citation already outside (must remain untouched):
                $V_{max} = 10\\,\\text{V}$ [Document: Analog_Communication_Important_Topics.pdf | Chunk #7]
                Ordinary math brackets (must remain untouched):
                $x[n] = a[n] + b[n]$
                """;
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        String answer = response.getAnswer();

        // 1. Trapped inline citation moved outside delimiter
        assertThat(answer).contains("$\\beta = \\frac{\\Delta f}{f_m}$ [Document: Analog_Communication_Important_Topics.pdf | Chunk #7]");
        assertThat(answer).doesNotContain("$\\beta = \\frac{\\Delta f}{f_m} [Document: Analog_Communication_Important_Topics.pdf | Chunk #7]$");

        // 2. Trapped display citation moved outside delimiter in multiline $$...$$ format
        assertThat(answer).contains("$$\nBW = 2(\\Delta f + f_m)\n$$\n[Document: Analog_Communication_Important_Topics.pdf | Chunk #7]");
        assertThat(answer).doesNotContain("$$BW = 2(\\Delta f + f_m) [Document: Analog_Communication_Important_Topics.pdf | Chunk #7]$$");

        // 3. Citation already outside remains untouched
        assertThat(answer).contains("$V_{max} = 10\\,\\text{V}$ [Document: Analog_Communication_Important_Topics.pdf | Chunk #7]");

        // 4. Ordinary math brackets remain untouched
        assertThat(answer).contains("$x[n] = a[n] + b[n]$");
    }

    @Test
    @DisplayName("processChat: normalizes single-line math and katex blocks with optional whitespace around tag")
    void processChat_singleLineFencedMathAndKatexBlocks_normalizedToKatexDisplayMath() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Single line math blocks test");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));

        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        String rawLlmAnswer = """
                Single line math:
                ```math \\beta = 5 ```
                Single line latex:
                ```latex BW = 10 ```
                Whitespace around tag:
                ```  math
                \\Delta f = 75\\,\\text{kHz}
                ```
                Katex tag:
                ```katex
                f_m = 15\\,\\text{kHz}
                ```
                Programming language block must remain code:
                ```javascript
                console.log("Not math");
                ```
                """;
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        assertThat(response).isNotNull();
        String answer = response.getAnswer();

        assertThat(answer).doesNotContain("```math");
        assertThat(answer).doesNotContain("```latex");
        assertThat(answer).doesNotContain("```katex");

        assertThat(answer).contains("$$\n\\beta = 5\n$$");
        assertThat(answer).contains("$$\nBW = 10\n$$");
        assertThat(answer).contains("$$\n\\Delta f = 75\\,\\text{kHz}\n$$");
        assertThat(answer).contains("$$\nf_m = 15\\,\\text{kHz}\n$$");

        // JavaScript code block remains untouched
        assertThat(answer).contains("```javascript\nconsole.log(\"Not math\");\n```");
    }

    @Test
    @DisplayName("getSessionHistory: normalizes historical assistant messages while leaving user messages untouched")
    void getSessionHistory_normalizesHistoricalAssistantMessages_leavesUserMessagesUntouched() {
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatMessage userMsg = ChatMessage.builder()
                .id(UUID.randomUUID())
                .sessionId(sessionId)
                .role(ChatMessage.MessageRole.USER)
                .content("What is Carson's rule? Here is user text: ```math \\beta = 1``` and $BW = 2 [Document: A.pdf | Chunk #1]$")
                .createdAt(java.time.LocalDateTime.now().minusMinutes(5))
                .build();

        ChatMessage assistantMsg = ChatMessage.builder()
                .id(UUID.randomUUID())
                .sessionId(sessionId)
                .role(ChatMessage.MessageRole.ASSISTANT)
                .content("""
                        Carson's rule from [Document: Analog_Communication.pdf | Chunk #7]:
                        ```math
                        BW = 2(\\Delta f + f_m)
                        ```
                        Trapped inline citation:
                        $\\beta = \\frac{\\Delta f}{f_m} [Document: Analog_Communication.pdf | Chunk #7]$
                        """)
                .sourcesJson("[]")
                .createdAt(java.time.LocalDateTime.now().minusMinutes(4))
                .build();

        when(chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId))
                .thenReturn(List.of(userMsg, assistantMsg));

        ChatSessionResponse history = ragService.getSessionHistory(sessionId, userId);

        assertThat(history).isNotNull();
        assertThat(history.getMessages()).hasSize(2);

        // User message must remain completely untouched
        ChatSessionResponse.MessageItem userItem = history.getMessages().get(0);
        assertThat(userItem.getRole()).isEqualTo(ChatMessage.MessageRole.USER);
        assertThat(userItem.getContent()).isEqualTo("What is Carson's rule? Here is user text: ```math \\beta = 1``` and $BW = 2 [Document: A.pdf | Chunk #1]$");

        // Assistant message must be normalized
        ChatSessionResponse.MessageItem assistantItem = history.getMessages().get(1);
        assertThat(assistantItem.getRole()).isEqualTo(ChatMessage.MessageRole.ASSISTANT);
        // Fenced math converted
        assertThat(assistantItem.getContent()).doesNotContain("```math");
        assertThat(assistantItem.getContent()).contains("$$\nBW = 2(\\Delta f + f_m)\n$$");
        // Trapped citation extracted outside delimiters
        assertThat(assistantItem.getContent()).contains("$\\beta = \\frac{\\Delta f}{f_m}$ [Document: Analog_Communication.pdf | Chunk #7]");
        assertThat(assistantItem.getContent()).doesNotContain("$\\beta = \\frac{\\Delta f}{f_m} [Document: Analog_Communication.pdf | Chunk #7]$");
    }

    // -----------------------------------------------------------------------
    // Phase 6 Step 0 & Step 1 — Baseline Runtime Reproduction & Fence Variants
    // -----------------------------------------------------------------------

    @Test
    @DisplayName("Phase 6 Step 0 & 1: exact runtime Unicode fenced math blocks with U+2009 thin space are normalized in returned and saved content")
    void processChat_exactRuntimeUnicodeFencedMath_normalizedInReturnedAndSavedContent() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Calculate modulation index and bandwidth");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        String rawLlmAnswer =
                "Modulation index:\n" +
                "```math\n" +
                "  β=75/15=5\n" +
                "```\n" +
                "Bandwidth:\n" +
                "```math\n" +
                "  BW=2(75+15)=2(90)=180\u2009kHz\n" +
                "```\n";
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        ArgumentCaptor<ChatMessage> savedMsgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        when(chatMessageRepository.save(savedMsgCaptor.capture())).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);

        String answer = response.getAnswer();
        assertThat(answer).doesNotContain("```math");
        assertThat(answer).contains("$$\nβ=75/15=5\n$$");
        assertThat(answer).contains("$$\nBW=2(75+15)=2(90)=180\u2009kHz\n$$");

        ChatMessage savedAssistantMsg = savedMsgCaptor.getAllValues().stream()
                .filter(m -> m.getRole() == ChatMessage.MessageRole.ASSISTANT)
                .findFirst()
                .orElseThrow();
        assertThat(savedAssistantMsg.getContent()).isEqualTo(answer);
    }

    @Test
    @DisplayName("Phase 6 Step 1: fenced math variants (latex, tex, tilde, CRLF, trailing spaces, indented, unclosed, multiple)")
    void processChat_fencedMathVariants_normalizedSafely() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Test fenced math variants");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        String rawLlmAnswer =
                "1. latex:\n```latex\na = 1\n```\n" +
                "2. tex:\n```tex\nb = 2\n```\n" +
                "3. tilde:\n~~~math\nc = 3\n~~~\n" +
                "4. CRLF and trailing spaces:\r\n```math   \r\nd = 4\r\n```\r\n" +
                "5. indented:\n    ```math\n    e = 5\n    ```\n" +
                "6. two in one:\n```math\nf = 6\n```\n```latex\ng = 7\n```\n" +
                "7. unclosed at end:\n```math\nh = 8\nRemainder of answer";
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);
        String answer = response.getAnswer();

        assertThat(answer).contains("$$\na = 1\n$$");
        assertThat(answer).contains("$$\nb = 2\n$$");
        assertThat(answer).contains("$$\nc = 3\n$$");
        assertThat(answer).contains("$$\nd = 4\n$$");
        assertThat(answer).contains("$$\ne = 5\n$$");
        assertThat(answer).contains("$$\nf = 6\n$$");
        assertThat(answer).contains("$$\ng = 7\n$$");
        // Unclosed fence at end must not swallow the rest of the answer
        assertThat(answer).contains("Remainder of answer");
    }

    @Test
    @DisplayName("Phase 6 Step 2: inline backtick math normalized to $...$ while ordinary code, filenames, URLs, paths, and keywords remain unchanged")
    void processChat_inlineBacktickMath_conservativeDecisionRules() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Explain modulation index and code references");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        String rawLlmAnswer =
                "Inline Greek/division: `β=75/15=5` and `Δf = 75 kHz`.\n" +
                "Inline multiplication/addition: `BW=2(75+15)=180 kHz` and `BW=2(75+15)=2(90)=180\u2009kHz`.\n" +
                "Already in math (skip): $\\alpha = `x`$.\n" +
                "Negative cases (keep as code): `chunk_size=500`, `RagService.java`, `/api/chat`, " +
                "`x = 5`, `npm install`, `getUser(id)`, `https://example.com/a=b`, `embeddings.json`.\n" +
                "```bash\n" +
                "echo `β=75/15=5` $HOME\n" +
                "```\n" +
                "```sql\n" +
                "SELECT * FROM chunks WHERE id = 1;\n" +
                "```\n" +
                "```\n" +
                "unlabeled `β=75/15=5` $10\n" +
                "```\n" +
                "```tex\n" +
                "\\documentclass{article}\n" +
                "\\begin{document}\n" +
                "Hello\n" +
                "\\end{document}\n" +
                "```";
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        ArgumentCaptor<ChatMessage> savedMsgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        when(chatMessageRepository.save(savedMsgCaptor.capture())).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);
        String answer = response.getAnswer();

        // Converted inline math (no backticks around them)
        assertThat(answer).contains("Inline Greek/division: $β=75/15=5$ and $Δf = 75 kHz$.");
        assertThat(answer).doesNotContain("`Δf = 75 kHz`");
        assertThat(answer).doesNotContain("`BW=2(75+15)=180 kHz`");
        assertThat(answer).contains("$BW=2(75+15)=180 kHz$");
        assertThat(answer).doesNotContain("`BW=2(75+15)=2(90)=180\u2009kHz`");
        assertThat(answer).contains("$BW=2(75+15)=2(90)=180\u2009kHz$");
        assertThat(answer).contains("Already in math (skip): $\\alpha = `x`$.");

        // Negative cases remain unchanged in backticks
        assertThat(answer).contains("`chunk_size=500`");
        assertThat(answer).contains("`RagService.java`");
        assertThat(answer).contains("`/api/chat`");
        assertThat(answer).contains("`x = 5`");
        assertThat(answer).contains("`npm install`");
        assertThat(answer).contains("`getUser(id)`");
        assertThat(answer).contains("`https://example.com/a=b`");
        assertThat(answer).contains("`embeddings.json`");

        // Genuine code fences (bash, sql, unlabeled) and full-document tex fence remain untouched
        assertThat(answer).contains("```bash\necho `β=75/15=5` $HOME\n```");
        assertThat(answer).contains("```sql\nSELECT * FROM chunks WHERE id = 1;\n```");
        assertThat(answer).contains("```\nunlabeled `β=75/15=5` $10\n```");
        assertThat(answer).contains("```tex\n\\documentclass{article}\n\\begin{document}\nHello\n\\end{document}\n```");

        // Saved entity matches returned answer
        ChatMessage savedAssistantMsg = savedMsgCaptor.getAllValues().stream()
                .filter(m -> m.getRole() == ChatMessage.MessageRole.ASSISTANT)
                .findFirst()
                .orElseThrow();
        assertThat(savedAssistantMsg.getContent()).isEqualTo(answer);
    }

    @Test
    @DisplayName("Phase 6 Step 3, 4 & 6: idempotency, dollar prose safety, fenced-to-citation extraction, and malformed/blank inputs")
    void processChat_idempotencyProseDollarsFencedCitationAndMalformedInputs_handledSafely() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Mixed edge cases");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        String rawLlmAnswer =
                "The sensor costs $5 and the cable costs $10, while `β=75/15=5`.\n" +
                "```math\n" +
                "β = \\frac{Δf}{fm} [Document: Analog.pdf | Chunk #7]\n" +
                "```\n" +
                "Odd dollar $ and lone ` backtick and ```math\nunclosed";
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        ArgumentCaptor<ChatMessage> savedMsgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        when(chatMessageRepository.save(savedMsgCaptor.capture())).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);
        String firstPass = response.getAnswer();

        // Dollar prose untouched; inline backtick math converted
        assertThat(firstPass).contains("The sensor costs $5 and the cable costs $10, while $β=75/15=5$.");
        // Fenced math converted in Step 2, then trapped citation extracted on its own line in Step 3
        assertThat(firstPass).contains("$$\nβ = \\frac{Δf}{fm}\n$$\n[Document: Analog.pdf | Chunk #7]");
        // Malformed tail preserved without exception
        assertThat(firstPass).contains("Odd dollar $ and lone ` backtick and ```math\nunclosed");

        // Idempotency: re-reading via getSessionHistory() runs normalizeAssistantAnswer() a second time
        ChatMessage savedAssistantMsg = savedMsgCaptor.getAllValues().stream()
                .filter(m -> m.getRole() == ChatMessage.MessageRole.ASSISTANT)
                .findFirst()
                .orElseThrow();
        when(chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId))
                .thenReturn(List.of(savedAssistantMsg));

        ChatSessionResponse history = ragService.getSessionHistory(sessionId, userId);
        String secondPass = history.getMessages().get(0).getContent();
        assertThat(secondPass).isEqualTo(firstPass);

        // Null, blank, and whitespace-only LLM responses do not throw
        for (String edgeInput : Arrays.asList(null, "", "   \n\t  ")) {
            when(chatLanguageModel.generate(anyString())).thenReturn(edgeInput);
            ChatResponse edgeResp = ragService.processChat(sessionId, userId, req);
            assertThat(edgeResp.getAnswer()).isEqualTo(edgeInput);
        }
    }

    @Test
    @DisplayName("Phase 6.1: independent display-math spans with intervening prose citation must not cross-pair")
    void processChat_twoDisplayMathSpansWithInterveningCitation_doesNotCrossPair() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Explain modulation index and Carson's rule");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        String rawLlmAnswer = "$$\nβ=\\frac{Δf}{f_m}\n$$\nThe modulation index is 5. [Document: Analog.pdf | Chunk #7]\n\n$$\nBW=2(Δf+f_m)\n$$";
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        ArgumentCaptor<ChatMessage> savedMsgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        when(chatMessageRepository.save(savedMsgCaptor.capture())).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);
        String answer = response.getAnswer();

        assertThat(answer).isEqualTo(rawLlmAnswer);

        ChatMessage savedAssistantMsg = savedMsgCaptor.getAllValues().stream()
                .filter(m -> m.getRole() == ChatMessage.MessageRole.ASSISTANT)
                .findFirst()
                .orElseThrow();
        assertThat(savedAssistantMsg.getContent()).isEqualTo(rawLlmAnswer);

        // Two consecutive getSessionHistory() reads remain identical and idempotent
        when(chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId))
                .thenReturn(List.of(savedAssistantMsg));
        String historyRead1 = ragService.getSessionHistory(sessionId, userId).getMessages().get(0).getContent();
        String historyRead2 = ragService.getSessionHistory(sessionId, userId).getMessages().get(0).getContent();
        assertThat(historyRead1).isEqualTo(rawLlmAnswer);
        assertThat(historyRead2).isEqualTo(historyRead1);
    }

    @Test
    @DisplayName("Phase 6.1: inline math spans with intervening citation and fenced math blocks with intervening citation do not cross-pair")
    void processChat_inlineSpansAndFencedBlocksWithInterveningCitations_remainIndependent() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Inline and fenced pairing");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        String rawLlmAnswer =
                "where $\\beta$ is the index [Document: A | Chunk #1] $f_m$ is 15 kHz\n\n" +
                "```math\nβ=\\frac{Δf}{f_m}\n```\n" +
                "[Document: Analog.pdf | Chunk #7]\n" +
                "```math\nBW=2(Δf+f_m)\n```";
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        ArgumentCaptor<ChatMessage> savedMsgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        when(chatMessageRepository.save(savedMsgCaptor.capture())).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);
        String answer = response.getAnswer();

        assertThat(answer).contains("where $\\beta$ is the index [Document: A | Chunk #1] $f_m$ is 15 kHz");
        assertThat(answer).contains("$$\nβ=\\frac{Δf}{f_m}\n$$");
        assertThat(answer).contains("[Document: Analog.pdf | Chunk #7]");
        assertThat(answer).contains("$$\nBW=2(Δf+f_m)\n$$");

        ChatMessage savedAssistantMsg = savedMsgCaptor.getAllValues().stream()
                .filter(m -> m.getRole() == ChatMessage.MessageRole.ASSISTANT)
                .findFirst()
                .orElseThrow();
        assertThat(savedAssistantMsg.getContent()).isEqualTo(answer);
    }

    @Test
    @DisplayName("Phase 6.1: lone single-line display math normalized with/without citation, prose display math untouched, idempotent")
    void processChat_loneSingleLineDisplayMath_normalizedWhileProseDisplayMathUntouched() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Single line display math");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        String rawLlmAnswer =
                "$$β=75/15=5$$\n" +
                "$$BW=2(75+15)=2(90)=180\u2009kHz$$ [Document: Analog.pdf | Chunk #7]\n" +
                "The formula $$β=75/15=5$$ gives the index.";
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        ArgumentCaptor<ChatMessage> savedMsgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        when(chatMessageRepository.save(savedMsgCaptor.capture())).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);
        String answer = response.getAnswer();

        assertThat(answer).isEqualTo(
                "$$\nβ=75/15=5\n$$\n" +
                "$$\nBW=2(75+15)=2(90)=180\u2009kHz\n$$\n[Document: Analog.pdf | Chunk #7]\n" +
                "The formula $$β=75/15=5$$ gives the index."
        );

        ChatMessage savedAssistantMsg = savedMsgCaptor.getAllValues().stream()
                .filter(m -> m.getRole() == ChatMessage.MessageRole.ASSISTANT)
                .findFirst()
                .orElseThrow();
        assertThat(savedAssistantMsg.getContent()).isEqualTo(answer);

        // Idempotency via getSessionHistory()
        when(chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId))
                .thenReturn(List.of(savedAssistantMsg));
        String historyAnswer = ragService.getSessionHistory(sessionId, userId).getMessages().get(0).getContent();
        assertThat(historyAnswer).isEqualTo(answer);
    }

    @Test
    @DisplayName("Phase 6.1: inline-backtick safeguards preserve $HOME, gemini-2.0-flash, top-k=5, and 2024-11-26")
    void processChat_inlineBacktickSafeguards_preservesIdentifiersDatesAndEnvVars() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Check model config and formula");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        String rawLlmAnswer =
                "Model `gemini-2.0-flash` with `top-k=5` on `2024-11-26` using `$HOME` computes `β=75/15=5`, `Δf = 75 kHz`, and `BW=2(75+15)=180 kHz`.";
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);
        String answer = response.getAnswer();

        assertThat(answer).isEqualTo(
                "Model `gemini-2.0-flash` with `top-k=5` on `2024-11-26` using `$HOME` computes $β=75/15=5$, $Δf = 75 kHz$, and $BW=2(75+15)=180 kHz$."
        );
    }

    @Test
    @DisplayName("Phase 6.3: AM inline backtick formulas converted while config, snake_case, URLs, and paths remain preserved")
    void processChat_phase63InlineAmBacktickMath_convertsMathWhilePreservingConfigAndCode() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Summarize AM formulas and config");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        String rawLlmAnswer =
                "AM formulas: `BW=2fm`, `BW = 2f_m`, `m = A_m/A_c`, `fc + fm`, `f_c - f_m`, " +
                "`\u2206f = 75 kHz`, `β = \u2206f/f_m`, `P_t = P_c(1 + m^2/2)`, `s(t) = A_c cos(2πf_c t)`. " +
                "Config/code: `chunk_size=500`, `user_id = 1`, `API_KEY=value`, `gemini-2.0-flash`, " +
                "`top-k=5`, `/api/chat`, `https://example.com/a=b`, `RagService.java`.";
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        ArgumentCaptor<ChatMessage> savedMsgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        when(chatMessageRepository.save(savedMsgCaptor.capture())).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);
        String answer = response.getAnswer();

        String expected =
                "AM formulas: $BW=2fm$, $BW = 2f_m$, $m = A_m/A_c$, $fc + fm$, $f_c - f_m$, " +
                "$\u2206f = 75 kHz$, $β = \u2206f/f_m$, $P_t = P_c(1 + m^2/2)$, $s(t) = A_c cos(2πf_c t)$. " +
                "Config/code: `chunk_size=500`, `user_id = 1`, `API_KEY=value`, `gemini-2.0-flash`, " +
                "`top-k=5`, `/api/chat`, `https://example.com/a=b`, `RagService.java`.";
        assertThat(answer).isEqualTo(expected);

        ChatMessage savedAssistantMsg = savedMsgCaptor.getAllValues().stream()
                .filter(m -> m.getRole() == ChatMessage.MessageRole.ASSISTANT)
                .findFirst()
                .orElseThrow();
        assertThat(savedAssistantMsg.getContent()).isEqualTo(expected);

        when(chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId))
                .thenReturn(List.of(savedAssistantMsg));
        assertThat(ragService.getSessionHistory(sessionId, userId).getMessages().get(0).getContent())
                .isEqualTo(expected);
    }

    @Test
    @DisplayName("Phase 6.3: fenced math handles inline backticks, 4-char fences, blockquotes, tags, and inner delimiters without nested $$")
    void processChat_phase63FencedMathVariants_handlesInlineBackticksNestingBlockquotesAndInnerDelimiters() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Test fenced edge cases");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        String rawLlmAnswer =
                "Note on syntax ``` in prose.\n" +
                "```math\nBW = 2f_m\n```\n" +
                "````math\nm = A_m/A_c\n````\n" +
                "~~~~math\nP_t = P_c\n~~~~\n" +
                "> ```math\n> f_c + f_m\n> ```\n" +
                "```mathematics\nBW = 2(f_m)\n```\n" +
                "```math\n$$BW = 2f_m$$\n```\n" +
                "```latex\n$m = A_m/A_c$\n```\n" +
                "````markdown\nExample:\n```math\nkept = 1\n```\n````\n" +
                "```java\nint x = 1;\n```";
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        ArgumentCaptor<ChatMessage> savedMsgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        when(chatMessageRepository.save(savedMsgCaptor.capture())).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);
        String answer = response.getAnswer();

        assertThat(answer).contains("Note on syntax ``` in prose.");
        assertThat(answer).contains("$$\nBW = 2f_m\n$$");
        assertThat(answer).contains("$$\nm = A_m/A_c\n$$");
        assertThat(answer).contains("$$\nP_t = P_c\n$$");
        assertThat(answer).contains("$$\nf_c + f_m\n$$");
        assertThat(answer).contains("$$\nBW = 2(f_m)\n$$");
        // No orphan backticks/tildes or nested $$ or leaked blockquote >
        assertThat(answer).doesNotContain("`\n\n$$");
        assertThat(answer).doesNotContain("$$\n\n`\n");
        assertThat(answer).doesNotContain("~\n\n$$");
        assertThat(answer).doesNotContain("$$\n$$");
        assertThat(answer).doesNotContain("$$\n>");
        assertThat(answer).doesNotContain(">\n$$");
        // Outer markdown wrapper and genuine java fence preserved untouched
        assertThat(answer).contains("````markdown\nExample:\n```math\nkept = 1\n```\n````");
        assertThat(answer).contains("```java\nint x = 1;\n```");

        ChatMessage savedAssistantMsg = savedMsgCaptor.getAllValues().stream()
                .filter(m -> m.getRole() == ChatMessage.MessageRole.ASSISTANT)
                .findFirst()
                .orElseThrow();
        when(chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId))
                .thenReturn(List.of(savedAssistantMsg));
        assertThat(ragService.getSessionHistory(sessionId, userId).getMessages().get(0).getContent())
                .isEqualTo(answer);
    }

    @Test
    @DisplayName("Phase 6.3: unmatched $$, space-padded inline math, and trapped citations with punctuation do not merge across prose")
    void processChat_phase63MalformedAndSpacePaddedDelimiters_neverMergeAcrossProseAndExtractPunctuation() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Test malformed delimiters and citations");

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));

        String rawLlmAnswer =
                "$$BW = 2f_m\n" +
                "Sidebands are at $f_c$. [Document: Analog.pdf | Chunk #4]\n\n" +
                "$$\n" +
                "P_t = P_c(1 + m^2/2)\n" +
                "$$\n" +
                "Bandwidth is $ BW = 2f_m $. Here `fc + fm` and $P_t=P_c$.\n" +
                "Cited inline: $BW = 2f_m [Document: Analog.pdf | Chunk #4].$\n" +
                "Cited display: $$BW = 2f_m [Document: Analog.pdf | Chunk #4].$$";
        when(chatLanguageModel.generate(anyString())).thenReturn(rawLlmAnswer);

        ArgumentCaptor<ChatMessage> savedMsgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        when(chatMessageRepository.save(savedMsgCaptor.capture())).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ChatResponse response = ragService.processChat(sessionId, userId, req);
        String answer = response.getAnswer();

        // Prose and citation must never be pulled into a merged $$...$$ block
        assertThat(answer).contains("Sidebands are at $f_c$. [Document: Analog.pdf | Chunk #4]");
        assertThat(answer).contains("$$\nP_t = P_c(1 + m^2/2)\n$$");
        // Space-padded inline math does not cross-pair and block `fc + fm` normalization
        assertThat(answer).contains("Bandwidth is $ BW = 2f_m $. Here $fc + fm$ and $P_t=P_c$.");
        // Citations and trailing punctuation extracted outside delimiters
        assertThat(answer).contains("Cited inline: $BW = 2f_m$ [Document: Analog.pdf | Chunk #4].");
        assertThat(answer).contains("Cited display: $$\nBW = 2f_m\n$$\n[Document: Analog.pdf | Chunk #4].");

        ChatMessage savedAssistantMsg = savedMsgCaptor.getAllValues().stream()
                .filter(m -> m.getRole() == ChatMessage.MessageRole.ASSISTANT)
                .findFirst()
                .orElseThrow();
        when(chatMessageRepository.findBySessionIdOrderByCreatedAtAsc(sessionId))
                .thenReturn(List.of(savedAssistantMsg));
        assertThat(ragService.getSessionHistory(sessionId, userId).getMessages().get(0).getContent())
                .isEqualTo(answer);
    }

    @Test
    @DisplayName("Phase 3.4: unscoped processChat executes ChatSession ownership lookup only once")
    void processChat_unscopedQuery_queriesSessionOwnershipOnlyOnce() {
        when(rateLimitingService.tryConsume(userId)).thenReturn(true);
        when(chatSessionRepository.findByIdAndUserId(sessionId, userId)).thenReturn(Optional.of(session));

        ChatRequest req = new ChatRequest();
        req.setQuestion("Single session lookup verification");
        req.setDocumentId(null);

        float[] vec = new float[384];
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(new Embedding(vec)));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class)))
                .thenReturn(new EmbeddingSearchResult<>(List.of()));
        when(chatLanguageModel.generate(anyString())).thenReturn("Answer.");
        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(i -> {
            ChatMessage m = i.getArgument(0);
            m.setId(UUID.randomUUID());
            return m;
        });

        ragService.processChat(sessionId, userId, req);

        verify(chatSessionRepository, times(1)).findByIdAndUserId(sessionId, userId);
    }
}
