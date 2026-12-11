@echo off
chcp 65001 >nul
title 资产处置平台 - 前端
cd /d "%~dp0"

REM ============================================================
REM  前端一键启动（Windows 双击即可）
REM
REM  实际逻辑都在 ..\scripts\dev.ps1 里：
REM    · 已在运行 → 直接复用（打印地址）
REM    · 端口被残留的 vite 占用 → 自动清理后启动
REM    · 端口被其他程序占用 → 只提示，不误杀
REM  这样不会再出现「端口被占、必须手工 taskkill」的情况。
REM
REM  参数可直接透传，例如：启动前端.cmd -Restart
REM ============================================================

powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0..\scripts\dev.ps1" %*
if errorlevel 1 pause
