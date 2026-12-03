@echo off
title 手机方向盘 - 一键启动（含游戏）
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0tools\launch-wheel.ps1" -LaunchGame
exit
