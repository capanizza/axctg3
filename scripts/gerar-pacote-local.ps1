# Gera o pacote de instalacao LOCAL (sem Docker) do axctg3: um .zip com o jar de producao e
# os scripts de deploy\local (instalar, atualizar, backup) mais o roteiro. Para cliente que
# roda o sistema numa maquina Windows propria - roteiro em docs\INSTALACAO-LOCAL.md.
#
# Uso (na raiz do projeto, nesta maquina de desenvolvimento):
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts\gerar-pacote-local.ps1 -Versao 1.2.0
#   -> C:\axctg3-imagens\axctg3-local-1.2.0.zip
#
# O WinSW-x64.exe NAO vai no pacote: baixar uma vez (github.com/winsw/winsw/releases, v2.12.0)
# e por na pasta descompactada antes do instalar.ps1. Para so atualizar, basta o jar.
#
# Arquivo so em ASCII de proposito: o PowerShell 5.1 le .ps1 sem BOM como ANSI.

param(
    [Parameter(Mandatory = $true)][string]$Versao,
    [string]$Destino = "C:\axctg3-imagens"
)

$ErrorActionPreference = "Stop"
$raiz = Split-Path -Parent $PSScriptRoot
$zip = Join-Path $Destino "axctg3-local-$Versao.zip"

function Passo([string]$msg) { Write-Host ""; Write-Host "==> $msg" -ForegroundColor Cyan }

function Executar([string]$exe) {
    & $exe @args
    if ($LASTEXITCODE -ne 0) { throw "$exe $($args -join ' ') falhou (exit $LASTEXITCODE)" }
}

if (Test-Path $zip) { throw "$zip ja existe. Use outra versao (cada entrega = uma versao nova)." }

Push-Location $raiz
try {
    Passo "Compilando o jar de producao"
    Executar ".\gradlew.bat" --no-daemon "-Pvaadin.productionMode=true" "-Pversao=$Versao" clean bootJar

    $jars = @(Get-ChildItem "build\libs\*.jar" | Where-Object { $_.Name -notlike "*-plain.jar" })
    if ($jars.Count -ne 1) { throw "Esperava 1 jar em build\libs, achei $($jars.Count)" }

    Passo "Montando $zip"
    $temp = Join-Path $env:TEMP "axctg3-local-$Versao"
    if (Test-Path $temp) { Remove-Item $temp -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $temp | Out-Null
    Copy-Item $jars[0].FullName $temp
    Copy-Item "deploy\local\*.ps1" $temp
    Copy-Item "docs\INSTALACAO-LOCAL.md" $temp
    New-Item -ItemType Directory -Force -Path $Destino | Out-Null
    Compress-Archive -Path (Join-Path $temp "*") -DestinationPath $zip
    Remove-Item $temp -Recurse -Force

    Passo ("Pronto: {0} ({1:N0} MB) - jar {2}" -f $zip, ((Get-Item $zip).Length / 1MB), $jars[0].Name)
}
finally {
    Pop-Location
}
