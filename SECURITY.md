# Security Policy

## Supported Versions

Security fixes are applied to the `main` branch and the latest release (`v1.161.x` series). Please ensure you are testing on the newest build before reporting an issue.

| Version | Supported |
| :--- | :--- |
| `v1.161.x` / `main` | Yes |
| Older builds | No |

## Reporting a Vulnerability

Please **do not** open public GitHub issues for security vulnerabilities or exploitable bugs.

Report vulnerabilities privately using GitHub Private Vulnerability Reporting:

- https://github.com/RyanHidayat96/AI-ssistant/security/advisories/new

Include as much detail as possible so the report can be reproduced and fixed promptly:

- Affected component (for example, `aissistant-core` JNI boundary, `RootShell`, `AttachmentContentProvider`, or credential storage).
- App version and target device/Android API level.
- Step-by-step reproduction or proof-of-concept.
- Relevant redacted logs (`adb logcat`) if applicable.

## Security Architecture & Boundaries

`AI-ssistant` separates Android platform integration from core deterministic parsing, policy checks, and tool validation:

- **Rust Memory Safety & Isolated FFI:** All 7 domain crates (`aissistant-agent`, `aissistant-runtime`, `aissistant-execution`, `aissistant-platform`, `aissistant-data`, `aissistant-ui`, `aissistant-inspect`) enforce `#![forbid(unsafe_code)]`. `unsafe` JNI FFI code is isolated to `aissistant-core`.
- **Credential Storage & App Lock:** Provider API credentials are encrypted using `AndroidKeystoreProviderSecretStore`. Optional application lock protection uses PBKDF2 verification implemented in `aissistant-platform`.
- **Strict Per-Provider Request Isolation:** Error cooldowns and refusal recovery never forward conversation history or credentials across different configured providers.
- **Privileged Shell & Root Gate:** Root access is optional. When granted, root commands are gated by interactive user approval by default unless explicitly permitted.
- **Accessibility Isolation:** When `AgentA11y` is enabled, `AgentWindowFilter` excludes the app's own overlay window from node inspection to prevent self-triggering loops.
- **Content Provider Scoping:** Attached documents and media shared to external viewers are served through scoped `content://` URIs via `AttachmentContentProvider` (`grantUriPermissions="true"`, `exported="false"`).
