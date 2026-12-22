param(
  [string]$Ndk = "C:\Android\ndk\28.2.13676358",
  [string]$Sdk = "C:\Android",
  [string]$LlamaRepo = "https://github.com/ggml-org/llama.cpp.git",
  [string]$LlamaRef = "",
  [switch]$SkipCleanCache
)

$ErrorActionPreference = "Stop"
$RustRoot = $PSScriptRoot
$OutDir = Join-Path $RustRoot "jniLibs\arm64-v8a"
$OutBin = Join-Path $OutDir "libllama_server.so"

function Find-Tool($name, $sdkRoot) {
  $fromSdk = Get-ChildItem (Join-Path $sdkRoot "cmake") -Recurse -Filter $name -ErrorAction SilentlyContinue |
    Sort-Object FullName -Descending | Select-Object -First 1
  if ($fromSdk) { return $fromSdk.FullName }
  $onPath = Get-Command $name -ErrorAction SilentlyContinue
  if ($onPath) { return $onPath.Source }
  return $null
}

$Cmake = Find-Tool "cmake.exe" $Sdk
$Ninja = Find-Tool "ninja.exe" $Sdk
if (-not $Cmake) { throw "cmake.exe not found under $Sdk\cmake or PATH" }
if (-not $Ninja) { throw "ninja.exe not found under $Sdk\cmake or PATH" }

$Toolchain = Join-Path $Ndk "build\cmake\android.toolchain.cmake"
$Strip = Join-Path $Ndk "toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-strip.exe"
$ReadElf = Join-Path $Ndk "toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-readelf.exe"
if (-not (Test-Path $Toolchain)) { throw "Missing NDK toolchain: $Toolchain" }

$SrcDir = Join-Path ([IO.Path]::GetTempPath()) "ai-ssistant-llama-src"
$BuildDir = Join-Path ([IO.Path]::GetTempPath()) "ai-ssistant-llama-build-arm64"

if (-not (Test-Path (Join-Path $SrcDir "CMakeLists.txt"))) {
  Write-Host "Cloning llama.cpp into $SrcDir ..." -ForegroundColor Cyan
  if ($LlamaRef) {
    & git clone --depth 1 --branch $LlamaRef $LlamaRepo $SrcDir
  } else {
    & git clone --depth 1 $LlamaRepo $SrcDir
  }
  if ($LASTEXITCODE -ne 0) { throw "git clone failed" }
} else {
  Write-Host "Using existing llama.cpp source at $SrcDir" -ForegroundColor Gray
}

Write-Host "Configuring llama-server (arm64-v8a, multi-variant CPU + KleidiAI, GGML_BACKEND_DL, 16KB page aligned)..." -ForegroundColor Cyan
if (-not $SkipCleanCache) {
  $CacheFile = Join-Path $BuildDir "CMakeCache.txt"
  $CacheDir = Join-Path $BuildDir "CMakeFiles"
  if (Test-Path $CacheFile) { Remove-Item -LiteralPath $CacheFile -Force }
  if (Test-Path $CacheDir) { Remove-Item -LiteralPath $CacheDir -Recurse -Force }
}
$pageFlags = "-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"
$cmakeArgs = @(
  "-S", $SrcDir,
  "-B", $BuildDir,
  "-G", "Ninja",
  "-DCMAKE_MAKE_PROGRAM=$Ninja",
  "-DCMAKE_TOOLCHAIN_FILE=$Toolchain",
  "-DANDROID_ABI=arm64-v8a",
  "-DANDROID_PLATFORM=android-26",
  "-DANDROID_STL=c++_static",
  "-DCMAKE_BUILD_TYPE=Release",
  "-DBUILD_SHARED_LIBS=ON",
  "-DCMAKE_PLATFORM_NO_VERSIONED_SONAME=ON",
  "-DLLAMA_BUILD_TESTS=OFF",
  "-DLLAMA_BUILD_EXAMPLES=OFF",
  "-DLLAMA_BUILD_TOOLS=ON",
  "-DLLAMA_BUILD_SERVER=ON",
  "-DLLAMA_BUILD_COMMON=ON",
  "-DLLAMA_CURL=OFF",
  "-DLLAMA_OPENSSL=OFF",
  "-DLLAMA_HTTPLIB_OPENSSL=OFF",
  "-DGGML_OPENMP=OFF",
  "-DGGML_LLAMAFILE=OFF",
  "-DGGML_NATIVE=OFF",
  "-DGGML_BACKEND_DL=ON",
  "-DGGML_CPU_ALL_VARIANTS=ON",
  "-DGGML_CPU_KLEIDIAI=ON",
  "-DCMAKE_EXE_LINKER_FLAGS=$pageFlags",
  "-DCMAKE_SHARED_LINKER_FLAGS=$pageFlags"
)
& $Cmake @cmakeArgs
if ($LASTEXITCODE -ne 0) { throw "CMake configure failed" }

Write-Host "Building llama-server and dynamic CPU backends..." -ForegroundColor Cyan
& $Cmake --build $BuildDir --target llama-server --parallel
if ($LASTEXITCODE -ne 0) { throw "CMake build llama-server failed" }

$BuiltBin = Get-ChildItem (Join-Path $BuildDir "bin") -Filter "llama-server*" -File -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $BuiltBin) {
  $BuiltBin = Get-ChildItem $BuildDir -Recurse -Filter "llama-server" -File -ErrorAction SilentlyContinue | Select-Object -First 1
}
if (-not $BuiltBin) { throw "Built llama-server binary not found in $BuildDir" }

# Also build all dynamic backend targets explicitly if CMake puts them outside llama-server deps.
& $Cmake --build $BuildDir --target ggml --parallel
if ($LASTEXITCODE -ne 0) { Write-Host "Note: explicit ggml target build returned $LASTEXITCODE; continuing with built outputs." -ForegroundColor Yellow }

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
# Clean only stale llama/ggml/mtmd binaries; keep libaissistant_core.so intact.
Get-ChildItem -LiteralPath $OutDir -File -ErrorAction SilentlyContinue | Where-Object {
  $_.Name -like "libllama*.so*" -or $_.Name -like "libggml*.so*" -or $_.Name -like "libmtmd*.so*"
} | ForEach-Object { Remove-Item -LiteralPath $_.FullName -Force }

$Copied = New-Object System.Collections.Generic.List[string]
Copy-Item -LiteralPath $BuiltBin.FullName -Destination $OutBin -Force
$Copied.Add($OutBin)

# Collect built shared libraries (resolve symlinks to real files, exact .so names only).
$BinDir = Join-Path $BuildDir "bin"
$SoCandidates = Get-ChildItem -Path @($BinDir, $BuildDir) -Recurse -File -ErrorAction SilentlyContinue | Where-Object {
  ($_.Name -match '^(libllama|libggml|libmtmd).*\.so$') -and
  ($_.FullName -notmatch 'CMakeFiles') -and
  ($_.Name -ne 'libllama_server.so')
} | Sort-Object Name -Unique

foreach ($so in $SoCandidates) {
  $dest = Join-Path $OutDir $so.Name
  Copy-Item -LiteralPath $so.FullName -Destination $dest -Force
  $Copied.Add($dest)
}

if (Test-Path $Strip) {
  foreach ($f in $Copied) {
    & $Strip --strip-unneeded $f
    if ($LASTEXITCODE -ne 0) { throw "llvm-strip failed for $f" }
  }
}

$TotalBytes = 0L
$Variants = New-Object System.Collections.Generic.List[string]
foreach ($f in $Copied) {
  $hdr = [IO.File]::ReadAllBytes($f)[0..19]
  $isElf = ($hdr[0] -eq 0x7F -and $hdr[1] -eq [byte][char]'E' -and $hdr[2] -eq [byte][char]'L' -and $hdr[3] -eq [byte][char]'F')
  $isAarch64 = ($hdr[18] -eq 0xB7 -and $hdr[19] -eq 0x00)
  if (-not $isElf -or -not $isAarch64) {
    throw "Invalid ELF / non-aarch64 binary produced at $f"
  }
  if (Test-Path $ReadElf) {
    $dyn = (& $ReadElf -d $f) -join "`n"
    if ($dyn -match '\.so\.\d+') {
      throw "Versioned SONAME/NEEDED (.so.<digit>) detected in $f. Android PackageManager rejects versioned shared libs.`n$dyn"
    }
    $phdrs = (& $ReadElf -l $f)
    $loadAlignLines = $phdrs | Select-String '^\s*LOAD\s' -Context 0,1
    foreach ($line in $phdrs) {
      if ($line -match '^\s*LOAD\s+.*0x([0-9a-fA-F]+)\s*$') {
        $align = [Convert]::ToInt64($matches[1], 16)
        if ($align -lt 0x4000) {
          throw "LOAD segment alignment 0x$($matches[1]) < 0x4000 (16KB) in $f"
        }
      }
    }
  }
  $len = (Get-Item $f).Length
  $TotalBytes += $len
  $name = [IO.Path]::GetFileName($f)
  if ($name -like "libggml-cpu*.so") { $Variants.Add($name) }
  Write-Host ("  OK {0} ({1} MB)" -f $name, [math]::Round($len / 1MB, 2)) -ForegroundColor Gray
}

$TotalMb = [math]::Round($TotalBytes / 1MB, 2)
Write-Host ("SUCCESS: {0} files in {1} ({2} MB total, ELF64 AArch64, 16KB aligned, unversioned SONAME verified)" -f $Copied.Count, $OutDir, $TotalMb) -ForegroundColor Green
if ($Variants.Count -gt 0) {
  Write-Host ("CPU backend variants: " + ($Variants -join ", ")) -ForegroundColor Cyan
} else {
  Write-Host "WARNING: no libggml-cpu*.so variants found in $OutDir" -ForegroundColor Yellow
}
