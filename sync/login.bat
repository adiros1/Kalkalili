@echo off
chcp 65001 >nul
cd /d "%~dp0"
title Kalkalili Sync - Hapoalim login
echo A browser window will open. If the bank sends an SMS code - type it there.
node sync.js --login hapoalim
pause
