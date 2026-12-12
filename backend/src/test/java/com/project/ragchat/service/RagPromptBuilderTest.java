package com.project.ragchat.service;

import com.project.ragchat.dto.response.SourceCitation;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

class RagPromptBuilderTest {

    private RagPromptBuilder builder;

    @BeforeEach
    void setUp() {
        builder = new RagPromptBuilder();
    }

    @Test
    @DisplayName("Prompt preserves exact five sections, citation separation, general-knowledge heading, and trailing reminder order")
    void build_preservesExactPromptSectionsAndOrder() {
        RagPromptBuilder.BuiltPrompt built = builder.build(List.of(), "What is Carson's rule?");
        String prompt = built.promptText();

        int s1 = prompt.indexOf("1. DOCUMENT-FIRST GROUND TRUTH:");
        int s2 = prompt.indexOf("2. GENERAL KNOWLEDGE SUPPLEMENTATION:");
        int s3 = prompt.indexOf("3. ZERO RELEVANT RETRIEVED CHUNKS:");
        int s4 = prompt.indexOf("4. CITATION INTEGRITY & FACTUALITY:");
        int s5 = prompt.indexOf("5. MATHEMATICAL FORMULA & EQUATION FORMATTING:");
        int ctx = prompt.indexOf("Context from uploaded documents:");
        int q = prompt.indexOf("User Question: What is Carson's rule?");
        int rem = prompt.indexOf("Mathematical formatting requirement:");
        int ans = prompt.indexOf("Answer:");

        assertThat(s1).isGreaterThanOrEqualTo(0);
        assertThat(s2).isGreaterThan(s1);
        assertThat(s3).isGreaterThan(s2);
        assertThat(s4).isGreaterThan(s3);
        assertThat(s5).isGreaterThan(s4);
        assertThat(ctx).isGreaterThan(s5);
        assertThat(q).isGreaterThan(ctx);
        assertThat(rem).isGreaterThan(q);
        assertThat(ans).isGreaterThan(rem);

        assertThat(prompt).contains("CITATION SEPARATION RULE:");
        assertThat(prompt).contains("### Additional Explanation (General Knowledge — Not directly available in your uploaded documents)");
        assertThat(prompt).contains("$\\beta = \\frac{\\Delta f}{f_m}$ [Document: Analog_Communication_Important_Topics.pdf | Chunk #7]");
    }

    @Test
    @DisplayName("Multiple documents and chunks preserve order, citation fields, relevance score, and formatting")
    void build_multipleDocumentsAndChunks_preservesOrderAndCitations() {
        UUID doc1 = UUID.randomUUID();
        UUID doc2 = UUID.randomUUID();

        EmbeddingMatch<TextSegment> match1 = new EmbeddingMatch<>(
                0.91, "m1", new Embedding(new float[384]),
                TextSegment.from("Chunk zero content", Metadata.from(Map.of(
                        "documentId", doc1.toString(),
                        "filename", "DocOne.pdf",
                        "chunkIndex", 0
                )))
        );
        EmbeddingMatch<TextSegment> match2 = new EmbeddingMatch<>(
                0.84, "m2", new Embedding(new float[384]),
                TextSegment.from("Chunk seven content", Metadata.from(Map.of(
                        "documentId", doc2.toString(),
                        "filename", "DocTwo.pdf",
                        "chunkIndex", 7
                )))
        );

        RagPromptBuilder.BuiltPrompt built = builder.build(List.of(match1, match2), "Compare both");

        assertThat(built.citations()).hasSize(2);
        SourceCitation c1 = built.citations().get(0);
        assertThat(c1.getDocumentId()).isEqualTo(doc1);
        assertThat(c1.getFilename()).isEqualTo("DocOne.pdf");
        assertThat(c1.getChunkIndex()).isEqualTo(0);
        assertThat(c1.getExcerpt()).isEqualTo("Chunk zero content");
        assertThat(c1.getRelevanceScore()).isEqualTo(0.91);

        SourceCitation c2 = built.citations().get(1);
        assertThat(c2.getDocumentId()).isEqualTo(doc2);
        assertThat(c2.getFilename()).isEqualTo("DocTwo.pdf");
        assertThat(c2.getChunkIndex()).isEqualTo(7);
        assertThat(c2.getExcerpt()).isEqualTo("Chunk seven content");
        assertThat(c2.getRelevanceScore()).isEqualTo(0.84);

        String expectedContext =
                "[Document: DocOne.pdf | Chunk #0]\nChunk zero content\n\n" +
                "[Document: DocTwo.pdf | Chunk #7]\nChunk seven content\n\n";
        assertThat(builder.formatContext(List.of(match1, match2))).isEqualTo(expectedContext);
        assertThat(built.promptText()).contains(expectedContext);
    }

    @Test
    @DisplayName("Missing metadata falls back to Unknown filename, chunkIndex 0, and null documentId")
    void build_missingMetadata_usesSafeFallbacks() {
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(
                0.75, "m-missing", new Embedding(new float[384]),
                TextSegment.from("Orphan metadata text", Metadata.from(Map.of()))
        );

        RagPromptBuilder.BuiltPrompt built = builder.build(List.of(match), "Explain");

        assertThat(built.citations()).hasSize(1);
        SourceCitation citation = built.citations().get(0);
        assertThat(citation.getDocumentId()).isNull();
        assertThat(citation.getFilename()).isNull();
        assertThat(citation.getChunkIndex()).isNull();
        assertThat(citation.getExcerpt()).isEqualTo("Orphan metadata text");
        assertThat(citation.getRelevanceScore()).isEqualTo(0.75);

        assertThat(builder.formatContext(List.of(match)))
                .isEqualTo("[Document: Unknown | Chunk #0]\nOrphan metadata text\n\n");
    }

    @Test
    @DisplayName("Empty and null match lists produce exact fallback text and empty citations")
    void build_emptyAndNullMatches_usesFallback() {
        assertThat(builder.formatContext(null)).isEqualTo(RagPromptBuilder.NO_CONTEXT_FALLBACK);
        assertThat(builder.formatContext(Collections.emptyList())).isEqualTo(RagPromptBuilder.NO_CONTEXT_FALLBACK);

        RagPromptBuilder.BuiltPrompt emptyBuilt = builder.build(Collections.emptyList(), "Question?");
        RagPromptBuilder.BuiltPrompt nullBuilt = builder.build(null, "Question?");

        assertThat(emptyBuilt.citations()).isEmpty();
        assertThat(nullBuilt.citations()).isEmpty();
        assertThat(emptyBuilt.promptText()).contains(RagPromptBuilder.NO_CONTEXT_FALLBACK);
        assertThat(nullBuilt.promptText()).isEqualTo(emptyBuilt.promptText());
    }

    @Test
    @DisplayName("Multiline content, $, LaTeX, and {{...}} braces plus null/blank questions are handled safely")
    void build_specialCharactersBracesAndNullBlankQuestions_handledSafely() {
        String specialChunk = "Line 1: $BW = 2(f_m)$\nLine 2: \\frac{\\Delta f}{f_m}\nLine 3: {{template_like}} & $100";
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(
                0.88, "m-special", new Embedding(new float[384]),
                TextSegment.from(specialChunk, Metadata.from(Map.of(
                        "documentId", UUID.randomUUID().toString(),
                        "filename", "Special.pdf",
                        "chunkIndex", 3
                )))
        );

        RagPromptBuilder.BuiltPrompt built = builder.build(List.of(match), "Explain {{x}} and $y$?");
        assertThat(built.promptText()).contains(specialChunk);
        assertThat(built.promptText()).contains("User Question: Explain {{x}} and $y$?");

        RagPromptBuilder.BuiltPrompt nullQuestion = builder.build(List.of(match), null);
        RagPromptBuilder.BuiltPrompt blankQuestion = builder.build(List.of(match), "   ");
        assertThat(nullQuestion.promptText()).contains("User Question: \n");
        assertThat(blankQuestion.promptText()).contains("User Question:    \n");
    }

    @Test
    @DisplayName("Character-for-character equality between build() and buildPromptText(formatContext(), question)")
    void build_characterForCharacterEquality_withDirectFormatAndTemplateApplication() {
        UUID docId = UUID.randomUUID();
        EmbeddingMatch<TextSegment> match = new EmbeddingMatch<>(
                0.93, "m-exact", new Embedding(new float[384]),
                TextSegment.from("FM modulation index \\beta = \\Delta f / f_m", Metadata.from(Map.of(
                        "documentId", docId.toString(),
                        "filename", "Analog.pdf",
                        "chunkIndex", 7
                )))
        );

        String legacyFormattedContext = String.format("[Document: %s | Chunk #%d]\n%s\n\n",
                "Analog.pdf", 7, "FM modulation index \\beta = \\Delta f / f_m");
        assertThat(builder.formatContext(List.of(match))).isEqualTo(legacyFormattedContext);

        String expectedPrompt = builder.buildPromptText(legacyFormattedContext, "State FM modulation index");
        RagPromptBuilder.BuiltPrompt actual = builder.build(List.of(match), "State FM modulation index");
        assertThat(actual.promptText()).isEqualTo(expectedPrompt);
        assertThat(actual.promptText()).startsWith("You are an expert AI document assistant for DocuRAG.");
        assertThat(actual.promptText().stripTrailing()).endsWith("Answer:");
    }
}
