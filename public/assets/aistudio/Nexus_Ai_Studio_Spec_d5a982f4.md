# NEXUS — Complete Build Specification for Google AI Studio

Upload this file to **Google AI Studio** and prompt:
> *"Build the complete NEXUS project described in this specification. Follow every architectural, security, UI, and Android build requirement strictly, and verify all modules with automated tests."*

---

## 1. Project Vision & Target Constraints
Build **NEXUS**, a modular, local-first personal AI agent and controlled terminal/workspace environment designed to live on Android tablets/smartphones and desktop browsers.

- **Initial Target Hardware:** **Lenovo Tab M10** — Android 10, ARM64, **2 GB RAM**.
- **Core Design Constraints:**
  - Keep memory and CPU usage low; zero unnecessary heavy frameworks or background daemons.
  - Zero third-party npm runtime dependencies for the Node.js backend (use built-in `http`, `https`, `fs`, `path`, `crypto`, `os`, `child_process`).
  - Do not require a large local model to run; make cloud inference (OpenRouter) fast and reliable on 2 GB RAM, with local `llama.cpp` inference as a clean, switchable offline mode.
  - Never simulate or fake successful tool execution, model startup, or file writes.

---

## 2. Modular Architecture (8 Independent Backend Layers)
All backend logic lives in independent modules under `src/` and is orchestrated by `server.js` as the **single source of truth** (never duplicate business logic in the frontend):

1. **AI Provider Layer (`src/ai/providerLayer.js`)**
   - Interchangeable `OpenRouterProvider` (online) and `LocalLlamaCppProvider` (offline via `llama-server` HTTP API `http://127.0.0.1:8080/v1/chat/completions`).
   - Supports configurable `model`, `systemPrompt`, `temperature`, `maxTokens`, and **SSE streaming** (`chatCompletionStream`).
   - Clear typed errors (`MISSING_API_KEY`, `AUTH_ERROR`, `MODEL_UNAVAILABLE`, `RATE_LIMIT`, `LOCAL_SERVER_UNREACHABLE`, `NETWORK_TIMEOUT`).
   - API keys remain strictly server-side (`process.env.OPENROUTER_API_KEY` or volatile server memory) — never exposed to frontend JS, `localStorage`, or logs.

2. **Agent Core (`src/agent/agentCore.js`)**
   - Implements an iterative **LLM-powered Plan → Select Tool → Request Approval → Execute → Verify → Adapt** loop (`maxIterations = 5`).
   - Uses structured JSON tool-calling with the active LLM provider (`plannerMode: 'llm'`), feeding verified tool observations back to the LLM to adapt its plan.
   - Falls back transparently to deterministic pattern matching (`plannerMode: 'deterministic_fallback'`) only when no LLM is configured/reachable.
   - Distinct task states: `PLANNING`, `PROPOSED`, `AWAITING_APPROVAL`, `EXECUTING`, `COMPLETED`, `FAILED`.

3. **Tool Registry (`src/tools/toolRegistry.js`)**
   - Modular tools with explicit `scope`, `consequential` flag, and parameter schemas:
     - `workspace_list`, `workspace_read`, `workspace_search`, `workspace_write`, `workspace_mkdir`, `workspace_delete`
     - `android_list`, `android_read`, `android_search`, `android_write` (Termux mounted `Downloads` / `Documents`)
     - `calculator` (safe recursive-descent math parser — never `eval()`)
     - `note_add`, `note_list`, `reminder_add`, `reminder_list`, `reminder_complete`
     - `memory_save`, `memory_search`
     - `device_info`
     - `terminal_run` (strictly allowlisted read-only commands: `pwd`, `ls`, `whoami`, `uname`, `df`, `free`, `date`, `node -v`)
     - `script_run` (executes `.js` or `.py` scripts strictly inside the controlled workspace with a 5s timeout)
     - User-created custom skills.

4. **Permission Manager & Audit Log (`src/security/permissionManager.js`)**
   - Explicit `allow` / `ask` / `deny` policies per scope (`workspace_read`, `workspace_write`, `workspace_delete`, `android_storage_read`, `android_storage_write`, `restricted_terminal`, `script_exec`, `memory_read`, `memory_write`, `task_manage`, `web_research`).
   - `shell_exec` (arbitrary shell execution) is **permanently locked to `deny`**.
   - Consequential actions pause in an approval queue (`pendingApprovals`) and log every action to an append-only audit log.

5. **Controlled Workspace & Android Storage (`src/workspace/workspaceManager.js`)**
   - `WorkspaceManager`: sandboxed to `nexus_workspace/` with strict `path.resolve` prefix checks blocking `../` traversal.
   - `AndroidStorageAdapter`: controlled access to Termux `~/storage/downloads` and `~/storage/documents` (via `termux-setup-storage` or `NEXUS_ANDROID_STORAGE_ROOT`).

6. **Memory Engine (`src/memory/memoryEngine.js`)**
   - Persistent categorized memory (`user_preferences`, `important_facts`, `project_context`, `conversation_summaries`, `task_history`, `technical_configurations`) with inspect, update, delete, search, and keyword-scored context retrieval.
   - Keeps raw conversation history (`conversations`) separate from curated permanent memory.

7. **Device Adapter (`src/device/deviceAdapter.js`)**
   - Reads real hardware specs: `/proc/meminfo` (`MemTotal`, `MemAvailable`), Android/Termux `getprop` (`ro.product.model`, `ro.build.version.release`), `fs.statfsSync()` for real free storage, CPU cores/model, and installed AI runtimes (`llama-server`, `llama-cli`, `ollama`, `node`, `python3`).
   - Explicitly tags detected values vs. preset profiles (including a **Lenovo Tab M10** preset).

8. **Model Manager (`src/models/modelManager.js`)**
   - Evaluates Hugging Face GGUF models against actual free RAM and storage (`smooth`, `tight`, `incompatible`) and recommends the highest-capability model that runs smoothly without OOM (e.g., `Qwen/Qwen2.5-0.5B-Instruct-GGUF` on 2 GB RAM).
   - Supports atomic `.part` GGUF downloads (with duplicate check, direct URL support, Pause/Resume via HTTP `Range`, and Cancel), SHA-256 verification, removal, and launching/stopping `llama-server` with real `/health` polling verification.

---

## 3. Security & Backend API (`server.js`)
- Bind strictly to `127.0.0.1` by default (`NEXUS_HOST=127.0.0.1`).
- Generate/load a 24-byte random Bearer token (`data/auth_token` with `0600` permissions or `NEXUS_AUTH_TOKEN`).
- Enforce `Authorization: Bearer <token>` (timing-safe comparison) on all `/api/*` endpoints except `GET /api/auth/status`.
- Core endpoints:
  - `GET /api/status`, `POST /api/settings`
  - `POST /api/chat`, `POST /api/chat/stream` (SSE), `GET/POST /api/conversations`
  - `GET/POST /api/tasks`, `POST /api/tasks/:id/execute`
  - `GET /api/security`, `POST /api/security/permission`, `POST /api/security/approve`
  - `GET/POST/PUT/DELETE /api/memory`
  - `GET /api/workspace`, `GET /api/workspace/file`, `GET /api/workspace/search`, `POST /api/workspace/write`, `POST /api/workspace/delete`
  - `GET /api/tools`, `POST /api/tools/invoke`, `GET/POST /api/reminders`, `GET/POST/DELETE /api/skills`, `GET/POST /api/notes`
  - `GET /api/models`, `GET /api/models/recommend`, `POST /api/models/install`, `POST /api/models/run`, `POST /api/models/stop`, `POST /api/models/switch`, `GET /api/models/progress`, `POST /api/device/scan`

---

## 4. Lightweight Frontend (`public/index.html`)
- Single-file HTML + Tailwind CDN + Lucide Icons (zero build step, fast on 2 GB RAM).
- **Dark & Light theme** toggle, responsive sidebar drawer for tablets/phones, and persistent top status bar (`BACKEND`, `MODE: ONLINE/LOCAL`, `PROVIDER`, `MODEL`, `APPROVALS`).
- **10 Sections:** Home/Dashboard, AI Chat (with SSE streaming), Agent Tasks, Tools & Skills, Workspace/Files, Model Manager, Memory, History, Security & Permissions, Settings.
- Prompts for the server Bearer token in an in-page modal (kept in volatile JS memory only).

---

## 5. Android APK Wrapper (`nexus-android-project/`)
Minimal zero-dependency Android WebView shell (`minSdk 26`, `targetSdk 34`):
- `settings.gradle` **must** include `google()` in both `pluginManagement.repositories` and `dependencyResolutionManagement.repositories` so Android Gradle Plugin `8.2.2` resolves cleanly.
- `gradle/wrapper/gradle-wrapper.properties` pinned to `gradle-8.2-bin.zip`.
- `MainActivity.java`: loads `file:///android_asset/index.html` with `setDomStorageEnabled(false)` and `INTERNET` permission.

---

## 6. Automated Verification (`tests/nexus.test.js`)
Write and run an automated Node.js test suite covering:
1. Online/offline `AIProviderLayer` error handling and SSE streaming.
2. Multi-step LLM autonomous planning, observation adaptation, approval pausing, and verification.
3. `WorkspaceManager` & `AndroidStorageAdapter` permission gating and path-traversal blocking.
4. `PermissionManager` (`shell_exec` permanently locked) and `terminal_run` allowlist + `script_run` execution.
5. `MemoryEngine` categories, CRUD, and context-aware retrieval.
6. `DeviceAdapter` (`/proc/meminfo` parsing) and `ModelManager` (2 GB RAM recommendation + honest `llama-server` health check failure when binary is absent).
7. Full HTTP integration tests (`127.0.0.1` binding, `401` unauthenticated rejection, hot model switching, `/api/chat`, and approval-gated `/api/workspace/write`).
