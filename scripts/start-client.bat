@echo off
chcp 65001 >nul
cd /d "%~dp0.."
java -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -cp "lib/*;out" com.chat.client.ClientMain
if errorlevel 1 pause
