@echo off
title Build Footsy
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0tools\build-release.ps1"
echo.
pause
