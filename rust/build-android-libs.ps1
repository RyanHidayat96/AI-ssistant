param(
  [string[]]$Crates,
  [switch]$AllPerCrate,
  [string]$Ndk = "C:\Android\ndk\28.2.13676358"
)

$ErrorActionPreference = "Stop"
$RustRoot = $PSScriptRoot
$JniLibs = Join-Path $RustRoot "jniLibs"
$ToolchainBin = Join-Path $Ndk "toolchains\llvm\prebuilt\windows-x86_64\bin"

$Aarch64Linker = Join-Path $ToolchainBin "aarch64-linux-android26-clang.cmd"
$Armv7Linker = Join-Path $ToolchainBin "armv7a-linux-androideabi26-clang.cmd"

foreach ($f in @($Aarch64Linker, $Armv7Linker)) {
  if (-not (Test-Path $f)) { throw "Missing NDK linker wrapper: $f" }
}

$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = $Aarch64Linker
$env:CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER = $Armv7Linker
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS = "-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384"
$env:CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_RUSTFLAGS = "-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384"

$LlvmAr = Join-Path $ToolchainBin "llvm-ar.exe"
if (-not (Test-Path $LlvmAr)) { throw "Missing NDK archiver: $LlvmAr" }
$env:CC_aarch64_linux_android = $Aarch64Linker
$env:AR_aarch64_linux_android = $LlvmAr
$env:CC_armv7_linux_androideabi = $Armv7Linker
$env:AR_armv7_linux_androideabi = $LlvmAr

$unifiedDefault = (-not $Crates -or $Crates.Count -eq 0) -and -not $AllPerCrate
if ($AllPerCrate) {
  $Crates = @(Get-ChildItem -LiteralPath (Join-Path $RustRoot "crates") -Directory | Sort-Object Name | ForEach-Object { $_.FullName })
} elseif ($unifiedDefault) {
  $Crates = @(Join-Path $RustRoot "crates\aissistant-core")
}

$Targets = @(
  @{ Triple = "aarch64-linux-android"; Abi = "arm64-v8a" },
  @{ Triple = "armv7-linux-androideabi"; Abi = "armeabi-v7a" }
)

if ($unifiedDefault) {
  foreach ($t in $Targets) {
    $abiDir = Join-Path $JniLibs $t.Abi
    if (Test-Path $abiDir) {
      Get-ChildItem -LiteralPath $abiDir -File -Filter "*.so" | Where-Object {
        $_.Name -ne "libaissistant_core.so" -and
        $_.Name -notlike "libllama*.so" -and
        $_.Name -notlike "libggml*.so" -and
        $_.Name -notlike "libmtmd*.so"
      } | Remove-Item -Force
    }
  }
}

foreach ($crateArg in $Crates) {
  $crateDir = if ([IO.Path]::IsPathRooted($crateArg)) { $crateArg } else { Join-Path (Split-Path -Parent $RustRoot) $crateArg }
  $manifest = Join-Path $crateDir "Cargo.toml"
  if (-not (Test-Path $manifest)) { throw "Missing Cargo.toml: $manifest" }
  $meta = (& cargo metadata --manifest-path $manifest --no-deps --format-version 1) | ConvertFrom-Json
  if ($LASTEXITCODE -ne 0) { throw "cargo metadata failed for $manifest" }
  $resolvedManifest = (Resolve-Path -LiteralPath $manifest).Path
  $pkg = $meta.packages | Where-Object {
    ([IO.Path]::GetFullPath($_.manifest_path)) -eq ([IO.Path]::GetFullPath($resolvedManifest))
  } | Select-Object -First 1
  if (-not $pkg) { throw "Package not found for $manifest" }
  $pkgName = $pkg.name
  $libFileName = "lib" + ($pkgName -replace "-", "_") + ".so"
  $targetDir = $meta.target_directory

  foreach ($t in $Targets) {
    Write-Host "Building $pkgName ($($t.Abi))..." -ForegroundColor Cyan
    & cargo build --release --manifest-path $manifest -p $pkgName --target $t.Triple
    if ($LASTEXITCODE -ne 0) { throw "cargo build failed for $pkgName ($($t.Triple))" }
    $builtSo = Join-Path $targetDir "$($t.Triple)\release\$libFileName"
    if (-not (Test-Path $builtSo)) { throw "Built .so not found: $builtSo" }
    $outDir = Join-Path $JniLibs $t.Abi
    New-Item -ItemType Directory -Force -Path $outDir | Out-Null
    Copy-Item -LiteralPath $builtSo -Destination (Join-Path $outDir $libFileName) -Force
    Write-Host "  -> $outDir\$libFileName ($((Get-Item $builtSo).Length) bytes)" -ForegroundColor Green
  }
}
