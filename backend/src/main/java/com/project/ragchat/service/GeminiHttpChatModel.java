package com.project.ragchat.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.output.Response;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/**
 * Custom {@link ChatLanguageModel} implementation for Google Gemini using Java 21's
 * built-in {@link HttpClient}.
 *
 * <p>Motivation: LangChain4j 0.35.0's {@code GoogleAiGeminiChatModel} creates its own
 * {@code OkHttpClient} with a hardcoded 10-second {@code readTimeout} and does not
 * expose a way to override it. This implementation uses Java 21's {@link HttpClient}
 * with a fully configurable per-request timeout (default 90 s) and a 15-second
 * connection timeout, eliminating the spurious timeouts seen with long Gemini responses.
 *
 * <p>Security notes:
 * <ul>
 *   <li>The API key is never logged — not even partially.</li>
 *   <li>The API key is sent in the {@code x-goog-api-key} header over HTTPS only.</li>
 *   <li>All error messages are sanitized before being thrown; no secrets are included.</li>
 * </ul>
 */
@Slf4j
public class GeminiHttpChatModel implements ChatLanguageModel {

    private static final String DEFAULT_BASE_URL =
            "https://generativelanguage.googleapis.com/v1beta/models";

    private final String apiKey;
    private final String modelName;
    private final double temperature;
    private final int maxOutputTokens;
    private final int timeoutSeconds;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String baseUrl;

    /**
     * Production constructor – uses the Google Gemini REST endpoint.
     *
     * @param apiKey          Gemini API key (never logged)
     * @param modelName       Gemini model identifier (e.g. {@code gemini-3.5-flash-lite})
     * @param temperature     Sampling temperature (0.0–1.0)
     * @param maxOutputTokens Maximum number of tokens in the generated response
     * @param timeoutSeconds  Per-request timeout in seconds (recommended: 90)
     * @param objectMapper    Shared Jackson {@link ObjectMapper} instance
     */
    public GeminiHttpChatModel(String apiKey,
                               String modelName,
                               double temperature,
                               int maxOutputTokens,
                               int timeoutSeconds,
                               ObjectMapper objectMapper) {
        this(apiKey, modelName, temperature, maxOutputTokens, timeoutSeconds,
                objectMapper, DEFAULT_BASE_URL);
    }

    /**
     * Full constructor – also accepts a custom {@code baseUrl} for unit testing
     * (e.g. {@code http://localhost:PORT}).
     */
    public GeminiHttpChatModel(String apiKey,
                               String modelName,
                               double temperature,
                               int maxOutputTokens,
                               int timeoutSeconds,
                               ObjectMapper objectMapper,
                               String baseUrl) {
        this.apiKey = apiKey;
        this.modelName = modelName;
        this.temperature = temperature;
        this.maxOutputTokens = maxOutputTokens;
        this.timeoutSeconds = timeoutSeconds;
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    // ── ChatLanguageModel interface ───────────────────────────────────────────

    /**
     * The only abstract method in {@code ChatLanguageModel} (LangChain4j 0.35.0).
     *
     * <p>Builds a combined prompt from all chat messages, sends it to the Gemini
     * REST endpoint, and returns the generated text wrapped in a {@link Response}.
     *
     * @param messages list of chat messages (at least one expected)
     * @return {@link Response} containing the generated {@link AiMessage}
     * @throws RuntimeException on HTTP errors, timeouts, or empty/blocked responses
     */
    @Override
    public Response<AiMessage> generate(List<ChatMessage> messages) {
        String combinedPrompt = buildPrompt(messages);
        String generatedText = callGeminiApi(combinedPrompt);
        return Response.from(AiMessage.from(generatedText));
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    /**
     * Concatenates all chat messages into a single prompt string.
     * Each message is separated by a newline so context is preserved.
     */
    private String buildPrompt(List<ChatMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            throw new RuntimeException("GeminiHttpChatModel: message list must not be empty.");
        }
        StringBuilder sb = new StringBuilder();
        for (ChatMessage msg : messages) {
            if (sb.length() > 0) {
                sb.append("\n");
            }
            sb.append(msg.text());
        }
        return sb.toString();
    }

    /**
     * Sends the prompt to the Gemini {@code generateContent} REST endpoint.
     *
     * @param prompt the full text prompt
     * @return generated answer text
     * @throws RuntimeException on any network, timeout, or API-level error
     */
    private String callGeminiApi(String prompt) {
        String endpoint = baseUrl + "/" + modelName + ":generateContent";

        // Build request JSON
        String requestBody;
        try {
            ObjectNode root = objectMapper.createObjectNode();
            ArrayNode contents = root.putArray("contents");
            ObjectNode content = contents.addObject();
            ArrayNode parts = content.putArray("parts");
            parts.addObject().put("text", prompt);

            ObjectNode generationConfig = root.putObject("generationConfig");
            generationConfig.put("temperature", temperature);
            generationConfig.put("maxOutputTokens", maxOutputTokens);

            requestBody = objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new RuntimeException("GeminiHttpChatModel: failed to serialize request body.", e);
        }

        // Build HTTP request (API key in header, never in URL or logs)
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .build();
        } catch (Exception e) {
            throw new RuntimeException("GeminiHttpChatModel: failed to build HTTP request.", e);
        }

        // Send and handle response
        HttpResponse<String> httpResponse;
        try {
            log.debug("Sending request to Gemini model '{}'...", modelName);
            httpResponse = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (java.net.http.HttpTimeoutException e) {
            log.error("Gemini request timed out after {} seconds (model: {}).", timeoutSeconds, modelName);
            throw new RuntimeException(
                    "Gemini API request timed out after " + timeoutSeconds + " seconds.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Gemini API request was interrupted (model: {}).", modelName);
            throw new RuntimeException("Gemini API request was interrupted.", e);
        } catch (Exception e) {
            log.error("Gemini HTTP request failed: {}", e.getMessage());
            throw new RuntimeException("Gemini API request failed: " + e.getMessage(), e);
        }

        int statusCode = httpResponse.statusCode();
        String responseBody = httpResponse.body();

        if (statusCode != 200) {
            handleHttpError(statusCode);
        }

        return parseSuccessResponse(responseBody);
    }

    /**
     * Throws a sanitized {@link RuntimeException} for non-200 HTTP status codes.
     * Response bodies, headers, and credentials are never logged.
     */
    private void handleHttpError(int statusCode) {
        log.warn("Gemini API returned error HTTP status {}.", statusCode);
        String message = switch (statusCode) {
            case 400 -> "Bad request to Gemini API (HTTP 400). Check model name and request format.";
            case 401 -> "Gemini API authentication failed (HTTP 401). Check the API key configuration.";
            case 403 -> "Gemini API authorization failed (HTTP 403). The API key may lack access to this model.";
            case 404 -> "Gemini model not found (HTTP 404). The model '" + modelName + "' may not be available on this API key.";
            case 429 -> "Gemini API rate limit exceeded (HTTP 429). Please try again later.";
            case 500 -> "Gemini API internal server error (HTTP 500). Please try again later.";
            case 503 -> "Gemini service temporarily unavailable (HTTP 503). Please try again in a few minutes.";
            default  -> "Gemini API returned unexpected HTTP status " + statusCode + ".";
        };
        throw new RuntimeException(message);
    }

    /**
     * Parses the Gemini {@code generateContent} response JSON and extracts the
     * generated text from {@code candidates[0].content.parts[0].text}.
     *
     * <p>Handles:
     * <ul>
     *   <li>Empty {@code candidates} array</li>
     *   <li>Safety-blocked responses ({@code finishReason == "SAFETY"})</li>
     *   <li>Missing or empty {@code parts} / {@code text}</li>
     * </ul>
     */
    private String parseSuccessResponse(String responseBody) {
        JsonNode root;
        try {
            root = objectMapper.readTree(responseBody);
        } catch (Exception e) {
            throw new RuntimeException("Gemini API: failed to parse response JSON.", e);
        }

        JsonNode candidates = root.path("candidates");
        if (!candidates.isArray() || candidates.isEmpty()) {
            log.error("Gemini API returned an empty candidates array.");
            throw new RuntimeException(
                    "Gemini API returned no candidates. The request may have been blocked or the model returned an empty response.");
        }

        JsonNode firstCandidate = candidates.get(0);

        // Check for safety block
        String finishReason = firstCandidate.path("finishReason").asText("");
        if ("SAFETY".equalsIgnoreCase(finishReason)) {
            log.warn("Gemini response was blocked by safety filters (finishReason=SAFETY).");
            throw new RuntimeException(
                    "Gemini API blocked the response due to safety filters. Please rephrase your question.");
        }

        JsonNode parts = firstCandidate.path("content").path("parts");
        if (!parts.isArray() || parts.isEmpty()) {
            log.error("Gemini API returned a candidate with no content parts.");
            throw new RuntimeException(
                    "Gemini API returned a candidate with no content parts.");
        }

        String text = parts.get(0).path("text").asText("").trim();
        if (text.isEmpty()) {
            log.error("Gemini API returned an empty text in the response parts.");
            throw new RuntimeException(
                    "Gemini API returned an empty response text.");
        }

        log.debug("Gemini response parsed successfully ({} chars).", text.length());
        return text;
    }
}
