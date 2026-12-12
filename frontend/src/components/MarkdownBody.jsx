import React from 'react';
import ReactMarkdown from 'react-markdown';
import remarkMath from 'remark-math';
import rehypeKatex from 'rehype-katex';
import rehypeHighlight from 'rehype-highlight';

/**
 * MarkdownBody
 * Renders assistant answer text as formatted Markdown with:
 *  - Headings (H1–H6), bold, italic, lists, tables, blockquotes, HR
 *  - Inline and block LaTeX math via KaTeX ($ ... $ and $$ ... $$)
 *  - Fenced code blocks with syntax highlighting (rehype-highlight)
 *  - Safe rendering: rehype-raw is intentionally NOT used, so raw HTML
 *    from AI output is never executed — it is escaped to plain text.
 */
export default function MarkdownBody({ content }) {
  return (
    <div className="md-body">
      <ReactMarkdown
        remarkPlugins={[remarkMath]}
        rehypePlugins={[rehypeKatex, rehypeHighlight]}
      >
        {content}
      </ReactMarkdown>
    </div>
  );
}
