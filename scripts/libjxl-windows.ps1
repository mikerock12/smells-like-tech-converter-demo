# Ferramentas oficiais da libjxl para o Windows e o plugin (cjxl, djxl, jxlinfo), com versão e
# SHA-256 fixos. Elas fazem o que o Magick.NET não faz: JPEG reversível (JPEG → JXL → o mesmo
# JPEG, byte a byte) e JXL animado de/para GIF e APNG. Licença BSD-3-Clause (vai junto).
#
#   pwsh scripts/libjxl-windows.ps1            baixa (se faltar), confere e extrai
#   pwsh scripts/libjxl-windows.ps1 -Conferir  só confere o que já está em build/nativo/libjxl
param([switch]$Conferir)
$ErrorActionPreference = 'Stop'

$Versao = 'v0.13.0'
$Arquivo = 'jxl-x64-windows-static.zip'
$Url = "https://github.com/libjxl/libjxl/releases/download/$Versao/$Arquivo"
$Sha256 = 'e394519c05ea9e5b83947f89b40afbf1ea7c631a608406c5de945a4c5bdcdcb7'
$Raiz = Join-Path $PSScriptRoot '..\build\nativo\libjxl' | Resolve-Path -ErrorAction SilentlyContinue
if (-not $Raiz) { $Raiz = New-Item -ItemType Directory -Force (Join-Path $PSScriptRoot '..\build\nativo\libjxl') }
$Zip = Join-Path $Raiz "$Versao-$Arquivo"
$Destino = Join-Path $Raiz $Versao

if (-not (Test-Path $Zip)) {
  if ($Conferir) { throw "Falta $Zip. Rode sem -Conferir para baixar." }
  Write-Host "Baixando $Url"
  Invoke-WebRequest -Uri $Url -OutFile $Zip -UseBasicParsing
}
$hash = (Get-FileHash $Zip -Algorithm SHA256).Hash.ToLowerInvariant()
if ($Sha256 -ne 'PREENCHER' -and $hash -ne $Sha256) { Remove-Item $Zip; throw "SHA-256 do $Arquivo não confere: $hash" }
Write-Host "SHA-256 $hash"

if (-not (Test-Path (Join-Path $Destino 'cjxl.exe'))) {
  $tmp = Join-Path $Raiz 'extraindo'
  Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
  Expand-Archive $Zip $tmp
  New-Item -ItemType Directory -Force $Destino | Out-Null
  foreach ($nome in 'cjxl.exe', 'djxl.exe', 'jxlinfo.exe') {
    $achado = Get-ChildItem $tmp -Recurse -Filter $nome | Select-Object -First 1
    if (-not $achado) { throw "O pacote não tem $nome." }
    Copy-Item $achado.FullName (Join-Path $Destino $nome)
  }
  # As licenças da libjxl e das bibliotecas que ela embute (vão no instalador).
  $licencas = Get-ChildItem $tmp -Recurse -Directory -Filter 'licenses' | Select-Object -First 1
  if (-not $licencas) { throw "O pacote não tem as licenças." }
  Copy-Item $licencas.FullName (Join-Path $Destino 'licencas') -Recurse -Force
  Remove-Item $tmp -Recurse -Force
}
& (Join-Path $Destino 'cjxl.exe') --version | Select-Object -First 1
