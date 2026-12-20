; Silan IME Windows x64 Installer Script (Inno Setup 6)
; Compiles silan_tsf.dll (TSF COM Text Input Processor), silan_ime_server.exe,
; librime v1.19.0, pre-deployed Silan dictionaries, and Silan brand icon into a single installer.

#ifndef MyAppVersion
  #define MyAppVersion "0.2.1"
#endif

#ifndef StageDir
  #define StageDir "..\dist\stage"
#endif

#ifndef OutputDirPath
  #define OutputDirPath "..\dist\release"
#endif

[Setup]
AppId={{7C4E91A2-8B3F-4D62-A91E-52F0C8D41E01}
AppName=Silan IME
AppVersion={#MyAppVersion}
AppVerName=Silan IME {#MyAppVersion}
AppPublisher=Silan
AppPublisherURL=https://github.com/K1ym/silan-ime
AppSupportURL=https://github.com/K1ym/silan-ime/issues
DefaultDirName={autopf}\SilanIME
DefaultGroupName=Silan IME
DisableProgramGroupPage=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=admin
OutputDir={#OutputDirPath}
OutputBaseFilename=SilanIME-Setup-v{#MyAppVersion}-win64
SetupIconFile=..\assets\silan.ico
UninstallDisplayIcon={app}\silan.ico
UninstallDisplayName=Silan IME ({#MyAppVersion})
Compression=lzma2/ultra64
SolidCompression=yes
WizardStyle=modern
CloseApplications=yes
RestartApplications=no

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "autostart"; Description: "Start Silan IME background service automatically on Windows sign-in"; Flags: checkedonce

[Files]
Source: "{#StageDir}\silan_tsf.dll"; DestDir: "{app}"; Flags: ignoreversion restartreplace uninsrestartdelete
Source: "{#StageDir}\silan_ime_server.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#StageDir}\*.dll"; DestDir: "{app}"; Excludes: "silan_tsf.dll"; Flags: ignoreversion
Source: "{#StageDir}\silan.ico"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#StageDir}\register-tip-user.ps1"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#StageDir}\README.md"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#StageDir}\rime_data\*"; DestDir: "{app}\rime_data"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\Silan IME Settings"; Filename: "{app}\silan_ime_server.exe"; Parameters: "--settings"; IconFilename: "{app}\silan.ico"
Name: "{group}\Silan IME Server"; Filename: "{app}\silan_ime_server.exe"; IconFilename: "{app}\silan.ico"
Name: "{group}\Uninstall Silan IME"; Filename: "{uninstallexe}"

[Registry]
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "SilanIME"; ValueData: """{app}\silan_ime_server.exe"""; Tasks: autostart; Flags: uninsdeletevalue

[Run]
Filename: "{sys}\icacls.exe"; Parameters: """{app}"" /grant ""*S-1-15-2-1:(OI)(CI)RX"" /T /Q"; StatusMsg: "Granting Windows AppContainer read/execute permissions..."; Flags: runhidden waituntilterminated
Filename: "{sys}\regsvr32.exe"; Parameters: "/s ""{app}\silan_tsf.dll"""; StatusMsg: "Registering Silan IME Text Service (TSF)..."; Flags: runhidden waituntilterminated
Filename: "powershell.exe"; Parameters: "-NoProfile -ExecutionPolicy Bypass -File ""{app}\register-tip-user.ps1"" -Action enable"; StatusMsg: "Adding Silan IME to Windows language switcher (Win+Space)..."; Flags: runhidden waituntilterminated runasoriginaluser
Filename: "{app}\silan_ime_server.exe"; Description: "Launch Silan IME background service now"; Flags: nowait postinstall runasoriginaluser skipifsilent

[UninstallRun]
Filename: "{sys}\taskkill.exe"; Parameters: "/F /IM silan_ime_server.exe"; Flags: runhidden waituntilterminated; RunOnceId: "KillSilanServer"
Filename: "powershell.exe"; Parameters: "-NoProfile -ExecutionPolicy Bypass -File ""{app}\register-tip-user.ps1"" -Action disable"; Flags: runhidden waituntilterminated; RunOnceId: "DisableSilanTip"
Filename: "{sys}\regsvr32.exe"; Parameters: "/u /s ""{app}\silan_tsf.dll"""; Flags: runhidden waituntilterminated; RunOnceId: "UnregSilanTsf"

[Code]
function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  ResultCode: Integer;
begin
  Exec(ExpandConstant('{sys}\taskkill.exe'), '/F /IM silan_ime_server.exe', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Result := '';
end;
