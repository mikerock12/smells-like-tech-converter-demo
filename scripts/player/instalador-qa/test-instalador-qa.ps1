param(
    [string] $IsccPath = "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe"
)
# Ensaio isolado de instalação, atualização e remoção das associações do SLT Player (P10.5).
# Roda 100% silencioso (/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /CURRENTUSER) com AppId separado,
# sem abrir janelas na sessão do titular e sem tocar no UserChoice.
$ErrorActionPreference = 'Stop'

if (!(Test-Path -LiteralPath $IsccPath)) {
    $fallback = @(
        "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe",
        "${env:ProgramFiles}\Inno Setup 6\ISCC.exe"
    ) | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
    if ($fallback) { $IsccPath = $fallback }
    else { throw "Inno Setup 6 (ISCC.exe) não encontrado." }
}

$raiz = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$assocReal = Join-Path $raiz 'desktop/installer/PlayerAssociations.iss'
if (!(Test-Path -LiteralPath $assocReal)) { throw "PlayerAssociations.iss ausente: $assocReal" }

# Extrai todas as extensões registradas no catálogo real do PlayerAssociations.iss
$extensoes = @(
    Select-String -Path $assocReal -Pattern 'FileAssociations"; ValueType: string; ValueName: "(\.[a-z0-9]+)"' |
    ForEach-Object { $_.Matches[0].Groups[1].Value } |
    Select-Object -Unique
)
if ($extensoes.Count -lt 15) { throw "Catálogo de extensões inesperado: $($extensoes.Count)" }
# Cada extensão aponta para o ProgID do seu tipo (música, vídeo, imagem, documento), cada um com seu ícone.
$tipos = @{}
Select-String -Path $assocReal -Pattern 'FileAssociations"; ValueType: string; ValueName: "(\.[a-z0-9]+)"; ValueData: "\{#Player(Audio|Video|Image|Document)Id\}"' |
    ForEach-Object { $tipos[$_.Matches[0].Groups[1].Value] = $_.Matches[0].Groups[2].Value }
if ($tipos.Count -ne $extensoes.Count) { throw 'Extensão sem tipo no catálogo' }
foreach ($par in @{ '.mp3' = 'Audio'; '.mp4' = 'Video'; '.avi' = 'Video'; '.png' = 'Image'; '.pdf' = 'Document'; '.txt' = 'Document' }.GetEnumerator()) {
    if ($tipos[$par.Key] -ne $par.Value) { throw "Tipo inesperado para $($par.Key): $($tipos[$par.Key])" }
}
foreach ($ext in '.avi', '.mp4', '.mp3', '.jpg', '.jpeg', '.png') {
    if ($ext -notin $extensoes) { throw "Falta $ext nas categorias padrão do Windows 10" }
}
Write-Output "Extensões do catálogo real ($($extensoes.Count)): $($extensoes -join ', ')"

$base = Join-Path $raiz 'build/player/instalador-qa'
$payload = Join-Path $base 'payload'
$outDir = Join-Path $base 'out'
$installDir = Join-Path $base 'app'
$assocQa = Join-Path $base 'associations-qa.iss'
if (Test-Path -LiteralPath $base) { Remove-Item -LiteralPath $base -Recurse -Force }
New-Item -ItemType Directory -Force -Path $payload, $outDir | Out-Null

# Exercita as linhas reais do instalador com PlayerCaps e PlayerId exclusivos de QA.
$linhas = Get-Content -LiteralPath $assocReal | Where-Object {
    $_.StartsWith('Root: HKA; Subkey: "{#PlayerCaps}\FileAssociations";') -or
    $_ -match '^Root: HKA; Subkey: "Software\\Classes\\\.[a-z0-9]+\\OpenWithProgids"; ValueType: string;'
}
if ($linhas.Count -ne 2 * $extensoes.Count) { throw 'Pares de associações incompletos' }
Set-Content -LiteralPath $assocQa -Value $linhas -Encoding ASCII

# Snapshot de UserChoice e OpenWithProgids existentes ANTES do ensaio
function Get-UserChoiceSnapshot($exts) {
    $snap = @{}
    foreach ($ext in $exts) {
        $key = "HKCU:\Software\Microsoft\Windows\CurrentVersion\Explorer\FileExts\$ext\UserChoice"
        if (Test-Path -LiteralPath $key) {
            $props = Get-ItemProperty -LiteralPath $key -ErrorAction SilentlyContinue
            $snap[$ext] = "$($props.ProgId)|$($props.Hash)"
        } else {
            $snap[$ext] = '<ausente>'
        }
    }
    return $snap
}

function Get-OpenWithSnapshot($exts) {
    $snap = @{}
    foreach ($ext in $exts) {
        $key = "HKCU:\Software\Classes\$ext\OpenWithProgids"
        if (Test-Path -LiteralPath $key) {
            $item = Get-Item -LiteralPath $key
            $snap[$ext] = @($item.GetValueNames() | Sort-Object)
        } else {
            $snap[$ext] = @()
        }
    }
    return $snap
}

$userChoiceAntes = Get-UserChoiceSnapshot $extensoes
$openWithAntes = Get-OpenWithSnapshot $extensoes

function Build-QaInstaller([string]$versao) {
    Set-Content -LiteralPath (Join-Path $payload 'versao.txt') -Value $versao -Encoding UTF8
    # Placeholder não executável de zero risco (nunca é invocado)
    [System.IO.File]::WriteAllBytes((Join-Path $payload 'SmellsLikeTechConverterQA.exe'), [byte[]]@(0x4D, 0x5A, 0x00, 0x00))
    $iss = Join-Path $PSScriptRoot 'PlayerQA.iss'
    & $IsccPath "/Q" "/DAppVersion=$versao" "/DPayloadDir=$payload" "/DOutputDirPath=$outDir" "/DAssociationsFile=$assocQa" $iss
    if ($LASTEXITCODE -ne 0) { throw "Falha ao compilar instalador QA $versao (código $LASTEXITCODE)" }
    return (Join-Path $outDir "SLTPlayerQASetup-$versao.exe")
}

function Assert-Registered([string]$versaoEsperada) {
    $ver = (Get-Content -LiteralPath (Join-Path $installDir 'versao.txt') -Raw).Trim()
    if ($ver -ne $versaoEsperada) { throw "Versão instalada divergente: $ver != $versaoEsperada" }

    $regApp = (Get-ItemProperty -LiteralPath 'HKCU:\Software\RegisteredApplications' -Name 'SmellsLikeTechConverterQA').SmellsLikeTechConverterQA
    if ($regApp -ne 'Software\SmellsLikeTechConverterQA\PlayerCapabilities') { throw "RegisteredApplications inesperado: $regApp" }

    $cmd = (Get-ItemProperty -LiteralPath 'HKCU:\Software\Classes\SLTConverter.Player.QA\shell\open\command').'(default)'
    $esperadoCmd = "`"$installDir\SmellsLikeTechConverterQA.exe`" --player --open `"%1`""
    if ($cmd -ne $esperadoCmd) { throw "Comando do ProgID divergente: $cmd != $esperadoCmd" }

    $fileAssocKey = 'HKCU:\Software\SmellsLikeTechConverterQA\PlayerCapabilities\FileAssociations'
    $fileAssocs = Get-ItemProperty -LiteralPath $fileAssocKey
    foreach ($tipo in 'Audio', 'Video', 'Image', 'Document') {
        $id = "SLTConverter.Player.QA.$tipo"
        $cmdTipo = (Get-ItemProperty -LiteralPath "HKCU:\Software\Classes\$id\shell\open\command").'(default)'
        if ($cmdTipo -ne $esperadoCmd) { throw "Comando do ProgID $id divergente: $cmdTipo" }
        $icone = (Get-ItemProperty -LiteralPath "HKCU:\Software\Classes\$id\DefaultIcon").'(default)'
        if ($icone -ne "$installDir\Assets\player-$($tipo.ToLowerInvariant()).ico") { throw "Ícone do ProgID $id divergente: $icone" }
    }
    foreach ($ext in $extensoes) {
        $id = "SLTConverter.Player.QA.$($tipos[$ext])"
        if ($fileAssocs.$ext -ne $id) { throw "FileAssociations ausente para $ext" }
        $ow = Get-Item -LiteralPath "HKCU:\Software\Classes\$ext\OpenWithProgids"
        if ($ow.GetValueNames() -notcontains $id) { throw "OpenWithProgids ausente para $ext" }
    }
}

function Assert-UserChoiceIntact($antes, $depois, [string]$etapa) {
    foreach ($ext in $extensoes) {
        if ($antes[$ext] -ne $depois[$ext]) {
            throw "UserChoice alterado na etapa '$etapa' para $ext ($($antes[$ext]) -> $($depois[$ext]))"
        }
    }
}

$instalado = $false
try {
    # 1. Instalação limpa (1.0.0)
    $setup1 = Build-QaInstaller '1.0.0'
    $p1 = Start-Process -FilePath $setup1 -ArgumentList @('/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART','/CURRENTUSER',"/DIR=$installDir","/LOG=$base\install-1.0.0.log") -WindowStyle Hidden -Wait -PassThru
    if ($p1.ExitCode -ne 0) { throw "Instalação silenciosa 1.0.0 falhou: $($p1.ExitCode)" }
    $instalado = $true
    Assert-Registered '1.0.0'
    Assert-UserChoiceIntact $userChoiceAntes (Get-UserChoiceSnapshot $extensoes) 'install-1.0.0'
    Write-Output "PASS: Instalação limpa 1.0.0 verificada ($($extensoes.Count) extensões, UserChoice intacto)."

    # 2. Atualização idempotente (1.0.1)
    $setup2 = Build-QaInstaller '1.0.1'
    $p2 = Start-Process -FilePath $setup2 -ArgumentList @('/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART','/CURRENTUSER',"/DIR=$installDir","/LOG=$base\update-1.0.1.log") -WindowStyle Hidden -Wait -PassThru
    if ($p2.ExitCode -ne 0) { throw "Atualização silenciosa 1.0.1 falhou: $($p2.ExitCode)" }
    Assert-Registered '1.0.1'
    Assert-UserChoiceIntact $userChoiceAntes (Get-UserChoiceSnapshot $extensoes) 'update-1.0.1'
    Write-Output "PASS: Atualização 1.0.1 idempotente verificada (UserChoice intacto)."

    # 3. Desinstalação silenciosa
    $unins = Join-Path $installDir 'unins000.exe'
    if (!(Test-Path -LiteralPath $unins)) { throw "Desinstalador ausente: $unins" }
    $p3 = Start-Process -FilePath $unins -ArgumentList @('/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART',"/LOG=$base\uninstall.log") -WindowStyle Hidden -Wait -PassThru
    if ($p3.ExitCode -ne 0) { throw "Desinstalação silenciosa falhou: $($p3.ExitCode)" }
    Start-Sleep -Seconds 2
    $instalado = $false

    # 4. Conferir remoção limpa apenas das entradas de QA
    if (Test-Path -LiteralPath 'HKCU:\Software\SmellsLikeTechConverterQA\PlayerCapabilities') {
        throw 'PlayerCapabilities de QA não foi removido'
    }
    if (Test-Path -LiteralPath 'HKCU:\Software\Classes\SLTConverter.Player.QA') {
        throw 'ProgID de QA não foi removido'
    }
    $regAppDepois = (Get-ItemProperty -LiteralPath 'HKCU:\Software\RegisteredApplications' -Name 'SmellsLikeTechConverterQA' -ErrorAction SilentlyContinue)
    if ($null -ne $regAppDepois) { throw 'RegisteredApplications de QA não foi removido' }

    $openWithDepois = Get-OpenWithSnapshot $extensoes
    foreach ($ext in $extensoes) {
        if (@($openWithDepois[$ext] | Where-Object { $_ -like 'SLTConverter.Player.QA*' }).Count -gt 0) {
            throw "OpenWithProgids de QA sobrou em $ext"
        }
        foreach ($pre in $openWithAntes[$ext]) {
            if ($openWithDepois[$ext] -notcontains $pre) {
                throw "Desinstalação removeu entrada pré-existente '$pre' em $ext"
            }
        }
    }
    Assert-UserChoiceIntact $userChoiceAntes (Get-UserChoiceSnapshot $extensoes) 'uninstall'
    Write-Output "PASS: Desinstalação removeu somente entradas próprias de QA; entradas pré-existentes e UserChoice 100% intactos."
} finally {
    if ($instalado) {
        $unins = Join-Path $installDir 'unins000.exe'
        if (Test-Path -LiteralPath $unins) {
            Start-Process -FilePath $unins -ArgumentList @('/VERYSILENT','/SUPPRESSMSGBOXES','/NORESTART') -WindowStyle Hidden -Wait | Out-Null
        }
    }
}
