@echo off
rem Build and deploy AI-ssistant to a connected Android device.
rem Usage: deploy.cmd [serial] (or set AI_SSISTANT_SERIAL / AI_SSISTANT_SDK)
setlocal
cd /d "%~dp0"
if not defined AI_SSISTANT_SDK if defined ANDROID_HOME set "AI_SSISTANT_SDK=%ANDROID_HOME%"
if "%~1" NEQ "" set "AI_SSISTANT_SERIAL=%~1"
set "PKG=com.aissistant.app"

if defined AI_SSISTANT_SERIAL (
  set "ADB_TARGET=-s %AI_SSISTANT_SERIAL%"
  set "DEPLOY_ARGS=-Serial %AI_SSISTANT_SERIAL%"
) else (
  set "ADB_TARGET="
  set "DEPLOY_ARGS="
)
if defined AI_SSISTANT_SDK set "DEPLOY_ARGS=-Sdk "%AI_SSISTANT_SDK%" %DEPLOY_ARGS%"

adb %ADB_TARGET% get-state >nul 2>&1
if errorlevel 1 (
  echo No target device detected over ADB. Check USB debugging and retry.
  exit /b 1
)

powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0build.ps1" -Deploy %DEPLOY_ARGS%
if errorlevel 1 exit /b 1

adb %ADB_TARGET% shell appops set %PKG% SYSTEM_ALERT_WINDOW allow >nul 2>&1
adb %ADB_TARGET% shell pm grant %PKG% android.permission.POST_NOTIFICATIONS >nul 2>&1
adb %ADB_TARGET% shell am force-stop %PKG%
adb %ADB_TARGET% shell am start -n %PKG%/.MainActivity >nul 2>&1
adb %ADB_TARGET% shell dumpsys package %PKG% | findstr versionName
