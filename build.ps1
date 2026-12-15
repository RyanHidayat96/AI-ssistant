<#
  AI-ssistant - build a standalone rooted-device AI assistant APK.

    .\build.ps1              build + sign  ->  release\AI-ssistant-v<ver>.apk
    .\build.ps1 -Deploy      also `adb install -r` the APK
    .\build.ps1 -NoClean     skip the clean step (faster when nothing changed)

  No Gradle: aapt2 + javac + d8 + zipalign + apksigner, same proven pipeline the
  Causentry module uses. The Android SDK is taken from, in order:
  $env:AI_SSISTANT_SDK, the sibling Causentry checkout, %LOCALAPPDATA%\Android\Sdk.
#>
[CmdletBinding()]
param(
  [switch]$Deploy,
  [switch]$NoClean,
  [string]$Version,
  [string]$Sdk,
  [string]$Serial
)

$ErrorActionPreference = "Stop"
$Root = $PSScriptRoot
$Src = Join-Path $Root "app-src"
# Keep intermediate files isolated per invocation. IDE language servers and antivirus can keep
# a previous manifest or resource archive open on Windows; only the signed APK is persistent.
$Build = Join-Path ([System.IO.Path]::GetTempPath()) ("ai-ssistant-build-" + $PID)
$Release = Join-Path $Root "release"
$Ks = Join-Path $Root "ai-ssistant.keystore"
$KsAlias = "aissistant"
$KsPass = "aissistant"

function Say($m, $c = "Gray") { Write-Host $m -ForegroundColor $c }
function Die($m) { Write-Host "ERROR: $m" -ForegroundColor Red; exit 1 }

function Get-TextSha256 {
  param([string]$Value)
  $bytes = [Text.Encoding]::UTF8.GetBytes($Value)
  $sha = [Security.Cryptography.SHA256]::Create()
  try { return ([BitConverter]::ToString($sha.ComputeHash($bytes))).Replace("-", "").ToLowerInvariant() }
  finally { $sha.Dispose() }
}

function Get-ReleaseRolloutFlags {
  $source = Join-Path $Src "src\com\aissistant\app\ReleaseRollout.java"
  if (-not (Test-Path $source)) { return @() }
  return @(
    Select-String -LiteralPath $source -Pattern 'public static final String [A-Z_]+ = "([^"]+)";' |
      ForEach-Object { $_.Matches[0].Groups[1].Value }
  )
}

function Write-ReleaseProvenance {
  param([string]$Apk, [string]$SignatureResult, [string]$InstallResult)
  $assetsRoot = Join-Path $Src "assets"
  $assets = @()
  if (Test-Path $assetsRoot) {
    $assets = @(Get-ChildItem -LiteralPath $assetsRoot -File -Recurse | Sort-Object FullName | ForEach-Object {
      [pscustomobject]@{
        path = $_.FullName.Substring($assetsRoot.Length).TrimStart('\', '/').Replace('\', '/')
        sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
        bytes = $_.Length
      }
    })
  }
  $revision = "unknown"; $dirty = $true
  try {
    $revision = ((& git -C $Root rev-parse HEAD 2>$null) | Select-Object -First 1).Trim()
    if ([string]::IsNullOrWhiteSpace($revision)) { $revision = "unknown" }
    $dirty = [bool](((& git -C $Root status --porcelain 2>$null) | Measure-Object).Count)
  } catch { }
  # `java -version` writes to stderr on Windows; with Stop preference that turns a
  # successful signed build into a false failure. `--version` is stdout-oriented.
  $javaVersion = ((& $Java --version 2>$null) | Select-Object -First 1).ToString()
  if ([string]::IsNullOrWhiteSpace($javaVersion)) { $javaVersion = "unknown" }
  $jniRoot = Join-Path $Root "rust\jniLibs"
  $bundledAbis = @()
  $nativeLibs = @()
  if (Test-Path $jniRoot) {
    $bundledAbis = @(Get-ChildItem -LiteralPath $jniRoot -Directory | Sort-Object Name | ForEach-Object { $_.Name })
    $nativeLibs = @(Get-ChildItem -LiteralPath $jniRoot -File -Filter "*.so" -Recurse | Sort-Object FullName | ForEach-Object {
      $rel = $_.FullName.Substring($jniRoot.Length).TrimStart('\', '/').Replace('\', '/')
      [pscustomobject]@{
        path = "lib/$rel"
        sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
        bytes = $_.Length
      }
    })
  }
  $abiLabel = if ($bundledAbis.Count -gt 0) { $bundledAbis -join "," } else { "universal" }
  $provenance = [ordered]@{
    schema_version = 1
    built_at_utc = [DateTime]::UtcNow.ToString("o")
    source = [ordered]@{ revision = $revision; dirty = $dirty; assets_sha256 = Get-TextSha256 (($assets | ConvertTo-Json -Compress -Depth 4)) }
    artifact = [ordered]@{ path = [IO.Path]::GetFileName($Apk); sha256 = (Get-FileHash -LiteralPath $Apk -Algorithm SHA256).Hash.ToLowerInvariant(); bytes = (Get-Item -LiteralPath $Apk).Length }
    android = [ordered]@{ package = "com.aissistant.app"; version = $Version; min_sdk = 26; target_sdk = 35; abi = $abiLabel }
    rollout = [ordered]@{ migration_version = 1; feature_flags = @(Get-ReleaseRolloutFlags) }
    toolchain = [ordered]@{ java = $Java; java_version = $javaVersion; sdk = $Sdk; build_tools = "35.0.0" }
    signing = [ordered]@{ mode = "local-keystore"; alias = $KsAlias; verified = ($SignatureResult -match "Verified"); key_reference = [IO.Path]::GetFileName($Ks) }
    verification = [ordered]@{ install = $InstallResult; smoke_test = "not_run" }
    assets = $assets
    native_libs = $nativeLibs
  }
  $path = [IO.Path]::ChangeExtension($Apk, ".provenance.json")
  [IO.File]::WriteAllText($path, ($provenance | ConvertTo-Json -Depth 8), [Text.UTF8Encoding]::new($false))
  return $path
}

function Select-OutputApkPath {
  param([string]$Directory, [string]$BaseName, [string]$FallbackDirectory)
  foreach ($root in @($Directory, $FallbackDirectory)) {
    if ([string]::IsNullOrWhiteSpace($root)) { continue }
    try { New-Item -ItemType Directory -Force -Path $root -ErrorAction Stop | Out-Null } catch { continue }
    for ($attempt = 0; $attempt -lt 100; $attempt++) {
      $suffix = if ($attempt -eq 0) { "" } else { "-" + [DateTime]::UtcNow.ToString("yyyyMMddHHmmss") + "-" + $attempt }
      $candidate = Join-Path $root ($BaseName + $suffix + ".apk")
      try {
        if (Test-Path -LiteralPath $candidate) {
          $probe = [IO.File]::Open($candidate, [IO.FileMode]::Open, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
          $probe.Dispose()
        } else {
          $probe = [IO.File]::Open($candidate, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
          $probe.Dispose()
          Remove-Item -LiteralPath $candidate -Force -ErrorAction Stop
        }
        if ($root -ne $Directory) { Say "      release folder locked; signing fallback APK for deploy" "Yellow" }
        elseif ($attempt -gt 0) { Say "      prior APK is locked; writing $([IO.Path]::GetFileName($candidate)) instead" "Yellow" }
        return $candidate
      } catch { }
    }
  }
  Die "no writable APK output path: $Directory or $FallbackDirectory"
}

function Read-Version {
  $mf = Join-Path $Src "manifest\AndroidManifest.xml"
  $m = Select-String -Path $mf -Pattern 'android:versionName="([^"]+)"' | Select-Object -First 1
  if ($m) { return $m.Matches[0].Groups[1].Value }
  return "1.0.0"
}

function Find-Java {
  if ($env:JAVA_HOME) {
    $c = Join-Path $env:JAVA_HOME "bin\java.exe"
    if (Test-Path $c) { return $c }
  }
  $cands = @()
  $cands += Get-ChildItem "C:\Program Files\Java" -Filter "jdk*" -Directory -ErrorAction SilentlyContinue |
    Sort-Object Name -Descending | ForEach-Object { Join-Path $_.FullName "bin\java.exe" }
  $cands += Get-ChildItem "C:\Program Files\Eclipse Adoptium" -Filter "jdk*" -Directory -ErrorAction SilentlyContinue |
    Sort-Object Name -Descending | ForEach-Object { Join-Path $_.FullName "bin\java.exe" }
  foreach ($c in $cands) { if (Test-Path $c) { return $c } }
  $onPath = Get-Command java.exe -ErrorAction SilentlyContinue
  if ($onPath) { return $onPath.Source }
  Die "no JDK found - install JDK 17+ or set JAVA_HOME"
}

if (-not $Version) { $Version = Read-Version }

$Java = Find-Java
$JavaBin = Split-Path -Parent $Java
$Javac = Join-Path $JavaBin "javac.exe"
$Jar = Join-Path $JavaBin "jar.exe"
$Keytool = Join-Path $JavaBin "keytool.exe"
function Invoke-Keytool {
  param([string[]]$KeytoolArgs)
  if (Test-Path $Keytool) {
    & $Keytool @KeytoolArgs
  } else {
    & $Java -m "java.base/sun.security.tools.keytool.Main" @KeytoolArgs
  }
}

if (-not $Sdk) {
  $candidates = @(
    $env:AI_SSISTANT_SDK,
    $env:ANDROID_HOME,
    $env:ANDROID_SDK_ROOT,
    (Join-Path (Split-Path -Parent $Root) "Causentry\tools\sdk"),
    (Join-Path $env:LOCALAPPDATA "Android\Sdk")
  )
  foreach ($cand in $candidates) {
    if ([string]::IsNullOrWhiteSpace($cand)) { continue }
    if ((Test-Path (Join-Path $cand "build-tools\35.0.0\aapt2.exe")) -and (Test-Path (Join-Path $cand "platforms\android-35\android.jar"))) {
      $Sdk = $cand
      break
    }
  }
  if (-not $Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
}

$Bt = Join-Path $Sdk "build-tools\35.0.0"
$AJar = Join-Path $Sdk "platforms\android-35\android.jar"
$aapt2 = Join-Path $Bt "aapt2.exe"
$zipalign = Join-Path $Bt "zipalign.exe"
$d8Jar = Join-Path $Bt "lib\d8.jar"
$signerJar = Join-Path $Bt "lib\apksigner.jar"

foreach ($f in @($Javac, $aapt2, $zipalign, $d8Jar, $signerJar, $AJar)) {
  if (-not (Test-Path $f)) { Die "missing toolchain file: $f`n     install build-tools 35.0.0 + platform android-35, or set AI_SSISTANT_SDK" }
}

Say "== AI-ssistant build =="
Say "   root    : $Root"
Say "   java    : $Java"
Say "   sdk     : $Sdk"
Say "   version : v$Version"
try {
  New-Item -ItemType Directory -Force -Path $Release -ErrorAction Stop | Out-Null
} catch {
  # Select-OutputApkPath will use its writable temp fallback during signing.
  Say "      release folder unavailable; build will use fallback APK output" "Yellow"
}

if (-not $NoClean -and (Test-Path $Build)) {
  Get-ChildItem -Force $Build | ForEach-Object {
    try { Remove-Item -Recurse -Force $_.FullName -ErrorAction Stop } catch { Write-Host "   (skip locked: $($_.Name))" }
  }
}
foreach ($d in "classes", "dex", "gen", "apk", "res") {
  New-Item -ItemType Directory -Force -Path (Join-Path $Build $d) | Out-Null
}

# AGP uses `namespace`; standalone aapt2 still requires package on its input manifest.
# Keep source manifest modern, inject the identical package only into this build-local copy.
$ManifestForAapt = Join-Path $Build "manifest\AndroidManifest.xml"
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $ManifestForAapt) | Out-Null
$manifestText = [IO.File]::ReadAllText((Join-Path $Src "manifest\AndroidManifest.xml"))
if ($manifestText -notmatch '<manifest[^>]*\bpackage=') {
  $manifestText = [regex]::Replace($manifestText, '<manifest(\s)', '<manifest package="com.aissistant.app"$1', 1)
}
[IO.File]::WriteAllText($ManifestForAapt, $manifestText, [Text.UTF8Encoding]::new($false))

Say "[0/6] aapt2 resources -> R.java (javac needs it, so it must run before the compile)"
& $aapt2 compile --dir (Join-Path $Src "res") -o (Join-Path $Build "res.zip")
if ($LASTEXITCODE -ne 0) { Die "aapt2 compile failed" }
& $aapt2 link -o (Join-Path $Build "apk\base.apk") -I $AJar `
  --manifest $ManifestForAapt `
  --java (Join-Path $Build "gen") `
  --rename-manifest-package com.aissistant.app --custom-package com.aissistant.app --min-sdk-version 26 --target-sdk-version 35 --no-version-vectors (Join-Path $Build "res.zip")
if ($LASTEXITCODE -ne 0) { Die "aapt2 link failed" }
$genR = Get-ChildItem (Join-Path $Build "gen") -Recurse -Filter R.java -ErrorAction SilentlyContinue
if (-not $genR) { Die "aapt2 did not generate R.java under $Build\gen" }

Say "[1/6] compiling java"
$javaSrc = (Get-ChildItem (Join-Path $Src "src") -Recurse -Filter *.java).FullName
if (-not $javaSrc) { Die "no sources under $Src\src" }
# R.java lives in build\gen (outside src), so add the generated sources to the compile set
$javaSrc += (Get-ChildItem (Join-Path $Build "gen") -Recurse -Filter *.java -ErrorAction SilentlyContinue).FullName
& $Javac -nowarn --release 11 -cp $AJar -d (Join-Path $Build "classes") @javaSrc
if ($LASTEXITCODE -ne 0) { Die "javac failed" }

Say "[2/6] dexing (d8)"
$classes = (Get-ChildItem (Join-Path $Build "classes") -Recurse -Filter *.class).FullName
# Windows has a command-line length limit. The complete class list can exceed it as the app
# grows, so let the Java launcher expand an argument file instead of passing every class path
# through CreateProcess.
$d8ArgsFile = Join-Path $Build "d8.args"
$d8Args = @("-cp", $d8Jar, "com.android.tools.r8.D8", "--release", "--min-api", "26",
  "--lib", $AJar, "--output", (Join-Path $Build "dex")) + $classes
[IO.File]::WriteAllLines($d8ArgsFile, [string[]]$d8Args, [Text.UTF8Encoding]::new($false))
& $Java "@$d8ArgsFile"
if ($LASTEXITCODE -ne 0) { Die "d8 failed" }

Say "[3/6] aapt2 compile + link"
& $aapt2 compile --dir (Join-Path $Src "res") -o (Join-Path $Build "res.zip")
if ($LASTEXITCODE -ne 0) { Die "aapt2 compile failed" }
& $aapt2 link -o (Join-Path $Build "apk\base.apk") -I $AJar `
  --manifest $ManifestForAapt `
  --java (Join-Path $Build "gen") `
  --rename-manifest-package com.aissistant.app --custom-package com.aissistant.app --min-sdk-version 26 --target-sdk-version 35 --no-version-vectors (Join-Path $Build "res.zip")
if ($LASTEXITCODE -ne 0) { Die "aapt2 link failed" }

Say "[4/6] injecting classes.dex"
Add-Type -AssemblyName System.IO.Compression -ErrorAction SilentlyContinue
Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue
$dexed = Join-Path $Build "apk\dexed.apk"
Copy-Item (Join-Path $Build "apk\base.apk") $dexed -Force
$dexBytes = [IO.File]::ReadAllBytes((Join-Path $Build "dex\classes.dex"))
$za = [System.IO.Compression.ZipFile]::Open($dexed, [System.IO.Compression.ZipArchiveMode]::Update)
try {
  $old = $za.GetEntry("classes.dex"); if ($old) { $old.Delete() }
  $e = $za.CreateEntry("classes.dex", [System.IO.Compression.CompressionLevel]::Optimal)
  $s = $e.Open(); $s.Write($dexBytes, 0, $dexBytes.Length); $s.Dispose()

  # APK runtime instructions live in app-src\assets. Keep this custom build equivalent to Gradle's
  # assets source set so deploy.cmd cannot produce an APK missing its prompt/skill package.
  $assetRoot = Join-Path $Src "assets"
  if (Test-Path $assetRoot) {
    Get-ChildItem -LiteralPath $assetRoot -File -Recurse | ForEach-Object {
      $relative = $_.FullName.Substring($assetRoot.Length).TrimStart('\', '/').Replace('\', '/')
      $entryName = "assets/$relative"
      $oldAsset = $za.GetEntry($entryName); if ($oldAsset) { $oldAsset.Delete() }
      $assetEntry = $za.CreateEntry($entryName, [System.IO.Compression.CompressionLevel]::Optimal)
      $assetInput = [IO.File]::OpenRead($_.FullName)
      $assetOutput = $assetEntry.Open()
      try { $assetInput.CopyTo($assetOutput) } finally { $assetOutput.Dispose(); $assetInput.Dispose() }
    }
  }

  # Remove any stale lib/ entries via ZipFile; actual STORED injection happens below via `jar -0M`.
  $jniRoot = Join-Path $Root "rust\jniLibs"
  if (Test-Path $jniRoot) {
    @($za.Entries | Where-Object { $_.FullName -like "lib/*" }) | ForEach-Object { $_.Delete() }
  }
} finally { $za.Dispose() }

if (Test-Path $jniRoot) {
  # .NET Framework ZipFile CompressionLevel.NoCompression still uses Deflate (method 8);
  # Android targetSdk 35 requires true ZIP_STORED (method 0) for direct mmap via zipalign -p 4.
  $jniStage = Join-Path $Build "jni_stage"
  $jniStageLib = Join-Path $jniStage "lib"
  if (Test-Path $jniStage) { Remove-Item -Recurse -Force $jniStage }
  New-Item -ItemType Directory -Force -Path $jniStageLib | Out-Null
  Get-ChildItem -LiteralPath $jniRoot -File -Filter "*.so" -Recurse | ForEach-Object {
    $relative = $_.FullName.Substring($jniRoot.Length).TrimStart('\', '/')
    $dest = Join-Path $jniStageLib $relative
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $dest) | Out-Null
    Copy-Item -LiteralPath $_.FullName -Destination $dest -Force
  }
  & $Jar --update --file=$dexed --no-manifest --no-compress -C $jniStage lib
  if ($LASTEXITCODE -ne 0) { Die "jar native lib injection failed" }
}

Say "[5/6] zipalign"
$aligned = Join-Path $Build "apk\aligned.apk"
& $zipalign -f -p 4 $dexed $aligned
if ($LASTEXITCODE -ne 0) { Die "zipalign failed" }

Say "[6/6] signing"
if (-not (Test-Path $Ks)) {
  Say "      creating keystore (alias $KsAlias)"
  Invoke-Keytool @(
    "-genkeypair", "-keystore", $Ks, "-alias", $KsAlias,
    "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
    "-storepass", $KsPass, "-keypass", $KsPass,
    "-dname", "CN=AI-ssistant,O=AI-ssistant,C=ID"
  )
  if ($LASTEXITCODE -ne 0) { Die "keytool failed" }
}
$outApk = Select-OutputApkPath $Release "AI-ssistant-v$Version" (Join-Path $env:TEMP "AI-ssistant-artifacts")
& $Java -jar $signerJar sign --ks $Ks --ks-key-alias $KsAlias `
  --ks-pass "pass:$KsPass" --key-pass "pass:$KsPass" --out $outApk $aligned
if ($LASTEXITCODE -ne 0) { Die "apksigner failed" }
$prevEap = $ErrorActionPreference
$ErrorActionPreference = "Continue"
$signatureResult = (& $Java -jar $signerJar verify --verbose $outApk 2>&1 | Out-String)
$verifyExit = $LASTEXITCODE
$ErrorActionPreference = $prevEap
if ($verifyExit -ne 0) { Die "apk verification failed" }

$size = (Get-Item $outApk).Length
Say "APK : $outApk ($([math]::Round($size/1KB,1)) KB)" "Green"
$installResult = "not_requested"

if ($Deploy) {
  $adbArgs = @()
  if ($Serial) { $adbArgs += @("-s", $Serial) }
  & adb @adbArgs install -r $outApk
  if ($LASTEXITCODE -ne 0) { Die "adb install failed" }
  $installResult = "installed"
  Say "installed on device" "Green"
}
$provenance = Write-ReleaseProvenance $outApk $signatureResult $installResult
Say "PROVENANCE : $provenance" "Green"
Say "DONE" "Green"
