import React, { useState, useEffect } from 'react';
import { documentApi } from '../api';
import { UploadCloud, FileText, Trash2, CheckCircle, AlertTriangle, Loader2 } from 'lucide-react';

export default function DocumentsModal({ isOpen, onClose }) {
  const [documents, setDocuments] = useState([]);
  const [loading, setLoading] = useState(false);
  const [uploading, setUploading] = useState(false);
  const [error, setError] = useState('');
  const [success, setSuccess] = useState('');

  useEffect(() => {
    if (isOpen) {
      loadDocuments();
    }
  }, [isOpen]);

  const loadDocuments = async () => {
    setLoading(true);
    setError('');
    try {
      const resp = await documentApi.list();
      setDocuments(resp.data);
    } catch (err) {
      setError('Failed to fetch documents.');
    } finally {
      setLoading(false);
    }
  };

  const handleFileUpload = async (e) => {
    const file = e.target.files[0];
    if (!file) return;

    setUploading(true);
    setError('');
    setSuccess('');

    try {
      await documentApi.upload(file);
      setSuccess(`"${file.name}" ingested and indexed successfully!`);
      loadDocuments();
    } catch (err) {
      if (err.response && err.response.data && err.response.data.message) {
        setError(err.response.data.message);
      } else {
        setError('Error uploading file. Only PDF, DOCX, and TXT under 10MB are permitted.');
      }
    } finally {
      setUploading(false);
      e.target.value = '';
    }
  };

  const handleDelete = async (id, name) => {
    if (!window.confirm(`Delete document "${name}" and remove all its vector embeddings?`)) return;

    setError('');
    setSuccess('');
    try {
      await documentApi.delete(id);
      setDocuments((prev) => prev.filter((d) => d.id !== id));
      setSuccess(`Deleted "${name}".`);
    } catch (err) {
      setError(err.response?.data?.message || 'Failed to delete document.');
    }
  };

  if (!isOpen) return null;

  return (
    <div style={{
      position: 'fixed',
      inset: 0,
      backgroundColor: 'rgba(0, 0, 0, 0.7)',
      backdropFilter: 'blur(4px)',
      display: 'flex',
      alignItems: 'center',
      justifyContent: 'center',
      zIndex: 50,
      padding: '20px'
    }}>
      <div style={{
        backgroundColor: 'var(--bg-surface)',
        border: '1px solid var(--border-color)',
        borderRadius: '16px',
        width: '100%',
        maxWidth: '640px',
        maxHeight: '85vh',
        display: 'flex',
        flexDirection: 'column',
        boxShadow: '0 25px 50px -12px rgba(0, 0, 0, 0.6)'
      }}>
        {/* Header */}
        <div style={{
          padding: '20px 24px',
          borderBottom: '1px solid var(--border-color)',
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center'
        }}>
          <div>
            <h2 style={{ fontSize: '18px', fontWeight: '700' }}>Knowledge Base Documents</h2>
            <p style={{ fontSize: '13px', color: 'var(--text-secondary)', marginTop: '2px' }}>
              Upload PDF, DOCX, or TXT files to enable vector semantic search.
            </p>
          </div>
          <button
            onClick={onClose}
            style={{ background: 'transparent', color: 'var(--text-muted)', fontSize: '20px', padding: '4px 8px' }}
          >
            ✕
          </button>
        </div>

        {/* Content */}
        <div style={{ padding: '24px', overflowY: 'auto', display: 'flex', flexDirection: 'column', gap: '20px' }}>
          {/* Upload Area */}
          <label style={{
            border: '2px dashed var(--border-color)',
            borderRadius: '12px',
            padding: '28px',
            display: 'flex',
            flexDirection: 'column',
            alignItems: 'center',
            justifyContent: 'center',
            gap: '10px',
            cursor: uploading ? 'not-allowed' : 'pointer',
            backgroundColor: 'rgba(255, 255, 255, 0.02)',
            transition: 'border-color 0.2s'
          }}>
            <input
              type="file"
              disabled={uploading}
              accept=".pdf,.docx,.txt"
              onChange={handleFileUpload}
              style={{ display: 'none' }}
            />
            {uploading ? (
              <Loader2 size={32} style={{ color: 'var(--accent)', animation: 'spin 1s linear infinite' }} />
            ) : (
              <UploadCloud size={32} style={{ color: 'var(--accent)' }} />
            )}
            <div style={{ textAlign: 'center' }}>
              <span style={{ fontWeight: '600', color: 'var(--text-primary)', fontSize: '14px' }}>
                {uploading ? 'Parsing & Embedding Chunks...' : 'Click to browse or drop files here'}
              </span>
              <p style={{ fontSize: '12px', color: 'var(--text-muted)', marginTop: '4px' }}>
                Supported: PDF, DOCX, TXT up to 10MB
              </p>
            </div>
          </label>

          {/* Feedback banners */}
          {error && (
            <div style={{ display: 'flex', alignItems: 'center', gap: '8px', padding: '10px 14px', borderRadius: '8px', background: 'rgba(239, 68, 68, 0.1)', color: 'var(--error)', fontSize: '13px' }}>
              <AlertTriangle size={16} />
              <span>{error}</span>
            </div>
          )}
          {success && (
            <div style={{ display: 'flex', alignItems: 'center', gap: '8px', padding: '10px 14px', borderRadius: '8px', background: 'rgba(16, 185, 129, 0.1)', color: 'var(--success)', fontSize: '13px' }}>
              <CheckCircle size={16} />
              <span>{success}</span>
            </div>
          )}

          {/* Document list */}
          <div>
            <h3 style={{ fontSize: '14px', fontWeight: '600', marginBottom: '12px', color: 'var(--text-secondary)' }}>
              Uploaded Files ({documents.length})
            </h3>
            {loading ? (
              <p style={{ fontSize: '13px', color: 'var(--text-muted)' }}>Loading documents...</p>
            ) : documents.length === 0 ? (
              <p style={{ fontSize: '13px', color: 'var(--text-muted)', fontStyle: 'italic' }}>
                No documents uploaded yet. Upload a file to start querying.
              </p>
            ) : (
              <div style={{ display: 'flex', flexDirection: 'column', gap: '8px' }}>
                {documents.map((doc) => (
                  <div
                    key={doc.id}
                    style={{
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      padding: '12px 16px',
                      backgroundColor: 'var(--bg-surface-hover)',
                      borderRadius: '10px',
                      border: '1px solid var(--border-color)'
                    }}
                  >
                    <div style={{ display: 'flex', alignItems: 'center', gap: '12px', overflow: 'hidden' }}>
                      <FileText size={20} style={{ color: 'var(--accent)', flexShrink: 0 }} />
                      <div style={{ minWidth: 0 }}>
                        <div style={{ fontWeight: '500', fontSize: '14px', textOverflow: 'ellipsis', overflow: 'hidden', whiteSpace: 'nowrap' }}>
                          {doc.filename}
                        </div>
                        <div style={{ fontSize: '12px', color: 'var(--text-muted)', marginTop: '2px' }}>
                          {doc.chunkCount} vector chunks • {(doc.fileSize / 1024).toFixed(1)} KB • {doc.status}
                        </div>
                      </div>
                    </div>
                    <button
                      onClick={() => handleDelete(doc.id, doc.filename)}
                      style={{ background: 'transparent', color: 'var(--text-muted)', padding: '6px' }}
                      title="Delete document and embeddings"
                    >
                      <Trash2 size={16} onMouseEnter={(e) => e.target.style.color = 'var(--error)'} onMouseLeave={(e) => e.target.style.color = 'var(--text-muted)'} />
                    </button>
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
