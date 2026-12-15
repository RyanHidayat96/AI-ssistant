@echo off
rem Build the APK (uses AI_SSISTANT_SDK, ANDROID_HOME, or auto-detected SDK in build.ps1).
setlocal
cd /d "%~dp0"
if not defined AI_SSISTANT_SDK if defined ANDROID_HOME set "AI_SSISTANT_SDK=%ANDROID_HOME%"
if defined AI_SSISTANT_SDK (
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0build.ps1" -Sdk "%AI_SSISTANT_SDK%" %*
) else (
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0build.ps1" %*
)
