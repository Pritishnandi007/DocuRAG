# AI Document Q&A Chatbot (RAG) — Spring Boot + LangChain4j + React

[![Java](https://img.shields.io/badge/Java-21%20LTS-orange.svg)](https://www.oracle.com/java/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.4-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![LangChain4j](https://img.shields.io/badge/LangChain4j-0.35.0-blue.svg)](https://github.com/langchain4j/langchain4j)
[![React](https://img.shields.io/badge/React-18-blue.svg)](https://react.dev/)
[![Docker](https://img.shields.io/badge/Docker-Compose-2496ED.svg)](https://www.docker.com/)

A full-stack, production-grade **Retrieval-Augmented Generation (RAG)** chatbot application. Users register, authenticate with secure JWT tokens, upload documents (PDF, DOCX, TXT), and ask natural-language questions. The system retrieves the most relevant semantic text chunks through vector similarity search and synthesizes grounded answers via Google Gemini, accompanied by verifiable source citations with confidence scores.

---

## 🏗️ Architecture & Data Flow

```
┌─────────────────────────────────────────────────────────────────────────────┐
│                             REACT FRONTEND (Vite / SPA)                     │
│  - JWT Auth Guard       - Session Sidebar          - Markdown Thread View   │
│  - Drag-and-drop Dropzone - Real-time Source Drawer - Lucide Iconography   │
└──────────────────────────────────────┬──────────────────────────────────────┘
                                       │ HTTP / REST (Bearer JWT)
                                       ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│                           SPRING BOOT 3.3.4 BACKEND                         │
│  ┌──────────────────────┬────────────────────────┬───────────────────────┐  │
│  │    Security & Filter │   Document Ingestion   │   RAG Query Engine    │  │
│  │  - Stateless JWT     │  - Apache PDFBox / POI │  - Bucket4j Limiter   │  │
│  │  - BCrypt Hashing    │  - Paragraph Splitter  │  - Vector Retrieval   │  │
│  │  - User-scoped ACLs  │  - BGE-Small-EN Embed  │  - Context Augmenter  │  │
│  └──────────────────────┴───────────┬────────────┴───────────┬───────────┘  │
└─────────────────────────────────────┼────────────────────────┼──────────────┘
                                      │                        │
             ┌────────────────────────┴─────────┐              │ Prompt + Context
             ▼                                  ▼              ▼
┌─────────────────────────┐        ┌──────────────────┐   ┌───────────────────┐
│ PostgreSQL / H2 File DB │        │ In-Memory Vector │   │ Google AI Studio  │
│  - Users & Credentials  │        │ Store (LC4J)     │   │ (Gemini 1.5 Flash)│
│  - Document Metadata    │        │  - 384-dim Dense │   │ - Grounded Answer │
│  - Chat Threads/History │        │  - Cosine Search │   │   Synthesis       │
└─────────────────────────┘        └──────────────────┘   └───────────────────┘
```

---

## ⚡ Technical Highlights & Key Design Decisions

### 1. Document Chunking Strategy: Hierarchical Paragraph Splitting
* **Implementation:** `DocumentByParagraphSplitter(maxSegmentSizeInTokens = 500, maxOverlapSizeInTokens = 50)`
* **Interview Defense:** Preserves paragraph-level semantic coherence rather than arbitrarily slicing across sentences or clauses. If a paragraph exceeds 500 tokens, it recursively falls back to sentence-level splitting, ensuring strict upper-bound enforcement with a 50-token overlap to maintain context across chunk boundaries.

### 2. Local In-Process Embeddings: BGE-Small-EN (ONNX Quantized)
* **Model:** `bge-small-en-v1.5-q` (384-dimensional dense vectors)
* **Interview Defense:** Embeddings are computed **locally in-process** using ONNX runtime bindings. This eliminates per-chunk external API billing, network latency, and third-party data leaks during document ingestion. Only final answer generation calls the external LLM.

### 3. Vector Storage Architecture & Production Swappability
> [!NOTE]
> **Architectural Simplification Note:** This application uses LangChain4j's `InMemoryEmbeddingStore` as a deliberate, zero-dependency simplification for local development, reproducible testing, and portfolio demonstrations. In an enterprise cluster, this is swappable to a dedicated vector database (such as **Qdrant**, **pgvector**, or **Milvus**) simply by swapping the `EmbeddingStore` bean definition in `LangChain4jConfig.java` without touching any ingestion or RAG service code.

### 4. Resilient Multi-Tenancy & Data Isolation
* All vector queries and database queries are strictly scoped by `userId` extracted from the authenticated JWT token. Users cannot access, query, or leak other users' documents or conversation histories.

### 5. API Rate Limiting (Token Bucket)
* Protects the LLM endpoint using `Bucket4j` with a leaky token bucket algorithm (10 requests/minute per authenticated user), returning standard `HTTP 429 Too Many Requests` on exhaustion.

---

## 📋 Prerequisites

| Prerequisite | Recommended Version | Purpose |
|--------------|---------------------|---------|
| **Java** | 21 LTS | Backend runtime and compilation |
| **Maven** | 3.9+ | Java dependency and build management |
| **Node.js** | 20+ (LTS) or 24 | Frontend Vite and React build |
| **Docker & Compose** | Latest | Containerized stack deployment |
| **Gemini API Key** | Free Tier | From [Google AI Studio](https://aistudio.google.com) |

---

## 🚀 Getting Started

## 🚀 Getting Started

### Step 1: Clone & Configure Environment Variables (Mandatory First Step)

1. **Clone the repository:**
   ```bash
   git clone <repo-url>
   cd rag-chatbot
   ```

2. **Copy the environment template and configure secrets:**
   ```bash
   # On Linux/macOS
   cp .env.example .env

   # On Windows (PowerShell)
   Copy-Item .env.example .env
   ```

3. **Fill in `.env` with your actual credentials:**
   - `GEMINI_API_KEY`: Obtain a free API key from [Google AI Studio](https://aistudio.google.com).
   - `JWT_SECRET`: A secure 256-bit base64 random secret (generate via `openssl rand -base64 32` or any 32-byte CSPRNG).

---

### Option A: Running via Docker Compose (Recommended for Containerized Production)

Once `.env` is configured:

1. **Launch the entire stack:**
   ```bash
   docker-compose up --build
   ```
   This automatically starts:
   - **PostgreSQL 16** on `localhost:5432`
   - **Spring Boot API** on `localhost:8080` (with automatic DB health check wait)
   - **React (Nginx)** on `localhost:3000`

2. **Access the application:**
   Open [http://localhost:3000](http://localhost:3000) in your web browser.

---

### Option B: Local Development Setup (Without Docker)

If running without Docker (using local H2 file database and Node dev server):

#### 1. Backend Setup
1. Ensure `.env` is created in the project root (as described in Step 1).
2. Open a terminal in `rag-chatbot/backend`:
   ```bash
   # Ensure JAVA_HOME points to JDK 21
   mvn clean package -DskipTests
   ```
3. Run the Spring Boot application:
   ```bash
   # On Windows (PowerShell)
   Get-Content ..\.env | ForEach-Object { if ($_ -match '^([^#=]+)=(.*)$') { [System.Environment]::SetEnvironmentVariable($matches[1].Trim(), $matches[2].Trim(), 'Process') } }; mvn spring-boot:run

   # On Linux / macOS
   export $(grep -v '^#' ../.env | xargs) && mvn spring-boot:run
   ```
   The backend will start at `http://localhost:8080` using the local H2 file database at `./data/ragchatdb`.

#### 2. Frontend Setup
1. Open a second terminal in `rag-chatbot/frontend`:
   ```bash
   npm install
   npm run dev
   ```
2. The Vite dev server will start at `http://localhost:3000` with automated reverse-proxying of `/api/*` to `localhost:8080`.

---

## 📡 REST API Reference

All protected endpoints require an `Authorization: Bearer <token>` header.

### 🔐 Authentication (`/api/auth`)
| Method | Endpoint | Description | Request Body | Response |
|--------|----------|-------------|--------------|----------|
| `POST` | `/api/auth/register` | Register new account | `{ "name", "email", "password" }` | `201 Created` + JWT & user details |
| `POST` | `/api/auth/login` | Authenticate | `{ "email", "password" }` | `200 OK` + JWT & user details |
| `GET` | `/api/me` | Fetch active user profile | *None* | `200 OK` + User details |

### 📄 Document Ingestion (`/api/documents`)
| Method | Endpoint | Description | Request Body | Response |
|--------|----------|-------------|--------------|----------|
| `POST` | `/api/documents/upload` | Upload & chunk doc | `multipart/form-data (file)` | `201 Created` + `{ id, filename, chunkCount, status }` |
| `GET` | `/api/documents` | List user's documents | *None* | `200 OK` + Array of documents |
| `DELETE` | `/api/documents/{id}` | Delete document & embeddings | *None* | `204 No Content` |

### 💬 RAG Chat Engine (`/api/chat`)
| Method | Endpoint | Description | Request Body | Response |
|--------|----------|-------------|--------------|----------|
| `POST` | `/api/chat/sessions` | Create new conversation | *Optional `{ title }`* | `201 Created` + Session metadata |
| `GET` | `/api/chat/sessions` | List user's conversations | *None* | `200 OK` + Array of sessions |
| `GET` | `/api/chat/sessions/{id}` | Get session with full history | *None* | `200 OK` + Session with all messages & citations |
| `POST` | `/api/chat/sessions/{id}/messages` | Send question / RAG query | `{ "question": "..." }` | `200 OK` + `{ id, role, content, sources: [...] }` |

---

## 🧪 Testing & Verification

### Running Automated Backend Unit & Integration Tests
```bash
cd backend
mvn test
```
* **AuthServiceTest:** Verifies registration, password encryption, duplicate email rejection, and invalid credential denial.
* **JwtServiceTest:** Validates HS256 cryptographic signing, token claim extraction, and expiration constraints.
* **DocumentServiceTest:** Validates format validation, text extraction, chunking, and user metadata preservation.
* **RagServiceTest:** Validates query embedding, k-NN vector search, prompt assembly, and source citation construction.

### Running Frontend Production Build Check
```bash
cd frontend
npm run build
```

---

## 🔒 Security & Secrets Hygiene

1. **Zero Secret Leakage:** `.env` is listed in `.gitignore` and must never be committed.
2. **Key Formats:**
   - Google Gemini keys begin with `AIzaSy...`
   - JWT Secrets must be cryptographic 256-bit strings
3. **Pre-commit Secrets Audit Script:**
   A built-in script `check_secrets.ps1` scans all repository files for accidental secret patterns (`AIza`, `sk-`, exposed bearer tokens) before any commit.

---

## 🎓 Interview Talking Points & Technical Defense

1. **Why LangChain4j instead of building from scratch?**
   LangChain4j provides standardized abstractions (`EmbeddingModel`, `EmbeddingStore`, `DocumentSplitter`, `ChatLanguageModel`) that adhere to Clean Architecture principles, decoupling vendor-specific LLM APIs from domain logic.
2. **How does RAG prevent hallucinations?**
   The prompt explicitly instructs the LLM: *"You are an AI assistant answering questions strictly based on the provided context. If the answer cannot be found in the context, explicitly state that you do not know."* High-similarity chunks are injected into the context window with metadata markers.
3. **Why BGE-Small-EN over OpenAI embeddings?**
   BGE-Small-EN produces competitive 384-dimensional embeddings, runs completely locally in Java via ONNX runtime, has zero API cost, avoids network hops, and keeps ingested documents private.
4. **How is multi-tenancy handled in vector search?**
   Every stored chunk embedding metadata includes a `userId`. During vector similarity searches, an explicit filter predicate (`metadata.userId == currentUserId`) is passed into the vector search query, preventing any data cross-contamination between different users.
