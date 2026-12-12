package com.project.ragchat.service;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stateless normalizer for assistant-generated Markdown and KaTeX mathematical expressions.
 * Converts fenced math blocks and conservative inline backtick formulas into KaTeX
 * delimiters while protecting genuine programming code fences, preserving document
 * citations outside math delimiters, and avoiding cross-span merging.
 */
@Component
public class MarkdownMathNormalizer {

    private static final Pattern FENCED_OPEN_PATTERN = Pattern.compile(
            "^((?:>\\s*)*)[ \\t]*(`{3,}|~{3,})[ \\t]*([^\\r\\n`~]*?)[ \\t]*$"
    );

    private static final Pattern FENCED_MATH_TAG_PATTERN = Pattern.compile(
            "^(?:math|mathematics|latex|tex|katex)(?:[:.,;]|\\s+.*)?$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SINGLE_LINE_FENCED_MATH_PATTERN = Pattern.compile(
            "^((?:>\\s*)*)[ \\t]*(`{3,}|~{3,})[ \\t]*(math|mathematics|latex|tex|katex)(?:[ \\t]+|(?=\\\\))(.*?)\\2[ \\t]*$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern FULL_TEX_DOCUMENT_PATTERN = Pattern.compile(
            "\\\\(?:documentclass|begin\\{document\\}|end\\{document\\}|usepackage)\\b"
    );

    private static final Pattern TRAPPED_CITATION_SUFFIX_PATTERN = Pattern.compile(
            "(?s)^(.*?)\\s*(\\[Document:[^\\n\\]]+?\\s*\\|\\s*Chunk\\s*#\\d+\\])\\s*([.,;:!?])?\\s*$"
    );

    private static final Pattern LONE_SINGLE_LINE_DISPLAY_MATH_PATTERN = Pattern.compile(
            "(?m)^[ \\t]*\\$\\$([^$\\r\\n]+?)\\$\\$(?:[ \\t]*(\\[Document:[^\\n\\]]+?\\s*\\|\\s*Chunk\\s*#\\d+\\])([.,;:!?])?)?[ \\t]*$"
    );

    private static final Pattern INLINE_BACKTICK_PATTERN = Pattern.compile(
            "(?<!`)`([^`\\r\\n]+?)`(?!`)"
    );

    private static final Pattern GREEK_LETTER_PATTERN = Pattern.compile("[\\u0370-\\u03FF\\u2206]");
    private static final Pattern LATEX_COMMAND_PATTERN = Pattern.compile("\\\\[a-zA-Z]+");
    private static final Pattern MATH_OPERATOR_PATTERN = Pattern.compile("[+\\-*/×·÷±≤≥≈]");
    private static final Pattern FILE_EXTENSION_PATTERN = Pattern.compile("\\.[a-zA-Z]{2,5}\\b");
    private static final Pattern CAMEL_CASE_PATTERN = Pattern.compile("\\b[a-z]+[A-Z][a-zA-Z0-9]*\\b");
    private static final Pattern SI_UNIT_PATTERN = Pattern.compile("^(?:[munpfkMG]?Hz|[munpfkMG]?[VAWFHCJ]|dBm?|pH)$");
    private static final Pattern SNAKE_CASE_IDENTIFIER_PATTERN = Pattern.compile("\\b[a-zA-Z]{2,}_[a-zA-Z0-9_]{2,}\\b");
    private static final Pattern MATH_SUBSCRIPT_PATTERN = Pattern.compile("\\b[A-Za-z]_[A-Za-z0-9]+\\b");
    private static final Pattern IMPLICIT_MULT_PATTERN = Pattern.compile("\\b\\d+[A-Za-z](?:[A-Za-z0-9_]*\\b)?");
    private static final Pattern SI_VALUE_PATTERN = Pattern.compile("\\b\\d+(?:\\.\\d+)?\\s*(?:[munpfkMG]?Hz|[munpfkMG]?[VAWFHCJ]|dBm?)\\b");
    private static final Pattern SYMBOLIC_BINARY_MATH_PATTERN = Pattern.compile("^[A-Za-z0-9_()\\s]+[ \\t][+\\-*/×·÷][ \\t][A-Za-z0-9_()\\s]+$");
    private static final Pattern HYPHEN_JOINED_WORD_PATTERN = Pattern.compile("[A-Za-z]{2,}-[A-Za-z0-9]");
    private static final Pattern ISO_DATE_PATTERN = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern FUNCTION_CALL_PATTERN = Pattern.compile("\\b([a-zA-Z_][a-zA-Z0-9_]{1,})\\s*\\(");
    private static final Set<String> MATH_FUNCTION_NAMES = Set.of(
            "sin", "cos", "tan", "cot", "sec", "csc",
            "sinh", "cosh", "tanh", "arcsin", "arccos", "arctan",
            "log", "ln", "exp", "sqrt", "abs", "lim", "max", "min", "sinc", "rect"
    );
    private static final Pattern CODE_KEYWORD_PATTERN = Pattern.compile(
            "(?i)\\b(?:return|def|function|class|import|select|from|where|npm|git|mvn|java|python|const|let|var|public|private|void|null|true|false)\\b"
    );

    /**
     * Unified normalizer for assistant answers:
     * 1. Protects genuine programming-code fences (and full-document TeX fences).
     * 2. Converts fenced math/latex/tex/katex code blocks into KaTeX display math ($$...$$).
     * 3. Pairs display and inline math spans left-to-right and extracts trapped document citations.
     * 4. Normalizes lone single-line display-math lines (with optional trailing citation) to multiline $$...$$.
     * 5. Converts conservative inline backtick math expressions into $...$ outside existing math spans.
     * 6. Restores protected programming-code fences untouched.
     *
     * @param text raw generated or stored assistant message content
     * @return cleaned, KaTeX-compliant text
     */
    public String normalizeAssistantAnswer(String text) {
        if (text == null || text.isBlank()) {
            return text;
        }

        // 1. Protect genuine code fences (and full-document TeX fences)
        String tokenPrefix = "__DOCURAG_CODE_FENCE_";
        while (text.contains(tokenPrefix)) {
            tokenPrefix += "_";
        }
        List<String> protectedBlocks = new ArrayList<>();
        text = protectGenuineCodeFences(text, tokenPrefix, protectedBlocks);

        // 2. Normalize fenced math blocks to $$ ... $$
        text = normalizeFencedMathBlocks(text);

        // 3. Pair math spans left-to-right and extract citations trapped inside math delimiters
        text = extractTrappedCitations(text);

        // 4. Normalize lone single-line display-math lines (with optional trailing citation)
        text = normalizeLoneSingleLineDisplayMath(text);

        // 5. Normalize inline backtick math outside existing $...$ / $$...$$ spans
        text = normalizeInlineBacktickMath(text);

        // 6. Restore protected code fences
        for (int i = 0; i < protectedBlocks.size(); i++) {
            text = text.replace(tokenPrefix + i + "__", protectedBlocks.get(i));
        }

        return text;
    }

    private String protectGenuineCodeFences(String text, String tokenPrefix, List<String> protectedBlocks) {
        if (!text.contains("```") && !text.contains("~~~")) {
            return text;
        }
        return processFencesLineByLine(text, true, tokenPrefix, protectedBlocks);
    }

    /**
     * Normalizes any improperly generated fenced math blocks (```math, ```latex, ```tex, ```katex, ~~~math, etc.)
     * into standard KaTeX display math blocks ($$ ... $$).
     */
    private String normalizeFencedMathBlocks(String text) {
        if (text == null || text.isBlank() || (!text.contains("```") && !text.contains("~~~"))) {
            return text;
        }
        return processFencesLineByLine(text, false, null, null);
    }

    private String processFencesLineByLine(String text, boolean protectMode,
                                           String tokenPrefix, List<String> protectedBlocks) {
        List<String> lines = splitLinesPreservingNewlines(text);
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        while (i < lines.size()) {
            String fullLine = lines.get(i);
            String lineNoNl = stripTrailingNewline(fullLine);
            String lineNl = fullLine.substring(lineNoNl.length());

            Matcher singleMath = SINGLE_LINE_FENCED_MATH_PATTERN.matcher(lineNoNl);
            if (singleMath.matches()) {
                String body = singleMath.group(4) != null ? singleMath.group(4).trim() : "";
                String tag = singleMath.group(3) != null ? singleMath.group(3).trim().toLowerCase(Locale.ROOT) : "";
                boolean isFullTex = ("tex".equals(tag) || "latex".equals(tag))
                        && FULL_TEX_DOCUMENT_PATTERN.matcher(body).find();
                if (protectMode) {
                    if (isFullTex) {
                        String placeholder = tokenPrefix + protectedBlocks.size() + "__";
                        protectedBlocks.add(lineNoNl);
                        out.append(placeholder).append(lineNl);
                    } else {
                        out.append(fullLine);
                    }
                } else if (!isFullTex) {
                    String cleaned = stripOuterMathDelimiters(body);
                    out.append(cleaned.isEmpty() ? "" : "\n\n$$\n" + cleaned + "\n$$\n\n");
                } else {
                    out.append(fullLine);
                }
                i++;
                continue;
            }

            Matcher openMatcher = FENCED_OPEN_PATTERN.matcher(lineNoNl);
            if (openMatcher.matches()) {
                String quotePrefix = openMatcher.group(1);
                String fenceMarker = openMatcher.group(2);
                char fenceChar = fenceMarker.charAt(0);
                int fenceLen = fenceMarker.length();
                String rawTag = openMatcher.group(3) != null ? openMatcher.group(3).trim() : "";

                int closeIdx = findClosingFenceLine(lines, i + 1, quotePrefix, fenceChar, fenceLen);
                if (closeIdx != -1) {
                    StringBuilder innerBuilder = new StringBuilder();
                    for (int k = i + 1; k < closeIdx; k++) {
                        String innerLine = stripBlockquotePrefix(stripTrailingNewline(lines.get(k)), quotePrefix);
                        innerBuilder.append(innerLine);
                        if (k < closeIdx - 1) {
                            innerBuilder.append('\n');
                        }
                    }
                    String innerBody = innerBuilder.toString();
                    boolean isMathTag = isMathFenceTag(rawTag);
                    String normalizedTag = extractBaseFenceTag(rawTag);
                    boolean isFullTex = ("tex".equals(normalizedTag) || "latex".equals(normalizedTag))
                            && FULL_TEX_DOCUMENT_PATTERN.matcher(innerBody).find();

                    StringBuilder rawBlock = new StringBuilder();
                    for (int k = i; k <= closeIdx; k++) {
                        if (k < closeIdx) {
                            rawBlock.append(lines.get(k));
                        } else {
                            rawBlock.append(stripTrailingNewline(lines.get(k)));
                        }
                    }
                    String closeNl = lines.get(closeIdx).substring(stripTrailingNewline(lines.get(closeIdx)).length());

                    if (protectMode) {
                        if (!isMathTag || isFullTex) {
                            String placeholder = tokenPrefix + protectedBlocks.size() + "__";
                            protectedBlocks.add(rawBlock.toString());
                            out.append(placeholder).append(closeNl);
                        } else {
                            out.append(rawBlock).append(closeNl);
                        }
                    } else if (isMathTag && !isFullTex) {
                        String cleaned = stripOuterMathDelimiters(innerBody.trim());
                        out.append(cleaned.isEmpty() ? "" : "\n\n$$\n" + cleaned + "\n$$\n\n");
                    } else {
                        out.append(rawBlock).append(closeNl);
                    }
                    i = closeIdx + 1;
                    continue;
                }
            }

            out.append(fullLine);
            i++;
        }
        return out.toString();
    }

    private List<String> splitLinesPreservingNewlines(String text) {
        List<String> lines = new ArrayList<>();
        int pos = 0;
        int len = text.length();
        while (pos < len) {
            int nl = text.indexOf('\n', pos);
            if (nl == -1) {
                lines.add(text.substring(pos));
                break;
            }
            lines.add(text.substring(pos, nl + 1));
            pos = nl + 1;
        }
        return lines;
    }

    private String stripTrailingNewline(String line) {
        int end = line.length();
        if (end > 0 && line.charAt(end - 1) == '\n') {
            end--;
            if (end > 0 && line.charAt(end - 1) == '\r') {
                end--;
            }
        }
        return line.substring(0, end);
    }

    private int findClosingFenceLine(List<String> lines, int startIdx, String quotePrefix, char fenceChar, int minLen) {
        for (int k = startIdx; k < lines.size(); k++) {
            String candidate = stripBlockquotePrefix(stripTrailingNewline(lines.get(k)), quotePrefix).trim();
            if (candidate.length() >= minLen && isAllChar(candidate, fenceChar)) {
                return k;
            }
        }
        return -1;
    }

    private boolean isAllChar(String s, char c) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) != c) {
                return false;
            }
        }
        return !s.isEmpty();
    }

    private String stripBlockquotePrefix(String line, String quotePrefix) {
        if (quotePrefix == null || quotePrefix.isEmpty()) {
            return line;
        }
        int depth = 0;
        for (int i = 0; i < quotePrefix.length(); i++) {
            if (quotePrefix.charAt(i) == '>') {
                depth++;
            }
        }
        int idx = 0;
        for (int d = 0; d < depth && idx < line.length(); d++) {
            while (idx < line.length() && (line.charAt(idx) == ' ' || line.charAt(idx) == '\t')) {
                idx++;
            }
            if (idx < line.length() && line.charAt(idx) == '>') {
                idx++;
                if (idx < line.length() && line.charAt(idx) == ' ') {
                    idx++;
                }
            } else {
                break;
            }
        }
        return line.substring(idx);
    }

    private boolean isMathFenceTag(String rawTag) {
        return rawTag != null && FENCED_MATH_TAG_PATTERN.matcher(rawTag).matches();
    }

    private String extractBaseFenceTag(String rawTag) {
        if (rawTag == null || rawTag.isEmpty()) {
            return "";
        }
        int end = 0;
        while (end < rawTag.length() && Character.isLetter(rawTag.charAt(end))) {
            end++;
        }
        return rawTag.substring(0, end).toLowerCase(Locale.ROOT);
    }

    private String stripOuterMathDelimiters(String math) {
        String s = math.trim();
        if (s.startsWith("$$") && s.endsWith("$$") && s.length() >= 4) {
            String inner = s.substring(2, s.length() - 2).trim();
            if (!inner.contains("$$")) {
                return inner;
            }
        } else if (s.startsWith("$") && s.endsWith("$") && !s.startsWith("$$") && s.length() >= 2) {
            String inner = s.substring(1, s.length() - 1).trim();
            if (!hasUnescapedDollar(inner)) {
                return inner;
            }
        }
        return s;
    }

    private boolean hasUnescapedDollar(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\\') {
                i++;
                continue;
            }
            if (s.charAt(i) == '$') {
                return true;
            }
        }
        return false;
    }

    private record MathSpan(int start, int end, boolean display) {}

    /**
     * Deterministic left-to-right math-span scanner that never pairs an unmatched $$ across
     * blank lines or unescaped single-$ prose, and handles space-padded inline math safely.
     */
    private List<MathSpan> findMathSpans(String text) {
        List<MathSpan> spans = new ArrayList<>();
        int len = text.length();
        int i = 0;
        while (i < len) {
            char c = text.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == '$' && i + 1 < len && text.charAt(i + 1) == '$') {
                int close = findClosingDisplayMath(text, i + 2);
                if (close != -1) {
                    spans.add(new MathSpan(i, close + 2, true));
                    i = close + 2;
                } else {
                    i += 2;
                }
                continue;
            }
            if (c == '$') {
                int close = findClosingInlineMath(text, i);
                if (close != -1) {
                    spans.add(new MathSpan(i, close + 1, false));
                    i = close + 1;
                } else {
                    i++;
                }
                continue;
            }
            i++;
        }
        return spans;
    }

    private int findClosingDisplayMath(String text, int from) {
        int len = text.length();
        int j = from;
        while (j < len) {
            char ch = text.charAt(j);
            if (ch == '\\') {
                j += 2;
                continue;
            }
            if (ch == '\n') {
                int k = j + 1;
                if (k < len && text.charAt(k) == '\r') {
                    k++;
                }
                while (k < len && (text.charAt(k) == ' ' || text.charAt(k) == '\t')) {
                    k++;
                }
                if (k < len && (text.charAt(k) == '\n' || text.charAt(k) == '\r')) {
                    return -1;
                }
            }
            if (ch == '$' && j + 1 < len && text.charAt(j + 1) == '$') {
                return j;
            }
            if (ch == '$') {
                return -1;
            }
            j++;
        }
        return -1;
    }

    private int findClosingInlineMath(String text, int openIdx) {
        int len = text.length();
        if (openIdx + 1 >= len) {
            return -1;
        }
        char firstInner = text.charAt(openIdx + 1);
        if (firstInner == '\n' || firstInner == '\r') {
            return -1;
        }
        boolean spacePadded = (firstInner == ' ' || firstInner == '\t');
        int j = openIdx + 1;
        while (j < len) {
            char ch = text.charAt(j);
            if (ch == '\n' || ch == '\r') {
                return -1;
            }
            if (ch == '\\') {
                j += 2;
                continue;
            }
            if (ch == '$') {
                if (j + 1 < len && text.charAt(j + 1) == '$') {
                    return -1;
                }
                char prev = text.charAt(j - 1);
                boolean trailingSpace = (prev == ' ' || prev == '\t');
                if (spacePadded) {
                    if (trailingSpace && !text.substring(openIdx + 1, j).isBlank()) {
                        return j;
                    }
                    return -1;
                }
                if (!trailingSpace) {
                    return j;
                }
                return -1;
            }
            j++;
        }
        return -1;
    }

    /**
     * Pairs display ($$...$$) and inline ($...$) math spans strictly left-to-right and
     * extracts document citations like {@code [Document: filename | Chunk #N]} (and optional
     * trailing punctuation) from within an independently paired span.
     */
    private String extractTrappedCitations(String text) {
        if (text == null || text.isBlank() || !text.contains("[Document:")) {
            return text;
        }

        List<MathSpan> spans = findMathSpans(text);
        StringBuilder result = new StringBuilder(text.length());
        int lastEnd = 0;
        for (MathSpan span : spans) {
            if (span.start() > lastEnd) {
                result.append(text, lastEnd, span.start());
            }
            String rawSpan = text.substring(span.start(), span.end());
            if (span.display() && rawSpan.length() >= 4) {
                String inner = rawSpan.substring(2, rawSpan.length() - 2);
                Matcher citationMatcher = TRAPPED_CITATION_SUFFIX_PATTERN.matcher(inner);
                if (citationMatcher.matches()) {
                    String math = citationMatcher.group(1).trim();
                    String citation = citationMatcher.group(2).trim();
                    String punct = citationMatcher.group(3) != null ? citationMatcher.group(3) : "";
                    result.append(math.isEmpty() ? citation + punct : "$$\n" + math + "\n$$\n" + citation + punct);
                } else {
                    result.append(rawSpan);
                }
            } else if (!span.display() && rawSpan.length() >= 2) {
                String inner = rawSpan.substring(1, rawSpan.length() - 1);
                Matcher citationMatcher = TRAPPED_CITATION_SUFFIX_PATTERN.matcher(inner);
                if (citationMatcher.matches()) {
                    String math = citationMatcher.group(1).trim();
                    String citation = citationMatcher.group(2).trim();
                    String punct = citationMatcher.group(3) != null ? citationMatcher.group(3) : "";
                    result.append(math.isEmpty() ? citation + punct : "$" + math + "$ " + citation + punct);
                } else {
                    result.append(rawSpan);
                }
            } else {
                result.append(rawSpan);
            }
            lastEnd = span.end();
        }
        if (lastEnd < text.length()) {
            result.append(text, lastEnd, text.length());
        }
        return result.toString();
    }

    /**
     * Normalizes a complete line consisting solely of $$expression$$ (optionally followed
     * by a document citation) into a multiline KaTeX display block.
     */
    private String normalizeLoneSingleLineDisplayMath(String text) {
        if (text == null || text.isBlank() || !text.contains("$$")) {
            return text;
        }

        Matcher matcher = LONE_SINGLE_LINE_DISPLAY_MATH_PATTERN.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String expr = matcher.group(1) != null ? matcher.group(1).trim() : "";
            String citation = matcher.group(2) != null ? matcher.group(2).trim() : null;
            String punct = matcher.group(3) != null ? matcher.group(3) : "";
            if (expr.isEmpty()) {
                matcher.appendReplacement(sb, Matcher.quoteReplacement(matcher.group(0)));
                continue;
            }
            String replacement = citation != null
                    ? "$$\n" + expr + "\n$$\n" + citation + punct
                    : "$$\n" + expr + "\n$$";
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * Normalizes inline backtick spans into KaTeX inline math ($...$) only when they
     * unambiguously represent mathematical expressions and are outside existing $...$ / $$...$$ spans.
     */
    private String normalizeInlineBacktickMath(String text) {
        if (text == null || text.isBlank() || !text.contains("`")) {
            return text;
        }

        List<MathSpan> spans = findMathSpans(text);
        StringBuilder result = new StringBuilder(text.length());
        int lastEnd = 0;
        for (MathSpan span : spans) {
            if (span.start() > lastEnd) {
                result.append(replaceInlineBackticksInProse(text.substring(lastEnd, span.start())));
            }
            result.append(text, span.start(), span.end());
            lastEnd = span.end();
        }
        if (lastEnd < text.length()) {
            result.append(replaceInlineBackticksInProse(text.substring(lastEnd)));
        }
        return result.toString();
    }

    private String replaceInlineBackticksInProse(String segment) {
        if (!segment.contains("`")) {
            return segment;
        }
        Matcher matcher = INLINE_BACKTICK_PATTERN.matcher(segment);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String content = matcher.group(1);
            if (isInlineMathCandidate(content)) {
                matcher.appendReplacement(sb, Matcher.quoteReplacement("$" + content.trim() + "$"));
            } else {
                matcher.appendReplacement(sb, Matcher.quoteReplacement(matcher.group(0)));
            }
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private boolean isInlineMathCandidate(String raw) {
        if (raw == null) {
            return false;
        }
        String s = raw.trim();
        if (s.isEmpty() || s.length() > 80) {
            return false;
        }

        boolean hasLatexCommand = LATEX_COMMAND_PATTERN.matcher(s).find();

        // Rule B: Disqualifiers — if any match, keep as inline code
        if (s.contains("$")
                || s.contains("://")
                || s.startsWith("/")
                || s.contains(";")
                || s.contains("[")
                || s.contains("]")
                || FILE_EXTENSION_PATTERN.matcher(s).find()
                || hasNonUnitCamelCase(s)
                || (!hasLatexCommand && SNAKE_CASE_IDENTIFIER_PATTERN.matcher(s).find())
                || HYPHEN_JOINED_WORD_PATTERN.matcher(s).find()
                || ISO_DATE_PATTERN.matcher(s).find()
                || hasNonMathFunctionCall(s)
                || CODE_KEYWORD_PATTERN.matcher(s).find()) {
            return false;
        }

        if (!hasLatexCommand && (s.contains("\\") || s.contains("{") || s.contains("}"))) {
            return false;
        }

        // Rule A: Must clearly look like math
        boolean hasGreek = GREEK_LETTER_PATTERN.matcher(s).find();
        boolean hasCaret = s.contains("^");
        boolean hasOperatorWithMath = MATH_OPERATOR_PATTERN.matcher(s).find()
                && (s.contains("=") || s.matches(".*\\d.*"));
        boolean hasSymbolicBinaryOp = SYMBOLIC_BINARY_MATH_PATTERN.matcher(s).matches();
        boolean hasMathEquation = s.contains("=") && (
                IMPLICIT_MULT_PATTERN.matcher(s).find()
                        || MATH_SUBSCRIPT_PATTERN.matcher(s).find()
                        || SI_VALUE_PATTERN.matcher(s).find()
        );

        return hasGreek || hasLatexCommand || hasCaret || hasOperatorWithMath || hasSymbolicBinaryOp || hasMathEquation;
    }

    private boolean hasNonMathFunctionCall(String s) {
        Matcher m = FUNCTION_CALL_PATTERN.matcher(s);
        while (m.find()) {
            String fn = m.group(1);
            if (!MATH_FUNCTION_NAMES.contains(fn.toLowerCase(Locale.ROOT))
                    && !MATH_SUBSCRIPT_PATTERN.matcher(fn).matches()) {
                return true;
            }
        }
        return false;
    }

    private boolean hasNonUnitCamelCase(String s) {
        Matcher m = CAMEL_CASE_PATTERN.matcher(s);
        while (m.find()) {
            if (!SI_UNIT_PATTERN.matcher(m.group()).matches()) {
                return true;
            }
        }
        return false;
    }
}
