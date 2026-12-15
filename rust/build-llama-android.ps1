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

Write-Host "Configuring llama-server (arm64-v8a, universal armv8-a baseline, static, 16KB page aligned)..." -ForegroundColor Cyan
if (-not $SkipCleanCache) {
  $CacheFile = Join-Path $BuildDir "CMakeCache.txt"
  $CacheDir = Join-Path $BuildDir "CMakeFiles"
  if (Test-Path $CacheFile) { Remove-Item -LiteralPath $CacheFile -Force }
  if (Test-Path $CacheDir) { Remove-Item -LiteralPath $CacheDir -Recurse -Force }
}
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
  "-DBUILD_SHARED_LIBS=OFF",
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
  "-DGGML_CPU_ARM_ARCH=armv8-a",
  "-DCMAKE_C_FLAGS=-march=armv8-a",
  "-DCMAKE_CXX_FLAGS=-march=armv8-a",
  "-DCMAKE_EXE_LINKER_FLAGS=-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"
)
& $Cmake @cmakeArgs
if ($LASTEXITCODE -ne 0) { throw "CMake configure failed" }

Write-Host "Building llama-server target..." -ForegroundColor Cyan
& $Cmake --build $BuildDir --target llama-server --parallel
if ($LASTEXITCODE -ne 0) { throw "CMake build llama-server failed" }

$BuiltBin = Get-ChildItem (Join-Path $BuildDir "bin") -Filter "llama-server*" -File -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $BuiltBin) {
  $BuiltBin = Get-ChildItem $BuildDir -Recurse -Filter "llama-server" -File -ErrorAction SilentlyContinue | Select-Object -First 1
}
if (-not $BuiltBin) { throw "Built llama-server binary not found in $BuildDir" }

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
Copy-Item -LiteralPath $BuiltBin.FullName -Destination $OutBin -Force
if (Test-Path $Strip) {
  & $Strip --strip-unneeded $OutBin
  if ($LASTEXITCODE -ne 0) { throw "llvm-strip failed" }
}

$hdr = [IO.File]::ReadAllBytes($OutBin)[0..19]
$isElf = ($hdr[0] -eq 0x7F -and $hdr[1] -eq [byte][char]'E' -and $hdr[2] -eq [byte][char]'L' -and $hdr[3] -eq [byte][char]'F')
$isAarch64 = ($hdr[18] -eq 0xB7 -and $hdr[19] -eq 0x00)
if (-not $isElf -or -not $isAarch64) {
  throw "Invalid ELF / non-aarch64 binary produced at $OutBin"
}
$mb = [math]::Round((Get-Item $OutBin).Length / 1MB, 2)
Write-Host ("SUCCESS: $OutBin ($mb MB, ELF64 AArch64 verified)") -ForegroundColor Green
