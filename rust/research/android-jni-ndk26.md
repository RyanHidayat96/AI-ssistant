# Research Note: Android JNI Cross-Compile with NDK 26 & `rust-anything`

## Environment Verified
- `rustc 1.98.0` / `cargo 1.98.0`
- `rust-anything 3.3.0`
- Installed Android targets: `aarch64-linux-android` (`arm64-v8a`), `armv7-linux-androideabi` (`armeabi-v7a`)
- Android NDK: `C:\Users\exery\Documents\MyProject\Causentry\tools\sdk\ndk\26.1.10909125`
- App SDK constraints: `minSdk 26`, `targetSdk 35`

## Build Command
On Windows, `rust-anything build --profile android` passes `aarch64-linux-android26-clang` without `.cmd`, triggering `os error 193`. Use the wrapper script `rust/build-android-libs.ps1`, which sets `CARGO_TARGET_*_LINKER` to `*.cmd` and applies 16 KB page-size linker flags (`-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384`):
```powershell
.\rust\build-android-libs.ps1
```

## Packaging Requirements for Android (`targetSdk 35`)
1. Gradle (`app/build.gradle`):
   - Configure `sourceSets.main.jniLibs.srcDirs = ['../rust/jniLibs']`.
2. Standalone `build.ps1` (uses `aapt2` + `d8` + `ZipFile` + `zipalign` + `apksigner`):
   - Android requires `.so` entries inside the APK to be stored **uncompressed** (`CompressionLevel::NoCompression`) and page-aligned via `zipalign -f -p 4` so the dynamic linker can `mmap` them directly without `extractNativeLibs="true"` overhead.
   - Inject `rust/jniLibs/<abi>/*.so` into `lib/<abi>/*.so` before `zipalign` and `apksigner`.
3. Host vs Android Portability:
   - Keep `src/port.rs` platform-neutral where possible so `rust-anything diff` and `gate` pass on Windows host (`x86_64-pc-windows-msvc`) AND cross-compile cleanly to `aarch64-linux-android` / `armv7-linux-androideabi`. Guard Android-only calls with `#[cfg(target_os = "android")]`.
