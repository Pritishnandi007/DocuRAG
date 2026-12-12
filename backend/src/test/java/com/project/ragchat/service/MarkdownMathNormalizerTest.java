package com.project.ragchat.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MarkdownMathNormalizerTest {

    private MarkdownMathNormalizer normalizer;

    @BeforeEach
    void setUp() {
        normalizer = new MarkdownMathNormalizer();
    }

    @Test
    @DisplayName("Null, blank, and ordinary prose are returned safely without exceptions")
    void normalizeAssistantAnswer_nullBlankAndOrdinaryProse_handledSafely() {
        assertThat(normalizer.normalizeAssistantAnswer(null)).isNull();
        assertThat(normalizer.normalizeAssistantAnswer("")).isEmpty();
        assertThat(normalizer.normalizeAssistantAnswer("   \n\t  ")).isEqualTo("   \n\t  ");

        String prose = "The sensor costs $5 and the cable costs $10. Bandwidth is explained in Unit 2.";
        assertThat(normalizer.normalizeAssistantAnswer(prose)).isEqualTo(prose);
    }

    @Test
    @DisplayName("Backtick and tilde fenced math blocks normalize to multiline $$...$$ while preserving code and full TeX")
    void normalizeAssistantAnswer_fencedMathAndCodeProtection_behavesIdentically() {
        String input =
                "Note on syntax ``` in prose.\n" +
                "```math\n" +
                "  β=75/15=5\n" +
                "```\n" +
                "~~~math\n" +
                "BW=2(75+15)=2(90)=180\u2009kHz\n" +
                "~~~\n" +
                "> ```latex\n" +
                "> f_c + f_m\n" +
                "> ```\n" +
                "````math\n" +
                "$$m = A_m/A_c$$\n" +
                "````\n" +
                "````markdown\n" +
                "```math\n" +
                "kept = 1\n" +
                "```\n" +
                "````\n" +
                "```java\n" +
                "String price = \"$5\";\n" +
                "```\n" +
                "```tex\n" +
                "\\documentclass{article}\n" +
                "\\begin{document}\n" +
                "Hello\n" +
                "\\end{document}\n" +
                "```\n" +
                "```math\n" +
                "unclosed_tail";

        String output = normalizer.normalizeAssistantAnswer(input);

        assertThat(output).contains("Note on syntax ``` in prose.");
        assertThat(output).contains("$$\nβ=75/15=5\n$$");
        assertThat(output).contains("$$\nBW=2(75+15)=2(90)=180\u2009kHz\n$$");
        assertThat(output).contains("$$\nf_c + f_m\n$$");
        assertThat(output).contains("$$\nm = A_m/A_c\n$$");
        assertThat(output).doesNotContain("$$\n$$");
        assertThat(output).doesNotContain("`\n\n$$");
        assertThat(output).contains("````markdown\n```math\nkept = 1\n```\n````");
        assertThat(output).contains("```java\nString price = \"$5\";\n```");
        assertThat(output).contains("\\documentclass{article}");
        assertThat(output).contains("```math\nunclosed_tail");
        assertThat(normalizer.normalizeAssistantAnswer(output)).isEqualTo(output);
    }

    @Test
    @DisplayName("AM/FM inline backtick expressions convert to $...$ while config, identifiers, dates, and URLs stay code")
    void normalizeAssistantAnswer_inlineBacktickMathVsCodeSafeguards() {
        String input =
                "AM/FM: `BW=2fm`, `BW = 2f_m`, `m = A_m/A_c`, `fc + fm`, `f_c - f_m`, " +
                "`\u2206f = 75 kHz`, `β = \u2206f/f_m`, `P_t = P_c(1 + m^2/2)`, `s(t) = A_c cos(2πf_c t)`. " +
                "Code/config: `chunk_size=500`, `user_id = 1`, `API_KEY=value`, `gemini-2.0-flash`, " +
                "`top-k=5`, `2024-11-26`, `$HOME`, `x = 5`, `getUser(id)`, `/api/chat`, " +
                "`https://example.com/a=b`, `RagService.java`.";

        String expected =
                "AM/FM: $BW=2fm$, $BW = 2f_m$, $m = A_m/A_c$, $fc + fm$, $f_c - f_m$, " +
                "$\u2206f = 75 kHz$, $β = \u2206f/f_m$, $P_t = P_c(1 + m^2/2)$, $s(t) = A_c cos(2πf_c t)$. " +
                "Code/config: `chunk_size=500`, `user_id = 1`, `API_KEY=value`, `gemini-2.0-flash`, " +
                "`top-k=5`, `2024-11-26`, `$HOME`, `x = 5`, `getUser(id)`, `/api/chat`, " +
                "`https://example.com/a=b`, `RagService.java`.";

        String output = normalizer.normalizeAssistantAnswer(input);
        assertThat(output).isEqualTo(expected);
        assertThat(normalizer.normalizeAssistantAnswer(output)).isEqualTo(expected);
    }

    @Test
    @DisplayName("Citations, trailing punctuation, lone display math, and malformed delimiters do not cross-pair")
    void normalizeAssistantAnswer_citationsPunctuationAndMalformedDelimiters() {
        String input =
                "$$BW = 2f_m\n" +
                "Sidebands are at $f_c$. [Document: Analog.pdf | Chunk #4]\n\n" +
                "$$β=75/15=5$$ [Document: Analog.pdf | Chunk #7].\n" +
                "Inline: $BW = 2f_m [Document: Analog.pdf | Chunk #4].$\n" +
                "Space padded: $ BW = 2f_m $. Next `fc + fm` and $x[n] = a[n]$.";

        String output = normalizer.normalizeAssistantAnswer(input);

        assertThat(output).contains("Sidebands are at $f_c$. [Document: Analog.pdf | Chunk #4]");
        assertThat(output).contains("$$\nβ=75/15=5\n$$\n[Document: Analog.pdf | Chunk #7].");
        assertThat(output).contains("Inline: $BW = 2f_m$ [Document: Analog.pdf | Chunk #4].");
        assertThat(output).contains("Space padded: $ BW = 2f_m $. Next $fc + fm$ and $x[n] = a[n]$.");
        assertThat(normalizer.normalizeAssistantAnswer(output)).isEqualTo(output);
    }
}
