import React, { useState, useEffect, useRef } from 'react';
import { useAuth } from '../context/AuthContext';
import { chatApi, documentApi } from '../api';
import DocumentsModal from './DocumentsModal';
import CitationViewer from './CitationViewer';
import MarkdownBody from './MarkdownBody';
import {
  Bot,
  User as UserIcon,
  Send,
  Plus,
  Files,
  LogOut,
  MessageSquare,
  Sparkles,
  Loader2,
  AlertCircle,
  FileText
} from 'lucide-react';

export default function ChatDashboard() {
  const { user, logout } = useAuth();

  const [sessions, setSessions] = useState([]);
  const [currentSessionId, setCurrentSessionId] = useState(null);
  const [messages, setMessages] = useState([]);
  const [inputQuestion, setInputQuestion] = useState('');
  const [loadingAnswer, setLoadingAnswer] = useState(false);
  const [isDocModalOpen, setIsDocModalOpen] = useState(false);
  const [errorMessage, setErrorMessage] = useState('');
  const [availableDocs, setAvailableDocs] = useState([]);
  const [selectedDocId, setSelectedDocId] = useState('');

  const messagesEndRef = useRef(null);
  const skipNextHistoryLoadRef = useRef(null);

  useEffect(() => {
    loadSessions();
    loadAvailableDocs();
  }, []);

  // Refresh available docs when modal closes (in case files were added or deleted)
  useEffect(() => {
    if (!isDocModalOpen) {
      loadAvailableDocs();
    }
  }, [isDocModalOpen]);

  useEffect(() => {
    if (currentSessionId) {
      if (skipNextHistoryLoadRef.current === currentSessionId) {
        skipNextHistoryLoadRef.current = null;
        return;
      }
      loadSessionHistory(currentSessionId);
    }
  }, [currentSessionId]);

  useEffect(() => {
    messagesEndRef.current?.scrollIntoView({ behavior: 'smooth' });
  }, [messages, loadingAnswer]);

  const loadAvailableDocs = async () => {
    try {
      const resp = await documentApi.list();
      const docs = resp.data || [];
      setAvailableDocs(docs);
      // If currently selected doc was deleted in the modal, revert to all documents
      setSelectedDocId((prev) => (prev && !docs.some((d) => d.id === prev) ? '' : prev));
    } catch (err) {
      console.error('Failed to load available documents', err);
    }
  };

  const loadSessions = async () => {
    try {
      const resp = await chatApi.listSessions();
      setSessions(resp.data);
      if (resp.data.length > 0 && !currentSessionId) {
        setCurrentSessionId(resp.data[0].id);
      }
    } catch (err) {
      console.error('Failed to load sessions', err);
    }
  };

  const loadSessionHistory = async (sessionId) => {
    try {
      const resp = await chatApi.getSessionHistory(sessionId);
      setMessages(resp.data.messages || []);
    } catch (err) {
      console.error('Failed to load session history', err);
    }
  };

  const handleCreateNewSession = async () => {
    setErrorMessage('');
    try {
      const resp = await chatApi.createSession('New Conversation');
      skipNextHistoryLoadRef.current = resp.data.id;
      setSessions((prev) => [resp.data, ...prev]);
      setCurrentSessionId(resp.data.id);
      setMessages([]);
    } catch (err) {
      setErrorMessage(err.response?.data?.message || 'Failed to create new session');
    }
  };

  const handleSendMessage = async (e) => {
    e.preventDefault();
    if (!inputQuestion.trim() || loadingAnswer) return;

    const questionText = inputQuestion.trim();
    setInputQuestion('');
    setErrorMessage('');
    setLoadingAnswer(true);

    let optimisticId = null;
    try {
      // Ensure we have a session (inside try/catch so creation errors never go unhandled)
      let targetSessionId = currentSessionId;
      if (!targetSessionId) {
        const newSessionResp = await chatApi.createSession(
          questionText.length > 30 ? questionText.substring(0, 30) + '...' : questionText
        );
        targetSessionId = newSessionResp.data.id;
        skipNextHistoryLoadRef.current = targetSessionId;
        setCurrentSessionId(targetSessionId);
        setSessions((prev) => [newSessionResp.data, ...prev]);
      }

      // Append optimistic user message
      optimisticId = 'temp-' + Date.now();
      const optimisticUserMsg = {
        id: optimisticId,
        role: 'USER',
        content: questionText,
        createdAt: new Date().toISOString()
      };
      setMessages((prev) => [...prev, optimisticUserMsg]);

      const resp = await chatApi.sendMessage(
        targetSessionId,
        questionText,
        selectedDocId || null
      );
      const assistantMsg = {
        id: resp.data.messageId,
        role: 'ASSISTANT',
        content: resp.data.answer,
        sources: resp.data.sources,
        createdAt: resp.data.createdAt
      };
      setMessages((prev) => [...prev, assistantMsg]);
      loadSessions(); // refresh titles and updatedAt order
    } catch (err) {
      if (optimisticId) {
        setMessages((prev) => prev.filter((m) => m.id !== optimisticId));
      }
      setInputQuestion((prev) => prev || questionText);

      if (err.response && err.response.status === 429) {
        setErrorMessage('Rate limit reached (10 queries/minute). Please pause for a moment.');
      } else if (err.response?.data?.errors) {
        setErrorMessage(Object.values(err.response.data.errors).join(', '));
      } else if (err.response?.data?.message) {
        setErrorMessage(err.response.data.message);
      } else {
        setErrorMessage('An error occurred querying the document RAG engine.');
      }
    } finally {
      setLoadingAnswer(false);
    }
  };

  return (
    <div style={{ display: 'flex', height: '100vh', overflow: 'hidden' }}>
      {/* Sidebar */}
      <div style={{
        width: '280px',
        backgroundColor: 'var(--bg-surface)',
        borderRight: '1px solid var(--border-color)',
        display: 'flex',
        flexDirection: 'column',
        justifyContent: 'space-between',
        flexShrink: 0
      }}>
        <div>
          {/* Brand header */}
          <div style={{ padding: '20px', display: 'flex', alignItems: 'center', gap: '10px', borderBottom: '1px solid var(--border-color)' }}>
            <div style={{ background: 'var(--accent-light)', color: 'var(--accent)', padding: '8px', borderRadius: '8px', display: 'flex' }}>
              <Bot size={22} />
            </div>
            <div>
              <div style={{ fontWeight: '700', fontSize: '15px' }}>DocuRAG</div>
              <div style={{ fontSize: '12px', color: 'var(--text-muted)' }}>Spring Boot + LangChain4j</div>
            </div>
          </div>

          {/* Action buttons */}
          <div style={{ padding: '16px 12px 8px 12px', display: 'flex', flexDirection: 'column', gap: '8px' }}>
            <button
              onClick={handleCreateNewSession}
              style={{
                display: 'flex',
                alignItems: 'center',
                gap: '8px',
                width: '100%',
                padding: '10px 14px',
                backgroundColor: 'var(--accent)',
                color: '#fff',
                fontSize: '13px',
                fontWeight: '600'
              }}
            >
              <Plus size={16} /> New Chat Session
            </button>

            <button
              onClick={() => setIsDocModalOpen(true)}
              style={{
                display: 'flex',
                alignItems: 'center',
                gap: '8px',
                width: '100%',
                padding: '10px 14px',
                backgroundColor: 'var(--bg-surface-hover)',
                color: 'var(--text-primary)',
                border: '1px solid var(--border-color)',
                fontSize: '13px',
                fontWeight: '500'
              }}
            >
              <Files size={16} style={{ color: 'var(--accent)' }} /> Manage Documents
            </button>
          </div>

          {/* Session history list */}
          <div style={{ padding: '8px 12px', overflowY: 'auto', maxHeight: 'calc(100vh - 270px)' }}>
            <div style={{ fontSize: '11px', textTransform: 'uppercase', color: 'var(--text-muted)', fontWeight: '700', padding: '8px 6px' }}>
              Chat History
            </div>
            {sessions.map((s) => (
              <div
                key={s.id}
                onClick={() => setCurrentSessionId(s.id)}
                style={{
                  display: 'flex',
                  alignItems: 'center',
                  gap: '10px',
                  padding: '10px 12px',
                  borderRadius: '8px',
                  cursor: 'pointer',
                  fontSize: '13px',
                  backgroundColor: currentSessionId === s.id ? 'var(--bg-surface-hover)' : 'transparent',
                  color: currentSessionId === s.id ? 'var(--text-primary)' : 'var(--text-secondary)',
                  border: currentSessionId === s.id ? '1px solid var(--border-color)' : '1px solid transparent',
                  marginBottom: '4px'
                }}
              >
                <MessageSquare size={16} style={{ flexShrink: 0 }} />
                <span style={{ textOverflow: 'ellipsis', overflow: 'hidden', whiteSpace: 'nowrap' }}>
                  {s.title}
                </span>
              </div>
            ))}
          </div>
        </div>

        {/* User bar */}
        <div style={{ padding: '16px', borderTop: '1px solid var(--border-color)', display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          <div style={{ overflow: 'hidden' }}>
            <div style={{ fontSize: '13px', fontWeight: '600', textOverflow: 'ellipsis', overflow: 'hidden', whiteSpace: 'nowrap' }}>
              {user?.name}
            </div>
            <div style={{ fontSize: '11px', color: 'var(--text-muted)', textOverflow: 'ellipsis', overflow: 'hidden', whiteSpace: 'nowrap' }}>
              {user?.email}
            </div>
          </div>
          <button
            onClick={logout}
            style={{ background: 'transparent', color: 'var(--text-muted)', padding: '6px' }}
            title="Log Out"
          >
            <LogOut size={18} />
          </button>
        </div>
      </div>

      {/* Chat Area */}
      <div style={{ flex: 1, display: 'flex', flexDirection: 'column', height: '100%', position: 'relative' }}>
        {/* Messages view */}
        <div style={{ flex: 1, overflowY: 'auto', padding: '24px 32px' }}>
          {messages.length === 0 ? (
            <div style={{
              height: '100%',
              display: 'flex',
              flexDirection: 'column',
              alignItems: 'center',
              justifyContent: 'center',
              color: 'var(--text-secondary)',
              textAlign: 'center',
              maxWidth: '520px',
              margin: '0 auto'
            }}>
              <div style={{ background: 'var(--accent-light)', color: 'var(--accent)', padding: '16px', borderRadius: '16px', marginBottom: '16px' }}>
                <Sparkles size={36} />
              </div>
              <h2 style={{ fontSize: '20px', fontWeight: '700', color: 'var(--text-primary)', marginBottom: '8px' }}>
                Ground your prompts in your documents
              </h2>
              <p style={{ fontSize: '14px', lineHeight: '1.6', color: 'var(--text-muted)' }}>
                Upload PDF, DOCX, or TXT knowledge files in the <strong>Manage Documents</strong> modal, then ask any question. DocuRAG fetches relevant vector chunks and cites exact sources.
              </p>
            </div>
          ) : (
            <div style={{ maxWidth: '800px', margin: '0 auto', display: 'flex', flexDirection: 'column', gap: '24px' }}>
              {messages.map((m) => {
                const isUser = m.role === 'USER';
                return (
                  <div key={m.id} style={{ display: 'flex', gap: '14px', alignItems: 'flex-start' }}>
                    <div style={{
                      width: '34px',
                      height: '34px',
                      borderRadius: '8px',
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'center',
                      flexShrink: 0,
                      backgroundColor: isUser ? 'var(--bg-surface-hover)' : 'var(--accent-light)',
                      color: isUser ? 'var(--text-secondary)' : 'var(--accent)'
                    }}>
                      {isUser ? <UserIcon size={18} /> : <Bot size={18} />}
                    </div>
                    <div style={{ flex: 1 }}>
                      <div style={{ fontSize: '12px', fontWeight: '600', color: 'var(--text-muted)', marginBottom: '4px' }}>
                        {isUser ? 'You' : 'DocuRAG Assistant'}
                      </div>
                      {isUser ? (
                        // User messages: plain text, no Markdown parsing
                        <div style={{
                          fontSize: '14px',
                          lineHeight: '1.6',
                          color: 'var(--text-primary)',
                          backgroundColor: 'rgba(255, 255, 255, 0.02)',
                          padding: '12px 16px',
                          borderRadius: '10px',
                          whiteSpace: 'pre-wrap'
                        }}>
                          {m.content}
                        </div>
                      ) : (
                        // Assistant messages: full Markdown + LaTeX + code highlighting
                        <MarkdownBody content={m.content} />
                      )}

                      {/* Source Citations */}
                      {!isUser && m.sources && m.sources.length > 0 && (
                        <CitationViewer sources={m.sources} />
                      )}
                    </div>
                  </div>
                );
              })}

              {loadingAnswer && (
                <div style={{ display: 'flex', gap: '14px', alignItems: 'center', color: 'var(--text-muted)' }}>
                  <div style={{ width: '34px', height: '34px', borderRadius: '8px', background: 'var(--accent-light)', color: 'var(--accent)', display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
                    <Bot size={18} />
                  </div>
                  <div style={{ display: 'flex', alignItems: 'center', gap: '8px', fontSize: '13px' }}>
                    <Loader2 size={16} style={{ animation: 'spin 1s linear infinite' }} />
                    Searching vector embeddings & generating cited answer...
                  </div>
                </div>
              )}
              <div ref={messagesEndRef} />
            </div>
          )}
        </div>

        {/* Input box */}
        <div style={{ padding: '16px 32px 24px 32px', borderTop: '1px solid var(--border-color)', backgroundColor: 'var(--bg-primary)' }}>
          <div style={{ maxWidth: '800px', margin: '0 auto' }}>
            {errorMessage && (
              <div style={{ display: 'flex', alignItems: 'center', gap: '8px', padding: '8px 12px', background: 'rgba(239, 68, 68, 0.1)', color: 'var(--error)', borderRadius: '6px', fontSize: '12px', marginBottom: '10px' }}>
                <AlertCircle size={14} />
                <span>{errorMessage}</span>
              </div>
            )}

            {/* Document scope selector */}
            <div style={{
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'space-between',
              marginBottom: '10px',
              gap: '12px'
            }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: '8px', minWidth: 0 }}>
                <FileText size={15} style={{ color: selectedDocId ? 'var(--accent)' : 'var(--text-muted)', flexShrink: 0 }} />
                <span style={{ fontSize: '12px', color: 'var(--text-secondary)', fontWeight: '500', whiteSpace: 'nowrap' }}>
                  Document Scope:
                </span>
                <select
                  value={selectedDocId}
                  onChange={(e) => setSelectedDocId(e.target.value)}
                  disabled={loadingAnswer}
                  style={{
                    padding: '5px 10px',
                    fontSize: '12px',
                    backgroundColor: 'var(--bg-surface)',
                    color: selectedDocId ? 'var(--text-primary)' : 'var(--text-secondary)',
                    border: selectedDocId ? '1px solid var(--accent)' : '1px solid var(--border-color)',
                    borderRadius: '8px',
                    cursor: 'pointer',
                    maxWidth: '340px',
                    textOverflow: 'ellipsis',
                    outline: 'none',
                    fontWeight: selectedDocId ? '600' : '400'
                  }}
                >
                  <option value="">All Documents (default)</option>
                  {availableDocs.map((doc) => (
                    <option key={doc.id} value={doc.id}>
                      {doc.filename}
                    </option>
                  ))}
                </select>
              </div>

              {selectedDocId && (
                <button
                  type="button"
                  onClick={() => setSelectedDocId('')}
                  style={{
                    background: 'transparent',
                    border: 'none',
                    color: 'var(--accent)',
                    fontSize: '11px',
                    cursor: 'pointer',
                    padding: '4px 8px',
                    borderRadius: '4px',
                    fontWeight: '500'
                  }}
                >
                  Reset to All
                </button>
              )}
            </div>

            <form onSubmit={handleSendMessage} style={{ display: 'flex', gap: '10px' }}>
              <input
                type="text"
                placeholder="Ask a question about your uploaded documents..."
                value={inputQuestion}
                onChange={(e) => setInputQuestion(e.target.value)}
                style={{ flex: 1, padding: '14px 18px', fontSize: '14px' }}
              />
              <button
                type="submit"
                disabled={loadingAnswer || !inputQuestion.trim()}
                style={{
                  backgroundColor: 'var(--accent)',
                  color: '#fff',
                  padding: '0 20px',
                  display: 'flex',
                  alignItems: 'center',
                  gap: '6px',
                  fontSize: '14px',
                  fontWeight: '600',
                  opacity: (loadingAnswer || !inputQuestion.trim()) ? 0.5 : 1
                }}
              >
                <Send size={16} />
              </button>
            </form>
          </div>
        </div>
      </div>

      {/* Document Manager Modal */}
      <DocumentsModal isOpen={isDocModalOpen} onClose={() => setIsDocModalOpen(false)} />
    </div>
  );
}
