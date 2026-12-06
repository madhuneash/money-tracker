@echo off
rem Lets the Money tracker phone app sync and ask questions. Close this window to stop it.
title Money tracker phone link
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0start.ps1" phone-link
pause
