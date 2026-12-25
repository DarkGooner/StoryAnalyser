@echo off
setlocal
cd /d "%~dp0"
echo This key grants access to your local bridge and archived replies. Keep it private.
node client.js key
pause
