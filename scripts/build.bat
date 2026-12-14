@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0.."
if not exist out mkdir out
dir /s /b src\*.java > sources.txt
javac -encoding UTF-8 -cp "lib/*" -d out @sources.txt
set CODE=%ERRORLEVEL%
del sources.txt
if %CODE% neq 0 (
  echo [BUILD] 编译失败，退出码 %CODE%
) else (
  echo [BUILD] 编译成功，输出目录 out
)
exit /b %CODE%
