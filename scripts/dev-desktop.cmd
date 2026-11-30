@echo off
rem Start dev in Electron window (native folder picker available).
rem Double-click this file, or run: scripts\dev-desktop.cmd
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0dev-run.ps1" -Desktop
if errorlevel 1 pause
