[CmdletBinding()]
param(
    [ValidatePattern('^\d+\.\d+\.\d+$')][string]$Version = '0.1.3',
    [string]$Model,
    [string]$SpecialistFolder,
    [string]$DualityFolder,
    [string]$NativeDll,
    [switch]$UsePublishedPayload,
    [switch]$QaCopy
)

$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$rockRoot = Join-Path $repo 'outputs/rock-precision'
$dist = Join-Path $rockRoot 'prototipo-windows'
$manifest = (Get-Content -Raw (Join-Path $repo 'packages/converter-core/musica-catalogo/roformer-rock-precision.json') | ConvertFrom-Json).variants.windows
$specialists = Get-Content -Raw (Join-Path $repo 'desktop/src/SmellsLikeTech.Converter.Engine.Music/Models/rock-specialists.json') | ConvertFrom-Json
$duality = Get-Content -Raw (Join-Path $repo 'desktop/src/SmellsLikeTech.Converter.Engine.Music/Models/rock-duality.json') | ConvertFrom-Json
if (!$Model) { $Model = Join-Path $rockRoot $manifest.file }
if (!$SpecialistFolder) { $SpecialistFolder = Join-Path $dist 'especialistas-0.1.2' }
if (!$DualityFolder) { $DualityFolder = Join-Path $dist "vozes-guitarras-$Version" }
if (!$NativeDll) { $NativeDll = Join-Path $repo 'build/nativo/rock-precision-x64/Release/slt_native.dll' }
$Model = (Get-Item -LiteralPath $Model).FullName
$NativeDll = (Get-Item -LiteralPath $NativeDll).FullName
if ((Split-Path -Leaf $Model) -cne $manifest.file -or (Get-Item -LiteralPath $Model).Length -ne $manifest.bytes -or
    (Get-FileHash -LiteralPath $Model -Algorithm SHA256).Hash -ne $manifest.sha256) {
    throw 'O ONNX precisa corresponder ao nome, tamanho e SHA-256 do manifesto FP32.'
}
foreach ($specialist in @($specialists.drums, $specialists.vocals)) {
    $file = Get-Item -LiteralPath (Join-Path $SpecialistFolder $specialist.file)
    if ($file.Length -ne $specialist.bytes -or (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash -ne $specialist.sha256) {
        throw "O ONNX de $($specialist.id) não confere com o manifesto."
    }
}
$drumModel = (Get-Item -LiteralPath (Join-Path $SpecialistFolder $specialists.drums.file)).FullName
$vocalModel = (Get-Item -LiteralPath (Join-Path $SpecialistFolder $specialists.vocals.file)).FullName
$dualityFiles = foreach ($item in $duality.files) {
    $file = Get-Item -LiteralPath (Join-Path $DualityFolder $item.name)
    if ($file.Length -ne $item.bytes -or (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash -ne $item.sha256) {
        throw "O arquivo $($item.name) do Duality não confere com o manifesto."
    }
    $file.FullName
}

$compiler = @(
    "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe",
    "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe",
    "$env:ProgramFiles\Inno Setup 6\ISCC.exe"
) | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
if (!$compiler) { throw 'ISCC.exe do Inno Setup 6 não encontrado.' }

$app = Join-Path $dist "app-$Version"
New-Item -ItemType Directory -Force -Path $dist | Out-Null
if (!$UsePublishedPayload) {
    $project = Join-Path $repo 'desktop/src/SmellsLikeTech.Converter.Desktop/SmellsLikeTech.Converter.Desktop.csproj'
    dotnet publish $project -c Release -p:Platform=x64 -p:RockPrecisionStudio=true "-p:SltNativeDll=$NativeDll" "-p:Version=$Version" -o $app
    if ($LASTEXITCODE -ne 0) { throw 'Falha no publish do Estúdio.' }
}
foreach ($file in @('SLTRockPrecisionStudio.exe', 'SLTRockPrecisionStudio.pri', 'slt_native.dll', 'onnxruntime.dll')) {
    if (!(Test-Path -LiteralPath (Join-Path $app $file) -PathType Leaf)) { throw "Payload sem $file" }
}
if (Test-Path -LiteralPath (Join-Path $app 'SmellsLikeTechConverter.exe')) { throw 'Use uma pasta de publish exclusiva do Estúdio.' }

$suffix = if ($QaCopy) { '-QA' } else { '' }
$destination = if ($QaCopy) { (Resolve-Path -LiteralPath $DualityFolder).Path } else { $dist }
$compilerArgs = @("/DAppVersion=$Version", "/DPayloadDir=$app", "/DRockModel=$Model", "/DDrumModel=$drumModel",
    "/DVocalModel=$vocalModel", "/DDualityGraph=$($dualityFiles[0])", "/DDualityWeights=$($dualityFiles[1])", "/O$destination")
if ($QaCopy) { $compilerArgs += '/DQaCopy=1' }
& $compiler @compilerArgs (Join-Path $PSScriptRoot 'SLTRockPrecisionStudio.iss')
if ($LASTEXITCODE -ne 0) { throw 'Falha ao compilar o instalador do Estúdio.' }

$setup = Get-Item -LiteralPath (Join-Path $destination "SLTRockPrecisionStudio-$Version-Setup$suffix.exe")
$sha = (Get-FileHash -LiteralPath $setup.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
"$sha  $($setup.Name)" | Set-Content -LiteralPath (Join-Path $destination "SHA256SUMS-$Version$suffix.txt") -Encoding utf8
Write-Host "$($setup.FullName) ($($setup.Length) bytes)"
