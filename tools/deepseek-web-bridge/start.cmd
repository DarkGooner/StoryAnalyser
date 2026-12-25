@echo off
setlocal
cd /d "%~dp0"
where node >nul 2>&1
if errorlevel 1 goto missing
node -e "process.exit(parseInt(process.versions.node, 10) >= 22 ? 0 : 1)"
if errorlevel 1 goto missing
if exist "node_modules\playwright-core\package.json" if exist "node_modules\ssh2\package.json" goto launch
echo Installing the browser adapter...
call npm ci --ignore-scripts --omit=optional --no-audit --no-fund
if errorlevel 1 goto failed
:launch
node server.js
if errorlevel 1 goto failed
exit /b 0
:missing
echo Install Node.js 22 or newer from https://nodejs.org/ and then reopen start.cmd.
:failed
pause
exit /b 1
