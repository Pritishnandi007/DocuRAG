package com.project.ragchat.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for {@link GeminiHttpChatModel}.
 *
 * <p>All tests use an in-process {@link HttpServer} from the Java standard library
 * (no WireMock or external dependencies needed). The mock server is started on a
 * random available port before each test and stopped after.
 *
 * <p>No real Gemini API calls are made in any of these tests.
 */
class GeminiHttpChatModelTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String TEST_API_KEY = "test-api-key-not-real";
    private static final String TEST_MODEL = "gemini-3.5-flash-lite";

    private HttpServer mockServer;
    private String mockBaseUrl;

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    @BeforeEach
    void startMockServer() throws Exception {
        mockServer = HttpServer.create(new InetSocketAddress(0), 0);
        mockServer.setExecutor(Executors.newSingleThreadExecutor());
        mockServer.start();
        int port = mockServer.getAddress().getPort();
        mockBaseUrl = "http://localhost:" + port;
    }

    @AfterEach
    void stopMockServer() {
        if (mockServer != null) {
            mockServer.stop(0);
        }
    }

    // ── Helper: register a fixed response handler ─────────────────────────────

    /**
     * The URL the model constructs is: baseUrl + "/" + modelName + ":generateContent"
     * With baseUrl = "http://localhost:{port}", the path is "/" + TEST_MODEL + ":generateContent"
     */
    private static final String HANDLER_PATH = "/" + TEST_MODEL + ":generateContent";

    private void registerHandler(int statusCode, String responseBody) {
        mockServer.createContext(HANDLER_PATH, exchange -> {
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(statusCode, bytes.length);
            try (var os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
    }

    private void registerDelayedHandler(long delayMs) {
        mockServer.createContext(HANDLER_PATH, exchange -> {
            try {
                TimeUnit.MILLISECONDS.sleep(delayMs);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
    }

    private GeminiHttpChatModel buildModel(int timeoutSeconds) {
        return new GeminiHttpChatModel(
                TEST_API_KEY, TEST_MODEL, 0.3, 2048, timeoutSeconds, OBJECT_MAPPER, mockBaseUrl);
    }

    // ── Successful response ───────────────────────────────────────────────────

    @Test
    @DisplayName("HTTP 200 with valid candidates — returns generated text")
    void successfulResponse_returnsGeneratedText() throws Exception {
        String geminiJson = """
                {
                  "candidates": [
                    {
                      "content": {
                        "parts": [{"text": "RAG stands for Retrieval-Augmented Generation."}]
                      },
                      "finishReason": "STOP"
                    }
                  ]
                }
                """;
        registerHandler(200, geminiJson);

        GeminiHttpChatModel model = buildModel(30);
        Response<AiMessage> response = model.generate(List.of(UserMessage.from("What is RAG?")));

        assertThat(response).isNotNull();
        assertThat(response.content()).isNotNull();
        assertThat(response.content().text()).isEqualTo("RAG stands for Retrieval-Augmented Generation.");
    }

    // ── HTTP error responses ──────────────────────────────────────────────────

    @Test
    @DisplayName("HTTP 400 — throws RuntimeException with 'Bad request' message")
    void http400Response_throwsRuntimeException() {
        registerHandler(400, "{\"error\":{\"message\":\"Invalid request\"}}");

        GeminiHttpChatModel model = buildModel(30);

        assertThatThrownBy(() -> model.generate(List.of(UserMessage.from("test"))))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("Bad request to Gemini API (HTTP 400)");
    }

    @Test
    @DisplayName("HTTP 429 — throws RuntimeException with 'rate limit' message")
    void http429Response_throwsRuntimeException() {
        registerHandler(429, "{\"error\":{\"message\":\"Quota exceeded\"}}");

        GeminiHttpChatModel model = buildModel(30);

        assertThatThrownBy(() -> model.generate(List.of(UserMessage.from("test"))))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("rate limit exceeded");
    }

    @Test
    @DisplayName("HTTP 503 — throws RuntimeException with 'temporarily unavailable' message")
    void http503Response_throwsRuntimeException() {
        registerHandler(503, "{\"error\":{\"message\":\"Service overloaded\"}}");

        GeminiHttpChatModel model = buildModel(30);

        assertThatThrownBy(() -> model.generate(List.of(UserMessage.from("test"))))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("temporarily unavailable");
    }

    // ── Timeout ───────────────────────────────────────────────────────────────

    @Test
    @DisplayName("Server delay exceeds timeout — throws RuntimeException with 'timed out' message")
    void timeoutResponse_throwsRuntimeException() {
        // Handler sleeps 3 seconds; model timeout is 1 second
        registerDelayedHandler(3_000);

        GeminiHttpChatModel model = buildModel(1);

        assertThatThrownBy(() -> model.generate(List.of(UserMessage.from("test"))))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("timed out");
    }

    // ── Empty / malformed response bodies ────────────────────────────────────

    @Test
    @DisplayName("HTTP 200 with empty candidates array — throws RuntimeException")
    void emptyCandidates_throwsRuntimeException() {
        registerHandler(200, "{\"candidates\":[]}");

        GeminiHttpChatModel model = buildModel(30);

        assertThatThrownBy(() -> model.generate(List.of(UserMessage.from("test"))))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("no candidates");
    }

    @Test
    @DisplayName("HTTP 200 with candidate having empty parts array — throws RuntimeException")
    void emptyResponseText_throwsRuntimeException() {
        String geminiJson = """
                {
                  "candidates": [
                    {
                      "content": {"parts": []},
                      "finishReason": "STOP"
                    }
                  ]
                }
                """;
        registerHandler(200, geminiJson);

        GeminiHttpChatModel model = buildModel(30);

        assertThatThrownBy(() -> model.generate(List.of(UserMessage.from("test"))))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("no content parts");
    }

    // ── Safety block ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("Gemini safety block (finishReason=SAFETY) — throws RuntimeException with 'safety filters' message")
    void safetyBlockedResponse_throwsRuntimeException() {
        String geminiJson = """
                {
                  "candidates": [
                    {
                      "content": {"parts": []},
                      "finishReason": "SAFETY"
                    }
                  ]
                }
                """;
        registerHandler(200, geminiJson);

        GeminiHttpChatModel model = buildModel(30);

        assertThatThrownBy(() -> model.generate(List.of(UserMessage.from("harmful question"))))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("safety filters");
    }
}
