$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot

$AndroidJar = @(
  "C:\Users\exery\Documents\MyProject\Causentry\tools\sdk\platforms\android-35\android.jar",
  "C:\Users\exery\Documents\tools\Causentry\tools\sdk\platforms\android-35\android.jar",
  "C:\Android\platforms\android-35\android.jar"
) | Where-Object { Test-Path $_ } | Select-Object -First 1

if (-not $AndroidJar) {
  throw "android-35 android.jar not found"
}

$RecordCp = Join-Path $RepoRoot "rust\.record-cp"
$GenDir = Join-Path $RecordCp "gen"
$RClasses = Join-Path $RecordCp "r-classes"
$RClassMarker = Join-Path $RClasses "com\aissistant\app\R.class"

if (-not (Test-Path $RClassMarker)) {
  New-Item -ItemType Directory -Force -Path $GenDir, $RClasses | Out-Null
  $Aapt2 = @(
    "C:\Users\exery\Documents\MyProject\Causentry\tools\sdk\build-tools\35.0.0\aapt2.exe",
    "C:\Users\exery\Documents\tools\Causentry\tools\sdk\build-tools\35.0.0\aapt2.exe",
    "C:\Android\build-tools\35.0.0\aapt2.exe"
  ) | Where-Object { Test-Path $_ } | Select-Object -First 1
  if (-not $Aapt2) { throw "aapt2.exe not found" }

  $Src = Join-Path $RepoRoot "app-src"
  $Manifest = Join-Path $RecordCp "AndroidManifest.xml"
  $ManifestText = [IO.File]::ReadAllText((Join-Path $Src "manifest\AndroidManifest.xml"))
  if ($ManifestText -notmatch '<manifest[^>]*\bpackage=') {
    $ManifestText = [regex]::Replace($ManifestText, '<manifest(\s)', '<manifest package="com.aissistant.app"$1', 1)
  }
  [IO.File]::WriteAllText($Manifest, $ManifestText, [Text.UTF8Encoding]::new($false))
  & $Aapt2 compile --dir (Join-Path $Src "res") -o (Join-Path $RecordCp "res.zip")
  if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }
  & $Aapt2 link -o (Join-Path $RecordCp "base.apk") -I $AndroidJar --manifest $Manifest --java $GenDir `
    --rename-manifest-package com.aissistant.app --custom-package com.aissistant.app `
    --min-sdk-version 26 --target-sdk-version 35 --no-version-vectors (Join-Path $RecordCp "res.zip")
  if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }
  $RJava = @((Get-ChildItem $GenDir -Recurse -Filter "R.java").FullName)
  $prevJavacOpts = $env:JDK_JAVAC_OPTIONS
  $env:JDK_JAVAC_OPTIONS = $null
  & javac --release 11 -d $RClasses @RJava
  $env:JDK_JAVAC_OPTIONS = $prevJavacOpts
  if ($LASTEXITCODE -ne 0) { throw "javac R.java failed" }
}

$CpParts = @()
$JsonJar = Join-Path ([System.IO.Path]::GetTempPath()) "ai-ssistant-test-deps\json-20240303.jar"
if (Test-Path $JsonJar) {
  $CpParts += $JsonJar
  $env:JDK_JAVA_OPTIONS = "-Xbootclasspath/a:`"$JsonJar`""
}
$CpParts += $AndroidJar
$CpParts += $RClasses

$Cp = $CpParts -join ";"
$env:JDK_JAVAC_OPTIONS = "-cp `"$Cp`""
$env:CLASSPATH = $Cp
Write-Host "JDK_JAVAC_OPTIONS=$env:JDK_JAVAC_OPTIONS"
Write-Host "JDK_JAVA_OPTIONS=$env:JDK_JAVA_OPTIONS"
