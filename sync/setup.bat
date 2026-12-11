@echo off
chcp 65001 >nul
cd /d "%~dp0"
title Kalkalili Sync - setup
where node >nul 2>nul
if errorlevel 1 (
  echo Installing Node.js ^(one time^)...
  winget install -e --id OpenJS.NodeJS.LTS --accept-source-agreements --accept-package-agreements
  echo.
  echo Node.js installed. CLOSE this window and double-click setup.bat again.
  pause
  exit /b
)
echo Installing components - this can take a few minutes the first time...
call npm install --omit=dev --no-audit --no-fund
echo Downloading the browser component...
call npx --yes puppeteer browsers install chrome
if errorlevel 1 (
  echo.
  echo Installation failed. Send a screenshot of this window.
  pause
  exit /b 1
)
node setup.js
pause
