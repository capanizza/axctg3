# Instalação local do axctg3 (Windows, sem Docker) — e a virada da GB em 2027

Roteiro para rodar o axctg3 numa máquina Windows do próprio cliente, acessado pelos
computadores da mesma rede. Primeiro caso: **G. B. Produtos de Metal (GB)**, que sai do
legado e passa a emitir NF-e pelo axctg3 em **01/01/2027**, já como CRT 2 (Simples, excesso
de sublimite). Decidido em 2026-12-14.

| | |
|---|---|
| Máquina | Windows 11, 16 GB, IP fixo na rede do cliente; **também usada como estação** |
| Banco | PostgreSQL 18 (instalador oficial), serviço `postgresql-x64-18`, só `localhost` |
| App | o mesmo jar da nuvem, como serviço do Windows `axctg3` (WinSW), porta 8085 |
| Endereço | `http://<ip-da-maquina>:8085/axctg3` |
| Arquivos | `C:\axctg3\app` (jar), `C:\axctg3\arquivos` (certificado A1, logo), `C:\axctg3\logs`, `C:\axctg3\servico` (config com a senha do banco) |
| Backup | `C:\backups\axctg3` + cópia fora da máquina, todo dia |

Por que sem Docker: o Docker Desktop só sobe depois que alguém entra no Windows — depois de
uma queda de luz o sistema ficaria fora do ar até alguém logar. Como serviços, banco e app
sobem com a máquina, mesmo na tela de login, e continuam no ar se o usuário trocar de conta
ou sair.

Como a máquina também é estação: **desligar ou reiniciar derruba todo mundo** — combinar com
quem usa. O Java fica limitado a 2 GB (`-Xmx2g`), o que sobra bastante para o uso normal.

---

## 1. Na máquina de desenvolvimento: gerar o pacote

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\gerar-pacote-local.ps1 -Versao 1.2.2
```

Gera `C:\axctg3-imagens\axctg3-local-1.2.2.zip` com o jar de produção, `instalar.ps1`,
`atualizar.ps1`, `backup.ps1` e este roteiro. A versão aparece no rodapé do menu do app —
é assim que se confere qual versão a máquina está rodando.

Baixe também, uma vez, o **WinSW 2.12.0** (`WinSW-x64.exe`) em
<https://github.com/winsw/winsw/releases/tag/v2.12.0>. Leve tudo num pendrive, na pasta
`axctg3` (abaixo).

### O que levar para a instalação

1. O pacote `C:\axctg3-imagens\axctg3-local-1.2.2.zip` (127 MB; jar carimbado 1.2.2, tag
   `v1.2.2` no git).
2. O `WinSW-x64.exe` 2.12.0 — não vai dentro do pacote.
3. Os instaladores do **Java 21 (Temurin)** e do **PostgreSQL 18** (seção 3), se a máquina
   não tiver internet boa.
4. Este guia impresso (`docs\INSTALACAO-LOCAL.pdf`); dentro do zip vai só o texto.
5. As tabelas da seção 5 (municípios, NCM, IBPT vigente), em `axctg3\tabelas` no pendrive.
6. O `dist` do Axial, se o exportador for rodar na própria máquina do cliente (seção 8,
   opção A).
7. O certificado A1 da GB (arquivo `.pfx` + senha), para o cadastro da empresa (seção 5).

### O pendrive

Pendrive comum, formatado em **exFAT** (o FAT32 não aceita arquivo acima de 4 GB) e sem
nada de boot — um pendrive de instalação do Windows esquecido na porta faz a máquina iniciar
pela instalação. Na raiz, só a pasta `axctg3`:

| Pasta no pendrive | Conteúdo |
|---|---|
| `axctg3\` | `OpenJDK21U-jdk_x64_windows_hotspot_21.0.13.1_2.msi` (Java 21), `postgresql-18.7-4-windows-x64.exe` |
| `axctg3\app\` | o pacote `axctg3-local-1.2.2.zip` **já descompactado** ao lado dele (`axctg3-1.2.2.jar`, `instalar.ps1`, `atualizar.ps1`, `backup.ps1`) **e** o `WinSW-x64.exe` — é esta pasta que vai para o C: na seção 4 |
| `axctg3\tabelas\` | municípios (xlsx do Portal da NF-e), NCM (JSON do Siscomex) e IBPT de SP (CSV vigente) — seção 5 |
| `axctg3\docs\` | este roteiro (`INSTALACAO-LOCAL.pdf`/`.html`) e os demais guias |
| `axctg3\deploy\` | cópia dos scripts de `deploy\` do projeto (reserva) |
| `axctg3\certificado\` | o `.pfx` da GB — **apague do pendrive** depois do cadastro da empresa |

A letra do pendrive muda de máquina para máquina (D:, E:, ...); confira no Explorador de
Arquivos. O `INSTALACAO-LOCAL.md` de dentro do zip pode estar mais velho que este roteiro —
vale o PDF de `axctg3\docs`.

### Ensaio num notebook (Windows 10, 8 GB)

Antes do cliente, dá para fazer a instalação inteira num notebook de casa, seguindo o mesmo
roteiro. Diferenças:

- **8 GB bastam:** o Java fica limitado a 2 GB e o PostgreSQL usa pouco.
- **Caminhos do Windows 10** (seção 2): Energia = Configurações > Sistema > **Energia e
  suspensão**; Horário ativo = Configurações > **Atualização e Segurança** > Windows Update >
  Alterar horário ativo; Rede privada = Configurações > Rede e Internet > **Status** >
  Propriedades (da conexão) > Privada.
- **Importação** (seção 8): o legado e o Axial ficam no PC de desenvolvimento, então use a
  **opção B**, abrindo o PostgreSQL do notebook só para o IP do PC.
- **Só Homologação:** no notebook, nunca troque o ambiente da empresa para Produção — uma nota
  autorizada ali consumiria número real da GB.
- **Para desfazer o ensaio** ou reinstalar do zero: "Desinstalar tudo", logo abaixo.

### Desinstalar tudo

Para desfazer um ensaio ou refazer a instalação limpa. **Apaga o banco** (cadastros, notas,
títulos) e os backups desta máquina — numa máquina em produção, só com um backup guardado
**fora** dela. PowerShell como Administrador:

1. Serviço, tarefa de backup e regras de firewall:

   ```powershell
   Stop-Service axctg3 -ErrorAction SilentlyContinue
   $winsw = "C:\axctg3\servico\axctg3-servico.exe"
   if (Test-Path $winsw) { & $winsw uninstall }
   Unregister-ScheduledTask -TaskName "axctg3 backup" -Confirm:$false -ErrorAction SilentlyContinue
   Remove-NetFirewallRule -DisplayName "axctg3 (porta 8085)", "axctg3 importacao (temporario)" `
       -ErrorAction SilentlyContinue
   ```

2. Desinstale o **PostgreSQL 18** em Configurações > Aplicativos (o Java pode ficar).
3. Apague as pastas — **inclusive a do PostgreSQL**: o desinstalador deixa
   `C:\Program Files\PostgreSQL\18\data`, e um PostgreSQL instalado depois **reaproveita** essa
   pasta, com a senha, o `postgresql.conf` e o `pg_hba.conf` antigos:

   ```powershell
   Remove-Item "C:\Program Files\PostgreSQL\18" -Recurse -Force -ErrorAction SilentlyContinue
   Remove-Item C:\axctg3, C:\backups\axctg3, C:\instalacao -Recurse -Force -ErrorAction SilentlyContinue
   ```

Depois, para reinstalar, siga a partir da seção 2.

## 2. Na máquina do cliente: preparar o Windows

1. **Energia:** Configurações > Sistema > Energia — *Suspender* e *Desligar a tela* não
   importam, mas a máquina **nunca pode suspender/hibernar** ("Nunca" com o cabo ligado).
2. **Windows Update:** Configurações > Windows Update > Opções avançadas > **Horário ativo**
   cobrindo o expediente, para não reiniciar sozinho em horário de trabalho.
3. **Rede privada:** Configurações > Rede e Internet > (a conexão) > **Rede privada**. Em rede
   pública o firewall bloqueia o acesso dos outros computadores.
4. **Data, hora e fuso:** automáticos, fuso de Brasília (a NF-e usa a hora da máquina).
5. Anote o **IP fixo** (`ipconfig`).

## 3. Instalar Java e PostgreSQL

1. **Java 21:** instalador MSI do Temurin 21 (JRE ou JDK, x64) em <https://adoptium.net>.
   Padrões do instalador servem.
2. **PostgreSQL 18:** instalador oficial (EDB) em <https://www.postgresql.org/download/windows/>.
   - Componentes: *PostgreSQL Server* e *Command Line Tools* (pgAdmin e Stack Builder não
     precisam).
   - Pasta e porta padrão (`C:\Program Files\PostgreSQL\18`, **5432**), locale padrão.
   - **Senha do usuário `postgres`:** crie uma forte e guarde (gerenciador de senhas). Ela vai
     ser pedida pelo `instalar.ps1`.

## 4. Instalar o axctg3

1. Copie a pasta `axctg3\app` do pendrive para `C:\instalacao\axctg3-1.2.2` — ela já tem o
   pacote descompactado e o `WinSW-x64.exe` junto (o `instalar.ps1` só procura o jar e o
   WinSW na própria pasta). Sem o pendrive montado assim: descompacte o zip nessa pasta e
   ponha o `WinSW-x64.exe` junto. Rode do C:, não direto do pendrive.
2. Abra o **PowerShell como Administrador** nessa pasta e rode:

   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File .\instalar.ps1
   ```

   O script pede a senha do `postgres`, cria o banco `axctg3`, deixa o PostgreSQL ouvindo só
   a própria máquina (`listen_addresses = 'localhost'`; o original fica em
   `postgresql.conf.antes-axctg3`), cria `C:\axctg3`, instala o serviço `axctg3`, libera a
   porta 8085 no firewall e espera o app responder — **a primeira subida cria todas as
   tabelas e leva alguns minutos**. No fim mostra os endereços.
3. Num outro computador da rede, abra `http://<ip>:8085/axctg3`. Se não abrir e na própria
   máquina abrir (`http://localhost:8085/axctg3`), é firewall ou rede pública (passo 2.3).

Comandos do dia a dia (PowerShell como Administrador): `Get-Service axctg3`,
`Restart-Service axctg3`. Log: `C:\axctg3\logs\axctg3-servico.out.log`.

O serviço `axctg3` **depende** do `postgresql-x64-18`: parar ou reiniciar o PostgreSQL (inclusive
pelo Gerenciador de Tarefas) para o axctg3 junto e **não o religa**. Depois de mexer no
PostgreSQL, `Start-Service axctg3` — o app leva de 1 a 3 minutos para voltar a responder.

## 5. Primeiro acesso

1. Entre com **admin / admin** e **troque a senha na hora** (o banco novo vem só com esse
   usuário, do grupo 0 — Axial).
2. **Tabelas globais** que o banco novo não traz (já vêm cClassTrib, CST e as alíquotas IBS/CBS
   de 2026). **Antes da empresa:** o endereço dela pede o município. Leve os arquivos no
   pendrive (`axctg3\tabelas`):
   - **Municípios** — Tabelas > Municípios, importar o xlsx do Portal da NF-e ("Diversos" >
     "Tabela de Municípios");
   - **NCM** — Tabelas > Classificações fiscais, importar o JSON do Siscomex (o vigente);
   - **IBPT** — Tabelas > Tabela IBPT, importar o CSV de **SP** baixado no site do IBPT (De Olho
     no Imposto). Confira a vigência nas colunas `vigenciainicio`/`vigenciafim` do CSV: a tabela
     vence a cada poucos meses (a 26.2.B, de outubro, valia só até 31/10/2026);
   - **Alíquotas IBS/CBS de 2027** — Tabelas > Alíquotas IBS/CBS por ano: ano 2027,
     IBS UF 0,05, IBS Mun 0,05 (a CBS não é usada no CRT 2). Sem essa linha a emissão de 2027
     com IBS ligado para com aviso.

   Tipos de logradouro não são mais usados no cadastro de empresa e de parceiro: não precisa
   importar.
3. **Grupo da GB:** em Administração > Grupos, crie o grupo, a primeira empresa e o
   administrador do grupo (mesma tela, salva tudo junto). Depois crie os usuários da GB.
4. **Cadastro da empresa** (aba Emissão NFe e as demais): CNPJ, IE, endereço e município,
   **CRT = 1** (até 31/12 a GB ainda é Simples normal), ambiente **Homologação**,
   certificado A1 (arquivo + senha), espécie/série, modalidade de frete padrão, logo; na aba
   Configuração financeira, **Numeração alternativa de título** marcada — a GB numera as
   duplicatas à parte, não pelo número da nota (as outras empresas usam o número da nota e
   deixam desmarcada). Marque antes de importar os títulos.
   **Clique Salvar** — escolher o arquivo do certificado/logo não grava nada sem salvar.

## 6. Backup — antes de pôr qualquer dado real

O backup leva **o banco e a pasta `C:\axctg3\arquivos`** (o certificado A1 e o logo ficam lá,
não no banco). A cópia fora da máquina é obrigatória: se o disco morrer ou a estação pegar
vírus, é ela que salva.

Escolha o destino da cópia (decisão pendente):

| Destino | Observação |
|---|---|
| HD externo/pendrive sempre ligado (ex.: `E:\axctg3-backup`) | simples; protege de disco morto, não de roubo/incêndio — trocar e levar um embora de vez em quando |
| Pasta do OneDrive/Google Drive (ex.: `C:\Users\<usuario>\OneDrive\axctg3-backup`) | sai do prédio; só sincroniza quando esse usuário está logado |
| Pasta de rede | o backup roda como SYSTEM, que normalmente **não** tem acesso a compartilhamentos — evitar |

Agendar (PowerShell como Administrador), por exemplo às 12:30:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File C:\axctg3\backup.ps1 -Copia E:\axctg3-backup -Agendar 12:30
```

Rodar uma vez na mão para conferir (mesmo comando sem `-Agendar`) e ver a última linha de
`C:\backups\axctg3\backup.log` — tem de ser `OK ... copiado para ...`. Mantém os 14 mais
recentes em cada lugar. **Ninguém é avisado se o backup falhar** (a máquina do cliente não
tem o alerta da máquina de dev): conferir o `backup.log` em toda visita/acesso remoto.

### Restaurar um backup

Ensaiar uma vez, antes da virada, restaurando num banco de teste:

```powershell
$env:PGPASSWORD = "<senha do postgres>"
$bin = "C:\Program Files\PostgreSQL\18\bin"
& "$bin\createdb.exe" -h localhost -U postgres axctg3_teste
& "$bin\pg_restore.exe" -h localhost -U postgres --no-owner -d axctg3_teste C:\backups\axctg3\axctg3-<data>.dump
& "$bin\dropdb.exe" -h localhost -U postgres axctg3_teste      # depois de conferir
```

Para valer: `Stop-Service axctg3`; apagar e recriar o banco `axctg3`
(`dropdb`/`createdb` como acima); `pg_restore` no `axctg3`; descompactar o
`arquivos-<data>.zip` por cima de `C:\axctg3\arquivos`; `Start-Service axctg3`.

## 7. Atualizar a versão

1. Na máquina de dev: `scripts\gerar-pacote-local.ps1 -Versao <nova>` (ou só o jar).
2. Na máquina do cliente, PowerShell como Administrador:

   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File C:\axctg3\atualizar.ps1 -Jar C:\instalacao\axctg3-<nova>.jar
   ```

   Faz backup, para o serviço, guarda o jar atual como `axctg3-anterior.jar`, põe o novo e
   espera responder. Conferir a versão no rodapé do menu.
3. Voltar: `atualizar.ps1 -Voltar`. Se a versão nova mudou o banco (changelog novo), o jar
   anterior pode não subir — aí restaurar o backup feito pela própria atualização (seção 6).

Fazer fora do expediente: durante a troca o sistema fica fora do ar por alguns minutos.

## 8. Importar o legado: abrir o banco temporariamente

O exportador do Axial (`exportacao2`) grava os lotes `IMP_*` direto no Postgres, e o
PostgreSQL desta máquina só aceita conexão dela mesma. Duas saídas:

- **Rodar o Axial nesta própria máquina** (Java 8 + o `dist` do Axial), apontando para
  `jdbc:postgresql://localhost:5432/axctg3` — nada a abrir; ou
- **Abrir só para o micro que roda o Axial, só durante a importação**, com os dois blocos
  abaixo. **Não edite os arquivos à mão:** no ensaio de 15/12, o Bloco de Notas não gravou o
  `postgresql.conf` (fora do modo Administrador, `C:\Program Files` não aceita) e uma edição
  errada impediu o PostgreSQL de subir, derrubando o axctg3 junto.

Os blocos ajustam `postgresql.conf`, `pg_hba.conf` e firewall, e reiniciam PostgreSQL e axctg3:
**o sistema fica fora do ar por 1 a 3 minutos** — combine com quem estiver usando. Cole cada
bloco inteiro num **PowerShell como Administrador** desta máquina.

**Abrir** — antes, troque `192.168.x.y` pelo IP do micro que roda o Axial (`ipconfig` nele):

```powershell
# ABRIR - troque o IP pelo do micro que roda o Axial (ipconfig nele)
$ip = "192.168.x.y"
$d = "C:\Program Files\PostgreSQL\18\data"
$utf8 = New-Object Text.UTF8Encoding($false)
$t = [IO.File]::ReadAllText("$d\postgresql.conf").TrimStart([char]0xFEFF)
$t = $t -replace "(?m)^[ \t]*#?[ \t]*listen_addresses[ \t]*=[^\r\n]*",
    "listen_addresses = '*'  # axctg3: ABERTO para importacao"
[IO.File]::WriteAllText("$d\postgresql.conf", $t, $utf8)
Add-Content "$d\pg_hba.conf" "`r`nhost axctg3 postgres $ip/32 scram-sha-256 # axctg3-importacao"
Remove-NetFirewallRule -DisplayName "axctg3 importacao (temporario)" -EA SilentlyContinue
New-NetFirewallRule -DisplayName "axctg3 importacao (temporario)" `
    -Direction Inbound -Protocol TCP -LocalPort 5432 `
    -RemoteAddress $ip -Profile Any -Action Allow | Out-Null
Stop-Service axctg3
Restart-Service postgresql-x64-18 -Force
Start-Service axctg3
Get-NetTCPConnection -LocalPort 5432 -State Listen | Select-Object LocalAddress
```

A última linha deve mostrar `0.0.0.0` (e `::`). Do micro do Axial, confira a porta com
`Test-NetConnection <ip-desta-máquina> -Port 5432` (`TcpTestSucceeded : True`) e conecte com
`jdbc:postgresql://<ip-desta-máquina>:5432/axctg3`, usuário `postgres`, senha do PostgreSQL
**desta** máquina. No DBeaver, o campo *Database* tem que ser `axctg3` — o `postgres` que ele
sugere não está liberado.

**Fechar** — ao terminar a importação, sem falta:

```powershell
# FECHAR - volta ao normal: so esta maquina acessa o banco
$d = "C:\Program Files\PostgreSQL\18\data"
$utf8 = New-Object Text.UTF8Encoding($false)
$t = [IO.File]::ReadAllText("$d\postgresql.conf").TrimStart([char]0xFEFF)
$t = $t -replace "(?m)^[ \t]*#?[ \t]*listen_addresses[ \t]*=[^\r\n]*",
    "listen_addresses = 'localhost'  # axctg3: so esta maquina"
[IO.File]::WriteAllText("$d\postgresql.conf", $t, $utf8)
$h = Get-Content "$d\pg_hba.conf" |
    Where-Object { $_ -notmatch "axctg3-importacao|^\s*host\s+axctg3\s" }
[IO.File]::WriteAllLines("$d\pg_hba.conf", [string[]]$h, $utf8)
Remove-NetFirewallRule -DisplayName "axctg3 importacao (temporario)" -EA SilentlyContinue
Stop-Service axctg3
Restart-Service postgresql-x64-18 -Force
Start-Service axctg3
Get-NetTCPConnection -LocalPort 5432 -State Listen | Select-Object LocalAddress
```

A última linha deve mostrar só `127.0.0.1` (e `::1`).

| Sintoma no micro do Axial | Causa |
|---|---|
| `TcpTestSucceeded : False` | rede desta máquina como Pública (passo 2.3), IP trocado no bloco, ou o PostgreSQL não subiu (`Get-Service postgresql-x64-18`) |
| `no pg_hba.conf entry for host ...` | o IP no bloco não é o do micro do Axial, ou o banco escolhido não é `axctg3` |
| `password authentication failed` | senha errada: é a do PostgreSQL desta máquina, não a do dev |

Na tela Importação do legado (Administração), cada lote é conferido e depois importado,
gravando na empresa do lote. Ordem que funcionou para a GB no dev em outubro: bancos,
históricos financeiros, parceiros, centros de custo, grupos de produtos, produtos, naturezas,
condições de pagamento, vendedores, transportadoras, mensagens; depois notas de saída,
pedidos e títulos. A GB não tem contabilidade no axctg3 (escritório externo): sem plano de
contas, lançamentos nem históricos contábeis. Reimportar um cadastro cria e atualiza, nunca
apaga — dá para importar agora e reimportar o que mudou na virada.

---

## 9. A virada da GB (dezembro de 2026 → janeiro de 2027)

O que muda em 01/01/2027 (manual do contador em `docs/Manual_Calculo_IBS_2027_NFe_NFSe.pdf`):
a GB passa a **CRT 2**: ICMS fora do DAS (CST da tabela B, ICMS destacado), federais (inclusive
CBS) continuam no DAS, e o **IBS de 0,05% + 0,05%** é calculado por fora, sobre a base sem o
ICMS, e cobrado no boleto (vNFTot). Detalhes do que o sistema faz: `docs/EMISSAO-NFE.md`,
"CRT 2 — excesso de sublimite".

O grupo IBS no XML do CRT 2 ainda **não é exigido nem tem leiaute definido** (NT 2025.002-RTC);
por isso ele fica atrás da caixa **"Informar IBS na NF-e (CRT 2)"** na aba Emissão NFe da
empresa — ligada: o IBS vai na nota e nos títulos; desligada: a nota sai sem o grupo e os
títulos pelo vNF. Troca na hora, sem versão nova.

### Calendário

A GB trabalha até **sexta, 18/12/2026**, entra em férias coletivas e volta **segunda,
04/01/2027**; a instalação na GB é na **terça, 05/01/2027** — a janela sem emissão entre a última
nota no legado e a primeira no axctg3. **Na segunda, 04/01, não se emite nota em lugar nenhum**:
nem no legado (o axctg3 já foi montado com a numeração de 18/12 e ficaria atrás), nem no axctg3
(ainda não instalado na GB).
Tudo é preparado no notebook; no dia 5 o banco já conferido vai para a máquina da GB por
**backup e restauração** (não por nova importação): lá não se depende do Axial nem do legado.

| Quando | O quê | Onde |
|---|---|---|
| até qui 17/12 | instalação limpa, configuração, backup "ponto zero", ensaio da importação, testes em homologação | notebook |
| sex 18/12 | última nota no legado; volta ao ponto zero; importação final | notebook |
| férias | conferência, naturezas e empresa para CRT 2, backup final no pendrive — **sem emitir nada** | notebook |
| seg 04/01 | GB de volta, **sem emitir nota** (nem no legado) | — |
| ter 05/01 | instalação, restauração, Produção, conferência **sem emitir** | máquina da GB |
| qua 06/01 | primeira nota de 2027 | máquina da GB |

**Regra de ouro:** depois da importação final, **nenhuma nota é emitida no notebook**, nem em
homologação. Cada emissão avança a numeração de notas e de duplicatas da GB, e esse banco é o
que vai para produção — a primeira nota real de 2027 sairia com número pulado.

### Até quinta, 17/12 — notebook

- [ ] **Contador confirma** (perguntar já: o escritório também costuma entrar em recesso):
      CST 50 nos retornos (5902/5925/6902/6925), CST da industrialização 5124/5125 (50 ou 51),
      a frase "Estabelecimento impedido de recolher o ICMS/ISS pelo Simples Nacional, nos
      termos do § 1º do art. 20 da LC 123/2006" no rodapé, e se o IBS vai mesmo no boleto já
      em janeiro.
- [ ] Destino da cópia do backup na GB escolhido (seção 6).
- [ ] Instalação limpa (seções 2 a 4) e **configuração** (seção 5): grupo, empresa (com
      certificado A1 e **Numeração alternativa de título**), usuários da GB, tabelas globais e
      as **alíquotas IBS/CBS de 2027**. Ainda sem importar nada do legado.
- [ ] **Backup "ponto zero"** — o banco configurado e vazio de movimento, para onde se volta
      no dia 18 (PowerShell como Administrador):

      ```powershell
      powershell -NoProfile -ExecutionPolicy Bypass -File C:\axctg3\backup.ps1 -Destino C:\backups\axctg3-pontozero
      ```

- [ ] Ensaio da importação com o backup atual do legado (seção 8), conferido na tela.
- [ ] **Teste em homologação como hoje (CRT 1):** emitir 2 ou 3 notas (venda e
      industrialização com retorno), conferir DANFE, título e boleto.
- [ ] **Teste em homologação como CRT 2:** trocar o CRT da empresa para 2, criar uma natureza
      de teste (venda, CST 00, ICMS 18%), emitir com a caixa do IBS **desligada** e depois
      **ligada**; anotar se a SEFAZ aceitou cada uma. Em dezembro valem as alíquotas de 2026
      (0,10 + 0), não as de 2027 — o teste mostra se a SEFAZ aceita o grupo do CRT 2, não os
      valores de janeiro.
- [ ] Usuários da GB treinados na emissão.

### Sexta, 18/12 — último dia no legado e importação final

1. **Parar de emitir no legado.** Depois da última NF-e da GB no AxFat, anotar o **número e a
   série da última NF-e**. A partir daqui, **só o axctg3 emite** — os dois emitindo na mesma
   série geram número repetido (rejeição de duplicidade, ou pior, nota pulada).
2. Trazer o `AXIALGB.FDB` atualizado (depois da última nota) para o micro do Axial.
3. **Voltar o notebook ao ponto zero** — apaga o ensaio e as notas de teste. Restaurar o
   backup do ponto zero com o bloco do fim desta seção, trocando `$pasta` por
   `C:\backups\axctg3-pontozero` e `$data` pelo carimbo dos arquivos de lá. A restauração fica
   ensaiada de quebra.
4. **Importação final** (seção 8: abrir o banco, exportar, importar, **fechar**). A
   importação acerta sozinha as duas numerações:
   - **notas:** `nota_saida_seq_<código da empresa>` fica no número da última NF-e do legado;
   - **duplicatas (títulos a receber):** a GB numera os títulos por uma sequência própria
     (generator `PROXIMADUPLICATA_GEN` do `AXIALGB.FDB`), não pelo número da nota. O exportador
     do Axial mostra no fim "Próxima duplicata no legado: N", e o relatório da importação dos
     títulos diz "o próximo título será 0N" — os dois têm de bater. Vale porque a empresa está
     com a **Numeração alternativa de título** marcada (seção 5).

   Nos títulos a receber, a pagar e diversos, um título com problema (parceiro que não existe,
   baixa sem data, etc.) **não trava mais o lote** (versão 1.2.2): ele fica de fora, e o
   relatório o lista em **NÃO IMPORTADOS** com o motivo. Anote esses títulos: corrija no legado
   e exporte o ano de novo, ou lance à mão no axctg3 se forem poucos e ainda em aberto.

### Férias (19/12 a 04/01) — notebook, sem emitir

1. Conferir na tela: cadastros, notas de dezembro, títulos em aberto, a última nota e a
   próxima duplicata (passo 4 de sexta).
2. **Naturezas** (Fiscal > Naturezas de operação, marcar várias e "Alterar em lote"; a
   seleção vale para a página aberta). Elas vêm do legado com CSOSN e a alíquota de crédito do
   Simples (4%), e com CRT 2 a emissão recusa CSOSN. Conforme o contador; sugestão:
   - vendas (5101, 5118, 5122, 6101, 6118, 6122): CST **00**, alíquota real (18% dentro de
     SP; interestadual pela alíquota do destino — ajustar cada uma);
   - retornos e remessas sem incidência (5901, 5902, 5903, 5915, 5916, 5923, 5925, ...): CST
     **50** ou **41**, alíquota 0, cClassTrib **410999** (sem IBS);
   - industrialização 5124/5125: CST indicado pelo contador; cClassTrib de tributação integral
     (leva IBS, modelo 1B do manual).
3. **Empresa:** CRT = **2** e a caixa do IBS conforme o teste de homologação e o contador.
   O ambiente **continua Homologação** — Produção só na máquina da GB. Salvar.
4. **Backup final no pendrive** (PowerShell como Administrador; confira a letra do pendrive):

   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File C:\axctg3\backup.ps1 -Destino D:\axctg3\backup-gb
   ```

   Confira em `D:\axctg3\backup-gb` o `axctg3-<data>.dump` e o `arquivos-<data>.zip`. Esse
   pendrive leva o certificado A1 da GB: guarde-o bem.

### Terça, 05/01 — máquina da GB

1. Preparar o Windows, instalar Java, PostgreSQL e o axctg3 (seções 2 a 4). O `instalar.ps1`
   cria um banco vazio — ele é substituído no passo seguinte.
2. **Restaurar o backup final** com o bloco abaixo (`$pasta` = `<pendrive>\axctg3\backup-gb`).
   Usuários, senhas, empresa, certificado e tudo o que foi importado vêm junto.
3. Entrar no sistema e conferir a última nota e os títulos. **Empresa:** ambiente =
   **Produção**; conferir CRT 2 e a caixa do IBS. Salvar.
4. **Agendar o backup** com a cópia fora da máquina e rodar uma vez na mão (seção 6).
5. **Não lançar nenhuma nota**, nem de teste, nem em Homologação: **gravar** uma nota de saída
   nova já consome o próximo número da sequência (mesmo sem emitir), e a primeira nota real
   sairia com número pulado. Conferir só a configuração e a próxima duplicata (Administração >
   Sequência, `numerotitulo<código>`).

### Quarta, 06/01 — primeira nota de 2027

1. Lançar a primeira nota real e, **antes de emitir**, usar **Pré-visualizar nota** (Notas de
   saída): confere CST, ICMS destacado e IBS (base sem ICMS, 0,05 + 0,05) sem transmitir.
2. Emitir e conferir no DANFE e no XML: os mesmos valores, vNFTot, a numeração (a seguinte à
   última do legado) e o título/boleto pelo mesmo valor. Consultar a chave no portal da NF-e.
3. Se a SEFAZ rejeitar por causa do grupo IBS: desligar a caixa do IBS e emitir de novo.
   **O legado não serve de plano B** para 2027 — ele não conhece CRT 2 nem IBS.

### Restaurar o backup (ponto zero e dia 05/01)

PowerShell como Administrador. Troque `$pasta`, `$data` (o carimbo `aaaammdd-hhmmss` que está
no nome dos dois arquivos) e a senha. **Apaga o banco atual** e põe o do backup no lugar; o
sistema volta a responder em 1 a 3 minutos.

```powershell
$pasta = "D:\axctg3\backup-gb"      # pasta do backup (no pendrive, confira a letra)
$data  = "20261218-170000"            # o carimbo do nome dos arquivos de backup
$env:PGPASSWORD = "<senha do postgres desta maquina>"
$bin = "C:\Program Files\PostgreSQL\18\bin"
Stop-Service axctg3
& "$bin\dropdb.exe" -h localhost -U postgres axctg3
& "$bin\createdb.exe" -h localhost -U postgres -E UTF8 -T template0 axctg3
& "$bin\pg_restore.exe" -h localhost -U postgres --no-owner -d axctg3 "$pasta\axctg3-$data.dump"
Expand-Archive "$pasta\arquivos-$data.zip" C:\axctg3\arquivos -Force
Start-Service axctg3
```

### Depois

- [ ] Conferir o `backup.log` na primeira semana.
- [ ] Com a GB rodando, **desinstalar tudo do notebook** (seção 1, "Desinstalar tudo") e
      apagar `C:\backups\axctg3-pontozero` — ele guarda uma cópia do banco e do certificado A1.
- [ ] Acompanhar a NT 2025.002-RTC: quando sair o leiaute do CRT 2, ajustar o sistema e a
      caixa do IBS.
