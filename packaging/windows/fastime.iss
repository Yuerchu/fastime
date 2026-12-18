; Inno Setup script for the FastIME Windows input method.
; Build with:
;   ISCC.exe /DAppVersion=0.1.0 /DStageDir=<abs path to staged files> fastime.iss
; StageDir must contain: fastime-host.exe (x64), fastime_tsf.dll (x86), fastime.ico, LICENSE

#ifndef AppVersion
  #define AppVersion "0.0.0-dev"
#endif
#ifndef StageDir
  #define StageDir "../../dist/windows/stage"
#endif

#define AppName "FastIME"
#define AppPublisher "于小丘 Yuerchu"
#define AppURL "https://github.com/Yuerchu/fastime"

[Setup]
; Same GUID as the text service CLSID so upgrades and uninstalls find each other.
AppId={{E3D669E0-5381-4735-B334-F5620824047C}
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppName} {#AppVersion}
AppPublisher={#AppPublisher}
AppPublisherURL={#AppURL}
AppSupportURL={#AppURL}/issues
AppUpdatesURL={#AppURL}/releases
DefaultDirName={autopf}\FastIME
DisableProgramGroupPage=yes
PrivilegesRequired=admin
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=..\..\dist\windows
OutputBaseFilename=fastime-setup-{#AppVersion}
SetupIconFile=fastime.ico
UninstallDisplayIcon={app}\fastime.ico
LicenseFile=..\..\LICENSE
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
; The host holds no window, so setup stops it in [Code] before replacing files.

[Files]
Source: "{#StageDir}/fastime-host.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#StageDir}/fastime_tsf.dll"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#StageDir}/fastime.ico"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#StageDir}/LICENSE"; DestDir: "{app}"; Flags: ignoreversion

[Run]
; 32-bit DLL lives in SysWOW64's registry view; use the 32-bit regsvr32 explicitly.
Filename: "{syswow64}\regsvr32.exe"; Parameters: "/s ""{app}\fastime_tsf.dll"""; StatusMsg: "正在注册 FastIME 输入法..."; Flags: runhidden waituntilterminated

[UninstallRun]
Filename: "{syswow64}\regsvr32.exe"; Parameters: "/u /s ""{app}\fastime_tsf.dll"""; Flags: runhidden waituntilterminated; RunOnceId: "FastImeUnregister"

[Code]
procedure StopHost();
var
  ResultCode: Integer;
begin
  Exec('taskkill.exe', '/F /IM fastime-host.exe', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  StopHost();
  Result := '';
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if CurUninstallStep = usUninstall then
    StopHost();
end;
