# Port map: AI-ssistant

20 of 28 units have a Rust port; no original changed since it was recorded.

## Ports

| Unit | Crate | In Rust | Kept in the original | Cases | Last diff | Original |
| --- | --- | --- | --- | ---: | ---: | --- |
| `app-src/src/com/aissistant/app/data/SessionExport.java` | `rust/data-session-export-rs` | `sanitizeFileNameTitle`, `isSensitiveExportKey`, `sha256Hex` | `create`, `createLegacy`, `fileName`, `read`, `markdown` | 692 | 692/692 | unchanged |
| `app-src/src/com/aissistant/app/data/SessionLog.java` | `rust/data-session-log-rs` | `safe` | - | 228 | 228/228 | unchanged |
| `app-src/src/com/aissistant/app/data/SessionSearch.java` | `rust/data-session-search-rs` | `parseScopeName`, `parseTerm`, `matchesBubbleFields` | `parse`, `find` | 752 | 752/752 | unchanged |
| `app-src/src/com/aissistant/app/data/run/DurableRunRepository.java` | `rust/data-run-repo-rs` | `validRunId` | - | 233 | 233/233 | unchanged |
| `app-src/src/com/aissistant/app/data/run/Evidence.java` | `rust/data-evidence-rs` | `contentAddressedId`, `boundedSnippet` | `fromJson` | 444 | 444/444 | unchanged |
| `app-src/src/com/aissistant/app/data/run/PlanStep.java` | `rust/data-planstep-rs` | `isStepDescriptionWordBounded`, `normalizeStepDescription` | `fromJson` | 458 | 458/458 | unchanged |
| `app-src/src/com/aissistant/app/execution/` | `rust/execution-rs` | `hasBackgroundProcess`, `normalizeKnownToolInvocation`, `bootstrap`, `resolverOverrides`, `truncateOutput`, `truncateOutputWithLimits`, `formatToolError`, `isJobActive`, `markJobTerminated`, `clearJobs` | `classify`, `deleteSelectedEphemeral`, `cleanupCandidates`, `validate`, `curated`, `validateShellPreflight`, `isPathContained`, `createScratchDirectory`, `safeResolve`, `safeReadFile`, `safeWriteFile`, `safeDelete`, `registerJob`, `getJob`, `listJobs` | 1473 | 1473/1473 | unchanged |
| `app-src/src/com/aissistant/app/rea/` | `rust/rea-rs` | `normalizeToolName`, `totalToolCount`, `hasTool`, `clusterFor`, `effectClassFor`, `descriptionFor`, `toolsForCluster` | `allToolNames`, `schemaFor` | 1301 | 1301/1301 | unchanged |
| `app-src/src/com/aissistant/app/rea/adapter/` | `rust/rea-adapter-rs` | `launchesTargetApp` | - | 218 | 218/218 | unchanged |
| `app-src/src/com/aissistant/app/rea/engine/` | `rust/rea-engine-rs` | `isValidPackageName`, `isValidProcessTarget`, `isValidActivityComponent`, `commandFailed`, `demangleSymbol`, `decodeElfMachineName`, `templateScript`, `buildNativeTraceScriptStatic`, `extractEvmSelectors`, `wasmSectionNameById` | - | 1829 | 1829/1829 | unchanged |
| `app-src/src/com/aissistant/app/rea/model/ReconstructionLedger.java` | `rust/rea-model-rs` | `computeCoveragePercentage` | `fromJson` | 155 | 155/155 | unchanged |
| `app-src/src/com/aissistant/app/runtime/CommandText.java` | `rust/runtime-command-rs` | `extractCommands`, `stripFences`, `display`, `firstLine` | - | 908 | 908/908 | unchanged |
| `app-src/src/com/aissistant/app/runtime/InvestigationLedger.java` | `rust/runtime-investigation-rs` | `transitionTier`, `isClaimVerified`, `modelRecord`, `historicalRecord` | - | 995 | 995/995 | unchanged |
| `app-src/src/com/aissistant/app/runtime/PlanCardRenderer.java` | `rust/runtime-plancard-rs` | `renderReaCard` | `renderLiveProgress`, `renderFinalReport` | 255 | 255/255 | unchanged |
| `app-src/src/com/aissistant/app/runtime/TaskRunPolicy.java` | `rust/runtime-policy-rs` | `maxAgentTurns`, `modeNameOf`, `isDiagnosisReport`, `requiresUiBaselineForTask`, `shouldRouteUiProbeToAccessibility`, `looksLikeRefusal`, `isContinuation`, `isShortFollowup`, `looksLikeConfirmationQuestion`, `followup`, `requiresFocusedPlan`, `focusedPlanDetails`, `focusedPlanMissing`, `wasNotExecuted`, `failed`, `toolPhase`, `shellPhase` | `forTask`, `modeOf` | 3749 | 3749/3749 | unchanged |
| `app-src/src/com/aissistant/app/runtime/TaskStepController.java` | `rust/runtime-step-rs` | `mayHaveSideEffect` | `fromJson`, `validateToolCall` | 277 | 277/277 | unchanged |
| `app-src/src/com/aissistant/app/runtime/UntrustedDataBoundary.java` | `rust/runtime-boundary-rs` | `containsPromptInjection`, `sanitizePromptInjection`, `redactSensitiveData`, `containsSensitiveData`, `wrap` | - | 1158 | 1158/1158 | unchanged |
| `app-src/src/com/aissistant/app/security/` | `rust/security-rs` | `deriveHex`, `verifyPassword` | `create`, `verify`, `wipe` | 496 | 496/496 | unchanged |
| `app-src/src/com/aissistant/app/ui/format/` | `rust/format-rs` | `stripAiSlop`, `isZeroSlopCompliant`, `formatActionableReport` | - | 780 | 780/780 | unchanged |
| `app-src/src/com/aissistant/app/ui/theme/` | `rust/theme-rs` | `relativeLuminance`, `contrastRatio`, `isWcagAaCompliant` | - | 271 | 271/271 | unchanged |

## Not ported yet

In the order `analyze` suggests.

| Unit | Lines | Exports | Readiness |
| --- | ---: | ---: | ---: |
| `app-src/src/com/aissistant/app/ui/model/` | 93 | 1 | 86 |
| `tests/java/android/util/` | 13 | 8 | 100 |
| `app-src/src/com/aissistant/app/ui/drawer/` | 245 | 7 | 67 |
| `app-src/src/com/aissistant/app/ui/overlay/` | 130 | 0 | 75 |
| `app-src/src/com/aissistant/app/ui/composer/` | 286 | 4 | 56 |
| `app-src/src/com/aissistant/app/runtime/adapter/` | 404 | 3 | 64 |
| `app-src/src/com/aissistant/app/ui/render/` | 501 | 11 | 25 |
| `app-src/src/com/aissistant/app/` | 15300 | 21 | 0 |

Regenerate with `rust-anything map --write`. Commit this file: when the original changes upstream, the next map marks every port whose recording it outdated.
