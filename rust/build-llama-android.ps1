param(
  [string]$Ndk = "C:\Android\ndk\28.2.13676358",
  [string]$Sdk = "C:\Android",
  [string]$LlamaRepo = "https://github.com/ggml-org/llama.cpp.git",
  [string]$LlamaRef = "",
  [switch]$DisableOpenCL,
  [switch]$DisableVulkan,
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

function Import-MsvcHostEnv {
  if (Get-Command cl.exe -ErrorAction SilentlyContinue) { return $true }
  $candidates = @(
    "C:\Program Files (x86)\Microsoft Visual Studio\18\BuildTools\VC\Auxiliary\Build\vcvars64.bat",
    "C:\Program Files\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat",
    "C:\Program Files\Microsoft Visual Studio\2022\Community\VC\Auxiliary\Build\vcvars64.bat"
  )
  foreach ($root in @("C:\Program Files (x86)\Microsoft Visual Studio", "C:\Program Files\Microsoft Visual Studio")) {
    if (Test-Path $root) {
      $found = Get-ChildItem $root -Recurse -Filter "vcvars64.bat" -ErrorAction SilentlyContinue | Select-Object -First 3
      foreach ($f in $found) { $candidates += $f.FullName }
    }
  }
  $bat = $candidates | Where-Object { Test-Path $_ } | Select-Object -First 1
  if (-not $bat) { return $false }
  Write-Host "Importing MSVC host environment from $bat ..." -ForegroundColor Gray
  $envDump = & cmd.exe /c "`"$bat`" >nul && set"
  if ($LASTEXITCODE -ne 0) { return $false }
  foreach ($line in $envDump) {
    $eq = $line.IndexOf('=')
    if ($eq -gt 0) {
      $k = $line.Substring(0, $eq)
      $v = $line.Substring($eq + 1)
      [Environment]::SetEnvironmentVariable($k, $v, "Process")
    }
  }
  return [bool](Get-Command cl.exe -ErrorAction SilentlyContinue)
}

$Cmake = Find-Tool "cmake.exe" $Sdk
$Ninja = Find-Tool "ninja.exe" $Sdk
if (-not $Cmake) { throw "cmake.exe not found under $Sdk\cmake or PATH" }
if (-not $Ninja) { throw "ninja.exe not found under $Sdk\cmake or PATH" }

$Toolchain = Join-Path $Ndk "build\cmake\android.toolchain.cmake"
$Strip = Join-Path $Ndk "toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-strip.exe"
$ReadElf = Join-Path $Ndk "toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-readelf.exe"
if (-not (Test-Path $Toolchain)) { throw "Missing NDK toolchain: $Toolchain" }
$pageFlags = "-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"

$PythonExe = (Get-Command python.exe -ErrorAction SilentlyContinue | Select-Object -First 1).Source
if (-not $PythonExe) { $PythonExe = (Get-Command python3.exe -ErrorAction SilentlyContinue | Select-Object -First 1).Source }

$EnableOpenCL = -not $DisableOpenCL
$EnableVulkan = -not $DisableVulkan
$OpenCLIncludeDir = ""
$OpenCLLib = ""

if ($EnableOpenCL) {
  if (-not $PythonExe) { throw "Python3 is required for GGML_OPENCL=ON" }
  $OclRoot = Join-Path ([IO.Path]::GetTempPath()) "ai-ssistant-opencl"
  $OclHeadersDir = Join-Path $OclRoot "OpenCL-Headers"
  $OclLoaderDir = Join-Path $OclRoot "OpenCL-ICD-Loader"
  $OclBuildDir = Join-Path $OclRoot "build-icd-arm64"
  New-Item -ItemType Directory -Force -Path $OclRoot | Out-Null
  if (-not (Test-Path (Join-Path $OclHeadersDir "CL\cl.h"))) {
    Write-Host "Cloning Khronos OpenCL-Headers..." -ForegroundColor Cyan
    & git clone --depth 1 "https://github.com/KhronosGroup/OpenCL-Headers.git" $OclHeadersDir
    if ($LASTEXITCODE -ne 0) { throw "OpenCL-Headers clone failed" }
  }
  if (-not (Test-Path (Join-Path $OclLoaderDir "CMakeLists.txt"))) {
    Write-Host "Cloning Khronos OpenCL-ICD-Loader..." -ForegroundColor Cyan
    & git clone --depth 1 "https://github.com/KhronosGroup/OpenCL-ICD-Loader.git" $OclLoaderDir
    if ($LASTEXITCODE -ne 0) { throw "OpenCL-ICD-Loader clone failed" }
  }
  $OpenCLIncludeDir = $OclHeadersDir
  $builtOcl = Join-Path $OclBuildDir "libOpenCL.so"
  if (-not (Test-Path $builtOcl)) {
    Write-Host "Building link-time libOpenCL.so (unversioned SONAME, arm64-v8a)..." -ForegroundColor Cyan
    & $Cmake -S $OclLoaderDir -B $OclBuildDir -G Ninja `
      "-DCMAKE_MAKE_PROGRAM=$Ninja" `
      "-DCMAKE_TOOLCHAIN_FILE=$Toolchain" `
      "-DANDROID_ABI=arm64-v8a" `
      "-DANDROID_PLATFORM=android-26" `
      "-DANDROID_STL=c++_static" `
      "-DCMAKE_BUILD_TYPE=Release" `
      "-DBUILD_SHARED_LIBS=ON" `
      "-DOPENCL_ICD_LOADER_BUILD_SHARED_LIBS=ON" `
      "-DOPENCL_ICD_LOADER_BUILD_TESTING=OFF" `
      "-DCMAKE_PLATFORM_NO_VERSIONED_SONAME=ON" `
      "-DOPENCL_ICD_LOADER_HEADERS_DIR=$OclHeadersDir" `
      "-DCMAKE_SHARED_LINKER_FLAGS=$pageFlags"
    if ($LASTEXITCODE -ne 0) { throw "OpenCL-ICD-Loader configure failed" }
    & $Cmake --build $OclBuildDir --target OpenCL --parallel
    if ($LASTEXITCODE -ne 0) { throw "OpenCL-ICD-Loader build failed" }
  }
  $foundOcl = Get-ChildItem $OclBuildDir -Recurse -Filter "libOpenCL.so" -File | Select-Object -First 1
  if (-not $foundOcl) { throw "Built libOpenCL.so not found in $OclBuildDir" }
  $OpenCLLib = $foundOcl.FullName
  if (Test-Path $ReadElf) {
    $oclDyn = (& $ReadElf -d $OpenCLLib) -join "`n"
    if ($oclDyn -match 'SONAME.*libOpenCL\.so\.\d+') {
      throw "Link-time libOpenCL.so has versioned SONAME; refusing to link ggml-opencl against it.`n$oclDyn"
    }
  }
  Write-Host "OpenCL link-time stub ready: $OpenCLLib (NOT bundled into APK jniLibs)" -ForegroundColor Gray
}

$GlslcExe = ""
$VulkanHppDir = ""
if ($EnableVulkan) {
  $GlslcExe = Join-Path $Ndk "shader-tools\windows-x86_64\glslc.exe"
  if (-not (Test-Path $GlslcExe)) { throw "Missing NDK glslc.exe: $GlslcExe" }
  if (-not (Import-MsvcHostEnv)) {
    throw "Host C/C++ compiler (cl.exe / vcvars64.bat) not found for Vulkan shader generator."
  }
  $SysrootVkInc = Join-Path $Ndk "toolchains\llvm\prebuilt\windows-x86_64\sysroot\usr\include\vulkan\vulkan.hpp"
  if (-not (Test-Path $SysrootVkInc)) {
    $VkRoot = Join-Path ([IO.Path]::GetTempPath()) "ai-ssistant-vulkan"
    $VkHppRepo = Join-Path $VkRoot "Vulkan-Hpp"
    New-Item -ItemType Directory -Force -Path $VkRoot | Out-Null
    if (-not (Test-Path (Join-Path $VkHppRepo "vulkan\vulkan.hpp"))) {
      Write-Host "Cloning Khronos Vulkan-Hpp (v1.3.275 matching NDK 28)..." -ForegroundColor Cyan
      & git clone --depth 1 --branch "v1.3.275" "https://github.com/KhronosGroup/Vulkan-Hpp.git" $VkHppRepo
      if ($LASTEXITCODE -ne 0) { throw "Vulkan-Hpp clone failed" }
    }
    $VulkanHppDir = $VkHppRepo
    Write-Host "Vulkan-Hpp headers ready: $VulkanHppDir" -ForegroundColor Gray
  }
}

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

Write-Host ("Configuring llama-server (arm64-v8a, multi-variant CPU + KleidiAI, OpenCL={0}, Vulkan={1}, GGML_BACKEND_DL, 16KB aligned)..." -f $EnableOpenCL, $EnableVulkan) -ForegroundColor Cyan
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
  "-DCMAKE_SHARED_LINKER_FLAGS=$pageFlags",
  "-DCMAKE_MODULE_LINKER_FLAGS=$pageFlags"
)
if ($PythonExe) { $cmakeArgs += "-DPython3_EXECUTABLE=$PythonExe" }
if ($EnableOpenCL) {
  $cmakeArgs += @(
    "-DGGML_OPENCL=ON",
    "-DGGML_OPENCL_EMBED_KERNELS=ON",
    "-DGGML_OPENCL_USE_ADRENO_KERNELS=ON",
    "-DOpenCL_INCLUDE_DIR=$OpenCLIncludeDir",
    "-DOpenCL_LIBRARY=$OpenCLLib"
  )
}
if ($EnableVulkan) {
  $VkLib = Join-Path $Ndk "toolchains\llvm\prebuilt\windows-x86_64\sysroot\usr\lib\aarch64-linux-android\28\libvulkan.so"
  $cmakeArgs += @(
    "-DGGML_VULKAN=ON",
    "-DVulkan_GLSLC_EXECUTABLE=$GlslcExe"
  )
  if (Test-Path $VkLib) {
    $cmakeArgs += "-DVulkan_LIBRARY=$VkLib"
  }
  if ($VulkanHppDir) {
    $cmakeArgs += "-DCMAKE_CXX_FLAGS=-isystem $($VulkanHppDir.Replace('\', '/'))"
  }
}
& $Cmake @cmakeArgs
if ($LASTEXITCODE -ne 0) { throw "CMake configure failed" }

Write-Host "Building llama-server and dynamic CPU/GPU backends..." -ForegroundColor Cyan
$Targets = @("llama-server", "ggml")
if ($EnableOpenCL) { $Targets += "ggml-opencl" }
if ($EnableVulkan) { $Targets += "ggml-vulkan" }
& $Cmake --build $BuildDir --target @Targets --parallel
if ($LASTEXITCODE -ne 0) { throw "CMake build failed for targets: $($Targets -join ', ')" }

$BuiltBin = Get-ChildItem (Join-Path $BuildDir "bin") -Filter "llama-server*" -File -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $BuiltBin) {
  $BuiltBin = Get-ChildItem $BuildDir -Recurse -Filter "llama-server" -File -ErrorAction SilentlyContinue | Select-Object -First 1
}
if (-not $BuiltBin) { throw "Built llama-server binary not found in $BuildDir" }

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
# Clean only stale llama/ggml/mtmd binaries; keep libaissistant_core.so intact.
# Also remove any stray libOpenCL.so so we never shadow Android's vendor driver.
Get-ChildItem -LiteralPath $OutDir -File -ErrorAction SilentlyContinue | Where-Object {
  $_.Name -like "libllama*.so*" -or $_.Name -like "libggml*.so*" -or $_.Name -like "libmtmd*.so*" -or $_.Name -like "libOpenCL*.so*"
} | ForEach-Object { Remove-Item -LiteralPath $_.FullName -Force }

$Copied = New-Object System.Collections.Generic.List[string]
Copy-Item -LiteralPath $BuiltBin.FullName -Destination $OutBin -Force
$Copied.Add($OutBin)

# Collect built shared libraries (resolve symlinks to real files, exact .so names only).
# Deliberately excludes libOpenCL.so (vendor driver is exposed via <uses-native-library>).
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
