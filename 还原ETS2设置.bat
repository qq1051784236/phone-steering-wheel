@echo off
title 还原 ETS2 转向设置
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0tools\tune-ets2.ps1" -Revert
exit
