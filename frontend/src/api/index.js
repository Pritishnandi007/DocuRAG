import api from './client';

export const authApi = {
  register: (name, email, password) =>
    api.post('/auth/register', { name, email, password }),

  login: (email, password) =>
    api.post('/auth/login', { email, password }),

  forgotPassword: (email) =>
    api.post('/auth/forgot-password', { email }),

  resetPassword: (email, verificationCode, newPassword) =>
    api.post('/auth/reset-password', { email, verificationCode, newPassword }),

  getMe: () =>
    api.get('/me')
};

export const documentApi = {
  upload: (file) => {
    const formData = new FormData();
    formData.append('file', file);
    return api.post('/documents/upload', formData, {
      headers: {
        'Content-Type': 'multipart/form-data'
      }
    });
  },

  list: () =>
    api.get('/documents'),

  delete: (id) =>
    api.delete(`/documents/${id}`)
};

export const chatApi = {
  createSession: (title) =>
    api.post('/chat/sessions', { title }),

  listSessions: () =>
    api.get('/chat/sessions'),

  getSessionHistory: (sessionId) =>
    api.get(`/chat/sessions/${sessionId}`),

  sendMessage: (sessionId, question, documentId = null) => {
    const payload = { question };
    if (documentId) {
      payload.documentId = documentId;
    }
    return api.post(`/chat/sessions/${sessionId}/messages`, payload);
  }
};
