# Repository Guidelines

## Project Structure & Module Organization

`app/build.gradle` maps the Android `main` source set to `app-src/`; do not duplicate Android source under `app/`. `MainActivity` composes programmatic screens and delegates persistence to `data/`, app locking to `security/`, execution helpers to `execution/`, and pure task policy to `runtime/`. Keep cross-package APIs narrow and public only when another package needs them.

Runtime model instructions are not Java string literals. `app-src/assets/agent/SOUL.md` defines stable identity; `AGENTS.md` contains operating rules; `skills/catalog.tsv` supplies IDs, descriptions, and router keywords; `skills/<id>.md` holds detailed guides. `AgentDocuments`, `AgentPrompt`, and `AgentSkills` load and validate that package. Update catalog and matching guide together.

## Build, Test, and Development Commands

- `./tests/run-reliability.ps1` compiles pure Java runtime code and runs `AgentReliabilityTest`.
- `./gradlew.bat :app:assembleDebug :app:lintDebug` builds the debug APK and runs Android lint.
- `./build.ps1 -Sdk "<Android SDK path>"` creates signed APK under `release/` through the standalone Android toolchain.
- `./build.ps1 -Sdk "<Android SDK path>" -Deploy -Serial <device>` builds and installs it.
- `./deploy.cmd` uses the configured local SDK and device serial, then launches the app.

## Coding Style & Naming Conventions

Use Java 11, four-space indentation, package names under `com.aissistant.app`, and one responsibility per class. Keep platform-independent logic in `runtime/`, `data/` interfaces, or `execution/` so `AgentReliabilityTest` can compile it without Android. `MainActivity` may wire features but must not absorb persistence or shell-policy logic. Android strings belong in `res/values/strings.xml` and `res/values-in/strings.xml`.

## Testing Guidelines

Run `tests/run-reliability.ps1` after changes to pure Java behavior or agent assets. Run Gradle build and lint after Android, manifest, resource, asset, or build-pipeline changes. Prompt/skill changes must retain deterministic catalog IDs, valid Markdown assets, and test coverage for routing or required text.

## Commit & Pull Request Guidelines

Recent history uses concise imperative titles, commonly `feat:` or `refactor:`. Keep commits scoped to one behavior and do not include generated `build/`, `app/build/`, `release/`, local SDK files, keystores, or diagnostic captures. No pull request template is present; describe changed behavior and executed checks in review text.