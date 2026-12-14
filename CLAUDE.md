# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

Axctg3 is a Brazilian multi-company accounting application (contabilidade) built on
Jmix 3 / Spring Boot 4 / Vaadin 25, Java 21, Gradle, PostgreSQL + Liquibase.
Pinned in `build.gradle`: `io.jmix` plugin and `bomVersion` `3.1.1`, which brings Spring Boot
4.1.2 and Vaadin 25.3 (`flow-server` 25.3.7; Gradle wrapper 9.8.0 — Studio's 3.1.1 upgrade wrongly set 9.5.1). Hilla/Copilot are excluded from `configurations.implementation`.

`AGENTS.md` and `.junie/guidelines.md` hold the same guidance for other tools. These
three files are kept identical apart from this header — mirror any change to all three.

## Commands

```bash
./gradlew compileJava                 # fast syntax/API check — BLIND to *-view.xml defects
./gradlew clean test                  # Gate 2: boots the Spring/Jmix context + Liquibase, then EXITS
./gradlew test --tests "br.com.axialsoftware.axctg3.user.UserUiTest"                 # one class
./gradlew test --tests "br.com.axialsoftware.axctg3.user.UserUiTest.test_createUser" # one method
./gradlew bootRun                     # http://localhost:8085/axctg3 — admin/admin
```

- Dev DB: PostgreSQL 18 in Docker — `jdbc:postgresql://localhost:5433/axctg3`
  (postgres/root), container `axctg3-postgres` from `docker-compose.yml`, data in the
  **external** volume `axctg3_axctg3_pgdata18` (so `docker compose down -v` can't wipe it; on
  a fresh machine `docker volume create axctg3_axctg3_pgdata18` before the first `up`).
  The image-18 volume mounts at `/var/lib/postgresql`, not `.../data`. Started empty on
  2026-10-08 to receive the legacy import that will become the production DB; the old
  Postgres 16 dev data stays untouched in volume `axctg3_axctg3_pgdata` (not running), with
  its last dump kept outside the rotation in `C:\backups\axctg3-pg16-final`. The cloud
  compose moved to `postgres:18` on 2026-11-12; the test-server one still uses `postgres:16`.
  Port 5433, not 5432, on purpose: the native Windows Postgres (service
  `postgresql-x64-16`, holding the pre-Docker copy of the dev DB) is stopped with
  startup type Manual — but if anyone starts it, it takes 5432, and sharing that port
  would let the app silently connect to the stale copy. 5433 keeps them apart.
  `restart: unless-stopped`, so it comes back on its own once Docker Desktop is up.
  Backup: `scripts/backup-dev-db.ps1` (`pg_dump -Fc` via `docker exec`, checked with
  `pg_restore -l`, keeps the 14 newest in `C:\backups\axctg3`, log in `backup.log` there).
  The volume lives inside the WSL2 VM, not in a Windows folder — those dumps are the only
  copy outside it. Liquibase
  runs on every startup from `br/com/axialsoftware/axctg3/liquibase/changelog.xml`.
- Tests use a file-backed HSQLDB at `.jmix/hsqldb/axctg3_test` (`@ActiveProfiles("test")`).
- Test server (Docker Desktop on a separate Windows 10 box): `docs/SERVIDOR-TESTE.md`.
  `scripts/gerar-imagem.ps1 -Versao X` builds the production jar + `axctg3:X` image + a
  `.tar`; the server runs `deploy/servidor-teste/docker-compose.yml` with profile `prod`
  (`application-prod.properties`: DB from env vars, blank login defaults).
  `-Versao` also stamps the jar (`-Pversao=X` → `build.gradle` `version`, else `0.0.0-dev` — must start with a digit or Studio 3.1 refuses to migrate), which
  the MainView drawer footer shows with the build time (Jmix's own `bootBuildInfo` →
  `BuildProperties`) — so the screen proves which image a server is running.
  `-Plataforma arm64` (for an ARM VM such as Oracle Always Free's Ampere A1) cross-builds
  via Docker Desktop's QEMU straight into `axctg3-X-arm64.tar` (`buildx --output
  type=docker,dest=`), never loaded locally; the tag inside is still `axctg3:X`. Under
  emulation the app takes ~7 min to boot — normal, not a hang.
- Local install at a client, no Docker (first: GB, from 2027): `docs/INSTALACAO-LOCAL.md` —
  PostgreSQL 18 + the same prod jar as a Windows service (WinSW), scripts in `deploy/local/`
  (`instalar`/`atualizar`/`backup`, which saves the DB **and** `C:\axctg3\arquivos`, the
  FileStorage with the A1 certificate), package from `scripts/gerar-pacote-local.ps1 -Versao X`.
- Cloud test VM (Magalu, `br-se1`, x86): https://axctg3.axialsoftware.com.br — runs
  `deploy/nuvem/docker-compose.yml` (same Postgres+app pair plus a Caddy container doing
  HTTPS/Let's Encrypt from `deploy/nuvem/Caddyfile`; app port bound to `127.0.0.1` only,
  `SERVER_FORWARDHEADERSSTRATEGY=native`). Since 2026-11-12 (image 1.1.0) it runs Postgres 18
  on a fresh, empty volume `axctg3_pgdata18` — no longer a copy of dev — published only on the
  VM's `127.0.0.1:5432`, so the Axial exporter reaches it through `ssh -N -L 5434:localhost:5432`
  to write the `IMP_*` legacy-import batches. If SSH or the backup times out, the home IP
  (dynamic) changed: fix the port-22 source rule in the Magalu security group. DNS is the registro.br zone (A record `axctg3`).
  Setup history: `docs/NUVEM-CONVERSA-2026-10-01.md` and `-2026-10-06.md`.
  Daily backup from Windows over SSH: `scripts/backup-nuvem.ps1` (task "axctg3 backup
  nuvem", 12:45, needs the key in the Windows ssh-agent) → `C:\backups\axctg3-nuvem`.
  Both backups are watched by `scripts/verificar-backups.ps1` (task "axctg3 verificar backups",
  20 min after logon and daily 13:15; the backup scripts also call it with `-SemEspera` on
  failure): a last log line `ERRO` or no `OK` in 30 h pops a TopMost window. It is UTF-8
  **with BOM** (accented text; PS 5.1 reads BOM-less .ps1 as ANSI) — keep the BOM if you edit
  it; `-Teste` shows the window without reading the logs. Before that, a month of failures
  (2026-10-08 → 11-12) sat unread in `backup.log`.
- NEVER use `bootRun` as a verification gate — it does not exit and will hang the turn.
  Gate 2 is `clean test`. See below for the cases where starting the app IS the point.

### Starting the app on purpose (render walk, or migrating the dev Postgres)

Two things genuinely require a running app: a Gate-3 render walk, and applying a
changelog to the dev Postgres — `clean test` only ever migrates HSQLDB, so a changeset
scoped `dbms="postgresql"` is never exercised by the test suite.

**There is no actuator on the classpath**, so do not poll `/actuator/health` — it 404s.
Wait on the startup line that `Axctg3Application` logs from its `ApplicationStartedEvent`
listener:

```bash
cmd.exe /c "gradlew.bat --no-daemon bootRun" > /tmp/bootrun.log 2>&1 &
# aguarde:  "Started Axctg3Application in N seconds" / "Application started at http://..."
# ou pare cedo em:  "APPLICATION FAILED TO START" / "BUILD FAILED"
```

Shut it down by matching the main class — matching on `axctg3` alone also hits the
IntelliJ process that has the project open:

```bash
powershell.exe -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { \$_.CommandLine -match 'Axctg3Application' } | ForEach-Object { Stop-Process -Id \$_.ProcessId -Force }"
```

Then confirm port 8085 is free before reporting the app stopped.

To inspect the dev Postgres directly, run `psql` inside the container. `docker` is not
on the PATH of WSL nor of `cmd.exe` — call the Docker Desktop binary by full path:

```bash
"/mnt/c/Program Files/Docker/Docker/resources/bin/docker.exe" exec axctg3-postgres psql -U postgres -d axctg3 -c "select ..."
```

(The native `C:\Program Files\Postgresql\16\bin\psql.exe` also works with `-p 5433`;
quoting it through `cmd.exe /c` fails, so write a small `.bat` under `%TEMP%` and run
that instead.) A booted app proves only that
Liquibase did not throw; query `pg_indexes` / `information_schema.columns` to confirm the
schema actually changed.

### Running the build from a WSL shell

There is **no JDK inside WSL** — Java lives only on the Windows side
(`C:\Program Files\Eclipse Adoptium\jdk-21.0.9.10-hotspot`, with `JAVA_HOME` set in the
Windows environment). A bare `./gradlew` from WSL dies with
`ERROR: JAVA_HOME is not set and no 'java' command could be found in your PATH`.

The project sits at `C:\projetos\jmix\axctg3`, so drive the Windows wrapper instead:

```bash
cmd.exe /c "gradlew.bat --no-daemon clean test"
```

**Do not pipe the result through `tail`/`tr`** — the pipeline's exit status is the last
command's, so a failed build reports exit 0 and reads as green. Redirect, then check:

```bash
cmd.exe /c "gradlew.bat --no-daemon clean test" > /tmp/gradle.log 2>&1; echo "EXIT=$?"
```

Either way, confirm `BUILD SUCCESSFUL` in the output before calling a gate passed.

## Architecture

### Company + period is application state carried on `User`

There is no Jmix multi-tenancy addon here. `User` carries `codEmpresa`, `anoContabil`,
`mesContabil` (and `anoFiscal`/`mesFiscal`), and **every query filters on those columns
by hand**. Entities store a plain `Integer codEmpresa` — not a FK to `Empresa`.

`UtilGeralService` is the single accessor for this context (`getCodEmpresa()`,
`getAnoContabil()`, `getMesContabil()`, `getMascContabil()`, `getNomeEmpresa()`,
`getLogoEmpresa()`, `prepararDatas()`). Go through it — do not read
`CurrentAuthentication` for these values in new code.

`SelecionarEmpresaListView` switches company/period. It writes the **persisted** `User`
row *and* mutates the in-memory principal (so the header updates), then calls
`UI.getCurrent().getPage().reload()`. Follow that pattern if you add another switcher.
That principal is shared by every browser tab of the session, so a switch in one tab would
leave the others showing one company in the header while saving into another. The three
switchers (`SelecionarEmpresa`, `PeriodoContabil`, `PeriodoFiscal`) therefore go through
`view/main/OutrasAbasSupport`: on open it warns, and on confirm it allows the switch only
with a single tab, offering "Fechar as outras abas" (pushes the other UIs to
`/public/aba-encerrada.html`). A new switcher must do the same.

### Grupo (client of Axial) sits above the company

`Grupo` is the tenant level: one per Axial client. `User.codGrupo` and `Empresa.codGrupo`
hold `Grupo.codigo` (plain `Integer`, same style as `codEmpresa`). Group **0 is Axial
itself** and sees every group. The isolation rests on two facts:

- **`Empresa.codigo` is unique across the whole DB** (`IDX_EMPRESA_UNQ`, Postgres partial
  index) and comes from the global Jmix `Sequence` `empresa_codigo`
  (`GrupoService.proximoCodigoEmpresa()`, which skips codes already used — soft-deleted
  ones included). So every table filtered by `codEmpresa` is already per-client; nothing
  else needed a `codGrupo` column.
- **What used to leak was only the choice of company.** `IsolamentoGrupoRole`
  (`@RowLevelRole`, JPQL on `:current_user_codGrupo`) limits `Empresa`, `User`, `Grupo` and
  `sec_RoleAssignmentEntity` to the user's own group; `DatabaseUserRepository.createAuthorities`
  adds it to **every** login in code, so it can't be forgotten or removed from the role
  screen. `UserEventListener` rejects a `User.codEmpresa` pointing to another group's
  company (a group-0 user may select any company — Axial support), and both `UserEventListener`/`EmpresaEventListener` force `codGrupo` to the
  saver's group unless the saver is group 0.

`AdminGrupoRole` is the client-side administrator: users and companies of the own group,
and may only assign the roles in `AdminGrupoRole.PAPEIS_ATRIBUIVEIS` (a predicate in
`IsolamentoGrupoRole` blocks e.g. `system-full-access`). New groups are created only by
Axial in `Grupo.detail`, which saves the group, its first company and its admin (with
`passwordChangeRequired`) in one `SaveContext` via `GrupoService.criarGrupo`. Usernames
stay unique across all groups. "Selected company" is per user (`codigo == User.codEmpresa`)
— the old global `Empresa.selecionada` column was dropped.

### Reports: view action → MenuBean → service → JasperReports

`MenuBean` (`@Component("MenuBean")`) is the entry point for every report. Today every
call site is a **list-view action**, not a menu item — `ContaContabilListView`
(`listarContasContabeis`, `listarBalancete`) and `LancamentoListView`
(`listarLancamentos`, `listarRazao`). `jmix.ui.composite-menu=true` is set, so `menu.xml`
*could* invoke bean methods, but no item currently does; don't assume a report is
reachable from the menu without grepping `menu.xml`.

The pipeline:

1. `UtilGeralService.prepararConfigRel()` loads-or-creates the caller's `ConfigRel` —
   one row per user holding last-used report filters (dates, account ranges, grau).
2. An `InputDialog` (`io.jmix.flowui.Dialogs`) prefilled from `ConfigRel`.
3. On OK: write the values back to `ConfigRel`, save, then call the domain service.
4. The service builds a `List<XxxDto>` and hands it to
   `RelatorioService.emitirRelatorio(...)` as a `JRBeanCollectionDataSource`.

`RelatorioService` resolves templates from the classpath, at `/relatorios/<file>.jasper`,
with the file name passed in full (`"Balancete.jasper"`) — **packaged inside the jar**,
not read off disk at runtime. The Jaspersoft Studio workspace at `<project-root>/relatorios/`
(`.jrxml` sources plus their compiled `.jasper`) stays outside `src/main/resources`;
`build.gradle`'s `processResources` copies just the `*.jasper` files from there into the
jar's classpath root on every build. A template edited in Jaspersoft Studio needs a rebuild
(`compileJava`/`bootRun`/packaging) before the change is picked up — unlike the old on-disk
lookup, there is no live-edit path anymore. The filled report goes to the browser through
the Jmix `Downloader` as `DownloadFormat.PDF` — nothing is written to disk.

`emitirRelatorio` swallows every exception into `log.info(e.getMessage())`, so a missing
template or a bean/field mismatch produces **no error in the UI** — just no download.
When a report "does nothing", read the app log before touching the code.

The `*Dto` classes in `entity/contabil` (`BalanceteDto`, `RazaoDto`, `LancamentoDto`,
`ContaContabilDto`) are non-persistent `@JmixEntity` beans with `@JmixId
@JmixGeneratedValue UUID id`. They serve double duty as Jasper beans and UI-bindable
model.

### Boleto emission: BancoCobrancaHandler → BoletoService → one JasperReports template per bank

A sibling pipeline to the one above, not a variant of it — no `ConfigRel`/`InputDialog`,
because there's no filter to remember: `TituloReceberListView`'s "Emitir boleto" (in the
`cobrancaBancariaDropdownButton` dropdown) acts on whatever rows are multi-selected in the
grid, same selection pattern as `gerarRemessaAction`. **One PDF per título**, as in the
legacy system — boletos are e-mailed by hand, one per customer. With a single row selected,
`BoletoService.emitirBoleto` returns its PDF and the view opens it in a new tab (no
download); with several, `BoletoService.emitirBoletosZip` returns a zip with one
`Boleto <número>.pdf` per título, delivered as a single download (browsers block or prompt
when a page fires many downloads at once). Nothing is kept; re-running "Emitir boleto"
regenerates it. Each título resolves its template as `"boleto" + codGeral + ".jasper"` — a **template
per bank**, not a shared one, because Febraban only standardizes the barcode's outer shape
(banco+moeda+DV+fator de vencimento+valor); the 25-digit "campo livre" inside it and the
printed layout are bank-specific. Requires `TituloReceber.getNumBanco()` (Nosso Número)
already set — either via `RemessaBancoService.gerarRemessa`, or carried over from a legacy
import (see below); `BoletoService` throws `IllegalArgumentException` when it's blank, and
`TituloReceberListView` pre-checks it too for a friendlier dialog.

**`TituloReceber.numBanco` only ever stores the bare 5-digit sequential, never the full
9-digit Nosso Número** (Sicredi format `AABXXXXXD`: ano+byte+sequencial+DV) — confirmed
against the legacy system 2026-09-09. The ano/byte/DV get recomposed from scratch every
time the full number is needed (`SicrediCnab400Handler.nossoNumeroCompleto`), using
`Banco.byteGeracaoNossoNumero` and **the current date** at that moment — not the título's
issue date, not whatever date the remessa was originally sent. So `gerarRemessa` and a
boleto print months apart can legitimately embed a different `ano` for the same título;
that's the legacy behavior being replicated, not a bug. Two consequences fall out of this:
`gerarRemessa` reuses whatever's already in `numBanco` unchanged (a legacy-imported
"00036" included) instead of pulling a fresh sequential off `Banco.nossoNumAtual` — it only
generates+advances the counter when `numBanco` is blank; and both `gerarRemessa` and the
boleto path stay backward-compatible with a título that already carries the full 9-digit
value (persisted by an axctg3 build from before this decision) — `nossoNumeroCompleto`
uses a stored value as-is when it's already 9+ digits, only reconstructing from a shorter
one.

`BancoCobrancaHandler` (the same interface `SicrediCnab400Handler` implements for
remessa/retorno) also owns the bank-specific pieces: `montarCodigoBarras`,
`getDigitoVerificadorBanco`, `formatarNossoNumero`, `formatarAgenciaCodigoBeneficiario`.
Formatting the linha digitável from the 44-digit barcode (`BoletoService.formatarLinhaDigitavel`)
is bank-agnostic Febraban standard, so it lives in `BoletoService`, not per-handler. The
barcode itself renders via JasperReports' built-in `<c:Interleaved2Of5>` component (same
`barcode4j`/`batik-bridge` dependency already pulled in for DANFE's `<c:Code128>`) with
`checksumMode="ignore"` — the DV is already embedded in the 44 digits, so letting barcode4j
compute and append its own would produce a 45-digit code and break the barcode.

`boleto<codGeral>.jasper` is compiled manually like any other hand-edited `.jrxml` in this
project (see "Compiling `.jrxml` to `.jasper` without Jaspersoft Studio" below) — there's no
Jaspersoft Studio on this machine to hot-compile it. A bank's logo is a plain classpath resource at
`src/main/resources/relatorios/logos/<codGeral>.png` (sourced from ACBrMonitorPLUS's
`logos/` folder, file named by the Febraban code), materialized to a stable temp path the
same way `UtilGeralService.getLogoEmpresa()` does for `Empresa.logo` — **not** copied via
`build.gradle`'s `processResources` step like the `.jasper` templates, since it's a static
asset already under `src/main/resources`, not something the Jaspersoft Studio workspace
folder needs to hand off.

No entity/schema change was needed to add this: `TituloReceber`/`Banco` already carried
everything the boleto prints. There's no desconto/mora/multa/juros line on the boleto —
those only exist on the baixa (`ItemReceber.juros`/`.desconto`), not on emission, matching
the legacy boleto (those lines print blank there too).

### Files: upload in, Downloader out — never a server folder

The app is meant to run in the cloud, where the server's disk is out of the user's reach.
So files **coming in** (NFe/NFCom XML, retorno CNAB, IBPT/ClassTrib/ContaReferencial
spreadsheets) arrive through an upload field, and files **going out** (reports, DANFE,
XMLs, remessa, boletos, SPED ECD) go to the browser through the Jmix `Downloader`. A file
the app itself must keep goes to the `FileStorage` as a `FileRef` column (`Empresa.logo`,
`Empresa.certificadoArquivo`, `RemessaBanco.arquivo`) — never a path typed into a field, and
never `Files.write` to a configured folder (`Banco.pastaRemessa`/`pastaRetorno` and
`ConfigRel.pastaSpedEcd` were removed for this reason on 2026-09-28). Writing to
`java.io.tmpdir` for Jasper's `$P{LOGO}` is fine — it's scratch, not delivery.

### Accounting posting and balance rollup

`LancamentoEventListener` is where the accounting rules live, not the view:

- `EntitySavingEvent` (new entry): stamps `codEmpresa`/`ano`/`mes`/`dia`/`dataLancamento`
  from the session context, and takes `numero` from a **per-period Jmix `Sequence`**
  named `lancamento_seq_<yyyy><MM>` (`Sequences.createNextValue`).
- `EntityChangedEvent`: `CREATED` → `LancamentoService.atualizarSaldos()`;
  `UPDATED` → `excluirSaldosAnteriores()` first (reverse the old amounts), then re-apply;
  `DELETED` → reverse only.

`atualizarSaldos` walks the chart of accounts **upward** via `ContaContabil.codContaSup`
and `grau`, updating a `SaldoConta` row per month on every ancestor account. Any change
to posting logic must keep debit/credit reversal symmetric or balances silently drift —
this is the highest-risk area in the codebase.

`ContaContabil` owns `List<SaldoConta>` as `@Composition` + `@OnDelete(CASCADE)`;
`SaldoContaService.criarSaldos()` seeds the 12 monthly rows for a new account.

`LancamentoTmp` is a staging table for entries imported from the legacy system — same
shape as `Lancamento`, unique index on `NUMERO, ANO, MES, COD_EMPRESA`. It has no view:
`LancamentoService.importarLancamentos()` reads it and posts real `Lancamento` rows, fired
from `lancamentoesDataGrid.importarAction` in `LancamentoListView`. An earlier
`BackgroundTask` + progress-dialog version of that flow is still in the file as a large
commented-out block — read it before rewriting the import, and delete it if you replace it.

### Enum convention (SPED/ECD numeric codes)

Enums implement `EnumClass<Integer>` with a static `fromId`. The entity field is declared
as a raw `Integer` column and converted in the getter/setter:

```java
@Column(name = "COD_NAT", nullable = false) private Integer codNat;
public CodNat getCodNat() { return codNat == null ? null : CodNat.fromId(codNat); }
public void setCodNat(CodNat v) { this.codNat = v == null ? null : v.getId(); }
```

The integer IDs are fiscal codes mandated by SPED/ECD — never renumber them.

### Layout

Java under `src/main/java/br/com/axialsoftware/axctg3/`: `entity/`, `entity/enums/`,
`view/`, `service/`, `bean/`, `listener/`, `security/`. Domain modules split each of
those: `tabelas`, `cadastros`, `contabil`, `financeiro`, `fiscal`, `almoxarifado`,
`compras`.

View XML mirrors the Java package under
`src/main/resources/br/com/axialsoftware/axctg3/view/<modulo>/<entidade>/`.

A new view is only reachable once it is added to `menu.xml`, whose four groups are
`application` (working set: select company, chart of accounts, entries), `contabil`,
`administracao` and `tabelas`. Items reference the **view id** (`Lancamento.list`), never
the class, and their `title` is a `msg://<view.package>/<viewId>.title` key that must exist
in both bundles — a typo there renders the raw `msg://…` string in the menu.

i18n is **one pair of bundles** for the whole app —
`src/main/resources/br/com/axialsoftware/axctg3/messages_{en,pt_BR}.properties`, not
per-package bundles. Both files must stay key-for-key identical. Keys are
`<entity.package>/<Entity>.<attr>` and `<view.package>/<viewId>.<element>`.

Custom CSS for the two themes lives in
`src/main/resources/META-INF/resources/css/axctg3-aura/` (active — wired via
`@StyleSheet("context://css/axctg3-aura/styles.css")` on `Axctg3Application`) and
`css/axctg3-lumo/` (unused today). **Never put this under a `themes/` path** — Vaadin's
`StaticFileServer` reserves every `/themes/<name>/...` URL for its own frontend
application-theme / dev-bundle asset resolution (`APP_THEME_ASSETS_PATTERN`), and this
project's CSS isn't one of those (no `theme.json`, no `frontend/themes/` folder). Serving
it from `/themes/...` "works" right after a cold `bootRun` but breaks after a Jmix
hotdeploy re-syncs the dev bundle — `IllegalStateException: Asset '...' is not found in
project frontend directory...` — and the running page loses the stylesheet, visibly
wrecking the main view's font sizes and logo sizing until a hard refresh or full restart.
Moving it out of `/themes/` has a second-order cost, though: `/themes/**` is hard-coded as
a public (no-auth) resource in `HandlerHelper.getPublicResources()`, so Jmix's default
security chain would otherwise demand a session for `/css/**` and the login page — which
needs the CSS *before* authenticating — would render unstyled. `Axctg3SecurityConfiguration`
carries a dedicated `SecurityFilterChain` bean permitting `/css/**`; if that custom CSS
path ever changes, update the `securityMatcher` there too.
One residual dev-only quirk after both fixes: hot-deploying a `*-view.xml` from Studio can
still leave the running tab looking deformed (bigger fonts, native-size logo) even with no
exception in the log — Studio's hot-deploy pushes the view refresh over the same
`BrowserLiveReload` websocket Vaadin uses for CSS live-reload, in-place, without an HTTP
request, and that in-place swap occasionally drops the stylesheet. A plain browser refresh
(F5) always fixes it — it forces a real GET of `/css/axctg3-aura/styles.css`, which now
serves correctly. Harmless and dev-only: production has no hot-deploy, so this never
happens there. Not worth chasing further inside Vaadin/Studio internals.
Never edit `src/main/frontend/generated/` — regenerated every build.

### Test harness — two flavors, both `@ActiveProfiles("test")`

The suite is **two sample classes only** (`user/UserTest`, `user/UserUiTest`); a green
`clean test` therefore proves the context boots, not that any feature works.

- **Data/service test** — `@SpringBootTest` + `@ExtendWith(AuthenticatedAsAdmin.class)`
  (`test_support/AuthenticatedAsAdmin` wraps each test in `SystemAuthenticator.begin("admin")`).
  Needed for anything touching `DataManager`; without it, saves fail unauthenticated.
- **UI test** — `@UiTest` +
  `@SpringBootTest(classes = {Axctg3Application.class, FlowuiTestAssistConfiguration.class})`.
  Drive views with `ViewNavigators` + `UiTestUtils.getCurrentView()` and grab components by
  their descriptor `id` via `UiTestUtils.getComponent(view, "usernameField")` — so a test is
  the cheapest way to catch the XML defects `compileJava` misses.

Beware the shared file-backed HSQLDB at `.jmix/hsqldb/axctg3_test`: state survives between
runs, so tests clean up after themselves in `@AfterEach`.

`UtilGeralService` reads company/period straight off the principal, and changelog `020`
leaves those columns **nullable and unseeded** — under `AuthenticatedAsAdmin` they are
`null`. Any test that exercises a listener or service touching `getCodEmpresa()` /
`getAnoContabil()` must set them on the `admin` `User` row first. The accessors return
`null` quietly; the failure lands downstream and looks unrelated — `getMascContabil()`
throwing on `.one()` with no `Empresa`, or a `ConstraintViolationException` on the
`@NotNull COD_EMPRESA` of the row being saved.

## Project conventions (obrigatórias)

### Entidades

- **Soft delete em todas as entidades**, exceto tabelas de referência pequenas
  importadas em bulk (hoje só `ClassificacaoFiscal`) — nessas, sem pedido explícito,
  não tire o quarteto abaixo. Campos `deletedBy` (`@DeletedBy`) e `deletedDate`
  (`@DeletedDate`) mais o quarteto de auditoria
  `createdBy`/`createdDate`/`lastModifiedBy`/`lastModifiedDate`.
- Por causa do soft delete, chave única **nunca** por `@UniqueConstraint` — sempre
  `@Index(name = "IDX_<TABELA>_UNQ", columnList = "...", unique = true)`.
- Booleanos recebem valor padrão `false` na declaração do campo
  (`private Boolean analitica = false;`).
- Campos monetários: `BigDecimal`, `precision = 19, scale = 2`, com
  `@NumberFormat(pattern = "###,###,##0.00", decimalSeparator = ",", groupingSeparator = ".")`.

### Layout de formulário em detail views

**Não usar `formLayout`** (o componente que o Jmix Studio gera por padrão). Ele monta um
grid de colunas *iguais* via `responsiveSteps` — cada campo ocupa uma célula inteira,
então um `integerField` de código sai do mesmo tamanho que um `textField` de nome longo
("campos gigantes"). Dá pra um campo ocupar mais de uma coluna (`colspan`), mas é
discreto (colunas inteiras), não fração de largura — não dá pra reproduzir uma linha tipo
código 10% / nome 45% / cfop 15% / venda 10%.

O padrão do projeto é montar o layout na mão: um `vbox` externo com várias `hbox`
internas (uma por linha), cada campo com `width` em `%` explícito e `themeNames="small"`.
Mais XML, mas dá controle fino de proporção e bate com a densidade esperada de uma tela
de sistema contábil. Ver `view/financeiro/banco/banco-detail-view.xml` ou
`view/fiscal/naturezaoperacao/natureza-operacao-detail-view.xml` como referência antes de
escrever uma nova detail view — **todas** as detail views do projeto seguem esse padrão,
não misturar com `formLayout` numa tela nova.

### Campos numéricos (valor, alíquota, quantidade)

Atributo `BigDecimal` vai na tela como **`textField`** com `property=`, nunca
`bigDecimalField`, e com `themeNames="small align-right"`. Só o `textField`
(`TypedTextField`) aplica o `@NumberFormat` da entidade ao sair do campo (`1500` →
`1.500,00`); o `bigDecimalField` (Vaadin `BigDecimalField`) ignora o datatype e mostra o
número cru. Por isso todo atributo `BigDecimal` exibido em tela precisa de `@NumberFormat`.
Campo sem `property=` (sidePanel que copia na mão, valor não gravado) empresta o datatype
de um atributo: `field.setDatatype(metadata.getClass(X.class).getProperty("y").getRange().asDatatype())`
(ver `VendedorListView`). No controller/teste o tipo é `TypedTextField<BigDecimal>`:
`getTypedValue()`/`setTypedValue()` — `getValue()` devolve o texto formatado.

### Changelogs Liquibase

Padrão Jmix: `changelog/<ano>/<mês 2 dígitos>/dd-hhMMss<cccccccc>-<descrição>.xml`.
`cccccccc` é o código do desenvolvedor — neste projeto, `c1f40fd1`. Na descrição, o
nome da entidade e a ação: `empresa-criar`, `lancamento_tmp-criar`.

O master `liquibase/changelog.xml` usa `<includeAll path=".../liquibase/changelog"/>`:
todo arquivo colocado ali roda automaticamente, **em ordem alfabética de caminho** — é o
nome datado que garante a ordem, não uma lista de `<include>`. Não há changelog a editar
ao criar um changeset; e um XML mal formado nessa pasta quebra a subida inteira.

O master também declara `offsetDateTime.type` para `postgresql` **e** para `hsqldb`. Sem a
linha do hsqldb, `${offsetDateTime.type}` não é substituído e os testes falham com
`Unknown JDBC escape sequence: {`. Ao usar uma nova propriedade de tipo, declare-a para os
dois bancos.

### Cópia dos projetos legados

`axctg-flow` e `axctg3-salvo` ficam "ao lado" da pasta `axctg3`. Ao copiar:

- **Entidades:** manter a subpasta de origem. **Listeners** → `listener/`,
  **services** → `service/`, e assim por diante. Criar a pasta de destino se não existir.
- **Views:** na origem não há subpastas — copiar para a subpasta correspondente à da
  entidade.
- O legado não tinha soft delete: acrescentar `deletedBy`/`deletedDate` no destino e
  converter chaves únicas para índice `unique = true`.

## Verification discipline

A task is not done when it compiles. Three gates, in order; never claim a gate passed
without showing the evidence.

| Gate | Primary (MCP, if connected) | Fallback (always available) |
|---|---|---|
| 1. API & static | Context7 (`/jmix-framework/jmix-context7`) for every Jmix/Vaadin symbol before typing it, plus the IDE inspection (`get_file_problems`) on every file written — the only static catch for unresolved `msg://`, invalid property paths, missing data containers in `*-view.xml` | `./gradlew compileJava` |
| 2. Context loads | *(no MCP substitute)* | `./gradlew clean test` |
| 3. Render | Playwright render-walk of every new view/button/field — no error overlay, no server exception, no raw `msg://` caption | none; state plainly `render not browser-verified` |

`compileJava` is blind to XML descriptors: a field bound to the wrong reference, a broken
`itemsQuery`, or an action opening a nonexistent view id (`NoSuchViewException`) all
compile clean. A green `clean test` boots the context but does **not** open your views,
exercise your roles, or fire your listeners — if nothing enters the code path, add a
caller or report it unverified.

In the completion report, give a per-file static verdict and, per new view/button/field,
how it was verified. When Gate 1 fell back to `compileJava`, name those files as
inspected-by-compile-only so the next session re-checks them.

### Verify a symbol before you type it

Inventing plausible Jmix/Vaadin API names is the top failure mode. Before typing any
symbol not already used in this project's `src/`: check Context7, else an IDE symbol
search, else grep this repo for a working call site and copy it.

Reference implementations already in the tree, worth reading before writing a new one:

| Artifact | Read |
|---|---|
| Entity (soft delete, audit, composition, enum column) | `entity/contabil/ContaContabil.java` |
| Non-persistent DTO | `entity/contabil/RazaoDto.java` |
| Enum | `entity/enums/CodNat.java` |
| Entity lifecycle logic | `listener/contabil/LancamentoEventListener.java` |
| Service + report emission | `service/contabil/ContaContabilService.java` |
| List view with custom renderer, side panel, dialogs | `view/cadastros/empresa/SelecionarEmpresaListView.java` |
| Menu-invoked bean + InputDialog | `bean/MenuBean.java` |
| Resource role | `security/FullAccessRole.java` |
| Row-level role (group isolation) | `security/IsolamentoGrupoRole.java` |
| UI integration test | `src/test/java/.../user/UserUiTest.java` |
| Changelog | `liquibase/changelog/2026/08/02-231248-c1f40fd1-empresa-criar.xml` |

Service- or listener-level defaulting does NOT relieve an entity from defaulting its
required fields on initial persist — defaults must hold through `DataManager.create()` +
`DataManager.save()`, because tests bypass the view layer entirely.

### When tests go red, you broke them

Do not label a newly red `clean test` "pre-existing." Usual causes:

- **`NoSuchViewException`** after adding views → the view registry is poisoned and
  navigation to *every* view breaks. Check: each view `.java` has a `package` line
  matching its directory; no duplicate `@ViewController(id=…)`; every `@ViewDescriptor`
  path resolves; no empty/malformed `*-view.xml` (an empty descriptor throws
  `SAXParseException: Premature end of file`).
- **`MetaClass not found for class X`** → missing `@JmixEntity`, or the package sits
  outside the scan root `br.com.axialsoftware.axctg3`.
- **`ConstraintViolationException` on save** → a `@NotNull` field has no value on the
  `DataManager` path.

### File-write trap

Always pass absolute paths to file-writing tools. After a batch of writes, `ls` the
target and confirm each file is non-empty — a 0-byte write survives both `compileJava`
and `clean test` (an empty role class silently drops all its policies; an empty
`*-view.xml` poisons the registry). If a file is missing or empty, rewrite it; do not
`rm -rf` to "clean up".

## Known rough edges

- `RelatorioService.emitirRelatorio2()` opens a hardcoded JDBC connection to a different
  database (`axialdb`) with inline credentials — legacy path, prefer `emitirRelatorio()`
  with a bean datasource.
- `application.properties` ships dev DB credentials and `ui.login.defaultUsername`/
  `defaultPassword`; both must go before any production deploy.
- `Empresa.logo` (`entity/cadastros/Empresa.java`) is a `FileRef` since 2026-08-25 (same
  `FileRef`/jmix-localfs pattern as `certificadoArquivo`, uploaded via
  `fileStorageUploadField` on the Endereço tab) — no longer a manual per-install file copy.
  `UtilGeralService.getLogoEmpresa()` materializes it to a stable temp path per company so
  the `LOGO` Jasper parameter (`$P{LOGO}` imageExpression, e.g. in `Balancete.jrxml`) keeps
  working unchanged. Gotcha confirmed live the same day: picking a file in the upload field
  does **not** persist it — the detail view still needs Save. Skip Save and the field looks
  filled but `Empresa.logo` stays `null`; reports then render with a silently blank logo
  area (no exception — same `emitirRelatorio` swallow-everything behavior noted above).
- **Compiling `.jrxml` to `.jasper` without Jaspersoft Studio:** run
  `JasperCompileManager.compileReportToFile` yourself via `javac`/`java` from the Windows
  JDK (`C:\Program Files\Eclipse Adoptium\jdk-21.0.9.10-hotspot`), against the project's
  runtime classpath (dump it with a throwaway Gradle task —
  `sourceSets.main.runtimeClasspath.asPath` — then delete the task again). Gotchas: strip
  `\r` from that dumped classpath before using it (`cmd.exe`/Gradle write CRLF, and the
  stray `\r` glued to the last jar quietly drops it from the classpath); a `libs\*` wildcard
  works directly on a `javac`/`java` command line but not when the same text comes from an
  `@argfile`; and in the `.jrxml` itself, `<box>` must be a **sibling** of `<reportElement>`,
  never nested inside it (`cvc-complex-type.2.4.a` from the Digester otherwise), and inside
  `<box>`, `topPen`/`leftPen`/`bottomPen`/`rightPen` must appear in that exact order or the
  same schema-validation error fires on a different child element. To eyeball the result
  without a PDF viewer, fill the report with a throwaway data source and export page 0
  through `JRGraphics2DExporter` (`SimpleGraphics2DExporterOutput` has a no-arg constructor
  — the `Graphics2D` goes in via `.setGraphics2D(g)`, not a constructor overload) onto a
  `BufferedImage`, then `ImageIO.write(..., "png", file)`.
