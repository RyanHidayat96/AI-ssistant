param(
  [switch]$DisableRust
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$Cache = Join-Path ([System.IO.Path]::GetTempPath()) "ai-ssistant-test-deps"
$Json = Join-Path $Cache "json-20240303.jar"
# Keep test bytecode out of Gradle/IDE output folders. Java language tooling can hold those
# classes open on Windows while this standalone check recompiles them.
$Classes = Join-Path ([System.IO.Path]::GetTempPath()) ("ai-ssistant-reliability-" + $PID)

if (-not (Test-Path $Json)) {
  New-Item -ItemType Directory -Force -Path $Cache | Out-Null
  & curl.exe -k -L --fail --retry 2 -o $Json "https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar"
  if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
New-Item -ItemType Directory -Force -Path $Classes | Out-Null

$sources = @(
  (Join-Path $Root "app-src\src\com\aissistant\core\NativeCodec.java"),
  (Join-Path $Root "app-src\src\com\aissistant\core\NativeCore.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\RefusalController.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\security\AppLock.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\AgentDocuments.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ReleaseRollout.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\AgentPrompt.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\AgentSkills.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\AgentTools.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ToolPolicy.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\AgentWindowFilter.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\OverlayHub.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ChatBranch.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\MemoryRecord.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\AgentMemory.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\StorageMaintenance.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ToolMemory.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\CapabilityCatalog.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ReferenceReader.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\execution\ShellCommandShape.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\execution\ToolSourceRegistry.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\execution\ToolWorkspace.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\CommandText.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\LiveStreamBuffer.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\RunGuard.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\RunActivitySummary.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\RunActivityTracker.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\RuntimeDiagnostics.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\RunActivityShadow.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\UiReadinessAdvisor.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\RunStreamCursor.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\ComposerIntent.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\ComposerIntentQueue.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\TurnSnapshot.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\AgentRunCoordinator.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\TaskStepController.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\OutcomeEffectLedger.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\InvestigationLedger.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/runtime/UntrustedDataBoundary.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/runtime/ContextCompactor.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/runtime/ApkInspector.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/runtime/PlanCardRenderer.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/runtime/adapter/DeviceCapabilities.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/runtime/adapter/ToolAdapter.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\DynamicWorkspaceLoader.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\execution\FuzzyEditReplacer.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\execution\FileSnapshotStore.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\execution\FastUiDriver.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\execution\PrivilegedUiProtocol.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\execution\LocalFileTools.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\DoomLoopDetector.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\SubagentPrompt.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\AgentTeamBoard.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\AgentTeamCoordinator.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\TaskRunPolicy.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\AgentExecutionRouter.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\ToolBatchExecutor.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\FencedToolCallParser.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\ModelStore.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\ProviderSecretStore.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\AttachmentHelper.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\WorkspaceRegistry.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\ModelRepository.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\SessionStore.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\SessionMetadata.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\SessionSearch.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\SessionLog.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\SessionExport.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\SessionRepository.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\TaskRun.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\PlanStep.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\Plan.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\RunEvent.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\ToolContract.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\ToolInvocation.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\Evidence.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\RecoveryState.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\TargetOperationLease.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\RunRecord.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\DurableRunRepository.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\AiClient.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ProviderRetryPolicy.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\ProviderCooldownStore.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\local\LocalModelCatalog.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\local\LocalModelFiles.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\local\LocalModelGuard.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\local\LocalOpenAiGateway.java"),
  (Join-Path $Root "tests\java\com\aissistant\app\LocalModelTest.java"),
  (Join-Path $Root "tests\java\com\aissistant\app\AgentExecutionRouterTest.java"),
  (Join-Path $Root "tests\java\com\aissistant\app\FencedToolCallParserTest.java"),
  (Join-Path $Root "tests\java\com\aissistant\app\AgentIntelligenceTest.java"),
  (Join-Path $Root "tests\java\com\aissistant\app\QuickAgentEvalTest.java"),
  (Join-Path $Root "tests\java\com\aissistant\app\AgentTeamworkTest.java"),
  (Join-Path $Root "tests\java\com\aissistant\app\FastUiDriverTest.java"),
  (Join-Path $Root "tests\java\com\aissistant\app\UiReadinessAdvisorTest.java"),
  (Join-Path $Root "tests\java\com\aissistant\app\ProviderRecoveryTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/DeterministicModelLoopTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/ToolContractAndSandboxTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/EvidenceDisciplineTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/ContextCompactionAndBoundaryTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/MemoryLifecycleAndStorageTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/TargetOperationLeaseTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/ReleaseRolloutAndDiagnosticsTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/InspectionAndReviewWorkflowsTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/PlanEngineAndActivityUxTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/RunEventLedgerTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/RunStreamRecoveryTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/CapabilityAdaptersTest.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/inspect/InspectToolRegistry.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/inspect/model/BinaryMetadata.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/inspect/model/ProcedureInfo.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/inspect/model/ReconstructionLedger.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/inspect/model/EvidenceBundle.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/inspect/engine/LedgerInspectEngine.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/inspect/engine/AndroidInspectEngine.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/inspect/engine/BinaryInspectEngine.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/inspect/engine/FridaInspectEngine.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/inspect/engine/ManagedInspectEngine.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/inspect/engine/ArtifactInspectEngine.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/inspect/engine/NetworkInspectEngine.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/inspect/adapter/InspectToolAdapter.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/InspectRegistryAndModelTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/LedgerInspectTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/AndroidInspectEngineTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/BinaryInspectEngineTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/FridaInspectEngineTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/ManagedInspectEngineTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/ArtifactAndNetworkInspectTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/InspectToolLoopIntegrationTest.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/ui/theme/AppTheme.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/ui/model/UiMessageItem.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/ui/model/ToolPresentation.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/ui/render/MarkdownBlockParser.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/ui/render/InlineMarkdownParser.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/ui/render/TableScrollRenderer.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/ui/render/CodeBlockCardView.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/ui/render/CollapsibleThinkingView.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/ui/render/BubbleViewFactory.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/ui/drawer/SessionItem.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/ui/drawer/SessionTimeGrouper.java"),
  (Join-Path $Root "app-src/src/com/aissistant/app/ui/format/ResponseStyleFormatter.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/UiThemeAndModelTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/UiProfessionalUxTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/BubbleLayoutAndRenderTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/MarkdownAstAndStreamTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/SessionDrawerTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/SessionHistoryAndExportTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/ComposerIntentQueueTest.java"),
  (Join-Path $Root "tests/java/com/aissistant/app/WritingStyleAndFormattingTest.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\RootShell.java"),
  (Join-Path $Root "tests\java\android\util\Log.java"),
  (Join-Path $Root "tests\java\com\aissistant\app\AgentReliabilityTest.java")
)

& javac --release 11 -cp $Json -d $Classes @sources
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$javaArgs = @()
$HostDll = Join-Path $Root "rust\target\release\aissistant_core.dll"
if ($DisableRust) {
  $javaArgs += "-Daissistant.rust.disable=true"
} elseif (Test-Path $HostDll) {
  $javaArgs += "-Daissistant.rust.lib=$HostDll"
  $javaArgs += "-Daissistant.rust.require=true"
}
$javaArgs += @("-cp", "$Classes;$Json", "com.aissistant.app.AgentReliabilityTest")
& java @javaArgs
exit $LASTEXITCODE
