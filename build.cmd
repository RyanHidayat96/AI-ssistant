@echo off
rem AI-ssistant - build the APK (no Gradle needed)
setlocal
cd /d "%~dp0"
rem Prefer an explicit user override; otherwise use same verified SDK as deploy.cmd.
if not defined AI_SSISTANT_SDK set "AI_SSISTANT_SDK=C:\Users\exery\Documents\tools\Causentry\tools\sdk"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0build.ps1" -Sdk "%AI_SSISTANT_SDK%" %*
