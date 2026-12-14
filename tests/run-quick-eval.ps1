param(
  [switch]$DumpPrompts,
  [switch]$DisableRust
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$Cache = Join-Path ([System.IO.Path]::GetTempPath()) "ai-ssistant-test-deps"
$Json = Join-Path $Cache "json-20240303.jar"
$Classes = Join-Path ([System.IO.Path]::GetTempPath()) ("ai-ssistant-quick-eval-" + $PID)

if (-not (Test-Path $Json)) {
  New-Item -ItemType Directory -Force -Path $Cache | Out-Null
  & curl.exe -k -L --fail --retry 2 -o $Json "https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar"
  if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

New-Item -ItemType Directory -Force -Path $Classes | Out-Null
try {
  $sources = @(
    (Join-Path $Root "app-src\src\rustanything\RustAnythingJson.java"),
    (Join-Path $Root "app-src\src\rustanything\AissistantCoreNative.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\RefusalController.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\AgentDocuments.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\ReleaseRollout.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\AgentPrompt.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\AgentSkills.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\DynamicWorkspaceLoader.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\AgentTools.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\ToolPolicy.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\MemoryRecord.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\AgentMemory.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\StorageMaintenance.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\ToolMemory.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\CapabilityCatalog.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\ReferenceReader.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\RootShell.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\AiClient.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\ProviderRetryPolicy.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\execution\ShellCommandShape.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\execution\ToolSourceRegistry.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\execution\ToolWorkspace.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\execution\FuzzyEditReplacer.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\execution\FileSnapshotStore.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\execution\LocalFileTools.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\runtime\CommandText.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\runtime\RunGuard.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\runtime\RuntimeDiagnostics.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\runtime\TaskRunPolicy.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\runtime\TaskStepController.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\runtime\UntrustedDataBoundary.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\runtime\ContextCompactor.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\runtime\AgentExecutionRouter.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\runtime\FencedToolCallParser.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\runtime\DoomLoopDetector.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\runtime\SubagentPrompt.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\data\ModelStore.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\data\ProviderSecretStore.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\data\ModelRepository.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\data\ProviderCooldownStore.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\data\run\TaskRun.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\data\run\RunEvent.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\data\run\PlanStep.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\data\run\Plan.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\data\run\Evidence.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\data\run\ToolContract.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\data\run\ToolInvocation.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\rea\ReaToolRegistry.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\local\LocalModelCatalog.java"),
    (Join-Path $Root "app-src\src\com\aissistant\app\local\LocalModelFiles.java"),
    (Join-Path $Root "tests\java\android\util\Log.java"),
    (Join-Path $Root "tests\java\com\aissistant\app\QuickAgentEvalTest.java")
  )

  & javac --release 11 -cp $Json -d $Classes @sources
  if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

  $javaArgs = @()
  $HostDll = Join-Path $Root "rust\aissistant-core\target\release\aissistant_core.dll"
  if ($DisableRust) {
    $javaArgs += "-Daissistant.rust.disable=true"
  } elseif (Test-Path $HostDll) {
    $javaArgs += "-Daissistant.rust.lib=$HostDll"
  }
  $javaArgs += @("-cp", "$Classes;$Json", "com.aissistant.app.QuickAgentEvalTest")
  if ($DumpPrompts) {
    $javaArgs = @("--enable-native-access=ALL-UNNAMED") + $javaArgs + "--dump-prompts"
  }
  & java @javaArgs
  exit $LASTEXITCODE
} finally {
  if (Test-Path $Classes) {
    Remove-Item -Recurse -Force $Classes -ErrorAction SilentlyContinue
  }
}
