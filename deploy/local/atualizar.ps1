# Troca a versao do axctg3 numa instalacao local (servico do Windows). Faz um backup antes,
# guarda o jar atual como axctg3-anterior.jar, poe o novo e espera o app responder.
# Roteiro: docs\INSTALACAO-LOCAL.md, secao "Atualizar a versao".
#
# Uso (PowerShell como Administrador):
#   powershell -NoProfile -ExecutionPolicy Bypass -File C:\axctg3\atualizar.ps1 -Jar D:\axctg3-1.3.0.jar
# Voltar para o jar anterior:
#   powershell -NoProfile -ExecutionPolicy Bypass -File C:\axctg3\atualizar.ps1 -Voltar
#
# Cuidado ao voltar: se a versao nova alterou o banco (changelog novo do Liquibase), o jar
# anterior pode nao subir com ele - ai e restaurar o backup feito antes da atualizacao.
#
# Arquivo so em ASCII de proposito: o PowerShell 5.1 le .ps1 sem BOM como ANSI.

param(
    [string]$Jar = "",
    [switch]$Voltar,
    [string]$Raiz = "C:\axctg3",
    [int]$Porta = 8085
)

$ErrorActionPreference = "Stop"

function Passo([string]$msg) { Write-Host ""; Write-Host "==> $msg" -ForegroundColor Cyan }

function EsperarPorta([int]$porta, [int]$minutos) {
    $limite = (Get-Date).AddMinutes($minutos)
    while ((Get-Date) -lt $limite) {
        $cliente = New-Object System.Net.Sockets.TcpClient
        try { $cliente.Connect("127.0.0.1", $porta); return $true } catch { Start-Sleep -Seconds 5 }
        finally { $cliente.Close() }
    }
    return $false
}

$admin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole(
    [Security.Principal.WindowsBuiltInRole]::Administrator)
if (-not $admin) { throw "Rode este script num PowerShell aberto como Administrador." }

$atual = Join-Path $Raiz "app\axctg3.jar"
$anterior = Join-Path $Raiz "app\axctg3-anterior.jar"
if ($Voltar) {
    if (-not (Test-Path $anterior)) { throw "Nao ha $anterior para voltar." }
} elseif (-not $Jar -or -not (Test-Path $Jar)) {
    throw "Informe o jar novo: -Jar <caminho\axctg3-X.jar> (ou -Voltar)."
}

Passo "Backup antes de mexer"
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Raiz "backup.ps1") -Raiz $Raiz
if ($LASTEXITCODE -ne 0) { throw "O backup falhou - nada foi trocado. Veja C:\backups\axctg3\backup.log" }

Passo "Parando o servico"
Stop-Service -Name "axctg3"

if ($Voltar) {
    Passo "Voltando para o jar anterior"
    $troca = Join-Path $Raiz "app\axctg3-troca.jar"
    Move-Item $atual $troca -Force
    Move-Item $anterior $atual -Force
    Move-Item $troca $anterior -Force
} else {
    Passo "Trocando o jar"
    Copy-Item $atual $anterior -Force
    Copy-Item $Jar $atual -Force
}

Passo "Iniciando (com changelog novo, a subida pode demorar mais)"
Start-Service -Name "axctg3"
if (-not (EsperarPorta $Porta 10)) {
    throw "O app nao respondeu em 10 minutos. Veja $Raiz\logs\axctg3-servico.out.log; para voltar: atualizar.ps1 -Voltar"
}
Passo "Pronto - confira a versao no rodape do menu (http://localhost:$Porta/axctg3)"
