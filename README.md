# DocuRAG – AI-Powered Document Q&A

DocuRAG is a full-stack Retrieval-Augmented Generation (RAG) application that allows users to upload PDF documents and ask questions about their content using AI.

## Features

- **User Authentication:** Secure signup and login with JWT authentication.
- **PDF Upload:** Upload and process PDF documents.
- **Semantic Search:** Retrieve relevant document content using vector embeddings.
- **AI-Powered Answers:** Generate context-based answers using Google Gemini.
- **Source Citations:** Display document names and chunk references.
- **Chat History:** Maintain separate chat sessions.
- **Persistent Storage:** Store application data and saved embeddings.

## System Architecture

![DocuRAG System Architecture](docs/DocuRAG%20System%20Architecture%20Infrographic.png)
## Tech Stack

- **Frontend:** React, Vite
- **Backend:** Java 21, Spring Boot
- **Database:** H2
- **AI Model:** Google Gemini API
- **Embeddings:** BGE-Small-EN (ONNX)
- **RAG Framework:** LangChain4j
- **Authentication:** Spring Security, JWT

## How It Works

1. User uploads a PDF document.
2. The backend extracts text and splits it into chunks.
3. BGE-Small-EN generates vector embeddings.
4. Relevant chunks are retrieved through semantic search.
5. Retrieved context is sent to Gemini.
6. The generated answer includes document source references.

## Key Technical Details

- 384-dimensional embeddings.
- Top-K retrieval: 8 chunks.
- Minimum relevance score: 0.50.
- Context expansion up to 12 chunks.
- Persisted embedding storage.
- User-specific document and chat data isolation.

## Run Locally

**Prerequisites:** Java 21, Maven, Node.js, and a Gemini API key.

1. Clone the repository:

   `git clone https://github.com/Pritishnandi007/DocuRAG.git`

2. Create a `.env` file using `.env.example` and add your API credentials.

3. Start the backend:

   `backend\start-backend.bat`

4. Start the frontend:

   `cd frontend`

   `npm install`

   `npm run dev`

5. Open `http://localhost:3000`.

## Project Links

- **GitHub:** https://github.com/Pritishnandi007/DocuRAG

---

Built as a portfolio project to explore Java backend development, AI integration, and Retrieval-Augmented Generation.
  
