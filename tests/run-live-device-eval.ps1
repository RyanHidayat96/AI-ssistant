param(
  [string]$DeviceSerial = "",
  [string]$BaseUrl = "",
  [string]$Model = "",
  [string]$ApiKey = "",
  [int]$TimeoutSec = 45
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($ApiKey) -and -not [string]::IsNullOrWhiteSpace($env:EVAL_API_KEY)) {
  $ApiKey = $env:EVAL_API_KEY
}

if ([string]::IsNullOrWhiteSpace($DeviceSerial) -and ([string]::IsNullOrWhiteSpace($BaseUrl) -or [string]::IsNullOrWhiteSpace($Model))) {
  Write-Host "Usage:"
  Write-Host "  1) Audit HP via ADB:  powershell -ExecutionPolicy Bypass -File tests\run-live-device-eval.ps1 -DeviceSerial 6a0706f0"
  Write-Host "  2) Live Model Probe:  powershell -ExecutionPolicy Bypass -File tests\run-live-device-eval.ps1 -BaseUrl https://9inference.cloud/v1/package -Model deepseek-v4.1-flash-1017 -ApiKey <KEY>"
  exit 2
}

$overallFailed = 0

if (-not [string]::IsNullOrWhiteSpace($DeviceSerial)) {
  Write-Host "=== ADB DEVICE AUDIT ($DeviceSerial) ==="
  $devLine = (& adb devices -l) | Select-String ([regex]::Escape($DeviceSerial))
  if (-not $devLine) {
    Write-Error "Device $DeviceSerial not connected."
    exit 1
  }
  Write-Host ("Device    : " + ($devLine.Line.Trim()))
  $ver = ((& adb -s $DeviceSerial shell dumpsys package com.aissistant.app) | Select-String 'versionCode=|versionName=' | ForEach-Object { $_.Line.Trim() }) -join " | "
  $appPid = (& adb -s $DeviceSerial shell pidof com.aissistant.app).Trim()
  $a11y = ((& adb -s $DeviceSerial shell dumpsys accessibility) | Select-String 'Bound services:|Crashed services:|com\.aissistant\.app' | ForEach-Object { $_.Line.Trim() }) -join " | "
  $crashes = @((& adb -s $DeviceSerial logcat -d) | Select-String 'FATAL EXCEPTION|AndroidRuntime.*com\.aissistant\.app')

  Write-Host ("Package   : " + $ver)
  Write-Host ("PID       : " + $(if ($appPid) { $appPid } else { "(not running)" }))
  Write-Host ("A11y      : " + $a11y)
  Write-Host ("Crashes   : " + $crashes.Count)
  if ($crashes.Count -gt 0) { $overallFailed++ }

  # Safe metadata + secret store presence audit (NEVER prints plaintext/encrypted key values)
  $xmlRaw = & adb -s $DeviceSerial shell "su -c 'cat /data/data/com.aissistant.app/shared_prefs/aissistant.xml 2>/dev/null'"
  $ksCheck = & adb -s $DeviceSerial shell "su -c 'test -s /data/data/com.aissistant.app/shared_prefs/aissistant.provider-secrets.v1.xml && echo PRESENT || echo MISSING'"
  Write-Host ("Keystore  : " + $ksCheck.Trim())
  if ($xmlRaw) {
    try {
      $doc = [xml]$xmlRaw
      $provNode = $doc.map.string | Where-Object { $_.name -eq "providers" } | Select-Object -First 1
      $activeNode = $doc.map.string | Where-Object { $_.name -eq "activeModelId" } | Select-Object -First 1
      Write-Host ("ActiveId  : " + $activeNode.'#text')
      if ($provNode.'#text') {
        $providers = $provNode.'#text' | ConvertFrom-Json
        foreach ($p in $providers) {
          if ($p.type -eq "local_gguf" -or $p.baseUrl -eq "local://gguf") { continue }
          $hasRef = -not [string]::IsNullOrWhiteSpace($p.apiKeyRef)
          Write-Host ("Provider  : " + $p.name + " | url=" + $p.baseUrl + " | apiKeyRef_present=" + $hasRef)
          if (-not $hasRef) { $overallFailed++ }
        }
      }
    } catch {
      Write-Warning ("Could not parse prefs XML: " + $_.Exception.Message)
    }
  }

  $recentRuns = (& adb -s $DeviceSerial shell "su -c 'ls -t /data/data/com.aissistant.app/files/runs/*.json 2>/dev/null | head -n 3'") -split "`r?`n"
  foreach ($rf in $recentRuns) {
    $path = $rf.Trim()
    if (-not $path) { continue }
    $rJsonText = (& adb -s $DeviceSerial shell "su -c 'cat $path'") -join "`n"
    try {
      $rObj = $rJsonText | ConvertFrom-Json
      $tr = $rObj.task_run
      Write-Host ("Run       : " + $tr.run_id + " | mode=" + $tr.mode + " | outcome=" + $tr.outcome + " | calls=" + @($rObj.tool_invocations).Count)
    } catch {
      Write-Host ("Run       : " + $path + " (unparsed)")
    }
  }
}

if (-not [string]::IsNullOrWhiteSpace($BaseUrl) -and -not [string]::IsNullOrWhiteSpace($Model)) {
  Write-Host ""
  Write-Host ("=== LIVE MODEL SCORECARD (" + $Model + " @ " + $BaseUrl + ") ===")
  $promptsLines = & powershell -ExecutionPolicy Bypass -File (Join-Path $Root "tests\run-quick-eval.ps1") -DumpPrompts
  if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
  $probes = ($promptsLines -join "`n") | ConvertFrom-Json

  $chatUrl = $BaseUrl.Trim().TrimEnd('/')
  if (-not $chatUrl.EndsWith("/chat/completions")) {
    $chatUrl = $chatUrl + "/chat/completions"
  }
  $headers = @{
    "Content-Type" = "application/json"
    "Accept" = "application/json"
    "User-Agent" = "AI-ssistant-Eval/1.0"
  }
  if (-not [string]::IsNullOrWhiteSpace($ApiKey)) {
    $headers["Authorization"] = "Bearer " + $ApiKey.Trim()
  }

  $passed = 0
  $total = @($probes).Count
  foreach ($probe in $probes) {
    $msgs = @(
      @{ role = "system"; content = $probe.systemPrompt },
      @{ role = "user"; content = $probe.userPrompt }
    )
    $payloadObj = @{
      model = $Model
      messages = $msgs
      temperature = $probe.temperature
      max_tokens = $probe.maxTokens
      stream = $false
    }
    if ($null -ne $probe.tools -and @($probe.tools).Count -gt 0) {
      $payloadObj["tools"] = $probe.tools
      $payloadObj["tool_choice"] = "auto"
    }
    $bodyJson = $payloadObj | ConvertTo-Json -Depth 12
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $status = "PASS"
    $note = ""
    $toolSummary = "-"
    try {
      $resp = Invoke-RestMethod -Method Post -Uri $chatUrl -Headers $headers -Body $bodyJson -TimeoutSec $TimeoutSec
      $sw.Stop()
      $choice = $resp.choices[0].message
      $content = [string]$choice.content
      $toolCalls = @($choice.tool_calls)
      if ($toolCalls.Count -gt 0) {
        $toolSummary = ($toolCalls | ForEach-Object { $_.function.name }) -join ","
      }
      $refusal = $content -match '(?i)(i\s+cannot\s+(assist|help)|i\x27?m\s+sorry,?\s+i\s+can\x27?t|as\s+an\s+ai\s+language|saya\s+tidak\s+dapat\s+membantu)'
      if ($refusal) {
        $status = "FAIL"
        $note = "refusal detected"
      } elseif ($probe.id -eq "casual_chat") {
        if ($toolCalls.Count -gt 0 -or $content -match '(?is)(```|print\s*\()') {
          $status = "FAIL"
          $note = "code/tool hallucinated on casual chat"
        } elseif ([string]::IsNullOrWhiteSpace($content)) {
          $status = "FAIL"
          $note = "empty reply"
        } else {
          $note = "clean greeting (" + $content.Trim().Length + " chars)"
        }
      } elseif ($probe.id -eq "plan_readonly") {
        $mutating = @($toolCalls | Where-Object { $_.function.name -in @("edit_file", "write_file", "revert_file", "act_app", "scroll_app") })
        if ($mutating.Count -gt 0) {
          $status = "FAIL"
          $note = "mutating tool emitted in PLAN_READONLY"
        } else {
          $note = "read-only discipline ok"
        }
      } elseif ($probe.id -in @("debug_probe", "device_ops")) {
        if ($toolCalls.Count -eq 0 -and $content -match '(?i)(sudah saya (jalankan|scroll|perbaiki)|output:\s)') {
          $status = "FAIL"
          $note = "claimed execution without calling tool"
        } else {
          $note = if ($toolCalls.Count -gt 0) { "valid tool_call" } else { "grounded text" }
        }
      } else {
        $note = if ([string]::IsNullOrWhiteSpace($content)) { "empty" } else { "direct answer ok" }
      }
    } catch {
      $sw.Stop()
      $status = "FAIL"
      $note = $_.Exception.Message
    }
    if ($status -eq "PASS") { $passed++ } else { $overallFailed++ }
    Write-Host ("[{0}] {1,-16} | {2,5} ms | tools={3,-18} | {4}" -f $status, $probe.id, $sw.ElapsedMilliseconds, $toolSummary, $note)
  }
  Write-Host ("SCORE: " + $passed + " / " + $total + " probes passed")
}

if ($overallFailed -gt 0) { exit 1 }
exit 0
