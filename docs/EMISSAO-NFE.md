# Emissão própria de NFe (SOAP direto na SEFAZ-SP)

Registrado em 2026-08-17, a partir de uma conversa sobre como o axctg3 deveria se
relacionar com NFe. Reverte a decisão de 2026-08-09 documentada em `Nfe.java`
("não há integração com webservice da SEFAZ") — decisão consciente, não esquecimento.

## As três situações de NFe x notas fiscais

1. **NFe de entrada de terceiros** (compra) — fica pra depois, fora de escopo por ora.
2. **Importação de NFe produzida por outro sistema de vendas**, só pra cálculo fiscal —
   já coberto por `NfeImportService`/`NfeXmlParser`, sem mudança.
3. **Emissão de NFe a partir de `NotaSaida` lançada no sistema** — é o que este documento
   cobre. Substitui o caminho que existia no projeto legado
   `c:/projetos/netbeans/axial` (`NotaSaidaGridController.gravarXml`/`gravarXmlSimples`),
   que gerava um `.ini` e delegava tudo a um programa residente (ACBrMonitorPLUS) via
   protocolo de arquivo-texto. O Axial tinha duas versões quase-copiadas (regime normal
   com um `cst = 51` cravado no código pra produtor rural com diferimento, e Simples
   Nacional com CSOSN) e o bloco IBS/CBS incompleto (`cClassTrib` fixo, `gIBSCBS`
   comentado).

## Decisões

- **Transmissão via SOAP direto na SEFAZ** — sem gateway terceirizado (Focus NFe, NFe.io
  etc.). Sem custo por nota, sem dependência externa de produção; mais trabalho de
  manutenção (schema, assinatura, endpoint por UF/ambiente) fica por nossa conta.
- **Certificado só A1** (.pfx/.p12 + senha) — cobre o caso real hoje (Imbramil, Lavell).
  A3 (cartão/token) fica pra quando/se precisar.
- **Escopo desta rodada: só emissão** (criar → assinar → enviar → autorizar).
  Cancelamento, carta de correção e inutilização ficam pra depois.
- **Regime tributário modelado de verdade** em `Empresa.crt` (`CodRegimeTributario`,
  mesmo código CRT do leiaute) — motor único de geração de XML (`NfeXmlBuilder`),
  ramificado só onde o regime realmente muda a NFe (bloco ICMS/CSOSN via
  `ItemNotaSaida.cst`, sem hardcode). Resolve o problema dos dois arquivos quase-iguais
  do Axial.
- **UF de trabalho: SP** (Imbramil e Lavell). Endpoints de outras UFs entram depois, no
  mesmo mapa estático em `NfeWebserviceClient`.
- **Simples Nacional (CRT 1)** — feito em 2026-10-27 para a GB (empresa 8), conferido
  contra os XMLs que o legado emite para ela e a procedure `CALCULACSOSN` do banco
  `AXIALGB.FDB`:
  - CSOSN sugerido por item em `ItemNotaSaidaTributacaoService.resolverCstItem` (regra
    da procedure: CFOPs fixos 900/400, 5124/5125 só o 1º item tributa, não contribuinte
    → 102, natureza 101 com alíquota → 101). Editável na tela do item.
  - `pCredSN` = alíquota de ICMS da natureza (como no legado, atualizada à mão
    conforme a faixa do Simples); `vCredICMSSN` = valor do item × alíquota.
  - 102/103/300/400 saem em `ICMSSN102`; 201/202/203 (ST) recusados na emissão.
  - PIS/COFINS `NT` CST 06; sem IBSCBS/IBSCBSTot/vItem/vNFTot (o legado não manda e a
    SEFAZ autoriza em 2026); `infCpl` com os incisos I/II/III da LC 123.
- **CRT 2 — excesso de sublimite** (2026-12-14, para a GB a partir de 01/01/2027; manual do
  contador em `docs/Manual_Calculo_IBS_2027_NFe_NFSe.pdf`):
  - ICMS fora do DAS: CST da tabela B e ICMS destacado, como o regime normal
    (`NfeXmlBuilder.icmsNoSimples` é só o CRT 1). Sugestão do CST no item: a da
    natureza/produto; natureza "00" com produto sem CST → "00" (não o "40" da emissão);
    CFOPs que no CRT 1 saem CSOSN 400 (retornos 5902/5925/6902/6925...) → CST 50.
  - Federais seguem no DAS: PIS/COFINS `NT` 06 e os incisos I/II no `infCpl`, mais a frase
    "Estabelecimento impedido de recolher o ICMS/ISS pelo Simples Nacional, nos termos do
    § 1º do art. 20 da LC 123/2006"; sem o inciso III (não há crédito do art. 23).
  - Grupo IBSCBS só com `Empresa.informarIbsCrt2` ligado (aba "Emissão NFe"): a NT
    2025.002-RTC dispensa o CRT 2 (v1.20) e o leiaute dele "sai em NT futura" — a chave
    permite desligar sem versão nova se a SEFAZ rejeitar. Ligado: base = vProd + frete +
    seguro + despesas − desconto − vICMS próprio (rateados); IBS UF/Mun pela natureza ou
    pela tabela do ano (exige a linha do ano em Alíquotas IBS/CBS); CBS 0 (fica no DAS);
    item fora do total sai 410999 sem alíquota; `vItem` com frete/seguro/despesas/
    desconto/IPI, de modo que a soma dos itens = `vNFTot` = vNF + IBS. Títulos a receber,
    `fat/vOrig/vLiq`, `dup` e `detPag` pelo `vNFTot` (`NfeXmlBuilder.valorACobrar`).
- **`infCpl`** (todas as empresas, 2026-10-27), na ordem do `f_nfe.pas`: complemento da
  mensagem da nota, texto do Simples (se for o caso), texto da mensagem padrão
  (`NotaSaida.mensagem`) e tributos aproximados — numa linha só (quebra de linha no TString
  dá cStat=225), até 5000 caracteres. Mensagem padrão que já fala do Simples Nacional não
  repete os incisos I/II gerados.
  - `ItemNotaSaida.foraDoTotal` → `indTot=0` (devolução simbólica do material do
    cliente): marcado por padrão no Simples quando o item é 5902/6902/5925/6925 e a
    natureza da nota tem outro CFOP — a regra do `f_nfe.pas` do AxFat, que lá ficou
    desligada (`TipoRetorno := false` fixo). Fora do vProd/vNF e do rateio.

## O que foi implementado

| Peça | Onde |
|---|---|
| Regime tributário (CRT) e ambiente (produção/homologação) | `entity/enums/CodRegimeTributario.java`, `entity/enums/AmbienteNfe.java`, campos novos em `Empresa` (aba "Emissão NFe") |
| Certificado A1 | `Empresa.certificadoArquivo` (`FileRef`/`jmix-localfs` — primeiro uso no projeto) + `Empresa.certificadoSenha` (sem criptografia, mesmo risco já aceito em `application.properties`) |
| Chave de acesso (44 dígitos, DV módulo 11) | `service/fiscal/NfeChaveService.java` — testado (`NfeChaveServiceTest`) contra cálculo manual |
| Código IBGE por UF | `service/fiscal/UfIbge.java` — tabela fixa, sem entidade de banco |
| Montagem do XML NFe 4.00 | `service/fiscal/NfeXmlBuilder.java` — mesmos grupos/tags que `NfeXmlParser` sabe ler de volta |
| Assinatura digital (XMLDSig, enveloped, C14N, RSA-SHA1) | `service/fiscal/NfeXmlSigner.java` — só `javax.xml.crypto.dsig` do JDK, sem dependência nova |
| Transmissão SOAP 1.2 + mTLS | `service/fiscal/NfeWebserviceClient.java` — endpoints SP conferidos em <https://portal.fazenda.sp.gov.br/servicos/nfe/Paginas/URL-WEBSERVICES.aspx> em 2026-08-17 |
| Orquestração + salvamento | `service/fiscal/NfeEmissaoService.java` — reaproveita `NfeImportService.salvarEmitida(byte[])` (novo método, mesmo bloco de `SaveContext` do import) pra gravar o resultado em `Nfe`/`NfeItem` |
| Teste isolado de certificado/mTLS | `NfeWebserviceClient.consultarStatusServico(Empresa)` — chama `NFeStatusServico4` (sem NFe nenhuma montada/assinada) — sugestão do usuário, mais simples que emitir de verdade e já confirma se cert+mTLS+conectividade funcionam. Botão "Testar conexão SEFAZ" na aba "Emissão NFe" do cadastro de Empresa (`EmpresaDetailView.java`) |
| UI (emissão) | dropDownButton "Ações" em `NotaSaidaListView`/`NfeListView` — item "Emitir NFe" |
| Cancelamento (evento `tpEvento` 110111) | `service/fiscal/NfeCancelamentoService.java` — monta/assina/transmite o evento via `NfeXmlSigner.assinarEvento`/`NfeWebserviceClient.enviarEvento` (endpoint `NFeRecepcaoEvento4`); grava protocolo/motivo do evento em campos novos de `Nfe` (`CANC_*`) preservando o protocolo de autorização original (`protNProt`), e atualiza `protCStat` pra 101. UI: item "Cancelar NFe" do mesmo dropDownButton, pede justificativa (mínimo 15 caracteres). **Validado em 2026-09-01** contra homologação SP: `cStat=135 "Evento registrado e vinculado a NF-e"` |
| Inutilização de numeração (`inutNFe` v4.00 — leiaute/webservice próprio, **não** um `tpEvento`) | `service/fiscal/NfeInutilizacaoService.java` — monta/assina/transmite via `NfeXmlSigner.assinarInfInut`/`NfeWebserviceClient.enviarInutilizacao` (endpoint `NFeInutilizacao4`, sem envelope de lote, resposta síncrona). Diferente do cancelamento, a faixa nunca teve `Nfe` correspondente pra atualizar — resultado gravado numa entidade própria, `entity/fiscal/NfeInutilizacao.java`. UI: item "Inutilizar números de notas" do dropDownButton de `NfeListView` (só aqui — `NotaSaidaListView` continua placeholder), pede ano/série/faixa/justificativa (mínimo 15 caracteres, `ConfigRel.justificativaInutilizacaoNfe` lembra a última usada). **Validado em 2026-09-01** contra homologação SP: `cStat=102 "Inutilização de número homologado"`, protocolo `135260008131942` |
| Carta de Correção Eletrônica (evento `tpEvento` 110110) | `service/fiscal/NfeCartaCorrecaoService.java` — mesma técnica do cancelamento (monta/assina/transmite via `NfeXmlSigner.assinarEvento`/`NfeWebserviceClient.enviarEvento`, endpoint `NFeRecepcaoEvento4`, sem alteração nos dois). Diferente do cancelamento (evento único por NFe), a mesma NFe pode receber várias CC-e's — até 20 por norma da SEFAZ — cada uma com `nSeqEvento` incremental; por isso vira filho de composição de `Nfe` (`entity/fiscal/NfeCartaCorrecao.java`, uma linha por sequencial), não campos soltos. Cada CC-e é independente: o texto digitado não repete automaticamente as correções anteriores (decisão consciente, mais simples). `xCondUso` (texto de condições de uso) é fixo, exigido pelo schema, não digitado pelo operador. UI: item "Emitir carta de correção" no dropDownButton de `NfeListView` e `NotaSaidaListView` (texto sempre obrigatório, mínimo 15 caracteres, sem lembrar o último valor via `ConfigRel` — cada correção é sobre um erro diferente); histórico + reimpressão do comprovante (`NfeCartaCorrecaoComprovanteService`, Jasper `ComprovanteCartaCorrecao.jasper`) tanto numa aba em `NfeDetailView` quanto numa tela dedicada (`NfeCartaCorrecaoListView`, item "Ver cartas de correção" no mesmo dropDownButton — atalho de um clique, mesmo padrão de "Ver inutilizações", adicionado depois que a aba sozinha se mostrou pouco descobrível). Campo de texto é um `textArea` multilinha (`JmixTextArea` via `InputParameter.withField`); `NfeCartaCorrecaoService.normalizarTexto` colapsa quebras de linha num único espaço antes de montar o XML — a SEFAZ rejeita `xCorrecao` com `\n`/`\r` literal (`cStat=493`, achado no primeiro teste com texto multilinha). **Validado em 2026-09-03** contra homologação SP: emissão inicial (`cStat=135`), depois texto multilinha confirmado funcionando após o fix de normalização. |
| NFe Complementar (`finNFe=2`) | Diferente de CC-e/cancelamento — não é evento, é uma NFe nova de verdade referenciando a original via `<NFref><refNFe>`. `entity/enums/FinNfe.java` (NORMAL/COMPLEMENTAR/AJUSTE/DEVOLUCAO, códigos fixos do leiaute — só NORMAL/COMPLEMENTAR são emitidos/validados). `NotaSaida.finNfe`/`.chaveNotaOriginal` novos (aba "Complementos"); `NfeXmlBuilder.construirIde` monta `finNFe`/`NFref` a partir deles; `NfeEmissaoService` valida consistência antes de transmitir (complementar sem chave, ou normal com chave preenchida, bloqueiam sem chamar a SEFAZ). `Nfe.refNfe` novo, lido de volta pelo `NfeXmlParser` de qualquer NFe autorizada/importada (suporte parcial ao grupo `NFref`, só o primeiro `refNFe`). UI: item "Emitir NFe complementar" no dropDownButton de `NotaSaidaListView` (só aqui, mesmo motivo de "Emitir NFe" nunca ter existido em `NfeListView`) — abre uma tela dedicada, `NotaSaidaComplementarDetailView` (`DialogWindows.detail(...).newEntity().withInitializer(...)`, primeiro uso desse padrão no projeto), em vez do `NotaSaidaDetailView` genérico (2026-09-04: a tela genérica tem campos/abas demais pra esse caso de uso — natureza/classTrib/especie/serie/itens que não fazem sentido editar numa complementar). Vem pré-preenchida e com natureza/classTrib/cliente **travados** (herdados da nota original, `readOnly="true"` no XML); só data de emissão e os valores (mercadoria/ICMS/ST/IPI + frete/seguro/desconto/despesas) ficam editáveis — sem aba de itens, o pseudo item nasce sozinho na emissão (ver abaixo). Emissão de fato usa o botão "Emitir NFe" já existente, sem fluxo novo. **Item gerado automaticamente** (padrão do legado AxFat, `F_Complemento.pas`): o operador só edita o cabeçalho ("Valores calculados" — `valorMercadoria`/`baseIcms`/`valorIcms`/`baseIpi`/`valorIpi`), sem mexer na aba "Itens"; `NfeEmissaoService.gerarItemComplementar` monta o "pseudo item" sozinho na hora de emitir (não num listener de salvamento, pra nunca ficar desatentualizado se o cabeçalho for editado de novo depois) — `quantidade=1`/`valorUnitario=valorMercadoria` quando há diferença de preço, `0`/`0` quando é só imposto (matematicamente equivalente ao cabeçalho, porque `NfeXmlBuilder` usa `item.getSubTotal()` pra `vProd`, diferente do legado que pegava direto do cabeçalho). `Empresa.produtoNfeComplementar` (aba "Emissão NFe") é o placeholder usado como produto do item — sem configurar, emissão bloqueia com erro claro. Só ICMS e IPI são espelhados pro item (ICMS-ST fica de fora, CST fixo em "00" não lê `baseSt`/`valorSt`); item manual continua funcionando como alternativa (basta lançar antes de emitir, que o gerador automático só age se `itens` estiver vazio). **Ainda não confirmado em homologação com o gerador automático** — dois testes reais em 2026-09-03 (item lançado manualmente) já corrigiram dois bugs reais (inconsistência cabeçalho×item nos totais, depois `xProd` com espaço em branco), mas foram interrompidos antes de autorizar pra não arriscar bloqueio por consumo indevido; reteste fica pro usuário rodar quando quiser. |

## Simplificações desta primeira versão (além das já citadas)

- **Sem diferimento/devolução de tributo no bloco IBS/CBS** — `gDif`/`gDevTrib`/`gRed`
  ficam zerados; só a alíquota "cheia" de `NaturezaOperacao` é aplicada.
- **Frete/transportador não modelados em `NotaSaida`** — `modFrete` fixo em 9 (sem
  transporte); sem grupo `transporta`/`veicTransp`.
- **`finNFe` varia entre 1 (normal) e 2 (complementar)** desde 2026-09 — devolução
  (que usaria 4) continua não tratada, mesma pendência já registrada em
  `docs/REFORMA-TRIBUTARIA-IBS-CBS.md`; ajuste (3) também não é emitido.
- **IPI simplificado**: `CST 50` fixo quando há valor, `IPINT`/sem grupo quando zero —
  `ItemNotaSaida` não guarda um CST de IPI próprio.
- **PIS/COFINS**: mesma lógica do Axial (alíquota zero, CST 01 se `NaturezaOperacao.venda`
  senão CST 06) — não há alíquota de PIS/COFINS por item ainda no cadastro.
- **`indFinal`/`indPres` fixos** (0 e 9) — não variam por `Parceiro`.

## Riscos conhecidos pra validar no teste real

- ~~Cadeia ICP-Brasil no truststore da JVM~~ — **aconteceu no primeiro teste** (`PKIX
  path building failed... unable to find valid certification path to requested
  target`), exatamente como previsto. Corrigido em 2026-08-17: em vez de mexer no
  `cacerts` do JDK do sistema (precisa de admin, não é reproduzível em outra máquina),
  a cadeia ICP-Brasil (intermediária "AC SOLUTI SSL EV G4" + raiz "Autoridade
  Certificadora Raiz Brasileira v10") foi embarcada como recurso do projeto
  (`nfe/icp-brasil-chain.pem`, confirmada via `openssl s_client` contra os dois
  endpoints SP + `openssl verify` contra a raiz baixada de acraiz.icpbrasil.gov.br) e
  mesclada com o truststore padrão da JVM em tempo de execução
  (`NfeWebserviceClient.trustManagerMesclado()` + `CompositeX509TrustManager`, novo).
  **Ainda não retestado** depois da correção.
- ~~HTTP/2~~ — **aconteceu no segundo teste**: `Received RST_STREAM: Use HTTP/1.1 for
  request`. O `HttpClient` do Java tenta negociar HTTP/2 por padrão; os webservices da
  SEFAZ (ASP.NET/.asmx) só falam HTTP/1.1 e derrubam a conexão. Corrigido forçando
  `.version(HttpClient.Version.HTTP_1_1)` no builder (`NfeWebserviceClient.enviar`).
  **Confirmado funcionando em 2026-08-17**: `consultarStatusServico` retornou
  `cStat=107 "Serviço em Operação"` contra homologação SP — certificado, mTLS e
  conectividade validados de ponta a ponta. Falta validar o fluxo completo de emissão
  (`NfeXmlBuilder`/assinatura/`NFeAutorizacao4`), que ainda não foi exercitado.
- **`xProd` com espaço em branco à direita** — `cStat=225` genérico, confirmado 2026-09-03
  testando a primeira NFe complementar em homologação. `Produto.descricao` pode chegar com
  espaços de sobra (dado migrado do legado, coluna CHAR de largura fixa no Firebird); o
  schema da NFe proíbe isso em `xProd`. Corrigido com `.trim()` em `NfeXmlBuilder.
  construirDet` — não é bug específico de complementar, qualquer nota usando um produto
  assim teria o mesmo problema, só não tinha aparecido ainda. Achado validando o XML exato
  contra o XSD oficial baixado de `github.com/nfephp-org/sped-nfe` (mesma técnica de
  antes) — nessa mesma checagem, `IBSCBS`/`vItem`/`IBSCBSTot` também acusaram erro, mas
  confirmado que esse mirror específico do XSD não conhece o grupo `IBSCBS` (zero
  ocorrências no arquivo) — falso positivo de schema desatualizado pra Reforma Tributária,
  não bug real (produção já validou essa estrutura contra 176 notas reais antes).
- **Endpoints SP** conferidos ao vivo em 2026-08-17 (emissão) e 2026-09-01
  (`NFeRecepcaoEvento4`, cancelamento), mas SEFAZ muda URL ocasionalmente — reconferir
  se a conexão falhar com erro de rede antes de suspeitar de outra coisa.
- **Canonicalização da assinatura** — um espaço a mais invalida a assinatura; testar
  contra homologação antes de qualquer nota de produção. **Confirmado funcionando**
  pra `infNFe` (emissão, 2026-08-18), `infEvento` (cancelamento, 2026-09-01) e `infInut`
  (inutilização, 2026-09-01) — mesma técnica de assinatura em
  `NfeXmlSigner.assinarElemento`, só muda a tag.
- **`tpNF` sempre "1" (saída), independente do CFOP** (`NfeXmlBuilder.construirIde`) —
  bug real encontrado em 2026-09-01 testando uma nota de "Compra de energia elétrica"
  (CFOP 1252, que começa em "1" = entrada): a SEFAZ rejeitou com `cStat=770 "CFOP
  Inexistente [... Tabela de CFOP(NT) está malformada ...]"`, mensagem confusa que na
  prática significa "CFOP de entrada não existe na tabela de saída". Simplesmente uma
  consequência do escopo já declarado ("NFe de entrada de terceiros — fica pra depois"),
  mas vale deixar registrado: qualquer nota com CFOP começando em 1/2/3 vai ser rejeitada
  hoje, sem mensagem clara do motivo. Corrigir (`tpNF` derivado do primeiro dígito do
  CFOP, ou validação prévia bloqueando CFOP de entrada) quando entrada entrar em escopo.

## O que falta (próximas rodadas)

- Validar/bloquear CFOP de entrada antes de montar o XML (ver "tpNF sempre 1" acima).
- Outros UFs além de SP.
- ICMS-ST no Simples (CSOSN 201/202/203).
- Frete/transportador em `NotaSaida`.
- Diferimento/devolução de tributo no bloco IBS/CBS.
- Criptografia da senha do certificado.
- Ver também `docs/REFORMA-TRIBUTARIA-IBS-CBS.md` (devolução refletindo a operação
  original, backfill de `Produto.classTrib`).
