# Backup da instalacao local do axctg3: o banco (pg_dump -Fc, conferido com pg_restore -l)
# E a pasta de arquivos (FileStorage: certificado A1, logo da empresa...), que nao fica no
# banco. Mantem os <Manter> mais recentes em <Destino> e, se <Copia> for informado, copia os
# dois arquivos para la tambem (pendrive/HD externo/pasta sincronizada) - a copia fora da
# maquina e o que salva os dados se o disco dela morrer. Log em <Destino>\backup.log.
#
# Uso manual (como Administrador):
#   powershell -NoProfile -ExecutionPolicy Bypass -File C:\axctg3\backup.ps1 -Copia E:\axctg3-backup
# Agendar todo dia (cria a tarefa "axctg3 backup", roda como SYSTEM mesmo sem ninguem logado):
#   powershell -NoProfile -ExecutionPolicy Bypass -File C:\axctg3\backup.ps1 -Copia E:\axctg3-backup -Agendar 12:30
# Restaurar: docs\INSTALACAO-LOCAL.md, secao "Restaurar um backup".
#
# A senha do banco e lida do XML do servico (C:\axctg3\servico), que so Administradores e
# SYSTEM leem - por isso o backup roda como SYSTEM.
#
# Arquivo so em ASCII de proposito: o PowerShell 5.1 le .ps1 sem BOM como ANSI.

param(
    [string]$Raiz = "C:\axctg3",
    [string]$Destino = "C:\backups\axctg3",
    [string]$Copia = "",
    [int]$Manter = 14,
    [string]$PgBin = "C:\Program Files\PostgreSQL\18\bin",
    [string]$Agendar = ""
)

$ErrorActionPreference = "Stop"

if ($Agendar) {
    $argumentos = "-NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`" -Raiz `"$Raiz`" -Destino `"$Destino`" -Manter $Manter -PgBin `"$PgBin`""
    if ($Copia) { $argumentos += " -Copia `"$Copia`"" }
    $acao = New-ScheduledTaskAction -Execute "powershell.exe" -Argument $argumentos
    $quando = New-ScheduledTaskTrigger -Daily -At $Agendar
    $quem = New-ScheduledTaskPrincipal -UserId "SYSTEM" -LogonType ServiceAccount -RunLevel Highest
    $config = New-ScheduledTaskSettingsSet -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Hours 2)
    Register-ScheduledTask -TaskName "axctg3 backup" -Action $acao -Trigger $quando -Principal $quem `
        -Settings $config -Force | Out-Null
    Write-Output "Tarefa 'axctg3 backup' agendada todo dia as $Agendar (roda como SYSTEM)."
    exit 0
}

$carimbo = Get-Date -Format "yyyyMMdd-HHmmss"
$dump = Join-Path $Destino "axctg3-$carimbo.dump"
$zip = Join-Path $Destino "arquivos-$carimbo.zip"
New-Item -ItemType Directory -Force -Path $Destino | Out-Null
$log = Join-Path $Destino "backup.log"

function Log([string]$msg) {
    $linha = "{0} {1}" -f (Get-Date -Format "yyyy-MM-dd HH:mm:ss"), $msg
    Add-Content -Path $log -Value $linha -Encoding UTF8
    Write-Output $linha
}

function Executar([string]$exe) {
    & $exe @args
    if ($LASTEXITCODE -ne 0) { throw "$(Split-Path -Leaf $exe) falhou (exit $LASTEXITCODE)" }
}

function Podar([string]$pasta, [string]$filtro) {
    $antigos = @(Get-ChildItem $pasta -Filter $filtro | Sort-Object Name -Descending | Select-Object -Skip $Manter)
    $antigos | Remove-Item
    return $antigos.Count
}

try {
    [xml]$servico = Get-Content (Join-Path $Raiz "servico\axctg3-servico.xml")
    $env:PGPASSWORD = ($servico.service.env | Where-Object { $_.name -eq "DB_SENHA" }).value

    Executar (Join-Path $PgBin "pg_dump.exe") -h localhost -U postgres -Fc -f $dump axctg3
    # Le o indice do dump inteiro: pega arquivo truncado/corrompido antes de confiar nele.
    Executar (Join-Path $PgBin "pg_restore.exe") -l $dump | Out-Null
    if ((Get-Item $dump).Length -eq 0) { throw "dump vazio: $dump" }

    $pastaArquivos = Join-Path $Raiz "arquivos"
    $temArquivos = @(Get-ChildItem $pastaArquivos -Recurse -File -ErrorAction SilentlyContinue).Count -gt 0
    if ($temArquivos) { Compress-Archive -Path (Join-Path $pastaArquivos "*") -DestinationPath $zip }

    $removidos = (Podar $Destino "axctg3-*.dump") + (Podar $Destino "arquivos-*.zip")
    $resumo = "{0} ({1:N1} MB){2}" -f (Split-Path -Leaf $dump), ((Get-Item $dump).Length / 1MB),
        $(if ($temArquivos) { " + " + (Split-Path -Leaf $zip) } else { ", sem arquivos" })

    if ($Copia) {
        New-Item -ItemType Directory -Force -Path $Copia | Out-Null
        Copy-Item $dump $Copia -Force
        if ($temArquivos) { Copy-Item $zip $Copia -Force }
        Podar $Copia "axctg3-*.dump" | Out-Null
        Podar $Copia "arquivos-*.zip" | Out-Null
        $resumo += ", copiado para $Copia"
    } else {
        $resumo += ", SEM copia fora da maquina"
    }
    Log ("OK {0}, {1} antigo(s) removido(s)" -f $resumo, $removidos)
    exit 0
}
catch {
    Log "ERRO: $_"
    exit 1
}
