@echo off
title 手机方向盘 - 一键启动
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0tools\launch-wheel.ps1"
exit
