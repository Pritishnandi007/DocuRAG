import React, { useState } from 'react';
import { ChevronDown, ChevronUp, BookOpen } from 'lucide-react';

export default function CitationViewer({ sources }) {
  const [isExpanded, setIsExpanded] = useState(false);

  if (!sources || sources.length === 0) return null;

  return (
    <div style={{
      marginTop: '12px',
      borderTop: '1px solid var(--border-color)',
      paddingTop: '10px'
    }}>
      <button
        onClick={() => setIsExpanded(!isExpanded)}
        style={{
          display: 'flex',
          alignItems: 'center',
          gap: '6px',
          background: 'transparent',
          color: 'var(--accent)',
          fontSize: '12px',
          fontWeight: '600',
          padding: '4px 0'
        }}
      >
        <BookOpen size={14} />
        <span>{sources.length} Grounding Source{sources.length > 1 ? 's' : ''} Cited</span>
        {isExpanded ? <ChevronUp size={14} /> : <ChevronDown size={14} />}
      </button>

      {isExpanded && (
        <div style={{
          display: 'flex',
          flexDirection: 'column',
          gap: '8px',
          marginTop: '8px'
        }}>
          {sources.map((src, idx) => (
            <div
              key={idx}
              style={{
                backgroundColor: 'rgba(255, 255, 255, 0.03)',
                border: '1px solid var(--border-color)',
                borderRadius: '8px',
                padding: '10px 12px',
                fontSize: '12px'
              }}
            >
              <div style={{ display: 'flex', justifyContent: 'space-between', color: 'var(--text-secondary)', marginBottom: '4px', fontWeight: '500' }}>
                <span>{src.filename} (Chunk #{src.chunkIndex})</span>
                {src.relevanceScore != null && (
                  <span style={{ color: 'var(--success)' }}>
                    Relevance: {(src.relevanceScore * 100).toFixed(1)}%
                  </span>
                )}
              </div>
              <p style={{ color: 'var(--text-muted)', lineHeight: '1.4', fontStyle: 'italic' }}>
                "{src.excerpt}"
              </p>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}
