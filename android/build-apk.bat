@echo off
setlocal
title Build CouchPad.apk
rem Builds CouchPad.apk from this folder.
rem Needs Java 17, Gradle 8.7 and the Android SDK, by default in D:\CouchPadTools
rem (set COUCHPAD_TOOLS=...\path before running to use another folder).

if not defined COUCHPAD_TOOLS set "COUCHPAD_TOOLS=D:\CouchPadTools"
for /d %%J in ("%COUCHPAD_TOOLS%\jdk-17*") do set "JAVA_HOME=%%~fJ"
set "ANDROID_HOME=%COUCHPAD_TOOLS%\android-sdk"
set "GRADLE_USER_HOME=%COUCHPAD_TOOLS%\gradle-home"
rem Keep Android's per-user files (incl. the app signing key debug.keystore) on D:, not C:
set "ANDROID_USER_HOME=%COUCHPAD_TOOLS%\android-user-home"
set "GRADLE=%COUCHPAD_TOOLS%\gradle-8.7\bin\gradle.bat"

if not defined JAVA_HOME (
  echo Java 17 not found in %COUCHPAD_TOOLS%.
  pause
  exit /b 1
)
if not exist "%GRADLE%" (
  echo Gradle not found at %GRADLE%.
  pause
  exit /b 1
)

rem Android builds break on long Windows paths, so build from a short folder.
set "WORK=%COUCHPAD_TOOLS%\build"
robocopy "%~dp0." "%WORK%" /MIR /XD build .gradle /XF build-apk.bat /NFL /NDL /NJH /NJS /NP >nul

rem Windows-ROOT: let Java trust the same certificates Windows does
rem (needed when antivirus software inspects HTTPS downloads).
call "%GRADLE%" -p "%WORK%" --no-daemon --console=plain -Djavax.net.ssl.trustStoreType=Windows-ROOT assembleRelease
if errorlevel 1 (
  echo.
  echo Build failed - see the messages above.
  pause
  exit /b 1
)

if not exist "%~dp0..\dist" mkdir "%~dp0..\dist"
copy /y "%WORK%\app\build\outputs\apk\release\app-release.apk" "%~dp0..\dist\CouchPad.apk" >nul
echo.
echo Done: %~dp0..\dist\CouchPad.apk
pause
