; CouchPad Server installer (Inno Setup 6). Built by installer\build-installer.bat.
; Expects the PyInstaller output in ..\dist\CouchPadServer and the ViGEmBus MSI path in VigemMsi.

#ifndef AppVer
  #define AppVer "1.0.0"
#endif
#ifndef VigemMsi
  #error Pass /DVigemMsi=path\to\ViGEmBusSetup_x64.msi
#endif

[Setup]
AppId={{5EC0D109-3487-432C-BCA7-9B0D2E653546}
AppName=CouchPad Server
AppVersion={#AppVer}
AppVerName=CouchPad Server {#AppVer}
AppPublisher=CouchPad
AppPublisherURL=https://github.com/rifatadnan1322/couchpad
DefaultDirName={autopf}\CouchPad
DisableDirPage=no
DefaultGroupName=CouchPad
DisableProgramGroupPage=yes
OutputDir=..\dist
OutputBaseFilename=CouchPad-Server-Setup-{#AppVer}
SetupIconFile=..\assets\couchpad.ico
UninstallDisplayIcon={app}\CouchPadServer.exe
UninstallDisplayName=CouchPad Server
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
; admin: installs the driver (if missing) and the firewall rule
PrivilegesRequired=admin
CloseApplications=yes
MinVersion=10.0

[Tasks]
Name: "desktopicon"; Description: "Create a desktop shortcut"; GroupDescription: "Shortcuts:"

[Files]
Source: "..\dist\CouchPadServer\*"; DestDir: "{app}"; Flags: recursesubdirs createallsubdirs ignoreversion
Source: "THIRD-PARTY-NOTICES.txt"; DestDir: "{app}"; Flags: ignoreversion
Source: "..\LICENSE"; DestDir: "{app}"; DestName: "LICENSE.txt"; Flags: ignoreversion
Source: "{#VigemMsi}"; DestDir: "{tmp}"; DestName: "ViGEmBusSetup_x64.msi"; Flags: deleteafterinstall; Check: not ViGEmInstalled

[Dirs]
; saved controller layouts live here and every user may change them
Name: "{app}\data"; Permissions: users-modify

[Icons]
Name: "{group}\CouchPad Server"; Filename: "{app}\CouchPadServer.exe"; Comment: "Turn phones into Xbox controllers"
Name: "{autodesktop}\CouchPad Server"; Filename: "{app}\CouchPadServer.exe"; Tasks: desktopicon

[Run]
Filename: "msiexec.exe"; Parameters: "/i ""{tmp}\ViGEmBusSetup_x64.msi"" /passive /norestart"; \
  StatusMsg: "Installing the ViGEmBus virtual gamepad driver..."; Check: not ViGEmInstalled; Flags: waituntilterminated
; let phones on Private (home) networks reach the server: TCP 8765 + discovery UDP 8766
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""CouchPad Server"""; Flags: runhidden waituntilterminated
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall add rule name=""CouchPad Server"" dir=in action=allow program=""{app}\CouchPadServer.exe"" enable=yes profile=private"; \
  StatusMsg: "Allowing phones on your home Wi-Fi to connect..."; Flags: runhidden waituntilterminated
Filename: "{app}\CouchPadServer.exe"; Description: "Start CouchPad Server now"; Flags: postinstall nowait skipifsilent

[UninstallRun]
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""CouchPad Server"""; Flags: runhidden; RunOnceId: "RemoveFirewallRule"

[UninstallDelete]
Type: filesandordirs; Name: "{app}\_internal"

[Code]
function ViGEmInstalled: Boolean;
begin
  Result := RegKeyExists(HKLM, 'SYSTEM\CurrentControlSet\Services\ViGEmBus');
end;
