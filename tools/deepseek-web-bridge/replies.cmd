@echo off
setlocal
set "folder=%LOCALAPPDATA%\DeepSeekBridge\archive"
if defined DS_BRIDGE_DIR set "folder=%DS_BRIDGE_DIR%\archive"
if exist "%folder%\" (
  start "" explorer.exe "%folder%"
) else (
  echo No replies saved yet.
  pause
)
