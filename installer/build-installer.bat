@echo off
setlocal
title Build CouchPad Server installer
rem Builds dist\CouchPad-Server-Setup-<version>.exe
rem   1. packs server.py + Python + libraries into dist\CouchPadServer\CouchPadServer.exe (PyInstaller)
rem   2. wraps that folder and the ViGEmBus driver into one Setup.exe (Inno Setup 6)
rem Tools are expected in D:\CouchPadTools (set COUCHPAD_TOOLS to use another folder).

if not defined COUCHPAD_TOOLS set "COUCHPAD_TOOLS=D:\CouchPadTools"
set "ROOT=%~dp0.."
set "VENV=%COUCHPAD_TOOLS%\pyi-venv"
set "ISCC=%COUCHPAD_TOOLS%\InnoSetup\ISCC.exe"

for /f "tokens=2 delims==" %%V in ('findstr /b "__version__" "%ROOT%\server\server.py"') do set "VER=%%~V"
set "VER=%VER: =%"
set "VER=%VER:"=%"
echo Version: %VER%

if not exist "%VENV%\Scripts\python.exe" (
  echo Creating the build environment in %VENV% ...
  python -m venv "%VENV%" || goto :fail
)
set "VGAMEPAD_SKIP_VIGEMBUS_INSTALL=true"
"%VENV%\Scripts\python.exe" -m pip install --disable-pip-version-check --no-cache-dir -q -r "%ROOT%\server\requirements.txt" pyinstaller || goto :fail

echo Packing the server with PyInstaller...
"%VENV%\Scripts\python.exe" -m PyInstaller --noconfirm --clean --log-level WARN ^
  --name CouchPadServer --console --icon "%ROOT%\assets\couchpad.ico" ^
  --add-data "%ROOT%\server\web;web" --collect-data vgamepad ^
  --distpath "%ROOT%\dist" --workpath "%COUCHPAD_TOOLS%\pyi-work" --specpath "%COUCHPAD_TOOLS%\pyi-work" ^
  "%ROOT%\server\server.py" || goto :fail

set "MSI=%VENV%\Lib\site-packages\vgamepad\win\vigem\install\x64\ViGEmBusSetup_x64.msi"
if not exist "%MSI%" (
  echo ViGEmBus installer not found at %MSI%
  goto :fail
)
if not exist "%ISCC%" (
  echo Inno Setup not found at %ISCC%
  goto :fail
)

echo Building the installer with Inno Setup...
"%ISCC%" /Q /DAppVer=%VER% "/DVigemMsi=%MSI%" "%~dp0couchpad.iss" || goto :fail

echo.
echo Done: %ROOT%\dist\CouchPad-Server-Setup-%VER%.exe
pause
exit /b 0

:fail
echo.
echo Build failed - see the messages above.
pause
exit /b 1
