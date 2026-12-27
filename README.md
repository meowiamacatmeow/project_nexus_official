# NEXUS — Offline-First Android AI Agent

NEXUS is a modular, offline-first personal AI agent and sandboxed workspace for Android, built natively with Kotlin, Jetpack Compose, and Material 3. It automatically detects device RAM, CPU, ABI, and free storage to run efficiently on low-memory devices (2 GB RAM+) and scale model recommendations to higher-RAM hardware.

## Architecture

Instead of bundling a background Node.js server and WebView shell, all NEXUS layers run **in-process** to minimize RAM usage (no embedded HTTP server or bearer token is needed):

| Layer | Location | Responsibility |
| --- | --- | --- |
| **UI & Navigation** | `com.example.MainActivity`, `com.example.nexus.ui.*` | Adaptive navigation drawer/rail, persistent Online/Offline toggle, 12 screens (Dashboard, Chat, Agent Tasks, Tools & Skills, Workspace, Terminal, Model Manager, Memory, History, Security, Permissions, Settings) plus a skippable 7-step first-run Setup Wizard. |
| **Pluggable Terminal Backends** | `com.example.nexus.terminal.*`, `TermuxBridge` | Common `ShellBackend` interface (`start`, `run`, `stop`, `status`) with switcher: (1) Kotlin sandbox (`nexus-sh`), (2) Inbuilt Linux (`proot` arm64 — setup UI, resumable rootfs download, SHA-256 check, workspace-only bind mount; `libproot.so` NOT bundled in this build), (3) External Termux (`RUN_COMMAND` with 3 explicit checks + non-exported `TermuxResultReceiver` `PendingIntent` output capture). |
| **Agent Core** | `com.example.nexus.agent.AgentCore` | Iterative Plan -> Tool -> Approval -> Verify loop (max 5 tool steps), compact prompts for small local models, balanced `{...}` JSON repair, single strict-JSON retry, and transparent `DETERMINISTIC_FALLBACK` trace logging. |
| **AI Providers** | `com.example.nexus.ai.AiProviderLayer` | **Local `llama.cpp`** (OpenAI-compatible `http://127.0.0.1:8080`, 180s read timeout), **OpenRouter Cloud** (SSE streaming), and **Gemini** (optional extra via Firebase AI Logic + App Check, with failover). |
| **Model Manager & Termux** | `com.example.nexus.models.*`, `com.example.nexus.device.*` | Always-on hardware auto-detection (`/proc/meminfo` + `ActivityManager`, `StatFs`, `/proc/cpuinfo`, ABI) driving dynamic fit scoring (`SMOOTH` / `TIGHT` / `INCOMPATIBLE`), resumable HTTP `Range` downloads with pre-registration size & SHA-256 verification, and `TermuxBridge` (`RUN_COMMAND` start/stop). |
| **Tool Registry** | `com.example.nexus.tools.*` | 21 built-in tools plus user-created custom skills backed by Room, all executed on `Dispatchers.IO` and gated by `PermissionManager`. |
| **Workspace & SAF** | `com.example.nexus.workspace.WorkspaceManager` | Canonical-path-confined `nexus_workspace/` (API 24+ bounded 256 KB reads) and `AndroidStorageAdapter` (zero-permission app Documents + optional persistable SAF `OpenDocumentTree`). |
| **Memory & Persistence** | `com.example.nexus.data.*`, `com.example.nexus.memory.*` | Room SQLite (`conversations`, `chat_messages`, `memory_items`, `agent_tasks`, `notes`, `reminders`, `custom_skills`, `audit_logs` capped at 500 rows) and DataStore Preferences. |
| **Onboarding & Permissions** | `com.example.nexus.onboarding.*`, `com.example.nexus.security.*` | First-run 7-step setup wizard (all steps skippable, re-openable from Settings), live Permissions Status screen (`ON_RESUME` re-checks), per-app allowlist without "Allow All", risky actions (`send`, `pay`, `delete`, `install`, `post`, `settings changes`) locked to `ASK`/`DENY`, `shell_exec` permanently locked to `DENY`, and `SecureKeyStore` (Android Keystore AES-256-GCM for the OpenRouter API key). |

## Setup

### 1. Default Provider & Online/Offline Switching
- On first launch (when no provider was explicitly chosen), NEXUS defaults to **Local `llama.cpp`** if a `.gguf` file is present in `nexus_models/`, and **OpenRouter Cloud** otherwise.
- Use the **Online / Offline** pill button in the top bar (or in **Settings**) to toggle between Local `llama.cpp` and your last-used online provider (`OpenRouter` or optional `Gemini`).
- To use **OpenRouter**, paste your `sk-or-v1-...` key in **Settings** and tap **Save Encrypted**. It is encrypted at rest using Android Keystore (`AES/GCM/NoPadding`, 256-bit) and fails closed (never written in plaintext).
- **Gemini** is kept as an optional extra via Firebase AI Logic (no `GEMINI_API_KEY` environment variable required).

### 2. Local Inference via Termux
Android's SELinux and Google Play policies prevent launching unbundled native binaries from app storage. To run local GGUF models:
1. Install **Termux** (`com.termux`) and make sure `llama-server` (from `llama.cpp`) is on Termux's `PATH`.
2. Enable external app commands in Termux:
   ```sh
   echo "allow-external-apps=true" >> ~/.termux/termux.properties
   ```
   Then restart Termux.
3. Download a `.gguf` model in **Model Manager** (stored under `Android/data/com.aistudio.nexus.kqvrtx/files/nexus_models/` when external storage is available).
4. Tap **Start in Termux** (grant `com.termux.permission.RUN_COMMAND` when prompted) or tap **Copy Cmd** to paste the command into Termux manually.

> **Android 11+ note:** Scoped storage may block Termux from reading `Android/data/<package>/files/` directly. If `llama-server` reports permission denied on Android 11+, copy the `.gguf` file into Termux's `$HOME/models/` or shared storage and run the command from Termux.

### 3. Restricting the Google API Key (Before Publishing)
Before publishing the project publicly, restrict the API key in `app/google-services.json` inside **Google Cloud Console -> APIs & Services -> Credentials**:
- **Application restriction:** Android apps
- **Package name:** `com.aistudio.nexus.kqvrtx`
- **SHA-1 fingerprint:** add both your debug certificate (`BF:F4:23:2B:E2:3C:BE:4B:C3:65:9A:C7:90:01:5F:8B:AB:A0:76:D2`) for testing and your upload/release signing certificate before release.
- **API restriction:** limit to the Firebase / Firebase AI Logic APIs used by the app.

## Permissions & Privacy

- `INTERNET`, `ACCESS_NETWORK_STATE` — cloud AI providers and GGUF downloads.
- `POST_NOTIFICATIONS` *(optional runtime permission, Android 13+)* — requested in the Setup Wizard for background model download and approval alerts.
- `com.termux.permission.RUN_COMMAND` *(optional runtime permission)* — requested only when tapping **Start in Termux** / **Stop**.
- **Scoped package visibility (`<queries>` MAIN/LAUNCHER):** populates the opt-in per-app allowlist without requesting `QUERY_ALL_PACKAGES`.
- **No broad storage permissions** (`READ_EXTERNAL_STORAGE`, `READ_MEDIA_*`) — shared folders use Android's Storage Access Framework (`OpenDocumentTree`).
- **Phone Control deep-links:** Accessibility, App Info ("Allow restricted settings" on Android 13+), Overlay, and Battery Optimization open Android Settings directly for explicit user consent; Restricted Settings cannot be read via public Android APIs and is shown as a manual verification step.
- **Risky action safety locks:** `send`, `pay`, `delete`, `install`, `post`, and `settings changes` (plus `workspace_delete`) default to `ASK`, cannot be set to `ALLOW` from the wizard or Security matrix, and always require approval.
- **Backups disabled:** `android:allowBackup="false"`, and both `backup_rules.xml` and `data_extraction_rules.xml` explicitly exclude `database`, `sharedpref`, `file`, `root`, and `external` domains from cloud backup and device transfer.
- **Cleartext traffic guard:** non-loopback `http://` URLs are rejected for AI endpoints and GGUF downloads (only `https://` or `http://127.0.0.1` / `localhost` are permitted).

## Known Limitations

- **In-app Terminal backends:**
  - **Kotlin Sandbox (`nexus-sh`, `READY`):** pure Kotlin/JVM POSIX-style shell confined to `nexus_workspace/`.
  - **Inbuilt Linux (`proot`, `NOT BUNDLED`):** `app/src/main/jniLibs/arm64-v8a/libproot.so` is not bundled in this build, and automatic `.tar.gz` extraction into an executable rootfs is not implemented (Play Policy forbids downloading native ELF binaries at runtime). The setup screen honestly reports missing items and supports resumable HTTPS rootfs download, SHA-256 verification, workspace-only bind-mount preview (`<workspace>:/workspace`), and **Remove environment**.
  - **External Termux (`RUN_COMMAND`):** checks Termux installation, `RUN_COMMAND` permission, and `allow-external-apps=true` (cannot be read directly from Android sandbox; flips to verified on first `PendingIntent` reply or failed on `SecurityException`). Captures `stdout`, `stderr`, and `exitCode` via a non-exported `TermuxResultReceiver`.
- **Agent `linux_command` tool:** restricted to `proot` and `termux` backends only (never Kotlin sandbox). Always opens an approval dialog showing exact command, backend, workspace path, and risk tags (`DELETE`, `INSTALL`, `CHMOD/PERM`, `NETWORK`), and logs every run to the audit log. AI `shell_exec` stays permanently locked to `DENY`.
- **Agent `terminal_run` tool (`EMULATED`):** stays restricted to 8 read-only diagnostic commands (`pwd`, `ls`, `whoami`, `uname`, `df`, `free`, `date`, `node -v`).
- **Sandboxed scripts (`.nx` only):** `script_run` and `nx` interpret 6 directives (`ECHO`, `CALC`, `SET`, `READ`, `LIST`, `NOTE`) with a 5-second timeout. Direct `.js` and `.py` execution is intentionally blocked.
- **Custom model URLs:** Custom direct-URL catalog entries are kept in memory for the current session (downloaded `.gguf` files stay on disk).
- **Package `namespace` vs. `applicationId`:** The Android `applicationId` (app identity on device, Play Store, and Firebase) is `com.aistudio.nexus.kqvrtx`. The Gradle `namespace` (`com.example`) and `com/example/` source path are kept for compatibility with the project build template and generated `R` class.

## Running Tests

```sh
./gradlew :app:testDebugUnitTest
```

If Maven Central rate-limits Robolectric runtime jar downloads (HTTP 429), pass Google's Maven Central mirror:

```sh
./gradlew :app:testDebugUnitTest -Drobolectric.dependency.repo.url=https://maven-central.storage-download.googleapis.com/maven2
```
