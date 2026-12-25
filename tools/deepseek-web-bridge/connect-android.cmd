@echo off
setlocal
cd /d "%~dp0"
set "ADB=adb.exe"
if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if exist "%ANDROID_HOME%\platform-tools\adb.exe" set "ADB=%ANDROID_HOME%\platform-tools\adb.exe"
if exist "%ANDROID_SDK_ROOT%\platform-tools\adb.exe" set "ADB=%ANDROID_SDK_ROOT%\platform-tools\adb.exe"
if not defined DS_BRIDGE_PORT set "DS_BRIDGE_PORT=8787"
node -e "require('./lib/local').config()"
if errorlevel 1 goto fail
"%ADB%" reverse tcp:8787 "tcp:%DS_BRIDGE_PORT%"
if errorlevel 1 goto fail
echo Connected. Keep the bridge running and the phone connected.
choice /M "Generate a one-time pairing code (choose N if already paired)"
if errorlevel 2 exit /b 0
node client.js pair
if errorlevel 1 goto fail
pause
exit /b 0
:fail
echo Start the bridge, install Android SDK Platform-Tools and authorize USB debugging on one phone.
pause
exit /b 1
