@echo off
rem Lets phones on your home (Private) Wi-Fi reach CouchPad on port 8765.
rem Only needed if phones can't connect. Right-click -> Run as administrator.
net session >nul 2>nul
if errorlevel 1 (
  echo Please right-click this file and choose "Run as administrator".
  pause
  exit /b 1
)
netsh advfirewall firewall delete rule name="CouchPad" >nul 2>nul
netsh advfirewall firewall add rule name="CouchPad" dir=in action=allow protocol=TCP localport=8765 profile=private
netsh advfirewall firewall add rule name="CouchPad" dir=in action=allow protocol=UDP localport=8766 profile=private
echo.
echo Done. Phones on PRIVATE networks can now connect (TCP 8765, app discovery UDP 8766).
echo If your Wi-Fi is marked "Public" in Windows, change it to Private in
echo Settings ^> Network ^& Internet ^> Wi-Fi ^> (your network).
pause
