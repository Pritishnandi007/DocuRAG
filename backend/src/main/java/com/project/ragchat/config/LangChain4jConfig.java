package com.project.ragchat.config;

import com.project.ragchat.service.EmbeddingStoreService;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.bgesmallenq.BgeSmallEnQuantizedEmbeddingModel;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.ragchat.service.GeminiHttpChatModel;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * LangChain4j configuration bean provider.
 *
 * Design choices:
 * 1. BGE Small En Quantized Embedding Model:
 *    - Runs locally in-memory inside the JVM (~25MB model size, 384 dimensions).
 *    - Ingestion and query embeddings are 100% free with zero network latency.
 *    - User document chunks never leave the server for embedding calculation.
 *
 * 2. Persistent InMemoryEmbeddingStore:
 *    - Loaded from data/embeddings.json on startup so vectors survive backend restarts.
 *    - Serialized atomically to disk after every successful document ingestion/deletion.
 *    - Swappable to Qdrant or PgVector for persistent production deployments.
 *
 * 3. Google Gemini Chat Language Model:
 *    - API key strictly injected via environment variable, never logged.
 *    - logRequestsAndResponses is disabled; LangChain4j already redacts
 *      the x-goog-api-key header in OkHttp via redactHeader(), but response bodies
 *      may contain user data so we leave that logging off.
 */
@Configuration
@Slf4j
public class LangChain4jConfig {

    @Value("${gemini.api-key:dummy-key}")
    private String geminiApiKey;

    @Value("${gemini.model-name:gemini-3.8-flash}")
    private String geminiModelName;

    @Value("${gemini.max-output-tokens:2048}")
    private Integer maxOutputTokens;

    @Value("${gemini.temperature:0.3}")
    private Double temperature;

    @Value("${gemini.timeout-seconds:90}")
    private Integer timeoutSeconds;

    /**
     * Local ONNX-quantized BGE-small-en embedding model.
     */
    @Bean
    public EmbeddingModel embeddingModel() {
        log.info("Initializing in-process BGE-Small-EN quantized embedding model...");
        return new BgeSmallEnQuantizedEmbeddingModel();
    }

    /**
     * Persistent in-memory vector store.
     * Loads any previously serialized embeddings from disk so they survive
     * a backend restart. Falls back to a fresh empty store if the file does
     * not yet exist or is corrupted.
     */
    @Bean
    public EmbeddingStore<TextSegment> embeddingStore(EmbeddingStoreService embeddingStoreService) {
        InMemoryEmbeddingStore<TextSegment> store = embeddingStoreService.loadStore();
        log.info("InMemoryEmbeddingStore ready ({} vectors loaded).",
                embeddingStoreService.getStoreSize(store));
        return store;
    }

    /**
     * Gemini LLM model bean used for RAG generation.
     * Uses Java 21 HttpClient with configurable timeout to bypass the
     * hardcoded 10-second OkHttp readTimeout in LangChain4j 0.35.0.
     * API key is injected via environment variable GEMINI_API_KEY (never logged).
     */
    @Bean
    public ChatLanguageModel chatLanguageModel(ObjectMapper objectMapper) {
        log.info("Initializing custom Gemini HTTP chat model: {}", geminiModelName);
        return new GeminiHttpChatModel(
                geminiApiKey,
                geminiModelName,
                temperature,
                maxOutputTokens,
                timeoutSeconds,
                objectMapper
        );
    }
}
