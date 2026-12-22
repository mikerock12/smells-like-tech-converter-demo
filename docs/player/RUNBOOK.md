# Verificar e reconstruir o SLT Player

## Build

- Para WASM, execute `rustup target add wasm32-unknown-unknown`, depois
  `node scripts/player/build.mjs web`. O núcleo e os módulos de texto e documentos ficam em
  `public/motores/player/`. O núcleo entra no cache offline no pós-build.
- Para Windows x64, execute `dotnet publish desktop/src/SmellsLikeTech.Converter.Desktop/SmellsLikeTech.Converter.Desktop.csproj -c Release -p:Platform=x64 -p:SltNativeDll=<slt_native.dll>`.
  O MSBuild compila o Rust e carrega a DLL na pasta publicada.
- Para Android, instale os targets Rust `aarch64-linux-android`,
  `armv7-linux-androideabi` e `x86_64-linux-android`. O Gradle constrói e
  empacota `libslt_player.so` nas três ABIs via NDK 27.
- O processo e o instalador do plugin atendem o encaminhamento por
  arquivo de resultado autenticado, com o plugin 0.9.42.

## Diagnóstico

Reproduza com a fixture gerada em `scripts/player/test-browser.mjs` e registre
versão do SO/navegador, contêiner, codec, etapa e mensagem. Num erro de codec,
tente a conversão local para um formato aceito pelo dispositivo. Num erro de
ABI, confira o pacote do núcleo, o caminho e o instalador. Evite anexar nomes,
caminhos completos, tokens do plugin, arquivos de clientes ou conteúdo privado.

Teste web em servidor local com `node scripts/player/test-browser.mjs
http://127.0.0.1:4319`. Para Android, execute `:app:testSiteDebugUnitTest`,
`:app:testPlayDebugUnitTest`, `:app:lintSiteDebug` e o teste instrumentado
`br.com.smellsliketech.converter.player.PlayerRuntimeTest` em emulador isolado.
O teste WinRT `PlayerRuntimeTests` usa reprodução muda e não abre janelas.

O ensaio `node scripts/player/test-offline.mjs http://127.0.0.1:4319` usa um
proxy local temporário. O desligamento do proxy permite medir separadamente
a reprodução em uma aba que já estava aberta e a reabertura do Player sem rede.

## Promoção e retorno

Mantenha o canal atual até todos os gates obrigatórios passarem. Caso uma futura
promoção seja revertida, restaure o Worker e os manifestos dos instaladores pelo
procedimento existente, preservando os binários anteriores no R2. A limpeza
manual do cache PWA exige preparar o uso offline novamente. Não há migração dos
projetos nem dos dados do Converter nesta versão.

### Publicação de 13/12/2026

O [Player](https://converter.smellsliketech.com.br/player) está no Worker
`64ad2398-6f84-4bc5-b8ec-35caeebdfc33`. Os manifestos públicos e os downloads
do [Converter](https://converter.smellsliketech.com.br/baixar/SmellsLikeTechConverterSetup-0.9.42.exe)
e do [plugin](https://converter.smellsliketech.com.br/baixar/SmellsLikeTechPluginSetup-0.9.42.exe)
correspondem à [matriz](SUPPORT_MATRIX.md). Para repetir a conferência, use
`npm run instaladores:conferir`. A conferência em produção abrangeu também os
três WASM, o processador de áudio e os seis arquivos OPUS-MT.

A versão anterior do Worker é `2226f0f1-d3aa-45a9-824f-c2979edc03bb`.
Em caso de regressão crítica, restaure essa versão em Deployments do Worker
`smells-like-tech-converter` e confira os manifestos 0.9.41 com a revisão
`93318d2`. Preserve ambas as versões no R2. Não houve migração de banco.
