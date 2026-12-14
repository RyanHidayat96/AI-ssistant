param()

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$Dll = Join-Path $Root "rust\aissistant-core\target\release\aissistant_core.dll"
if (-not (Test-Path $Dll)) {
  Write-Host "Building host aissistant_core.dll..." -ForegroundColor Cyan
  & cargo build --release --manifest-path (Join-Path $Root "rust\aissistant-core\Cargo.toml")
  if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

$Cache = Join-Path ([System.IO.Path]::GetTempPath()) "ai-ssistant-test-deps"
$Json = Join-Path $Cache "json-20240303.jar"
$Sdk = $env:AI_SSISTANT_SDK
if (-not $Sdk) {
  $sibling = Join-Path (Split-Path -Parent $Root) "Causentry\tools\sdk"
  if (Test-Path $sibling) { $Sdk = $sibling }
}
if (-not $Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$AndroidJar = Join-Path $Sdk "platforms\android-35\android.jar"
$RClasses = Join-Path $Root "rust\.record-cp\r-classes"
$Classes = Join-Path ([System.IO.Path]::GetTempPath()) ("ai-ssistant-cutover-" + $PID)
New-Item -ItemType Directory -Force -Path $Classes | Out-Null

$sources = @(
  (Join-Path $Root "app-src\src\rustanything\RustAnythingJson.java"),
  (Join-Path $Root "app-src\src\rustanything\AissistantCoreNative.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\security\AppLock.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ReferenceReader.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\AgentTools.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\AgentDocuments.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\AgentSkills.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\CapabilityCatalog.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\StorageMaintenance.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\local\LocalModelCatalog.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\local\LocalModelFiles.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\MemoryRecord.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\AgentMemory.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ToolMemory.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ChatBranch.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\DynamicWorkspaceLoader.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ReleaseRollout.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ToolPolicy.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\AgentWindowFilter.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\RefusalController.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\Hygiene.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\RootShell.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\AiClient.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ProviderRetryPolicy.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\execution\ShellCommandShape.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\execution\ToolSourceRegistry.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\execution\ToolWorkspace.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\execution\FuzzyEditReplacer.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\execution\FileSnapshotStore.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\execution\LocalFileTools.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\AgentExecutionRouter.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\AgentTeamBoard.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\SubagentPrompt.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\ContextCompactor.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\DoomLoopDetector.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\RunGuard.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\CommandText.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\ComposerIntent.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\ComposerIntentQueue.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\LiveStreamBuffer.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\OutcomeEffectLedger.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\RunActivitySummary.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\RunStreamCursor.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\RuntimeDiagnostics.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\TaskRunPolicy.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\TaskStepController.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\InvestigationLedger.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\UntrustedDataBoundary.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\ApkInspector.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\FencedToolCallParser.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\PlanCardRenderer.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\adapter\DeviceCapabilities.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\runtime\adapter\ToolAdapter.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\ProviderCooldownStore.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\SessionStore.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\SessionMetadata.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\SessionSearch.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\SessionLog.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\SessionExport.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\SessionRepository.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\ModelStore.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\ProviderSecretStore.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\ModelRepository.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\TaskRun.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\PlanStep.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\Plan.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\RunEvent.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\ToolContract.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\ToolInvocation.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\Evidence.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\TargetOperationLease.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\RecoveryState.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\RunRecord.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\data\run\DurableRunRepository.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\rea\ReaToolRegistry.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\rea\model\BinaryMetadata.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\rea\model\ProcedureInfo.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\rea\model\ReconstructionLedger.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\rea\model\EvidenceBundle.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\rea\engine\ReaLedgerEngine.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\rea\engine\ReaAndroidEngine.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\rea\engine\ReaBinaryEngine.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\rea\engine\ReaFridaEngine.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\rea\engine\ReaManagedEngine.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\rea\engine\ReaArtifactEngine.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\rea\engine\ReaNetworkEngine.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\rea\adapter\ReaToolAdapter.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ui\theme\AppTheme.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ui\render\CollapsibleThinkingView.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ui\render\CodeBlockCardView.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ui\render\TableScrollRenderer.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ui\render\MarkdownBlockParser.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ui\render\InlineMarkdownParser.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ui\drawer\SessionItem.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ui\drawer\SessionTimeGrouper.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ui\model\ToolPresentation.java"),
  (Join-Path $Root "app-src\src\com\aissistant\app\ui\format\ResponseStyleFormatter.java"),
  (Join-Path $Root "tests\java\android\util\Log.java"),
  (Join-Path $Root "tests\java\com\aissistant\app\RustCoreCutoverTest.java")
)

& javac --release 11 -cp "$Json;$AndroidJar;$RClasses" -d $Classes @sources
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
try {
  & java "-Daissistant.rust.lib=$Dll" "-Daissistant.rust.require=true" -cp "$Classes;$Json" com.aissistant.app.RustCoreCutoverTest
  exit $LASTEXITCODE
} finally {
  Remove-Item -Recurse -Force $Classes -ErrorAction SilentlyContinue
}
