@echo off
REM Hace que Marea Casa arranque solo cada vez que prendes la PC (minimizado).
set "DEST=%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup\Marea Casa.bat"
(
  echo @echo off
  echo cd /d "%~dp0"
  echo start "Marea Casa" /min cmd /c node marea-casa.js
) > "%DEST%"
echo Listo: Marea Casa arrancara sola al prender la PC.
pause
