<#
.SYNOPSIS
    Publica o Smells Like Tech Converter em Release e gera o instalador .exe.

.EXAMPLE
    pwsh desktop/installer/build-installer.ps1
    pwsh desktop/installer/build-installer.ps1 -Version 0.2.0 -SkipPublish
    pwsh desktop/installer/build-installer.ps1 -ApenasPublicarNoSite
#>
[CmdletBinding()]
param(
    [string]$Version = "",
    [switch]$SkipPublish,
    [switch]$SkipVerify,
    # Nao gera nada: pega o instalador que ja esta em artifacts e o prepara para o
    # site (copia com a versao no nome e regrava o app.json). Recompilar produziria
    # outro arquivo, com outro SHA-256, e a versao que ja foi verificada e guardada
    # em backup deixaria de ser a que esta no ar.
    [switch]$ApenasPublicarNoSite
)

$ErrorActionPreference = "Stop"
node (Join-Path $PSScriptRoot '../../scripts/check-image-model-licenses.mjs')
if ($LASTEXITCODE -ne 0) { throw 'Falha na revisão dos pesos do editor de imagem.' }
. (Join-Path $PSScriptRoot '../../scripts/giphy-ambiente.ps1')
$estadoGiphy = Ativar-AmbienteGiphy
$PSDefaultParameterValues['Start-Process:WindowStyle'] = 'Hidden'
try {

$installerDir = $PSScriptRoot
$desktopDir = Split-Path -Parent $installerDir
$project = Join-Path $desktopDir "src\SmellsLikeTech.Converter.Desktop\SmellsLikeTech.Converter.Desktop.csproj"
$payloadDir = Join-Path $desktopDir "artifacts\app"
$outputDir = Join-Path $desktopDir "artifacts\installer"
$raizArtefatos = [IO.Path]::GetFullPath((Join-Path $desktopDir "artifacts")) + [IO.Path]::DirectorySeparatorChar
if (-not [IO.Path]::GetFullPath($payloadDir).StartsWith($raizArtefatos, [StringComparison]::OrdinalIgnoreCase)) { throw "Payload fora da pasta de artefatos." }

# Versão: parâmetro > <Version> do Directory.Build.props
if (-not $Version) {
    $props = Get-Content (Join-Path $desktopDir "Directory.Build.props") -Raw
    if ($props -match "<Version>([^<]+)</Version>") { $Version = $Matches[1] } else { $Version = "0.1.0" }
}

Write-Host "Smells Like Tech Converter $Version" -ForegroundColor Yellow

if ($ApenasPublicarNoSite) { $SkipPublish = $true; $SkipVerify = $true }

if (-not $SkipPublish) {
    Write-Host "-> publicando (Release, self-contained, win-x64)…" -ForegroundColor Cyan
    if (Test-Path $payloadDir) { Remove-Item $payloadDir -Recurse -Force }
    $native = Join-Path $desktopDir "..\build\nativo\windows-vst3\Release\slt_native.dll"
    if (-not (Test-Path -LiteralPath $native)) { throw "Compile slt_native.dll com VST3 em build/nativo/windows-vst3 antes de gerar o instalador." }
    $native = (Resolve-Path -LiteralPath $native).Path
    dotnet publish $project -c Release -o $payloadDir --nologo "-p:SltNativeDll=$native"
    if ($LASTEXITCODE -ne 0) { throw "Falha ao publicar o aplicativo." }
}

if (-not (Test-Path (Join-Path $payloadDir "SmellsLikeTechConverter.exe"))) {
    throw "Payload não encontrado em $payloadDir. Rode sem -SkipPublish."
}

# Biblioteca de VST3 gratuitos: os marcados "preinstalado" no catálogo vão para {app}\VST3.
# Os bundles vêm de scripts/vst3-biblioteca.py (lançamentos oficiais, SHA-256 fixado).
if (-not $SkipPublish) {
    $catalogo = Get-Content (Join-Path $desktopDir "..\packages\converter-core\musica-catalogo\efeitos.json") -Raw -Encoding UTF8 | ConvertFrom-Json
    $vst3 = Join-Path $payloadDir "VST3"
    New-Item -ItemType Directory -Force -Path $vst3 | Out-Null
    foreach ($plugin in $catalogo.bibliotecaVst3 | Where-Object { $_.preinstalado }) {
        $origem = Join-Path $desktopDir "..\build\nativo\vst3-biblioteca\pacotes\$($plugin.id)\$($plugin.pacote)"
        if (-not (Test-Path -LiteralPath $origem)) { throw "VST3 $($plugin.id) ausente: rode python scripts/vst3-biblioteca.py antes." }
        Copy-Item -LiteralPath $origem -Destination $vst3 -Recurse -Force
    }
    Write-Host "-> biblioteca VST3: $((Get-ChildItem $vst3 -Directory).Count) plugin(s) incluído(s)" -ForegroundColor Cyan
}

# Ferramentas da libjxl (cjxl, djxl, jxlinfo, BSD-3): JPEG reversível e JXL animado.
# Vêm de scripts/libjxl-windows.ps1 (versão e SHA-256 fixos); as licenças vão junto.
if (-not $SkipPublish) {
    & pwsh (Join-Path $desktopDir "..\scripts\libjxl-windows.ps1") -Conferir | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "Ferramentas da libjxl ausentes: rode pwsh scripts/libjxl-windows.ps1 antes." }
    $libjxl = Join-Path $payloadDir "ferramentas\libjxl"
    New-Item -ItemType Directory -Force -Path $libjxl | Out-Null
    Copy-Item -Path (Join-Path $desktopDir "..\build\nativo\libjxl\v0.13.0\*") -Destination $libjxl -Recurse -Force
    Write-Host "-> libjxl v0.13.0: $((Get-ChildItem $libjxl -Filter *.exe).Count) ferramenta(s) incluída(s)" -ForegroundColor Cyan
}


# O .pri carrega o XAML compilado; sem ele o app publicado não abre.
if (-not (Test-Path (Join-Path $payloadDir "SmellsLikeTechConverter.pri"))) {
    throw "SmellsLikeTechConverter.pri ausente no payload: verifique EnableMsixTooling no csproj."
}

if (-not (Test-Path -LiteralPath (Join-Path $payloadDir 'slt_player.dll'))) {
    throw 'O pacote está sem o núcleo do SLT Player.'
}

foreach ($parte in 'llama-server.exe', 'llama.cpp-LICENSE.txt', 'gpu\ggml-vulkan.dll') {
    if (-not (Test-Path -LiteralPath (Join-Path $payloadDir "dublagem\$parte"))) { throw "O motor da dublagem está incompleto ($parte): rode npm run dublagem:windows antes." }
}

if (-not $ApenasPublicarNoSite) {
# Nenhum arquivo do pacote pode levar a pasta do usuário deste PC.
node (Join-Path $PSScriptRoot '..\..\scripts\sem-caminho-pessoal.mjs') $payloadDir
if ($LASTEXITCODE -ne 0) { throw 'O pacote leva o caminho da pasta do usuário deste PC.' }

$candidates = @(
    "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe",
    "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe",
    "$env:ProgramFiles\Inno Setup 6\ISCC.exe"
)
$iscc = $candidates | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $iscc) {
    throw "ISCC.exe não encontrado. Instale com: winget install JRSoftware.InnoSetup"
}

New-Item -ItemType Directory -Force -Path $outputDir | Out-Null

Write-Host "-> compilando o instalador…" -ForegroundColor Cyan
& $iscc "/DAppVersion=$Version" (Join-Path $installerDir "SmellsLikeTechConverter.iss") | Select-Object -Last 6
if ($LASTEXITCODE -ne 0) { throw "Falha ao compilar o instalador." }
}

$setup = Join-Path $outputDir "SmellsLikeTechConverterSetup.exe"
if (-not (Test-Path $setup)) { throw "Instalador nao encontrado em $setup." }
$size = [Math]::Round((Get-Item $setup).Length / 1MB, 1)

# Instalação de teste: já saiu um pacote com arquivo corrompido (hash SHA-256 diferente
# do original), e isso só aparece na hora de instalar. Melhor descobrir aqui.
if (-not $SkipVerify) {
    Write-Host "-> verificando o instalador (instalação de teste)…" -ForegroundColor Cyan
    $prova = Join-Path ([System.IO.Path]::GetTempPath()) "slt-verificacao-$([Guid]::NewGuid().ToString('N'))"
    if (-not [IO.Path]::GetFullPath($prova).StartsWith(([IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\') + '\slt-verificacao-'), [StringComparison]::OrdinalIgnoreCase)) { throw "Pasta de teste fora do destino temporário." }
    $registro = "$prova.log"

    $processo = Start-Process -FilePath $setup -Wait -PassThru -ArgumentList @(
        "/VERYSILENT", "/CURRENTUSER", "/SUPPRESSMSGBOXES", "/NORESTART", "/ENSAIO=1", "/DIR=$prova", "/LOG=$registro")

    $instalados = if (Test-Path $prova) { (Get-ChildItem $prova -Recurse -File).Count } else { 0 }

    if ($processo.ExitCode -ne 0 -or $instalados -lt 100) {
        if (Test-Path $registro) { Get-Content $registro -Tail 8 | ForEach-Object { Write-Host "   $_" -ForegroundColor DarkYellow } }
        throw "O instalador não passou na verificação (código $($processo.ExitCode), $instalados arquivos). Recompile."
    }

    $desinstalador = Join-Path $prova "unins000.exe"
    if (Test-Path $desinstalador) {
        Start-Process -FilePath $desinstalador -Wait -ArgumentList "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART" | Out-Null
        Start-Sleep -Seconds 2
    }

    Remove-Item $prova -Recurse -Force -ErrorAction SilentlyContinue
    Remove-Item $registro -Force -ErrorAction SilentlyContinue
    Write-Host "   instalou e desinstalou $instalados arquivos" -ForegroundColor DarkGray
}

# Prepara para o site baixar.
#
# O .exe fica fora do controle de versao de proposito: sao dezenas de MB por versao,
# e o repositorio carregaria todas elas para sempre. E tambem fora de public/: os assets
# do Worker param em 25 MiB, e o site o entrega a partir do bucket R2. Aqui ele so ganha
# a versao no nome, ao lado do original; quem o envia ao R2 e `npm run instaladores:publicar`.
# O JSON em public/baixar, esse sim, e versionado — e o que a pagina de download le para
# mostrar tamanho e conferencia, e o que o envio confere antes de subir o arquivo.
$paraOSite = Join-Path (Split-Path -Parent $desktopDir) "public/baixar"
New-Item -ItemType Directory -Force -Path $paraOSite | Out-Null

$nomePublicado = "SmellsLikeTechConverterSetup-$Version.exe"
$publicado = Join-Path $outputDir $nomePublicado
Copy-Item $setup $publicado -Force

$hash = (Get-FileHash $publicado -Algorithm SHA256).Hash.ToLower()
$metadados = [ordered]@{
    versao    = $Version
    arquivo   = $nomePublicado
    bytes     = (Get-Item $publicado).Length
    sha256    = $hash
    publicado = (Get-Date -Format "yyyy-MM-dd")
}
$metadados | ConvertTo-Json | Set-Content (Join-Path $paraOSite "app.json") -Encoding UTF8

Write-Host ""
Write-Host "OK: $setup ($size MB)" -ForegroundColor Green
Write-Host "Pronto para o site: $publicado (public/baixar/app.json atualizado)" -ForegroundColor Green
Write-Host "Envie ao R2 com: npm run instaladores:publicar -- --so app" -ForegroundColor Green

} finally { Restaurar-AmbienteGiphy $estadoGiphy }
