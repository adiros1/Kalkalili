@echo off
chcp 65001 >nul
cd /d "%~dp0"
title Kalkalili Sync - now
node sync.js --now
pause
