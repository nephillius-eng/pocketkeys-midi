@echo off
title PocketKeys MIDI bridge
cd /d "%~dp0"
where py >nul 2>nul && (set PY=py -3) || (set PY=python)
%PY% --version >nul 2>nul || (
  echo Python is not installed. Get Python 3.12 or 3.13 from https://www.python.org/downloads/
  echo and tick "Add python.exe to PATH" during install.
  pause & exit /b 1
)
if not exist ".venv\Scripts\python.exe" (
  echo First run: setting up...
  %PY% -m venv .venv || (pause & exit /b 1)
  ".venv\Scripts\python.exe" -m pip install --upgrade pip >nul
  ".venv\Scripts\python.exe" -m pip install -r requirements.txt || (pause & exit /b 1)
)
".venv\Scripts\python.exe" bridge.py %*
pause
