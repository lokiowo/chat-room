@echo off
setlocal
cd /d "%~dp0.."
"%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0start-tunnel.ps1"
set "RESULT=%ERRORLEVEL%"
if not defined CHAT_NO_PAUSE pause
exit /b %RESULT%
