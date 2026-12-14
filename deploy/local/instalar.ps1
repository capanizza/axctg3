# Instala o axctg3 numa maquina Windows do cliente, sem Docker: o app roda como servico do
# Windows (WinSW), ao lado de um PostgreSQL 18 ja instalado pelo instalador oficial.
# Roteiro completo: docs\INSTALACAO-LOCAL.md.
#
# Uso (PowerShell como Administrador, na pasta descompactada do pacote):
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\instalar.ps1
#
# O que faz:
#   1. cria C:\axctg3\{app,arquivos,logs,servico}
#   2. pede a senha do usuario postgres, confere a conexao e cria o banco axctg3 se faltar
#   3. deixa o Postgres ouvindo so a propria maquina (listen_addresses = 'localhost')
#   4. copia o jar para C:\axctg3\app\axctg3.jar
#   5. grava C:\axctg3\servico\axctg3-servico.xml (config do WinSW, com a senha do banco;
#      pasta restrita a Administradores e SYSTEM) e instala o servico "axctg3"
#   6. libera a porta 8085 no firewall (redes privada e de dominio)
#   7. inicia o servico e espera o app responder
#
# Arquivo so em ASCII de proposito: o PowerShell 5.1 le .ps1 sem BOM como ANSI.

param(
    [string]$Raiz = "C:\axctg3",
    [string]$Jar = "",
    [string]$Java = "",
    [string]$PgBin = "C:\Program Files\PostgreSQL\18\bin",
    [string]$PgData = "C:\Program Files\PostgreSQL\18\data",
    [string]$PgServico = "postgresql-x64-18",
    [string]$Memoria = "2g",
    [int]$Porta = 8085
)

$ErrorActionPreference = "Stop"
$aqui = $PSScriptRoot

function Passo([string]$msg) { Write-Host ""; Write-Host "==> $msg" -ForegroundColor Cyan }

function Executar([string]$exe) {
    & $exe @args
    if ($LASTEXITCODE -ne 0) { throw "$exe $($args -join ' ') falhou (exit $LASTEXITCODE)" }
}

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

if (Get-Service -Name "axctg3" -ErrorAction SilentlyContinue) {
    throw "O servico axctg3 ja existe. Para trocar de versao use atualizar.ps1."
}

# ---- pre-requisitos ----
Passo "Conferindo os pre-requisitos"
if (-not $Jar) {
    $jars = @(Get-ChildItem (Join-Path $aqui "axctg3-*.jar") | Where-Object { $_.Name -notlike "*-plain.jar" })
    if ($jars.Count -ne 1) { throw "Esperava 1 axctg3-*.jar ao lado do script, achei $($jars.Count). Informe -Jar." }
    $Jar = $jars[0].FullName
}
$winsw = @(Get-ChildItem (Join-Path $aqui "WinSW*.exe"))
if ($winsw.Count -ne 1) {
    throw "Baixe o WinSW-x64.exe (versao 2.12.0, github.com/winsw/winsw/releases) e coloque ao lado deste script."
}
if (-not $Java) {
    $candidatos = @(Get-ChildItem "C:\Program Files\Eclipse Adoptium\*-21*\bin\java.exe" -ErrorAction SilentlyContinue)
    if ($candidatos.Count -lt 1) { throw "Java 21 (Temurin) nao encontrado em C:\Program Files\Eclipse Adoptium. Informe -Java." }
    $Java = ($candidatos | Sort-Object FullName -Descending)[0].FullName
}
$psql = Join-Path $PgBin "psql.exe"
if (-not (Test-Path $psql)) { throw "psql.exe nao encontrado em $PgBin. Informe -PgBin." }
if (-not (Get-Service -Name $PgServico -ErrorAction SilentlyContinue)) { throw "Servico $PgServico nao existe. Informe -PgServico." }
Write-Host "  jar:   $Jar"
Write-Host "  java:  $Java"
Write-Host "  winsw: $($winsw[0].FullName)"

# ---- banco ----
Passo "Conferindo o PostgreSQL"
$seguro = Read-Host "Senha do usuario postgres (a definida na instalacao do PostgreSQL)" -AsSecureString
$senha = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($seguro))
$env:PGPASSWORD = $senha
$existe = & $psql -h localhost -U postgres -d postgres -tAc "select 1 from pg_database where datname = 'axctg3'"
if ($LASTEXITCODE -ne 0) { throw "Nao conectou no PostgreSQL com essa senha." }
if ("$existe".Trim() -ne "1") {
    Executar $psql -h localhost -U postgres -d postgres -c "create database axctg3 encoding 'UTF8' template template0"
    Write-Host "  banco axctg3 criado"
} else {
    Write-Host "  banco axctg3 ja existe (sera usado como esta)"
}

$conf = Join-Path $PgData "postgresql.conf"
if (Test-Path $conf) {
    $texto = [IO.File]::ReadAllText($conf)
    $novo = [Text.RegularExpressions.Regex]::Replace($texto, "(?m)^\s*#?\s*listen_addresses\s*=.*$",
        "listen_addresses = 'localhost'`t`t# axctg3: so esta maquina (ver docs\INSTALACAO-LOCAL.md)")
    if ($novo -ne $texto) {
        Copy-Item $conf "$conf.antes-axctg3" -Force
        [IO.File]::WriteAllText($conf, $novo, (New-Object Text.UTF8Encoding($false)))
        Restart-Service -Name $PgServico
        Write-Host "  PostgreSQL agora ouve so localhost (copia do original: postgresql.conf.antes-axctg3)"
    }
} else {
    Write-Warning "postgresql.conf nao encontrado em $PgData - confira listen_addresses a mao."
}

# ---- pastas e jar ----
Passo "Criando as pastas em $Raiz"
foreach ($p in "app", "arquivos", "logs", "servico") { New-Item -ItemType Directory -Force -Path (Join-Path $Raiz $p) | Out-Null }
Copy-Item $Jar (Join-Path $Raiz "app\axctg3.jar") -Force
Copy-Item $winsw[0].FullName (Join-Path $Raiz "servico\axctg3-servico.exe") -Force
foreach ($s in "atualizar.ps1", "backup.ps1") {
    if (Test-Path (Join-Path $aqui $s)) { Copy-Item (Join-Path $aqui $s) (Join-Path $Raiz $s) -Force }
}

# ---- servico ----
Passo "Gravando a configuracao do servico"
$e = { param($v) [Security.SecurityElement]::Escape($v) }
$appJar = Join-Path $Raiz "app\axctg3.jar"
$xml = @"
<!-- Servico do axctg3 (WinSW). Gerado por instalar.ps1 - contem a senha do banco. -->
<service>
  <id>axctg3</id>
  <name>axctg3</name>
  <description>Sistema axctg3 (Axial Software) - http://localhost:$Porta/axctg3</description>
  <executable>$(& $e $Java)</executable>
  <arguments>-Xms512m -Xmx$Memoria -Duser.language=pt -Duser.country=BR -Duser.timezone=America/Sao_Paulo -jar "$(& $e $appJar)"</arguments>
  <workingdirectory>$(& $e (Join-Path $Raiz "app"))</workingdirectory>
  <env name="SPRING_PROFILES_ACTIVE" value="prod"/>
  <env name="DB_URL" value="jdbc:postgresql://localhost:5432/axctg3"/>
  <env name="DB_USUARIO" value="postgres"/>
  <env name="DB_SENHA" value="$(& $e $senha)"/>
  <env name="JMIX_CORE_WORKDIR" value="$(& $e (Join-Path $Raiz "arquivos"))"/>
  <depend>$PgServico</depend>
  <startmode>Automatic</startmode>
  <onfailure action="restart" delay="30 sec"/>
  <resetfailure>1 hour</resetfailure>
  <stoptimeout>60 sec</stoptimeout>
  <logpath>$(& $e (Join-Path $Raiz "logs"))</logpath>
  <log mode="roll-by-size">
    <sizeThreshold>10240</sizeThreshold>
    <keepFiles>10</keepFiles>
  </log>
</service>
"@
$pastaServico = Join-Path $Raiz "servico"
[IO.File]::WriteAllText((Join-Path $pastaServico "axctg3-servico.xml"), $xml, (New-Object Text.UTF8Encoding($false)))
# So Administradores (S-1-5-32-544) e SYSTEM (S-1-5-18): o XML tem a senha do banco.
# SIDs em vez de nomes porque o Windows em portugues chama o grupo de "Administradores".
Executar icacls $pastaServico /inheritance:r /grant:r "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F" | Out-Null

Passo "Instalando o servico axctg3"
Executar (Join-Path $pastaServico "axctg3-servico.exe") install

Passo "Liberando a porta $Porta no firewall"
if (-not (Get-NetFirewallRule -DisplayName "axctg3 (porta $Porta)" -ErrorAction SilentlyContinue)) {
    New-NetFirewallRule -DisplayName "axctg3 (porta $Porta)" -Direction Inbound -Protocol TCP -LocalPort $Porta `
        -Action Allow -Profile Private, Domain | Out-Null
}
$publicas = @(Get-NetConnectionProfile | Where-Object { $_.NetworkCategory -eq "Public" })
if ($publicas.Count -gt 0) {
    Write-Warning (("A rede '{0}' esta como Publica: os outros computadores nao vao enxergar o axctg3. " +
        "Mude para Privada em Configuracoes > Rede e Internet.") -f $publicas[0].Name)
}

Passo "Iniciando (a primeira subida cria as tabelas e pode levar alguns minutos)"
Start-Service -Name "axctg3"
if (-not (EsperarPorta $Porta 10)) {
    throw "O app nao respondeu em 10 minutos. Veja o log em $Raiz\logs\axctg3-servico.out.log"
}
$ips = @(Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.IPAddress -notlike "127.*" -and $_.IPAddress -notlike "169.254.*" } |
    Select-Object -ExpandProperty IPAddress)
Passo "Pronto"
Write-Host "  Nesta maquina:   http://localhost:$Porta/axctg3"
foreach ($ip in $ips) { Write-Host "  Na rede:         http://${ip}:$Porta/axctg3" }
Write-Host "  Primeiro acesso: admin / admin - TROQUE A SENHA em seguida."
Write-Host "  Agende o backup: veja a secao 'Backup' em docs\INSTALACAO-LOCAL.md"
