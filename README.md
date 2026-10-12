# AI-ssistant

AI-ssistant is a chat-first Android assistant. It connects to an OpenAI-compatible provider, keeps
chat state locally, and can execute user-requested device automation through root and Accessibility
when those capabilities are enabled on the device.

## Requirements

- Android 8.0+ device (minSdk 26). Root is optional for UI-only work and required for root-shell
  operations. Developed against Android 16 (targetSdk 35).
- JDK 17 or newer.
- Android SDK build-tools 35.0.0 and platform android-35.
- Gradle Wrapper 8.9 with Android Gradle Plugin 8.7.3.

## Build

```powershell
.\gradlew.bat :app:assembleDebug      # app\build\outputs\apk\debug\app-debug.apk
.\gradlew.bat :app:assembleRelease    # app\build\outputs\apk\release\app-release.apk

.\build.ps1                           # release\AI-ssistant-<version>.apk
.\build.ps1 -Deploy                   # build then adb install -r
.\build.ps1 -Deploy -Serial <serial>  # choose device explicitly
.\build.ps1 -Sdk "C:\Android\Sdk"     # explicit SDK path
.\tests\run-reliability.ps1            # desktop regression checks
```

Set SDK path in `local.properties` (`sdk.dir=...`). Copy `keystore.properties.example` to
`keystore.properties` before creating a signed release. Both files are ignored by Git.

`app/build.gradle` maps Android's `main` source set to `app-src/`. This preserves the existing
project layout without duplicating source files.

## Project layout

```text
app/                                  Gradle module and build configuration
app-src/
  manifest/AndroidManifest.xml        app components and permissions
  res/                                localized resources, icons, themes, service config
  src/com/aissistant/app/
    MainActivity.java                 Activity composition, navigation, and UI event wiring
    AgentDocuments.java               packaged Markdown instruction loader and validator
    AgentPrompt.java                  model prompt composer for stable assets plus run context
    AgentSkills.java                  task-skill catalog parser and focused guide router
    AiClient.java                     OpenAI-compatible streaming client and retry handling
    RootShell.java                    persistent root-shell process, timeout, output cap
    AgentA11y.java                    Accessibility bridge for target-app observation/actions
    AgentBorder.java                  non-touchable target-app operation indicator
    OverlayView.java / OverlayHub.java floating chat panel and application-scoped state
    AgentService.java                 foreground service for an active run
    RunGuard.java                     loop and duplicate-command guard
    TaskRunPolicy.java                task phase and evidence-to-action policy
    AgentMemory.java                  compact task memory
    data/
      Store.java                      SharedPreferences keys and primitive settings
      ModelStore.java                 storage contract for provider/model configuration
      ModelRepository.java            provider/model persistence, selection, migration
      SessionLog.java                 append-only per-session journal and rolling backup
      SessionStore.java               storage contract for chat-session metadata
      SessionRepository.java          session loading, recovery, ordering, and persistence
    security/
      AppLock.java                    password hashing and verification only
tests/
  java/com/aissistant/app/            JVM reliability checks
docs/                                 audits and engineering notes
build.ps1 / build.cmd / deploy.cmd    Windows build and deployment entry points
```

## Runtime flow

```text
user prompt
  |
  +-- ModelRepository selects active model and fallback candidates
  +-- AiClient receives model output and tool requests
  +-- TaskRunPolicy and RunGuard constrain phases, repeats, timeouts, and evidence quality
  +-- RootShell or AgentA11y performs user-requested device work
  |
  v
persist evidence -> verify -> recover if needed -> reply
```

`$ <command>` in input executes a root command directly, without a model request.

## Agent instruction package

Runtime prompt and skill content is bundled from `app-src/assets/agent/`: `SOUL.md` for identity,
`AGENTS.md` for operating rules, and `skills/` for indexed focused guides. `AgentDocuments` validates
these assets at startup; both Gradle and `build.ps1` package them. Root [`AGENTS.md`](AGENTS.md) is a
contributor guide only and is never used as model context.

## Data and privacy

- Provider configuration, API keys, and chat metadata use private app storage.
- SessionLog writes recoverable per-session JSONL under app-private files storage.
- Attachments are stored in the app's private/external app-specific directory.
- The selected model provider receives only the request payload assembled for that run.
- Build outputs, local signing files, local SDK configuration, and `tmp-*` diagnostic captures are
  ignored by Git.
