# AI-ssistant Operational Runbook

This runbook provides complete operational procedures for installing, configuring, verifying, diagnosing, and maintaining the `AI-ssistant` (`com.aissistant.app`) autonomous agent runtime on Android devices.

---

## 1. System Overview and Architecture

AI-ssistant is an autonomous, uncensored mobile agent runtime designed for rooted Android environments. It ports the reasoning, planning, and task execution disciplines of OpenAI Codex into an Android-native architecture:

- **Durable Event-Sourced State (`com.aissistant.app.data.run.*`)**: Run records, plans, events, tool invocations, and evidence handles are written atomically to disk (`.tmp` $\rightarrow$ `sync()` $\rightarrow$ atomic rename to `.json`) with automatic `.bak` backups.
- **Serial Execution Loop (`com.aissistant.app.runtime.*`)**: Strict 7-step loop enforcing one model turn per step, tool batch bounds, wall-time limits, and decision-focused investigation stops.
- **Capability-Gated Native Adapters (`com.aissistant.app.runtime.adapter.*`)**: Non-core capabilities (computer-use, browser automation, deep research, visualization) use native Android APIs (Accessibility, local CDP, keyless MCP, VectorDrawable/SVG). Zero desktop Node, Electron, or Playwright runtimes are bundled.
- **Uncensored Stance**: Zero refusal gates, zero moralizing commentary, zero `authoriz*` prohibition tokens. The user's explicit instruction is the highest directive.

---

## 2. Installation and Deployment

### 2.1 Sideloading via ADB

Connect your Android device via USB or wireless debugging:

```bash
# Verify device connection
adb devices

# Install release APK with replacement flag (-r)
adb install -r release/AI-ssistant-v1.115.0.apk
```

### 2.2 Verifying Installation

Verify that the package is recognized and active:

```bash
adb shell pm path com.aissistant.app
# Expected output: package:/data/app/.../com.aissistant.app.../base.apk
```

---

## 3. Permission and Capability Setup

AI-ssistant dynamically probes device capabilities at runtime and only exposes tool adapters when prerequisites are satisfied.

### 3.1 Root Shell Access (`CAP_ROOT_SHELL`)
- **KernelSU / APatch / Magisk**: Open your root manager app and grant Superuser permission to `AI-ssistant`.
- **Verification**: Run `su -c id` in terminal or trigger a basic shell command in the app. Ensure UID is `0 (root)`.

### 3.2 Accessibility Service (`CAP_ACCESSIBILITY`)
Required for UI observation and computer-use automation (`input tap`, `input swipe`, view hierarchy dumps):
1. Open Android **Settings** $\rightarrow$ **Accessibility** $\rightarrow$ **Downloaded Apps**.
2. Select **AI-ssistant Accessibility Service** and toggle **ON**.
3. Confirm system permission dialogs.

### 3.3 Storage Access (`CAP_STORAGE`)
Required for workspace directories and evidence persistence:
1. Open Android **Settings** $\rightarrow$ **Apps** $\rightarrow$ **AI-ssistant** $\rightarrow$ **Permissions**.
2. Grant **Files and Media / All Files Access** (`MANAGE_EXTERNAL_STORAGE`).

---

## 4. Provider and Model Configuration

AI-ssistant communicates with LLM providers using OpenAI-compatible HTTP/SSE endpoints.

### 4.1 Recommended Provider Chains
- **Local Proxy Chain**: `free-llm-router` (:8686) $\rightarrow$ wrapper (:8687) $\rightarrow$ `headroom-ai[proxy]` (:8787) $\rightarrow$ `9Router` (:20128).
- **Direct Remote Providers**: DeepSeek, OpenAI, Anthropic, Gemini, Groq, or OpenRouter.

### 4.2 Rate Limit Recovery and Cooldowns
- The runtime automatically tracks HTTP 429 and provider cooldowns in `ProviderCooldownStore`.
- Cooldown timestamps and streak counters survive app restarts and process recreation.
- Tapping **Manual Resume** triggers one immediate live probe request. If it fails, the previous scheduled wait resumes without creating parallel request storms.

---

## 5. Offline Regression Verification

All test suites run locally and offline without contacting real LLM providers or external networks.

### 5.1 Running the Full Test Suite

Execute the regression runner from the repository root:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tests/run-reliability.ps1
```

### 5.2 Test Suite Matrix

| Test Suite | Scope & Verification | Target Invariant |
|---|---|---|
| `ProviderRecoveryTest` | Outage classification (DNS/TLS/408/5xx), backoff, cooldown store, restart persistence | Connection resilience |
| `DeterministicModelLoopTest` | Serial 7-step loop, tool batching, malformed calls, cancellation, partial side effects | Bounded execution |
| `ToolContractAndSandboxTest` | Tool schemas, sandbox boundaries, preflight checks, 1.5k+2.5k truncation, background jobs | Execution containment |
| `EvidenceDisciplineTest` | 4 relation tiers, content-addressed IDs, decision-focused stops, memory promotion filters | Factual integrity |
| `ContextCompactionAndBoundaryTest` | Compaction under token pressure, untrusted evidence boundary, prompt injection neutralization | Context budget |
| `InspectionAndReviewWorkflowsTest` | 5-point threshold code review, Android APK manifest/permission/ABI inspection | Diagnostic review |
| `PlanEngineAndActivityUxTest` | Single active step invariant, 5–7 word steps, live progress bubble, expandable final report | Plan discipline |
| `CapabilityAdaptersTest` | Capability probing, dynamic adapter registry, missing prerequisite rejection, native execution | Native modularity |
| `AgentReliabilityTest` | End-to-end integration, zero `authoriz*` tokens, streaming parse, persistent shell marker | Overall reliability |

All 9 suites must return **PASS** with zero failures.

---

## 6. Inspecting Failure Artifacts and Diagnostics

### 6.1 Run Storage Location
Persistent run records are stored in the app's internal files directory:
```
/data/data/com.aissistant.app/files/runs/
  ├── run_<timestamp>_<id>.json     # Primary run record
  └── run_<timestamp>_<id>.json.bak # Atomic backup copy
```

### 6.2 Scratch Workspace & Logs
- **Scratch Workspace**: `/data/data/com.aissistant.app/files/scratch/<runId>/`
  Contains temporary files, intermediate decompilation artifacts, and execution logs.
- **Evidence Files**: `/data/data/com.aissistant.app/files/agent-memory/<sessionId>/`
  Contains content-addressed raw evidence (`e-<timestamp>-<seq>.txt`) and index logs (`evidence-index.jsonl`).
- **Durable Learnings**: `/data/data/com.aissistant.app/files/agent-memory/learnings.jsonl`
  Contains verified, reusable device facts promoted across sessions.

### 6.3 Recovery State Inspection
If a task run is interrupted by OS process termination or an upstream provider outage, inspect `recovery_state` in the run JSON:
- `provider_wait_until_ms`: Timestamp until provider cooldown expires.
- `background_job_pid`: Tracked PID of ongoing detached operations.
- `partial_tool_effect`: Indicates whether mutations were partially applied before interruption.
- `is_cancelled`: User stop signal flag.

---

## 7. Interpreting Activity Cards and Progress Bubbles

The UI replaces flat text streaming with structured mobile dark-theme activity cards:

### 7.1 Live Progress Bubble (Active Runs)
Rendered by `PlanCardRenderer.renderLiveProgress`:
- **Status Header**: `⚡ Working on step 2 of 4 (45s elapsed)`
- **Collapsible Plan Progress (`<details>`)**:
  * `✔ [completed]`: Step finished with verified outcome.
  * `▶ [active]`: The single step currently executing.
  * `⏳ [pending]`: Steps queued for subsequent turns.
  * `✖ [blocked]` / `↷ [skipped]`: Halted or skipped steps.
- **Current Step Callout**: Shows active 5–7 word goal.

### 7.2 Expandable Final Report Card (Terminal Runs)
Rendered by `PlanCardRenderer.renderFinalReport`:
- **Outcome Badge**: `✅ Task Completed`, `⏹ Task Stopped`, `⛔ Task Blocked`, or `❌ Task Failed`.
- **Duration Summary**: Total elapsed time and completed step ratio.
- **Step Timeline**: Expandable breakdown of all steps with linked evidence IDs (`ev_<hash>`).
- **Evidence & Artifacts**: File paths, SHA-256 hashes, and verified output handles.
- **Log Preservation**: The final card replaces the live progress bubble in the UI view, but all underlying raw transcript entries, tool outputs, and evidence files remain intact in storage.

---

## 8. Package Hygiene and Release Verification

### 8.1 Verifying APK Signature
```bash
"build-tools/35.0.0/apksigner.bat" verify --verbose release/AI-ssistant-v1.115.0.apk
```
Must return:
- `Verified using v1 scheme (JAR signing): true`
- `Verified using v2 scheme (APK Signature Scheme v2): true`
- `Signer #1 certificate DN: ...`

### 8.2 Clean Package Verification
Verify that release APK excludes reference material:
```bash
python -c "
import zipfile
z = zipfile.ZipFile('release/AI-ssistant-v1.115.0.apk')
forbidden = ['.exe', '.dll', '.asar', 'codex-brain', 'node_modules', 'Test.class']
found = [n for n in z.namelist() if any(f in n for f in forbidden)]
assert not found, f'Forbidden artifacts found: {found}'
print('Package hygiene verified: 0 desktop or test artifacts.')
"
```
