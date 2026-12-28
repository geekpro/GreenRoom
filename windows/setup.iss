; The setup of GreenRoom, one file for x64 and ARM64. build.ps1 -Part setup makes it (with Inno Setup 7)
#define Name "GreenRoom"
#define Exe "GreenRoom.exe"
#define Site "https://github.com/geekpro/GreenRoom"

[Setup]
AppId={{6E0B2F0C-6B0B-4C57-9B0B-5A7C3E1D9F21}
AppName={#Name}
AppVersion={#Version}
AppVerName={#Name} {#Version}
AppPublisher=James Chisholm
AppPublisherURL={#Site}
AppSupportURL={#Site}
AppUpdatesURL={#Site}/releases/latest
VersionInfoVersion={#Version}
DefaultDirName={autopf}\{#Name}
DisableProgramGroupPage=yes
DisableDirPage=auto
PrivilegesRequired=admin
ArchitecturesAllowed=x64compatible or arm64
ArchitecturesInstallIn64BitMode=x64compatible or arm64
; The first Windows 11 that brings .NET Framework 4.8.1
MinVersion=10.0.22621
; Files that are in use can't be replaced. It asks to close GreenRoom first, also before it is removed
AppMutex=GreenRoom
CloseApplications=no
ChangesAssociations=yes
WizardStyle=modern dynamic
SetupIconFile=Resources\GreenRoom.ico
UninstallDisplayIcon={app}\{#Exe}
UninstallDisplayName={#Name}
Compression=lzma2/ultra64
SolidCompression=yes
OutputDir=dist
OutputBaseFilename={#Name}_{#Version}_Setup

[Tasks]
Name: desktop; Description: "Put a shortcut on the desktop"; Flags: unchecked

[Files]
Source: "build\app_arm64\*"; DestDir: "{app}"; Flags: ignoreversion; Check: IsArm64
Source: "build\app_x64\*"; DestDir: "{app}"; Flags: ignoreversion; Check: not IsArm64
Source: "build\Licenses.txt"; DestDir: "{app}"; Flags: ignoreversion
Source: "..\LICENSE.md"; DestDir: "{app}"; DestName: "LICENSE.txt"; Flags: ignoreversion

[Icons]
; Notifications get their name and picture from the shortcut with this ID
Name: "{autoprograms}\{#Name}"; Filename: "{app}\{#Exe}"; AppUserModelID: "GreenRoom.TorrentClient"
Name: "{autodesktop}\{#Name}"; Filename: "{app}\{#Exe}"; AppUserModelID: "GreenRoom.TorrentClient"; Tasks: desktop

[Registry]
; Tells Windows what GreenRoom can open. It takes nothing away from another program: the user decides, in the settings of Windows
Root: HKLM; Subkey: "Software\Classes\GreenRoom.Torrent"; ValueType: string; ValueData: "Torrent file"; Flags: uninsdeletekey
Root: HKLM; Subkey: "Software\Classes\GreenRoom.Torrent\DefaultIcon"; ValueType: string; ValueData: "{app}\{#Exe},0"
Root: HKLM; Subkey: "Software\Classes\GreenRoom.Torrent\shell\open\command"; ValueType: string; ValueData: """{app}\{#Exe}"" ""%1"""
Root: HKLM; Subkey: "Software\Classes\GreenRoom.Magnet"; ValueType: string; ValueData: "Magnet link"; Flags: uninsdeletekey
Root: HKLM; Subkey: "Software\Classes\GreenRoom.Magnet"; ValueType: string; ValueName: "URL Protocol"; ValueData: ""
Root: HKLM; Subkey: "Software\Classes\GreenRoom.Magnet\DefaultIcon"; ValueType: string; ValueData: "{app}\{#Exe},0"
Root: HKLM; Subkey: "Software\Classes\GreenRoom.Magnet\shell\open\command"; ValueType: string; ValueData: """{app}\{#Exe}"" ""%1"""
; Without this the settings of Windows don't list magnet links at all. It names no program, and stays as it is if there is one already
Root: HKLM; Subkey: "Software\Classes\magnet"; ValueType: string; ValueData: "URL:magnet"; Flags: createvalueifdoesntexist
Root: HKLM; Subkey: "Software\Classes\magnet"; ValueType: string; ValueName: "URL Protocol"; ValueData: ""; Flags: createvalueifdoesntexist
Root: HKLM; Subkey: "Software\Classes\.torrent\OpenWithProgids"; ValueType: string; ValueName: "GreenRoom.Torrent"; ValueData: ""; Flags: uninsdeletevalue
Root: HKLM; Subkey: "Software\GreenRoom"; Flags: uninsdeletekey
Root: HKLM; Subkey: "Software\GreenRoom\Capabilities"; ValueType: string; ValueName: "ApplicationName"; ValueData: "{#Name}"
Root: HKLM; Subkey: "Software\GreenRoom\Capabilities"; ValueType: string; ValueName: "ApplicationDescription"; ValueData: "A torrent client for Windows"
Root: HKLM; Subkey: "Software\GreenRoom\Capabilities"; ValueType: string; ValueName: "ApplicationIcon"; ValueData: "{app}\{#Exe},0"
Root: HKLM; Subkey: "Software\GreenRoom\Capabilities\FileAssociations"; ValueType: string; ValueName: ".torrent"; ValueData: "GreenRoom.Torrent"
Root: HKLM; Subkey: "Software\GreenRoom\Capabilities\UrlAssociations"; ValueType: string; ValueName: "magnet"; ValueData: "GreenRoom.Magnet"
Root: HKLM; Subkey: "Software\RegisteredApplications"; ValueType: string; ValueName: "{#Name}"; ValueData: "Software\GreenRoom\Capabilities"; Flags: uninsdeletevalue

[Run]
; Without this rule other computers can't connect, and downloads are slower. It is for GreenRoom alone
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""GreenRoom"" program=""{app}\{#Exe}"""; Flags: runhidden
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall add rule name=""GreenRoom"" dir=in action=allow program=""{app}\{#Exe}"" enable=yes profile=any"; Flags: runhidden; StatusMsg: "Allowing GreenRoom in the Windows firewall..."
Filename: "{app}\{#Exe}"; Description: "Start {#Name}"; Flags: nowait postinstall skipifsilent

[UninstallRun]
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""GreenRoom"" program=""{app}\{#Exe}"""; Flags: runhidden; RunOnceId: "Firewall"

[Code]
procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  { Another program may use magnet links by now. Then the entry is still needed }
  if (CurUninstallStep = usPostUninstall) and not RegKeyExists(HKLM, 'Software\Classes\magnet\shell') then
    RegDeleteKeyIncludingSubkeys(HKLM, 'Software\Classes\magnet');
end;
