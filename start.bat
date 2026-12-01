@echo off
setlocal
title CouchPad
cd /d "%~dp0server"

set "PY="
where py >nul 2>nul && set "PY=py -3"
if not defined PY (
  where python >nul 2>nul && set "PY=python"
)
if not defined PY (
  echo Python 3 is not installed. Get it from https://www.python.org/downloads/
  echo During setup, tick "Add python.exe to PATH".
  pause
  exit /b 1
)

if not exist ".venv\Scripts\python.exe" (
  echo First run: setting up CouchPad. This happens once and needs internet...
  %PY% -m venv .venv
  if errorlevel 1 (
    echo Could not create the Python environment.
    pause
    exit /b 1
  )
)

rem --no-cache-dir: don't keep a download cache on C:
".venv\Scripts\python.exe" -m pip install --disable-pip-version-check --no-cache-dir -q -r requirements.txt
if errorlevel 1 (
  echo Could not install CouchPad's Python packages. Check your internet connection.
  pause
  exit /b 1
)

".venv\Scripts\python.exe" server.py %*
echo.
pause
