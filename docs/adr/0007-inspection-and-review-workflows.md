# ADR-0007: On-Device Binary and Package Inspection Workflows

## Status
Accepted

## Context
Android APK, DEX, native binary, and packet inspection needs deterministic static parsers that run on device without relying on external desktop inspection servers or hand-wavy model guesses.

## Decision
- Implement core analyzers in `aissistant-inspect` (APK/AXML decoding, DEX scanning, ELF/binary analysis, PCAP inspection, managed/ASAR/WASM inspection, and Frida templates) backed by thin Java facades (`com.aissistant.app.runtime.ApkInspector` and `com.aissistant.app.inspect.*`).
- Bind inspect outputs to concrete file paths, decoded manifests, permissions, exported components, native ABI listings (`lib/<abi>/*.so`), and SHA-256 digests.
- Pair the tools with focused inspection skills under `app-src/assets/agent/skills/inspect-*.md`.

## Consequences
- Self-contained static analysis for Android and native artifacts directly inside Non-Root and Root sessions.
- Inspection reports cite observed hashes and paths rather than inferred symbol behavior.

## Evidence
- Unit tests: `InspectionAndReviewWorkflowsTest`, `AndroidInspectEngineTest`, `BinaryInspectEngineTest`, `FridaInspectEngineTest`, `ArtifactAndNetworkInspectTest`
