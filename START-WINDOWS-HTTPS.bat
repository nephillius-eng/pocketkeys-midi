@echo off
rem Same as START-WINDOWS.bat but over HTTPS (unlocks TILT + keep-screen-awake on phones).
call "%~dp0START-WINDOWS.bat" --https %*
