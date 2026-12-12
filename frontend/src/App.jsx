import React from 'react';
import { useAuth } from './context/AuthContext';
import AuthPage from './components/AuthPage';
import ChatDashboard from './components/ChatDashboard';

export default function App() {
  const { isAuthenticated, loading } = useAuth();

  if (loading) {
    return (
      <div style={{
        height: '100vh',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        backgroundColor: 'var(--bg-primary)',
        color: 'var(--text-muted)'
      }}>
        Loading DocuRAG...
      </div>
    );
  }

  return isAuthenticated ? <ChatDashboard /> : <AuthPage />;
}
