; Instalador isolado de QA para associações do SLT Player (P10.5).
; Usa AppId, ProgID e chaves de registro exclusivos de QA (HKCU / PrivilegesRequired=lowest).
; Nunca toca no aplicativo instalado do titular nem em UserChoice.

#ifndef AppVersion
  #define AppVersion "1.0.0"
#endif

#ifndef PayloadDir
  #define PayloadDir "payload"
#endif

#ifndef OutputDirPath
  #define OutputDirPath "out"
#endif

#ifndef AssociationsFile
  #define AssociationsFile "associations-qa.iss"
#endif

#define AppName "SLT Player QA Isolado"
#define AppShortName "SLTPlayerQA"
#define AppExe "SmellsLikeTechConverterQA.exe"
#define PlayerId "SLTConverter.Player.QA"
#define PlayerAudioId PlayerId + ".Audio"
#define PlayerVideoId PlayerId + ".Video"
#define PlayerImageId PlayerId + ".Image"
#define PlayerDocumentId PlayerId + ".Document"
#define PlayerCaps "Software\SmellsLikeTechConverterQA\PlayerCapabilities"

[Setup]
AppId={{D4B9F1E2-8A1C-4E77-B3C5-90F2E1A7C441}
AppName={#AppName}
AppVersion={#AppVersion}
AppPublisher=Smells Like Tech QA
PrivilegesRequired=lowest
DefaultDirName={localappdata}\SLTPlayerQA
DisableProgramGroupPage=yes
DisableDirPage=yes
AllowNoIcons=yes
OutputDir={#OutputDirPath}
OutputBaseFilename={#AppShortName}Setup-{#AppVersion}
Compression=none
SolidCompression=no
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
CloseApplications=no
RestartApplications=no
UninstallDisplayName={#AppName}

[Files]
Source: "{#PayloadDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Registry]
Root: HKA; Subkey: "Software\RegisteredApplications"; ValueType: string; ValueName: "SmellsLikeTechConverterQA"; ValueData: "{#PlayerCaps}"; Flags: uninsdeletevalue
Root: HKA; Subkey: "{#PlayerCaps}"; ValueType: string; ValueName: "ApplicationName"; ValueData: "SLT Player QA"; Flags: uninsdeletekey
Root: HKA; Subkey: "{#PlayerCaps}"; ValueType: string; ValueName: "ApplicationDescription"; ValueData: "Ensaio isolado de associações do SLT Player";
Root: HKA; Subkey: "Software\Classes\{#PlayerId}"; ValueType: string; ValueName: ""; ValueData: "SLT Player QA"; Flags: uninsdeletekey
Root: HKA; Subkey: "Software\Classes\{#PlayerId}\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: "{app}\{#AppExe},0";
Root: HKA; Subkey: "Software\Classes\{#PlayerId}\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#AppExe}"" --player --open ""%1""";
Root: HKA; Subkey: "Software\Classes\{#PlayerAudioId}"; ValueType: string; ValueName: ""; ValueData: "SLT Player QA Audio"; Flags: uninsdeletekey
Root: HKA; Subkey: "Software\Classes\{#PlayerAudioId}\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: "{app}\Assets\player-audio.ico";
Root: HKA; Subkey: "Software\Classes\{#PlayerAudioId}\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#AppExe}"" --player --open ""%1""";
Root: HKA; Subkey: "Software\Classes\{#PlayerVideoId}"; ValueType: string; ValueName: ""; ValueData: "SLT Player QA Video"; Flags: uninsdeletekey
Root: HKA; Subkey: "Software\Classes\{#PlayerVideoId}\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: "{app}\Assets\player-video.ico";
Root: HKA; Subkey: "Software\Classes\{#PlayerVideoId}\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#AppExe}"" --player --open ""%1""";
Root: HKA; Subkey: "Software\Classes\{#PlayerImageId}"; ValueType: string; ValueName: ""; ValueData: "SLT Player QA Image"; Flags: uninsdeletekey
Root: HKA; Subkey: "Software\Classes\{#PlayerImageId}\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: "{app}\Assets\player-image.ico";
Root: HKA; Subkey: "Software\Classes\{#PlayerImageId}\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#AppExe}"" --player --open ""%1""";
Root: HKA; Subkey: "Software\Classes\{#PlayerDocumentId}"; ValueType: string; ValueName: ""; ValueData: "SLT Player QA Document"; Flags: uninsdeletekey
Root: HKA; Subkey: "Software\Classes\{#PlayerDocumentId}\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: "{app}\Assets\player-document.ico";
Root: HKA; Subkey: "Software\Classes\{#PlayerDocumentId}\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#AppExe}"" --player --open ""%1""";
#include AssociationsFile

[UninstallDelete]
Type: dirifempty; Name: "{app}"
