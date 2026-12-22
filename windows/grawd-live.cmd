@echo off
rem Live-synced interactive agy session for cmd.exe. PowerShell users just run `agy`.
setlocal
set "AGY_EXE="
for %%I in (agy.exe) do set "AGY_EXE=%%~$PATH:I"
if not defined AGY_EXE set "AGY_EXE=%LOCALAPPDATA%\agy\bin\agy.exe"
node "%~dp0grawd-bridge.js" "%AGY_EXE%" %*
