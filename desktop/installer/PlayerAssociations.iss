#define PlayerId "SLTConverter.Player"
#define PlayerAudioId PlayerId + ".Audio"
#define PlayerVideoId PlayerId + ".Video"
#define PlayerImageId PlayerId + ".Image"
#define PlayerDocumentId PlayerId + ".Document"
#define PlayerCaps "Software\SmellsLikeTechConverter\PlayerCapabilities"

; Open With / Default Apps only. Existing defaults remain under Windows control.
; Cada tipo tem um ProgID e um ícone do guaxinim (música, vídeo, imagem, documento).
; O ProgID genérico continua registrado para quem já escolheu o SLT Player como padrão.
Root: HKA; Subkey: "Software\RegisteredApplications"; ValueType: string; ValueName: "SmellsLikeTechConverter"; ValueData: "{#PlayerCaps}"; Flags: uninsdeletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}"; ValueType: string; ValueName: "ApplicationName"; ValueData: "SLT Player"; Flags: uninsdeletekey; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}"; ValueType: string; ValueName: "ApplicationDescription"; ValueData: "Abra mídia local no Smells Like Tech Converter"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\{#PlayerId}"; ValueType: string; ValueName: ""; ValueData: "SLT Player"; Flags: uninsdeletekey; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\{#PlayerId}\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: "{app}\{#AppExe},0"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\{#PlayerId}\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#AppExe}"" --player --open ""%1"""; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\{#PlayerAudioId}"; ValueType: string; ValueName: ""; ValueData: "SLT Player · Música"; Flags: uninsdeletekey; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\{#PlayerAudioId}\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: "{app}\Assets\player-audio.ico"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\{#PlayerAudioId}\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#AppExe}"" --player --open ""%1"""; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\{#PlayerVideoId}"; ValueType: string; ValueName: ""; ValueData: "SLT Player · Vídeo"; Flags: uninsdeletekey; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\{#PlayerVideoId}\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: "{app}\Assets\player-video.ico"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\{#PlayerVideoId}\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#AppExe}"" --player --open ""%1"""; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\{#PlayerImageId}"; ValueType: string; ValueName: ""; ValueData: "SLT Player · Imagem"; Flags: uninsdeletekey; Check: NaoEnsaio
; Imagens usam o próprio arquivo como ícone: com um ícone fixo, a busca do Windows mostra o ícone do
; SLT Player no lugar dos logotipos .png dos apps da Store.
Root: HKA; Subkey: "Software\Classes\{#PlayerImageId}\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: "%1"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\{#PlayerImageId}\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#AppExe}"" --player --open ""%1"""; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\{#PlayerDocumentId}"; ValueType: string; ValueName: ""; ValueData: "SLT Player · Documento"; Flags: uninsdeletekey; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\{#PlayerDocumentId}\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: "{app}\Assets\player-document.ico"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\{#PlayerDocumentId}\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\{#AppExe}"" --player --open ""%1"""; Check: NaoEnsaio

; <formatos> Gerado por scripts/player/formatos.mjs a partir de packages/converter-core/player-formatos.json.
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".mp3"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.mp3\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".m4a"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.m4a\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".aac"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.aac\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".wav"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.wav\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".flac"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.flac\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".ogg"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.ogg\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".oga"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.oga\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".opus"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.opus\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".wma"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.wma\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".aif"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.aif\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".aiff"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.aiff\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".mka"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.mka\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".weba"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.weba\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".amr"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.amr\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".ac3"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.ac3\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".eac3"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.eac3\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".dts"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.dts\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".ape"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.ape\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".wv"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.wv\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".mpc"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.mpc\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".tta"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.tta\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".caf"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.caf\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".au"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.au\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".ra"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.ra\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".mp2"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.mp2\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".m4b"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.m4b\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".dsf"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.dsf\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".dff"; ValueData: "{#PlayerAudioId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.dff\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerAudioId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".mp4"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.mp4\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".m4v"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.m4v\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".mkv"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.mkv\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".webm"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.webm\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".mov"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.mov\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".avi"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.avi\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".wmv"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.wmv\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".mpg"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.mpg\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".mpeg"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.mpeg\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".ts"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.ts\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".m2ts"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.m2ts\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".mts"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.mts\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".3gp"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.3gp\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".flv"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.flv\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".ogv"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.ogv\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".asf"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.asf\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".rm"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.rm\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".rmvb"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.rmvb\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".vob"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.vob\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".divx"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.divx\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".f4v"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.f4v\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".3g2"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.3g2\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".mxf"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.mxf\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".wtv"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.wtv\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".dv"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.dv\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".m2v"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.m2v\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".ogm"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.ogm\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".nut"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.nut\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".bik"; ValueData: "{#PlayerVideoId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.bik\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerVideoId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".jpg"; ValueData: "{#PlayerImageId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.jpg\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerImageId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".jpeg"; ValueData: "{#PlayerImageId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.jpeg\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerImageId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".png"; ValueData: "{#PlayerImageId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.png\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerImageId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".gif"; ValueData: "{#PlayerImageId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.gif\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerImageId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".webp"; ValueData: "{#PlayerImageId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.webp\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerImageId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".bmp"; ValueData: "{#PlayerImageId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.bmp\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerImageId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".tif"; ValueData: "{#PlayerImageId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.tif\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerImageId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".tiff"; ValueData: "{#PlayerImageId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.tiff\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerImageId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".heic"; ValueData: "{#PlayerImageId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.heic\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerImageId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".heif"; ValueData: "{#PlayerImageId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.heif\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerImageId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".avif"; ValueData: "{#PlayerImageId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.avif\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerImageId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".jxl"; ValueData: "{#PlayerImageId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.jxl\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerImageId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".svg"; ValueData: "{#PlayerImageId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.svg\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerImageId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".ico"; ValueData: "{#PlayerImageId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.ico\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerImageId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".pdf"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.pdf\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".docx"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.docx\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".xlsx"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.xlsx\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".pptx"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.pptx\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".odt"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.odt\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".ods"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.ods\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".odp"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.odp\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".epub"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.epub\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".rtf"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.rtf\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".txt"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.txt\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".md"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.md\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".csv"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.csv\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".tsv"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.tsv\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".json"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.json\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".xml"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.xml\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".log"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.log\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".srt"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.srt\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".vtt"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.vtt\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".yaml"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.yaml\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations"; ValueType: string; ValueName: ".yml"; ValueData: "{#PlayerDocumentId}"; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.yml\OpenWithProgids"; ValueType: string; ValueName: "{#PlayerDocumentId}"; ValueData: ""; Flags: uninsdeletevalue uninsdeletekeyifempty; Check: NaoEnsaio
; </formatos>

; Até a 0.9.44 todas as extensões apontavam para o ProgID genérico: sai do "Abrir com" para não aparecer duas vezes.
Root: HKA; Subkey: "Software\Classes\.wav\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.flac\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.mp3\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.avi\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.mp4\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.webm\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.jpg\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.jpeg\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.png\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.webp\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.jxl\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.txt\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.pdf\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.docx\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.xlsx\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.pptx\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.odt\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.ods\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.odp\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.epub\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
Root: HKA; Subkey: "Software\Classes\.rtf\OpenWithProgids"; ValueType: none; ValueName: "{#PlayerId}"; Flags: deletevalue; Check: NaoEnsaio
