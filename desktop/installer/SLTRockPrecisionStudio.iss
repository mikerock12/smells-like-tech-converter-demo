; Instalador de bancada do Estúdio Musical.
#define AppName "SLT Rock Precision Studio"
#define AppExe "SLTRockPrecisionStudio.exe"

[Setup]
#ifdef QaCopy
AppId=SLTRockPrecisionStudio-QA
DefaultDirName={localappdata}\Programs\SLTRockPrecisionStudio-QA
OutputBaseFilename=SLTRockPrecisionStudio-{#AppVersion}-Setup-QA
Compression=none
#else
AppId={{CB380C66-97D4-4C4B-B3F1-C1952E1F0AF7}
DefaultDirName={localappdata}\Programs\SLTRockPrecisionStudio
OutputBaseFilename=SLTRockPrecisionStudio-{#AppVersion}-Setup
Compression=lzma2/fast
#endif
AppName={#AppName}
AppVersion={#AppVersion}
AppPublisher=Smells Like Tech Informatica
DefaultGroupName={#AppName}
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
UninstallDisplayIcon={app}\{#AppExe}
SetupIconFile=..\src\SmellsLikeTech.Converter.Desktop\Assets\icon.ico
WizardStyle=modern
SolidCompression=yes
MinVersion=10.0.19041
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
CloseApplications=no
RestartApplications=no
AllowNoIcons=yes
SetupMutex=SLTRockPrecisionStudioSetup

[Languages]
Name: "brazilianportuguese"; MessagesFile: "compiler:Languages\BrazilianPortuguese.isl"

[Files]
Source: "{#PayloadDir}\*"; DestDir: "{app}"; Excludes: "*.pdb,\Assets\stickers\*,\Assets\abertura.mp4,\kokoro\*,\ferramentas\*,\fontes\*"; Flags: ignoreversion recursesubdirs
Source: "{#RockModel}"; DestDir: "{app}\Modelos"; Flags: ignoreversion
Source: "{#DrumModel}"; DestDir: "{app}\Modelos"; Flags: ignoreversion
Source: "{#VocalModel}"; DestDir: "{app}\Modelos"; Flags: ignoreversion
Source: "{#DualityGraph}"; DestDir: "{app}\Modelos"; Flags: ignoreversion
Source: "{#DualityWeights}"; DestDir: "{app}\Modelos"; Flags: ignoreversion
Source: "Licenses\AVISOS-DE-TERCEIROS.txt"; DestDir: "{app}\Licenses"; Flags: ignoreversion
Source: "Licenses\Mega53-MIT.txt"; DestDir: "{app}\Licenses"; Flags: ignoreversion
Source: "Licenses\SCNet-MIT.txt"; DestDir: "{app}\Licenses"; Flags: ignoreversion
Source: "Licenses\Demixr-MIT.txt"; DestDir: "{app}\Licenses"; Flags: ignoreversion
Source: "Licenses\UVR-MIT.txt"; DestDir: "{app}\Licenses"; Flags: ignoreversion
Source: "Licenses\MathNet-MIT.txt"; DestDir: "{app}\Licenses"; Flags: ignoreversion
Source: "Licenses\Musetric-Apache-2.0.txt"; DestDir: "{app}\Licenses"; Flags: ignoreversion
Source: "..\..\LICENSE"; DestDir: "{app}\Licenses"; DestName: "GPL-3.0.txt"; Flags: ignoreversion
Source: "..\..\docs\rock-precision-estudio-windows.md"; DestDir: "{app}"; DestName: "Leia-me.md"; Flags: ignoreversion
Source: "..\..\docs\rock-precision-treino-guitarras.md"; DestDir: "{app}\Licenses"; Flags: ignoreversion
Source: "..\..\laboratorio\stems\rock-precision\creditos-guitarras-com-efeitos.md"; DestDir: "{app}\Licenses"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\{#AppName}"; Filename: "{app}\{#AppExe}"

[Run]
Filename: "{app}\{#AppExe}"; Description: "Abrir o Estúdio Musical"; Flags: nowait postinstall skipifsilent unchecked
