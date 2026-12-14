package br.com.axialsoftware.axctg3.service.fiscal;

import br.com.axialsoftware.axctg3.entity.cadastros.Empresa;
import br.com.axialsoftware.axctg3.entity.cadastros.Parceiro;
import br.com.axialsoftware.axctg3.entity.cadastros.Transportadora;
import br.com.axialsoftware.axctg3.entity.enums.AmbienteNfe;
import br.com.axialsoftware.axctg3.entity.enums.CodRegimeTributario;
import br.com.axialsoftware.axctg3.entity.enums.CstPisCofins;
import br.com.axialsoftware.axctg3.entity.enums.FinNfe;
import br.com.axialsoftware.axctg3.entity.enums.ModFrete;
import br.com.axialsoftware.axctg3.entity.fiscal.ItemNotaSaida;
import br.com.axialsoftware.axctg3.entity.fiscal.NaturezaOperacao;
import br.com.axialsoftware.axctg3.entity.fiscal.NotaSaida;
import br.com.axialsoftware.axctg3.entity.fiscal.Produto;
import br.com.axialsoftware.axctg3.entity.financeiro.TituloReceber;
import br.com.axialsoftware.axctg3.entity.tabelas.AliquotaIbsCbs;
import br.com.axialsoftware.axctg3.entity.tabelas.ClassTrib;
import br.com.axialsoftware.axctg3.entity.tabelas.ClassificacaoFiscal;
import br.com.axialsoftware.axctg3.entity.tabelas.TabelaIbpt;
import io.jmix.core.DataManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * Constrói o XML da NFe 4.00 (grupo {@code infNFe}, ainda sem assinatura — ver {@link
 * NfeXmlSigner}) a partir de {@link NotaSaida}/{@link ItemNotaSaida}, pra emissão própria
 * (docs/EMISSAO-NFE.md). Espelha exatamente os grupos e nomes de tag que {@link
 * NfeXmlParser} sabe ler de volta — depois de assinada e autorizada, a NFe emitida vira só
 * mais um XML que passa pelo mesmo parser (não existe um segundo mapeador entidade→XML e
 * XML→entidade fazendo a mesma coisa em paralelo).
 *
 * <p>Mesmo recorte de escopo do {@code Nfe}/{@code NfeItem} (ver Javadoc deles): sem
 * retirada/entrega/autXML/detExport/compra/cana/rastro/med/arma/veicProd/comb/
 * ISSQNtot/infIntermed/infRespTec/reboque/vagao/balsa/NVE/DI. {@code NFref} tem suporte
 * parcial desde a NFe Complementar (2026-09): só {@code refNFe} de referência simples
 * (ver {@code construirIde}), sem os demais sub-grupos. Simplificações adicionais
 * específicas da emissão própria (primeira versão, docs/EMISSAO-NFE.md tem a lista
 * completa): sem diferimento/devolução de tributo no bloco IBS/CBS (fica zerado), sem
 * ICMS-ST no Simples (CSOSN 201/202/203 recusados), frete/transportador não
 * modelados em {@code NotaSaida} (modFrete fixo em 9 = sem transporte).
 */
@Service
public class NfeXmlBuilder {

    private static final String NS_NFE = NfeXml.NS_NFE;
    private static final DateTimeFormatter DATA_HORA = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private final DataManager dataManager;
    private final NfeChaveService chaveService;
    private final TributosAproximadosService tributosAproximadosService;

    // DIAGNÓSTICO TEMPORÁRIO (2026-08-17, ver [[emissao-nfe-propria]]): homologação SEFAZ-SP
    // ainda valida a nota contra o pacote de schema PL_008i2 (anterior à Reforma
    // Tributária — confirmado pelo verAplic da resposta), enquanto produção já está em
    // PL009_V4 (com IBS/CBS, estrutura conferida contra 173 notas reais aceitas). Com essa
    // flag em false, pula IBSCBS/IBSCBSTot/vItem só pra isolar se o resto do XML passa no
    // schema antigo de homologação. Restaurar (deletar a flag e sempre incluir) assim que
    // SEFAZ-SP atualizar homologação, ou quando o teste passar a ser feito em produção.
    @Value("${axctg3.nfe.incluir-reforma-tributaria:true}")
    private boolean incluirReformaTributaria;

    public NfeXmlBuilder(DataManager dataManager, NfeChaveService chaveService,
                         TributosAproximadosService tributosAproximadosService) {
        this.dataManager = dataManager;
        this.chaveService = chaveService;
        this.tributosAproximadosService = tributosAproximadosService;
    }

    public record Resultado(Document documento, String chave) {
    }

    public Resultado construir(NotaSaida notaSaida) {
        Empresa empresa = notaSaida.getNatureza() == null ? null : buscarEmpresa(notaSaida);
        if (empresa == null) {
            throw new IllegalStateException("Empresa da nota não encontrada (codEmpresa=" + notaSaida.getCodEmpresa() + ")");
        }
        if (empresa.getCrt() == null || empresa.getAmbienteNfe() == null) {
            throw new IllegalStateException(
                    "Empresa sem regime tributário (CRT) ou ambiente de NFe configurado — ver aba \"Emissão NFe\" do cadastro");
        }
        if (empresa.getMunicipio() == null) {
            throw new IllegalStateException("Empresa sem município cadastrado — necessário pra cUF/cMunFG da NFe");
        }
        String cnpjSoDigitos = empresa.getCnpj() == null ? "" : empresa.getCnpj().replaceAll("\\D", "");
        if (cnpjSoDigitos.length() != 14) {
            throw new IllegalStateException(
                    "Empresa sem CNPJ válido cadastrado — necessário pra montar a chave de acesso da NFe");
        }
        // IE do emitente é obrigatória no schema (padrão [0-9]{2,14}|ISENTO, sem minOccurs="0")
        // — confirmado validando contra o XSD oficial em 2026-08-17; empresa sem IE precisa do
        // literal "ISENTO" cadastrado, não campo vazio.
        if (empresa.getInscEst() == null || empresa.getInscEst().isBlank()) {
            throw new IllegalStateException(
                    "Empresa sem Inscrição Estadual cadastrada — preencha com o número ou, se isenta, "
                            + "com o texto \"ISENTO\" (aba \"Emissão NFe\" do cadastro)");
        }
        if (notaSaida.getItens() == null || notaSaida.getItens().isEmpty()) {
            throw new IllegalStateException("Nota de saída sem itens");
        }
        String serieTexto = notaSaida.getSerie() == null ? "" : notaSaida.getSerie().trim();
        Integer serie;
        try {
            serie = Integer.valueOf(serieTexto);
        } catch (NumberFormatException e) {
            throw new IllegalStateException(
                    "Série da nota inválida (\"" + notaSaida.getSerie() + "\") — informe um número na aba de dados da nota");
        }

        Document doc = novoDocumento();
        Integer cUf = UfIbge.codigo(empresa.getMunicipio().getUf());
        Integer tpEmis = 1;
        // dhEmi é "agora" (momento real da transmissão pra SEFAZ, não a data de emissão
        // gravada na nota — que pode ser bem anterior, ver dhSaiEnt/dataSaida) — e o campo
        // AAMM da chave de acesso TEM que vir do mesmo ano/mês desse dhEmi, senão a SEFAZ
        // rejeita com cStat=502 "Campo Id não corresponde à concatenação dos campos
        // correspondentes" (confirmado 2026-08-17: usar notaSaida.getDataEmissao() aqui
        // gerava AAMM=0607/julho enquanto dhEmi ia com agosto). Calculado uma vez só e
        // repassado pra construirIde() em vez de cada um chamar OffsetDateTime.now() por
        // conta própria.
        OffsetDateTime dhEmi = OffsetDateTime.now(ZoneOffset.of("-03:00")).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Integer cNf = resolverCNf(notaSaida, dhEmi);
        String chave = chaveService.gerarChave(cUf, dhEmi.toLocalDate(), empresa.getCnpj(),
                55, serie, notaSaida.getNumero(), tpEmis, cNf);
        int cDv = Integer.parseInt(chave.substring(43));

        // xmlns não é setAttribute manual: com createElementNS o elemento já carrega o
        // namespace de verdade (Node.getNamespaceURI()), e é isso que a canonicalização do
        // XML-DSig (NfeXmlSigner) precisa pra calcular o mesmo digest que a SEFAZ recalcula
        // ao validar — setAttribute("xmlns", ...) só escrevia o texto "xmlns=..." sem o nó
        // de namespace por trás, causando cStat=297 "Assinatura difere do calculado" (ver
        // [[emissao-nfe-propria]]) porque o C14N incluso, que herda o namespace do
        // ancestral NFe para dentro do infNFe assinado, não enxergava esse namespace herdado
        // num documento não-namespace-aware.
        Element nfeEl = doc.createElementNS(NS_NFE, "NFe");
        doc.appendChild(nfeEl);

        Element infNFe = doc.createElementNS(NS_NFE, "infNFe");
        infNFe.setAttribute("Id", "NFe" + chave);
        infNFe.setAttribute("versao", "4.00");
        nfeEl.appendChild(infNFe);

        infNFe.appendChild(construirIde(doc, notaSaida, empresa, cUf, cNf, cDv, tpEmis, dhEmi));
        infNFe.appendChild(construirEmit(doc, empresa));
        infNFe.appendChild(construirDest(doc, notaSaida.getParceiro(), empresa.getAmbienteNfe()));

        // Alíquota-teste nacional do ano de emissão (LC 214/2025) — busca uma vez só e
        // repassa adiante; ver Javadoc de aliqIbsUfEfetiva()/aliqCbsEfetiva() sobre por que
        // isso entra como fallback e não como valor sempre usado.
        AliquotaIbsCbs aliquotaTeste = buscarAliquotaIbsCbs(dhEmi.getYear());
        exigirAliquotaCrt2(empresa, aliquotaTeste, dhEmi.getYear());

        BigDecimal totalVIbs = BigDecimal.ZERO;
        BigDecimal totalVIbsUf = BigDecimal.ZERO;
        BigDecimal totalVIbsMun = BigDecimal.ZERO;
        BigDecimal totalVCbs = BigDecimal.ZERO;
        BigDecimal totalBaseIbsCbs = BigDecimal.ZERO;
        RateioItem totalRateio = RateioItem.ZERO;

        // Tributos aproximados (Lei 12.741/2012) — ver TributosAproximadosService. Tabela
        // IBPT carregada uma vez só pros NCMs da nota inteira.
        Map<String, TabelaIbpt> ibptPorNcm = tributosAproximadosService.carregar(
                empresa.getMunicipio().getUf(),
                notaSaida.getItens().stream()
                        .map(i -> i.getProduto().getClassificacaoFiscal())
                        .filter(java.util.Objects::nonNull)
                        .map(ClassificacaoFiscal::getCodNcm)
                        .collect(java.util.stream.Collectors.toSet()));
        TributosAproximadosService.Valor totalTributos = TributosAproximadosService.Valor.ZERO;
        BigDecimal baseTributos = BigDecimal.ZERO;
        String chaveIbpt = null;

        int nItem = 1;
        for (ItemNotaSaida item : notaSaida.getItens()) {
            RateioItem rateio = calcularRateioItem(item, notaSaida, icmsNoSimples(empresa));
            IbsCbsItem ibsCbs = calcularIbsCbs(item, notaSaida.getNatureza(), aliquotaTeste, rateio, ibsCrt2(empresa));
            TributosAproximadosService.Valor tributosItem = TributosAproximadosService.Valor.ZERO;
            if (!Boolean.TRUE.equals(item.getForaDoTotal())
                    && tributosAproximadosService.aplicavel(notaSaida.getNatureza(), item.getCfop())) {
                ClassificacaoFiscal cf = item.getProduto().getClassificacaoFiscal();
                TabelaIbpt linhaIbpt = cf == null ? null : ibptPorNcm.get(cf.getCodNcm());
                BigDecimal vItem = simplesNacional(empresa)
                        ? (item.getSubTotal() == null ? BigDecimal.ZERO : item.getSubTotal())
                        : valorVItem(item, ibsCbs, rateio, false);
                tributosItem = tributosAproximadosService.calcular(linhaIbpt, vItem);
                if (linhaIbpt != null) {
                    baseTributos = baseTributos.add(vItem);
                    chaveIbpt = linhaIbpt.getChave();
                }
            }
            totalTributos = totalTributos.somar(tributosItem);
            Element det = construirDet(doc, item, empresa, notaSaida.getNatureza(), nItem, ibsCbs, rateio,
                    tributosItem.total());
            infNFe.appendChild(det);
            totalVIbsUf = totalVIbsUf.add(ibsCbs.vIbsUf());
            totalVIbsMun = totalVIbsMun.add(ibsCbs.vIbsMun());
            totalVIbs = totalVIbs.add(ibsCbs.vIbs());
            totalVCbs = totalVCbs.add(ibsCbs.vCbs());
            totalBaseIbsCbs = totalBaseIbsCbs.add(ibsCbs.base());
            totalRateio = totalRateio.somar(rateio);
            nItem++;
        }

        infNFe.appendChild(construirTotal(doc, notaSaida, reformaTributaria(empresa), totalVIbs, totalVIbsUf, totalVIbsMun, totalVCbs, totalRateio,
                totalTributos.total(), totalBaseIbsCbs));
        infNFe.appendChild(construirTransp(doc, notaSaida));
        List<TituloReceber> titulos = buscarTitulos(notaSaida);
        // CRT 2 com IBS: a fatura cobra o vNFTot (vNF + IBS), como os títulos — ver valorACobrar
        BigDecimal valorFatura = ibsCrt2(empresa) && reformaTributaria(empresa)
                ? notaSaida.getValor().add(totalVIbs).add(totalVCbs) : notaSaida.getValor();
        Element cobr = construirCobr(doc, notaSaida, titulos, valorFatura);
        if (cobr != null) {
            infNFe.appendChild(cobr);
        }
        infNFe.appendChild(construirPag(doc, titulos));
        // Na ordem do f_nfe.pas: observação da nota, texto do Simples, texto da mensagem padrão;
        // depois os tributos aproximados.
        // Mensagem padrão que já traz os incisos I/II do Simples: o III (crédito) vem logo
        // depois dela, para a ordem I, II, III não se inverter (NF 12784 da GB, 2026-10-27).
        String textoMensagem = notaSaida.getMensagem() == null ? null : notaSaida.getMensagem().getTexto();
        boolean mensagemComSimples = falaDoSimples(textoMensagem);
        String textoSimples = simplesNacional(empresa)
                ? textoSimplesNacional(notaSaida, !mensagemComSimples, empresa.getCrt()) : null;
        Element infAdic = construirInfAdic(doc, juntarTextos(
                notaSaida.getComplementoMensagem(),
                mensagemComSimples ? null : textoSimples,
                textoMensagem,
                mensagemComSimples ? textoSimples : null,
                tributosAproximadosService.textoInfCpl(totalTributos, baseTributos, chaveIbpt)));
        if (infAdic != null) {
            infNFe.appendChild(infAdic);
        }

        return new Resultado(doc, chave);
    }

    /**
     * Valor que os títulos a receber da nota cobram: o vNF; na empresa do CRT 2 com
     * {@code Empresa.informarIbsCrt2} ligado, o vNFTot (vNF + IBS, CBS fica no DAS) — o
     * manual do contador da GB para 2027 manda o boleto pelo total com IBS (decidido com o
     * usuário 2026-12-14). Mesma conta do {@link #construir}, com a alíquota do ano corrente
     * (os títulos são gerados logo antes do XML, ver {@code NfeEmissaoService}).
     */
    public BigDecimal valorACobrar(NotaSaida notaSaida) {
        BigDecimal valor = notaSaida.getValor() == null ? BigDecimal.ZERO : notaSaida.getValor();
        Empresa empresa = buscarEmpresa(notaSaida);
        if (empresa == null || !ibsCrt2(empresa) || !reformaTributaria(empresa)
                || notaSaida.getItens() == null) {
            return valor;
        }
        int ano = OffsetDateTime.now(ZoneOffset.of("-03:00")).getYear();
        AliquotaIbsCbs aliquotaTeste = buscarAliquotaIbsCbs(ano);
        exigirAliquotaCrt2(empresa, aliquotaTeste, ano);
        for (ItemNotaSaida item : notaSaida.getItens()) {
            RateioItem rateio = calcularRateioItem(item, notaSaida, false);
            IbsCbsItem ibsCbs = calcularIbsCbs(item, notaSaida.getNatureza(), aliquotaTeste, rateio, true);
            valor = valor.add(ibsCbs.vIbs()).add(ibsCbs.vCbs());
        }
        return valor;
    }

    private void exigirAliquotaCrt2(Empresa empresa, AliquotaIbsCbs aliquotaTeste, int ano) {
        if (ibsCrt2(empresa) && reformaTributaria(empresa) && aliquotaTeste == null) {
            throw new IllegalStateException("Sem alíquotas de IBS/CBS cadastradas para " + ano
                    + " — cadastre em Tabelas > Alíquotas IBS/CBS por ano (o CRT 2 com IBS ligado precisa delas)");
        }
    }

    /**
     * Reaproveita o {@code cNF} de uma tentativa de emissão anterior não confirmada
     * ({@code NotaSaida.chaveTentativa}, gravada por {@code NfeEmissaoService} antes de
     * assinar/transmitir) em vez de sortear outro — mesma chave numa reemissão evita
     * duplicidade quando a tentativa anterior tinha sido autorizada e só a resposta da
     * SEFAZ se perdeu (a SEFAZ rejeita o reenvio da MESMA chave como cStat=539
     * "Duplicidade de NF-e", em vez de autorizar duas NFe pro mesmo número). Só reaproveita
     * se o AAMM da chave antiga ainda bate com o mês/ano de {@code dhEmi} agora — chave de
     * mês anterior geraria a mesma inconsistência do cStat=502 já corrigido (chave e
     * {@code dhEmi} têm que concordar); nesse caso, sorteia um {@code cNF} novo (tentativa
     * antiga presumida resolvida ou abandonada há tempo demais pra ainda fazer sentido).
     */
    private Integer resolverCNf(NotaSaida notaSaida, OffsetDateTime dhEmi) {
        String chaveTentativa = notaSaida.getChaveTentativa();
        if (chaveTentativa != null && chaveTentativa.length() == 44) {
            String aammAtual = String.format("%02d%02d", dhEmi.getYear() % 100, dhEmi.getMonthValue());
            if (chaveService.extrairAamm(chaveTentativa).equals(aammAtual)) {
                return chaveService.extrairCNf(chaveTentativa);
            }
        }
        return chaveService.gerarCNf();
    }

    // ---- empresa/emitente ----

    private Empresa buscarEmpresa(NotaSaida notaSaida) {
        return dataManager.load(Empresa.class)
                .query("select e from Empresa e where e.codigo = :codigo")
                .parameter("codigo", notaSaida.getCodEmpresa())
                .optional()
                .orElse(null);
    }

    // ---- ide ----

    private Element construirIde(Document doc, NotaSaida notaSaida, Empresa empresa, Integer cUf,
                                  Integer cNf, int cDv, Integer tpEmis, OffsetDateTime dhEmi) {
        Element ide = doc.createElementNS(NS_NFE, "ide");
        text(doc, ide, "cUF", cUf);
        text(doc, ide, "cNF", String.format("%08d", cNf));
        text(doc, ide, "natOp", notaSaida.getNatureza() != null ? notaSaida.getNatureza().getNome() : "");
        text(doc, ide, "mod", 55);
        text(doc, ide, "serie", notaSaida.getSerie().trim());
        text(doc, ide, "nNF", notaSaida.getNumero());
        // dhEmi recebido de construir() (mesmo valor usado pro AAMM da chave de acesso —
        // ver comentário lá) — truncatedTo(SECONDS) já aplicado na origem, porque
        // TDateTimeUTC no schema oficial não aceita fração de segundo.
        text(doc, ide, "dhEmi", DATA_HORA.format(dhEmi));
        // dhSaiEnt tem que ser >= dhEmi (rejeição cStat=506 "Data de Saída menor que a
        // Data de Emissão", confirmado 2026-08-17) — notaSaida.getDataSaida() é a data de
        // negócio da nota (pode ser bem anterior a "agora", que é quando a emissão de
        // verdade acontece). Mesmo padrão das 173 notas reais de produção conferidas (ver
        // [[nfe-xmls-reais-teste]]): lá dhSaiEnt nunca é anterior a dhEmi — quando a saída é
        // no mesmo dia, os dois batem exatamente. Aqui: usa a data de saída se ela já é
        // igual/posterior a dhEmi, senão cai pra dhEmi mesmo (não dá pra declarar uma saída
        // no passado quando a emissão de fato só está acontecendo agora).
        OffsetDateTime dataSaidaInicioDia = notaSaida.getDataSaida().atStartOfDay().atOffset(ZoneOffset.of("-03:00"));
        OffsetDateTime dhSaiEnt = dataSaidaInicioDia.isBefore(dhEmi) ? dhEmi : dataSaidaInicioDia;
        text(doc, ide, "dhSaiEnt", DATA_HORA.format(dhSaiEnt));
        text(doc, ide, "tpNF", 1);
        String ufDestino = notaSaida.getParceiro() != null && notaSaida.getParceiro().getEstado() != null
                ? notaSaida.getParceiro().getEstado() : empresa.getMunicipio().getUf();
        text(doc, ide, "idDest", empresa.getMunicipio().getUf().equalsIgnoreCase(ufDestino) ? 1 : 2);
        text(doc, ide, "cMunFG", empresa.getMunicipio().getCodigo());
        text(doc, ide, "tpImp", 1);
        text(doc, ide, "tpEmis", tpEmis);
        text(doc, ide, "cDV", cDv);
        text(doc, ide, "tpAmb", empresa.getAmbienteNfe().getId());
        FinNfe finNfe = notaSaida.getFinNfe() != null ? notaSaida.getFinNfe() : FinNfe.NORMAL;
        text(doc, ide, "finNFe", finNfe.getId());
        text(doc, ide, "indFinal", 0);
        // indPres=0 ("Não se aplica") é o valor exigido pra NFe complementar — é a própria
        // nota oficial do schema pra esse código ("...Nota Fiscal complementar ou de
        // ajuste..."), confirmado contra 7/7 complementares reais aceitas (finNFe=2,
        // verAplic SP_NFE_PL009_V4) em 2026-09-06: nenhuma delas tem indPres=9 nem
        // indIntermed — o grupo indIntermed (venda via marketplace) não se aplica quando a
        // operação em si "não se aplica" (indPres=0), por isso só emite pra nota normal.
        boolean complementar = finNfe == FinNfe.COMPLEMENTAR;
        text(doc, ide, "indPres", complementar ? 0 : 9);
        if (!complementar) {
            text(doc, ide, "indIntermed", 0);
        }
        text(doc, ide, "procEmi", 0);
        text(doc, ide, "verProc", "axctg3");
        // NFref/refNFe — chave da NFe original que esta nota complementa/ajusta/devolve.
        // Não amarrado a um finNfe específico (o schema aceita NFref com finNFe 2/3/4);
        // genérico o bastante pra servir qualquer finalidade futura sem mudar de novo.
        // Posição no schema: último grupo dentro de <ide>, depois de verProc/dhCont/xJust
        // (os dois últimos não usados aqui — só emissão normal/complementar, sem
        // contingência).
        if (notaSaida.getChaveNotaOriginal() != null && !notaSaida.getChaveNotaOriginal().isBlank()) {
            Element nfRef = doc.createElementNS(NS_NFE, "NFref");
            text(doc, nfRef, "refNFe", notaSaida.getChaveNotaOriginal().trim());
            ide.appendChild(nfRef);
        }
        return ide;
    }

    // ---- emit ----

    private Element construirEmit(Document doc, Empresa empresa) {
        Element emit = doc.createElementNS(NS_NFE, "emit");
        text(doc, emit, "CNPJ", somenteDigitos(empresa.getCnpj()));
        text(doc, emit, "xNome", empresa.getNome());
        text(doc, emit, "xFant", empresa.getApelido());
        Element ender = doc.createElementNS(NS_NFE, "enderEmit");
        text(doc, ender, "xLgr", vazioComo(empresa.getLogradouro(), ""));
        text(doc, ender, "nro", vazioComo(empresa.getNumero(), "S/N"));
        if (empresa.getComplemento() != null && !empresa.getComplemento().isBlank()) {
            text(doc, ender, "xCpl", empresa.getComplemento());
        }
        text(doc, ender, "xBairro", empresa.getBairro());
        text(doc, ender, "cMun", empresa.getMunicipio().getCodigo());
        text(doc, ender, "xMun", empresa.getMunicipio().getNome());
        text(doc, ender, "UF", empresa.getMunicipio().getUf());
        text(doc, ender, "CEP", somenteDigitos(empresa.getCep()));
        text(doc, ender, "cPais", 1058);
        text(doc, ender, "xPais", "BRASIL");
        emit.appendChild(ender);
        text(doc, emit, "IE", inscEstOuIsento(empresa.getInscEst()));
        text(doc, emit, "CRT", empresa.getCrt().getId());
        return emit;
    }

    // ---- dest ----

    private Element construirDest(Document doc, Parceiro parceiro, AmbienteNfe ambiente) {
        Element dest = doc.createElementNS(NS_NFE, "dest");
        String cnpjOuCpf = somenteDigitos(parceiro.getCnpj());
        if (cnpjOuCpf.length() == 11) {
            text(doc, dest, "CPF", cnpjOuCpf);
        } else {
            text(doc, dest, "CNPJ", cnpjOuCpf);
        }
        // Homologação exige literalmente essa razão social no destinatário — não é dado
        // real, é validação da própria SEFAZ (rejeição cStat=598, confirmado 2026-08-17);
        // sem isso a nota nunca autoriza em ambiente de teste, mesmo com tudo mais certo.
        text(doc, dest, "xNome", ambiente == AmbienteNfe.HOMOLOGACAO
                ? "NF-E EMITIDA EM AMBIENTE DE HOMOLOGACAO - SEM VALOR FISCAL"
                : parceiro.getNome());
        Element ender = doc.createElementNS(NS_NFE, "enderDest");
        text(doc, ender, "xLgr", vazioComo(parceiro.getLogradouro(), ""));
        // nro é obrigatório no schema (sem ele: cStat=225); parceiro importado do legado com
        // número 0 fica sem número — 2026-10-30, Seara na 1ª nota do José
        text(doc, ender, "nro", vazioComo(parceiro.getNumero(), "S/N"));
        if (parceiro.getComplemento() != null && !parceiro.getComplemento().isBlank()) {
            text(doc, ender, "xCpl", parceiro.getComplemento());
        }
        text(doc, ender, "xBairro", parceiro.getBairro());
        text(doc, ender, "cMun", parceiro.getMunicipio() != null ? parceiro.getMunicipio().getCodigo() : null);
        text(doc, ender, "xMun", parceiro.getMunicipio() != null ? parceiro.getMunicipio().getNome() : null);
        text(doc, ender, "UF", parceiro.getEstado());
        text(doc, ender, "CEP", somenteDigitos(parceiro.getCep()));
        text(doc, ender, "cPais", 1058);
        text(doc, ender, "xPais", "BRASIL");
        dest.appendChild(ender);
        String inscricao = parceiro.getInscricao();
        if (inscricao == null || inscricao.isBlank()) {
            text(doc, dest, "indIEDest", 9);
        } else {
            text(doc, dest, "indIEDest", 1);
            text(doc, dest, "IE", somenteDigitos(inscricao));
        }
        return dest;
    }

    // ---- det (item) ----

    private Element construirDet(Document doc, ItemNotaSaida item, Empresa empresa, NaturezaOperacao natureza, int nItem,
                                  IbsCbsItem ibsCbs, RateioItem rateio, BigDecimal vTotTrib) {
        Element det = doc.createElementNS(NS_NFE, "det");
        det.setAttribute("nItem", String.valueOf(nItem));

        Element prod = doc.createElementNS(NS_NFE, "prod");
        text(doc, prod, "cProd", item.getProduto().getCodigo());
        text(doc, prod, "cEAN", "SEM GTIN");
        // trim: o schema rejeita xProd com espaço em branco à frente/atrás (padrão
        // "[!-ÿ]{1}[ -ÿ]*[!-ÿ]{1}|[!-ÿ]{1}" — tem que começar/terminar com caractere
        // não-espaço). Produto.descricao pode chegar com espaços de sobra (dado migrado
        // do legado, coluna CHAR de largura fixa no Firebird) — cStat=225 genérico
        // confirmado em homologação 2026-09-03, achado validando o XML contra o XSD
        // oficial (mesma técnica de [[emissao-nfe-propria]]).
        text(doc, prod, "xProd", item.getProduto().getDescricao().trim());
        text(doc, prod, "NCM", item.getProduto().getClassificacaoFiscal() != null
                ? item.getProduto().getClassificacaoFiscal().getCodNcm() : "00000000");
        // cBenef fica em prod, não em imposto/ICMS, apesar de depender do CST do ICMS —
        // ver Javadoc de cBenefDoItem().
        text(doc, prod, "cBenef", cBenefDoItem(item, natureza, icmsNoSimples(empresa)));
        text(doc, prod, "CFOP", item.getCfop());
        text(doc, prod, "uCom", vazioComo(item.getProduto().getUnidade(), "UN"));
        text(doc, prod, "qCom", dec(item.getQuantidade(), 4));
        text(doc, prod, "vUnCom", dec(item.getValorUnitario(), 10));
        text(doc, prod, "vProd", dec(item.getSubTotal(), 2));
        text(doc, prod, "cEANTrib", "SEM GTIN");
        text(doc, prod, "uTrib", vazioComo(item.getProduto().getUnidade(), "UN"));
        text(doc, prod, "qTrib", dec(item.getQuantidade(), 4));
        text(doc, prod, "vUnTrib", dec(item.getValorUnitario(), 10));
        // vFrete/vSeg/vDesc/vOutro por item — SEFAZ confere que o somatório desses valores
        // nos itens bate com total/ICMSTot (rejeição cStat=535 "Total do Frete difere do
        // somatório dos itens", confirmado 2026-08-18: total vinha de notaSaida.getFrete()
        // mas nenhum item carregava vFrete, então a soma dos itens dava zero). Desde
        // 2026-09-14 esses valores são RATEADOS a partir do cabeçalho (vProd do item /
        // vProd da nota, ver calcularRateioItem) em vez de lidos de um campo próprio do
        // item — o total do rateio é usado tal e qual no ICMSTot (construirTotal), então
        // os dois lados batem por construção. Só emite quando != 0 (campos opcionais).
        if (rateio.frete().compareTo(BigDecimal.ZERO) != 0) {
            text(doc, prod, "vFrete", dec(rateio.frete(), 2));
        }
        if (rateio.seguro().compareTo(BigDecimal.ZERO) != 0) {
            text(doc, prod, "vSeg", dec(rateio.seguro(), 2));
        }
        if (rateio.desconto().compareTo(BigDecimal.ZERO) != 0) {
            text(doc, prod, "vDesc", dec(rateio.desconto(), 2));
        }
        if (rateio.despesas().compareTo(BigDecimal.ZERO) != 0) {
            text(doc, prod, "vOutro", dec(rateio.despesas(), 2));
        }
        // indTot=0: retorno do material do cliente (ItemNotaSaida.foraDoTotal) — fora do
        // vProd/vNF, que NotaSaidaService já soma sem ele.
        text(doc, prod, "indTot", Boolean.TRUE.equals(item.getForaDoTotal()) ? 0 : 1);
        det.appendChild(prod);

        Element imposto = doc.createElementNS(NS_NFE, "imposto");
        text(doc, imposto, "vTotTrib", dec(vTotTrib, 2));
        imposto.appendChild(construirIcms(doc, item, empresa, rateio));
        Element ipi = construirIpi(doc, item);
        if (ipi != null) {
            imposto.appendChild(ipi);
        }
        boolean simples = simplesNacional(empresa);
        imposto.appendChild(construirPis(doc, item, natureza, simples));
        imposto.appendChild(construirCofins(doc, item, natureza, simples));
        if (reformaTributaria(empresa)) {
            imposto.appendChild(construirIbsCbs(doc, ibsCbs));
        }
        det.appendChild(imposto);

        // infAdProd (informação adicional do produto) — elemento do schema BASE da NFe
        // 4.00 (TDet), tem que vir logo depois de imposto/impostoDevol e ANTES de vItem:
        // vItem é uma extensão da Reforma Tributária (grupo acrescentado ao final do tipo
        // base por complexContent/extension), então só é válido depois de todo o conteúdo
        // do tipo base — colocá-lo antes de infAdProd rejeita o lote com cStat=225 "Falha
        // no Schema XML" (confirmado em homologação-SP 2026-09-17). Só emitido quando o
        // operador digitou algo em ItemNotaSaida.descricaoComplementar.
        if (item.getDescricaoComplementar() != null && !item.getDescricaoComplementar().isBlank()) {
            text(doc, det, "infAdProd", item.getDescricaoComplementar().trim());
        }

        if (reformaTributaria(empresa)) {
            // vItem (valor total do item já com IBS/CBS somado) — grupo novo da Reforma
            // Tributária, sibling de imposto, confirmado obrigatório em 30/30 notas reais de
            // teste com IBSCBS (ver conversa 2026-08-17); mesma fórmula do vNFTot do total.
            text(doc, det, "vItem", dec(valorVItem(item, ibsCbs, rateio, ibsCrt2(empresa)), 2));
        }

        return det;
    }

    // Também é a base do vTotTrib (tributos aproximados), calculada mesmo com a flag de
    // Reforma Tributária desligada — aí só a tag vItem deixa de sair no XML. No CRT 2 o
    // vItem leva também frete/seguro/despesas/desconto rateados e o IPI, pra soma dos
    // itens bater com o vNFTot (vNF + IBS) que vai na fatura; o regime normal continua
    // como foi aceito em homologação (subtotal + IBS + CBS).
    private BigDecimal valorVItem(ItemNotaSaida item, IbsCbsItem ibsCbs, RateioItem rateio, boolean crt2) {
        BigDecimal valor = (item.getSubTotal() == null ? BigDecimal.ZERO : item.getSubTotal())
                .add(ibsCbs.vIbs())
                .add(ibsCbs.vCbs());
        if (crt2) {
            valor = valor.add(rateio.frete()).add(rateio.seguro()).add(rateio.despesas()).subtract(rateio.desconto());
            if (item.getValorIpi() != null) {
                valor = valor.add(item.getValorIpi());
            }
        }
        return valor;
    }

    /**
     * Rateio de frete/seguro/desconto/despesas do cabeçalho por item — pedido do usuário
     * 2026-09-14: esses valores só existem no cabeçalho da {@link NotaSaida}, mas o
     * schema da NFe exige (e a SEFAZ confere) que o somatório por item bata com o total.
     * Ratear proporcionalmente ao vProd do item também é o critério pedido ("o rateio é
     * feito pelo vProd do item dividido pelo vProd da nota"). Calculado só na emissão —
     * não persiste em {@link ItemNotaSaida} nem aparece na aba "Valores calculados" da
     * tela, mesmo espírito do cálculo "ao vivo" de IBS/CBS.
     * <p>
     * Frete/seguro/despesas somam à base do ICMS e desconto subtrai (art. 13 §1º da LC
     * 87/96 — compõem a base de cálculo quando cobrados do destinatário); o valor do
     * ICMS é recalculado sobre essa base ajustada com a mesma alíquota já resolvida pra
     * o item ({@link ItemNotaSaida#getAliqIcms()}, que já reflete
     * {@code NaturezaOperacao.aliqIcms} — ver {@code ItemNotaSaidaTributacaoService}).
     */
    private record RateioItem(BigDecimal frete, BigDecimal seguro, BigDecimal desconto, BigDecimal despesas,
                               BigDecimal baseIcms, BigDecimal valorIcms) {
        private static final RateioItem ZERO = new RateioItem(
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);

        private RateioItem somar(RateioItem outro) {
            return new RateioItem(
                    frete.add(outro.frete),
                    seguro.add(outro.seguro),
                    desconto.add(outro.desconto),
                    despesas.add(outro.despesas),
                    baseIcms.add(outro.baseIcms),
                    valorIcms.add(outro.valorIcms));
        }
    }

    private RateioItem calcularRateioItem(ItemNotaSaida item, NotaSaida notaSaida, boolean simples) {
        BigDecimal totalVProd = notaSaida.getValorMercadoria();
        // item fora do total não recebe rateio — o total do rateio tem que bater com o
        // vProd da nota, que não o inclui
        BigDecimal vProdItem = item.getSubTotal() == null || Boolean.TRUE.equals(item.getForaDoTotal())
                ? BigDecimal.ZERO : item.getSubTotal();
        // nota com vProd total zerado (ex.: todos os itens a custo zero) — sem base pra
        // ratear, cada item fica sem parcela nenhuma em vez de dividir por zero.
        BigDecimal fator = (totalVProd == null || totalVProd.compareTo(BigDecimal.ZERO) == 0)
                ? BigDecimal.ZERO
                : vProdItem.divide(totalVProd, 10, RoundingMode.HALF_UP);

        BigDecimal frete = rateado(notaSaida.getFrete(), fator);
        BigDecimal seguro = rateado(notaSaida.getSeguro(), fator);
        BigDecimal desconto = rateado(notaSaida.getDesconto(), fator);
        BigDecimal despesas = rateado(notaSaida.getDespesas(), fator);

        // Base/valor de ICMS só entram no rateio (e daí no ICMSTot) quando o grupo ICMS do
        // item leva vBC/vICMS do rateio no XML — ver construirIcms. CST 40/41/50/60, 51
        // (vBC 0.00 fixo) e qualquer CSOSN do Simples saem sem isso, e somar a base
        // deles no total dá cStat=531 "Total da BC ICMS difere do somatório dos itens"
        // (nota de doação CST 41 em homologação, 2026-09-24).
        if (!icmsProprioNoXml(item, simples)) {
            return new RateioItem(frete, seguro, desconto, despesas, BigDecimal.ZERO, BigDecimal.ZERO);
        }
        BigDecimal baseIcmsPuro = item.getBaseIcms() == null ? BigDecimal.ZERO : item.getBaseIcms();
        BigDecimal baseIcms = baseIcmsPuro.add(frete).add(seguro).add(despesas).subtract(desconto);
        BigDecimal aliq = item.getAliqIcms() == null ? BigDecimal.ZERO : item.getAliqIcms();
        BigDecimal valorIcms = baseIcms.multiply(aliq).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);

        return new RateioItem(frete, seguro, desconto, despesas, baseIcms, valorIcms);
    }

    // Espelha os ramos de construirIcms que escrevem vBC/vICMS a partir do rateio.
    private boolean icmsProprioNoXml(ItemNotaSaida item, boolean simples) {
        if (simples) {
            return false;
        }
        return switch (resolverCstIcms(item, false)) {
            case "40", "41", "50", "51", "60" -> false;
            default -> true;
        };
    }

    private BigDecimal rateado(BigDecimal valorTotal, BigDecimal fator) {
        if (valorTotal == null || valorTotal.compareTo(BigDecimal.ZERO) == 0) {
            return BigDecimal.ZERO;
        }
        return valorTotal.multiply(fator).setScale(2, RoundingMode.HALF_UP);
    }

    /** CST/CSOSN de ICMS efetivo do item — "102" (Simples) ou "40" como default quando
     * {@link ItemNotaSaida#getCst()} vem vazio, senão o valor gravado. Extraído de {@link
     * #construirIcms} pra ser reaproveitado por {@link #cBenefDoItem} (o código de
     * benefício fiscal depende do mesmo CST resolvido). */
    private String resolverCstIcms(ItemNotaSaida item, boolean simples) {
        return item.getCst() == null || item.getCst().isBlank()
                ? (simples ? "102" : "40") : item.getCst().trim();
    }

    /** IBSCBS/IBSCBSTot/vItem/vNFTot saem pro regime normal e, com a chave da empresa
     * ligada, pro CRT 2. O CRT 1 não informa o grupo — os XMLs da GB autorizados pelo legado
     * até jul/2026 vêm todos sem ele, e a NT 2025.002-RTC dispensa CRT 1/2/4 (v1.20). */
    private boolean reformaTributaria(Empresa empresa) {
        return incluirReformaTributaria && (!simplesNacional(empresa) || ibsCrt2(empresa));
    }

    /** Optante do Simples (CRT 1 ou 2): PIS/COFINS no DAS e texto do Simples no infCpl. */
    private boolean simplesNacional(Empresa empresa) {
        return empresa.getCrt() == CodRegimeTributario.SIMPLES_NACIONAL
                || empresa.getCrt() == CodRegimeTributario.SIMPLES_NACIONAL_EXCESSO_SUBLIMITE;
    }

    /** ICMS pelo Simples (CSOSN): só o CRT 1. O CRT 2 (excesso de sublimite) paga o ICMS
     * fora do DAS — CST da tabela B e ICMS destacado, como o regime normal (GB a partir de
     * 01/01/2027, manual do contador em docs/). */
    private boolean icmsNoSimples(Empresa empresa) {
        return empresa.getCrt() == CodRegimeTributario.SIMPLES_NACIONAL;
    }

    /** CRT 2 com o grupo IBS ligado no cadastro da empresa ({@code Empresa.informarIbsCrt2}). */
    private boolean ibsCrt2(Empresa empresa) {
        return empresa.getCrt() == CodRegimeTributario.SIMPLES_NACIONAL_EXCESSO_SUBLIMITE
                && Boolean.TRUE.equals(empresa.getInformarIbsCrt2());
    }

    /** Código de benefício fiscal (tabela CONFAZ, campo {@code prod/cBenef} — não é dentro
     * de {@code imposto/ICMS} apesar do nome sugerir), nesta ordem:
     * <ol>
     * <li>{@link Produto#getCodBeneficioFiscal()} preenchido: vai sempre, qualquer CST —
     * numa mesma nota pode haver itens tributados e itens isentos/com redução de base;</li>
     * <li>senão {@link NaturezaOperacao#getCodBeneficioFiscal()}, mas só em CST que carrega
     * benefício (20, 30, 40, 41, 50, 51, 53, 70, 90) — produtor rural: SP052600 com CST 51,
     * igual ao legado (2026-10-29, XMLs autorizados da Agropec);</li>
     * <li>senão "SP099999" em CST 40/41/50: a SEFAZ-SP rejeita sem cBenef nesses CST
     * (cStat=930, confirmado 2026-08-17), e é o mesmo valor usado em 573/573 itens com
     * CST 40/41 nas notas reais de produção já conferidas ([[nfe-xmls-reais-teste]]).</li>
     * </ol>
     * Fora disso, nada. Simples Nacional nunca usa os passos 2 e 3. */
    private String cBenefDoItem(ItemNotaSaida item, NaturezaOperacao natureza, boolean simples) {
        String doProduto = item.getProduto() == null ? null : preenchido(item.getProduto().getCodBeneficioFiscal());
        if (doProduto != null) {
            return doProduto;
        }
        if (simples) {
            return null;
        }
        String daNatureza = natureza == null ? null : preenchido(natureza.getCodBeneficioFiscal());
        return switch (resolverCstIcms(item, false)) {
            case "40", "41", "50" -> daNatureza != null ? daNatureza : "SP099999";
            case "20", "30", "51", "53", "70", "90" -> daNatureza;
            default -> null;
        };
    }

    private static String preenchido(String texto) {
        return texto == null || texto.isBlank() ? null : texto.trim();
    }

    private Element construirIcms(Document doc, ItemNotaSaida item, Empresa empresa, RateioItem rateio) {
        Element icms = doc.createElementNS(NS_NFE, "ICMS");
        boolean simples = icmsNoSimples(empresa);
        String codigo = resolverCstIcms(item, simples);

        Element variante;
        if (simples) {
            // O schema agrupa CSOSN no mesmo elemento: 102/103/300/400 saem em ICMSSN102
            // (confirmado nos XMLs da GB autorizados pelo legado: CSOSN 400 em ICMSSN102).
            String elementoIcms = switch (codigo) {
                case "101", "500", "900" -> codigo;
                case "102", "103", "300", "400" -> "102";
                case "201", "202", "203" -> throw new IllegalStateException("CSOSN " + codigo
                        + " (com ICMS-ST) ainda não é suportado na emissão — item " + item.getItem());
                default -> throw new IllegalStateException("Empresa do Simples Nacional exige CSOSN no item "
                        + item.getItem() + ", não CST \"" + codigo + "\" — confira o CST da natureza/produto");
            };
            variante = doc.createElementNS(NS_NFE, "ICMSSN" + elementoIcms);
            text(doc, variante, "orig", 0);
            text(doc, variante, "CSOSN", codigo);
            if ("101".equals(codigo)) {
                // Crédito do art. 23 da LC 123/2006: alíquota da natureza (aliqIcms do
                // item), valor calculado por ItemNotaSaidaTributacaoService.
                if (item.getAliqIcms() == null || item.getAliqIcms().signum() == 0) {
                    throw new IllegalStateException("CSOSN 101 no item " + item.getItem()
                            + " sem alíquota de crédito — preencha a alíquota de ICMS da natureza de operação");
                }
                text(doc, variante, "pCredSN", dec(item.getAliqIcms(), 4));
                text(doc, variante, "vCredICMSSN", dec(item.getValorIcms(), 2));
            }
        } else {
            if (codigo.length() != 2) {
                throw new IllegalStateException("Empresa do regime normal exige CST no item " + item.getItem()
                        + ", não CSOSN \"" + codigo + "\" — confira o CST da natureza/produto");
            }
            // CST 40 (isenta), 41 (não tributada) e 50 (suspensão) são agrupados no mesmo
            // elemento ICMS40 no schema oficial — não é 1:1 elemento/CST como os demais
            // (confirmado validando contra o XSD oficial, 2026-08-17: "ICMS41" não existe,
            // schema espera um dos ICMS00/02/10/15/20/30/ICMS40/51/53/60/61/70/90/...).
            String elementoIcms = switch (codigo) {
                case "41", "50" -> "40";
                default -> codigo;
            };
            variante = doc.createElementNS(NS_NFE, "ICMS" + elementoIcms);
            text(doc, variante, "orig", 0);
            text(doc, variante, "CST", codigo);
            switch (codigo) {
                case "00":
                    text(doc, variante, "modBC", 3);
                    text(doc, variante, "vBC", dec(rateio.baseIcms(), 2));
                    text(doc, variante, "pICMS", dec(item.getAliqIcms(), 2));
                    text(doc, variante, "vICMS", dec(rateio.valorIcms(), 2));
                    break;
                case "20":
                    text(doc, variante, "modBC", 3);
                    text(doc, variante, "vBC", dec(rateio.baseIcms(), 2));
                    text(doc, variante, "pRedBC", BigDecimal.ZERO.toPlainString());
                    text(doc, variante, "pICMS", dec(item.getAliqIcms(), 2));
                    text(doc, variante, "vICMS", dec(rateio.valorIcms(), 2));
                    break;
                case "51":
                    // Diferimento — mesmo tratamento que o Axial cravava incondicionalmente
                    // (ver plano); aqui vem do dado (ItemNotaSaida.cst), não de hardcode.
                    text(doc, variante, "modBC", 3);
                    text(doc, variante, "vBC", "0.00");
                    text(doc, variante, "pICMS", dec(item.getAliqIcms(), 2));
                    text(doc, variante, "vICMSOp", dec(item.getValorIcms(), 2));
                    text(doc, variante, "pDif", "100.00");
                    text(doc, variante, "vICMSDif", dec(item.getValorIcms(), 2));
                    text(doc, variante, "vICMS", "0.00");
                    break;
                case "40":
                case "41":
                case "50":
                    break;
                case "10":
                    // ICMS10 (tributada com cobrança de ICMS por ST) exige o bloco ST
                    // completo (modBCST/pMVAST/vBCST/pICMSST/vICMSST) — schema rejeita sem
                    // isso com cStat=225 genérico "Falha no Schema XML do lote" (confirmado
                    // 2026-08-18: ItemNotaSaida já tem baseSt/valorSt, mas caía no `default`
                    // abaixo, que só cobre o ICMS próprio, sem ST nenhum). Estrutura e
                    // modBCST=4 conferidos contra 14/14 ocorrências reais de ICMS10 nas 176
                    // notas de referência ([[nfe-xmls-reais-teste]]); pICMSST=pICMS em
                    // 14/14 delas também (mesmo quando vICMSST/vBCST não bate exatamente com
                    // esse percentual — o ICMS-ST real é líquido do próprio, SEFAZ tolera).
                    // pMVAST não é campo próprio de ItemNotaSaida — derivado de vBCST/vBC (a
                    // margem que já gerou o baseSt gravado).
                    text(doc, variante, "modBC", 3);
                    text(doc, variante, "vBC", dec(rateio.baseIcms(), 2));
                    text(doc, variante, "pICMS", dec(item.getAliqIcms(), 2));
                    text(doc, variante, "vICMS", dec(rateio.valorIcms(), 2));
                    text(doc, variante, "modBCST", 4);
                    text(doc, variante, "pMVAST", dec(mvaSt(item), 4));
                    text(doc, variante, "vBCST", dec(item.getBaseSt(), 2));
                    text(doc, variante, "pICMSST", dec(aliqIcmsStEfetiva(item), 2));
                    text(doc, variante, "vICMSST", dec(item.getValorSt(), 2));
                    break;
                case "60":
                    text(doc, variante, "vBCSTRet", dec(item.getBaseSt(), 2));
                    text(doc, variante, "vICMSSTRet", dec(item.getValorSt(), 2));
                    break;
                default:
                    // 90/outras — mesma forma do CST 00, mais permissiva
                    text(doc, variante, "modBC", 3);
                    text(doc, variante, "vBC", dec(rateio.baseIcms(), 2));
                    text(doc, variante, "pICMS", dec(item.getAliqIcms(), 2));
                    text(doc, variante, "vICMS", dec(rateio.valorIcms(), 2));
                    break;
            }
        }
        icms.appendChild(variante);
        return icms;
    }

    /** MVA (Margem de Valor Agregado) implícita: derivada de vBCST/vBC do item — não é
     * campo próprio de {@link ItemNotaSaida} (só {@code baseIcms}/{@code baseSt} existem),
     * então em vez de inventar um valor, recalcula a margem que já produziu o {@code baseSt}
     * gravado. Só faz sentido junto do CST 10 (ver Javadoc no switch de {@link
     * #construirIcms}). */
    private BigDecimal mvaSt(ItemNotaSaida item) {
        BigDecimal vBc = item.getBaseIcms();
        BigDecimal vBcSt = item.getBaseSt();
        if (vBc == null || vBc.compareTo(BigDecimal.ZERO) == 0 || vBcSt == null) {
            return BigDecimal.ZERO;
        }
        return vBcSt.divide(vBc, 6, RoundingMode.HALF_UP).subtract(BigDecimal.ONE).multiply(new BigDecimal(100));
    }

    /** Alíquota efetiva do ICMS-ST ({@code pICMSST}): normalmente igual a {@code
     * item.getAliqIcms()} (a alíquota do ICMS próprio — mesmo padrão validado contra 14/14
     * ICMS10 reais em [[nfe-xmls-reais-teste]]). Mas numa complementar que ajusta SÓ o valor
     * de ST (baseIcms/valorIcms zerados de propósito, ver {@code
     * NfeEmissaoService.gerarItemComplementar}), {@code aliqIcms} também zera — declarar
     * {@code pICMSST=0} junto de um {@code vICMSST} diferente de zero é uma contradição
     * (0% de qualquer base não produz valor), rejeitada como "Falha no Schema XML"
     * (confirmado 2026-09-06, ver [[axctg3-nfe-complementar-cstat225]]). Nesse caso, deriva
     * de {@code valorSt}/{@code baseSt} em vez de herdar o zero do ICMS próprio. */
    private BigDecimal aliqIcmsStEfetiva(ItemNotaSaida item) {
        BigDecimal aliqIcms = item.getAliqIcms();
        if (aliqIcms != null && aliqIcms.compareTo(BigDecimal.ZERO) != 0) {
            return aliqIcms;
        }
        BigDecimal baseSt = item.getBaseSt();
        BigDecimal valorSt = item.getValorSt();
        if (baseSt == null || baseSt.compareTo(BigDecimal.ZERO) == 0 || valorSt == null) {
            return BigDecimal.ZERO;
        }
        return valorSt.multiply(new BigDecimal(100)).divide(baseSt, 2, RoundingMode.HALF_UP);
    }

    private Element construirIpi(Document doc, ItemNotaSaida item) {
        if (item.getValorIpi() == null || item.getValorIpi().compareTo(BigDecimal.ZERO) == 0) {
            return null;
        }
        Element ipi = doc.createElementNS(NS_NFE, "IPI");
        Element trib = doc.createElementNS(NS_NFE, "IPITrib");
        text(doc, trib, "CST", "50");
        text(doc, trib, "vBC", dec(item.getBaseIpi(), 2));
        text(doc, trib, "pIPI", dec(item.getAliqIpi(), 2));
        text(doc, trib, "vIPI", dec(item.getValorIpi(), 2));
        ipi.appendChild(trib);
        return ipi;
    }

    private Element construirPis(Document doc, ItemNotaSaida item, NaturezaOperacao natureza, boolean simples) {
        return construirPisCofins(doc, "PIS", item, natureza, simples);
    }

    private Element construirCofins(Document doc, ItemNotaSaida item, NaturezaOperacao natureza, boolean simples) {
        return construirPisCofins(doc, "COFINS", item, natureza, simples);
    }

    /** PIS e COFINS saem sempre com o mesmo CST, então um método só monta os dois
     * ({@code tributo} = "PIS" ou "COFINS"). Com {@link NaturezaOperacao#getCstPisCofins()}
     * em branco, o automático de antes: Simples recolhe no DAS — {@code xxxNT} CST 06 em
     * toda operação, como o legado emite pra GB (CRT=1); regime normal, venda = CST 01 com
     * alíquota zero, demais = 06. Preenchido, o CST da natureza decide o grupo — produtor
     * rural (Agropec) sai 06 como no legado, apesar de ser regime normal e venda. */
    private Element construirPisCofins(Document doc, String tributo, ItemNotaSaida item,
                                       NaturezaOperacao natureza, boolean simples) {
        Element grupo = doc.createElementNS(NS_NFE, tributo);
        CstPisCofins cst = natureza == null ? null : natureza.getCstPisCofins();
        if (cst == null) {
            boolean venda = !simples && natureza != null && Boolean.TRUE.equals(natureza.getVenda());
            cst = venda ? CstPisCofins.TRIBUTAVEL_ALIQUOTA_BASICA : CstPisCofins.ALIQUOTA_ZERO;
        }
        String codigo = String.format("%02d", cst.getId());
        Element variante;
        switch (cst) {
            case TRIBUTAVEL_ALIQUOTA_BASICA -> {
                variante = doc.createElementNS(NS_NFE, tributo + "Aliq");
                text(doc, variante, "CST", codigo);
                text(doc, variante, "vBC", dec(item.getSubTotal(), 2));
                text(doc, variante, "p" + tributo, "0.00");
                text(doc, variante, "v" + tributo, "0.00");
            }
            case OUTRAS_OPERACOES_SAIDA -> {
                variante = doc.createElementNS(NS_NFE, tributo + "Outr");
                text(doc, variante, "CST", codigo);
                text(doc, variante, "vBC", "0.00");
                text(doc, variante, "p" + tributo, "0.00");
                text(doc, variante, "v" + tributo, "0.00");
            }
            default -> {
                variante = doc.createElementNS(NS_NFE, tributo + "NT");
                text(doc, variante, "CST", codigo);
            }
        }
        grupo.appendChild(variante);
        return grupo;
    }

    // ---- IBS/CBS (Reforma Tributária) ----

    /** Alíquota de IBS-UF efetiva: a gravada em {@code NaturezaOperacao} se o usuário
     * configurou algo diferente de zero; senão a alíquota-teste nacional do ano ({@link
     * AliquotaIbsCbs}, ver Javadoc de {@link #buscarAliquotaIbsCbs}); senão zero. Testa
     * contra zero, não contra {@code null}: {@code NaturezaOperacao.aliqIbsUf} é {@code
     * nullable = false} com default {@code BigDecimal.ZERO} na declaração (convenção do
     * projeto pra campo monetário) — nunca vem null do banco, então um check de nulidade
     * nunca dispara o fallback (bug confirmado 2026-08-18: reemissão depois do changeset de
     * correção do split continuou mandando pIBSUF=0.0000). NaturezaOperacao continua tendo
     * prioridade sobre o valor nacional quando configurada com um valor não-zero — é o único
     * jeito de um caso específico sobrepor a alíquota-teste. */
    private BigDecimal aliqIbsUfEfetiva(NaturezaOperacao natureza, AliquotaIbsCbs aliquotaTeste) {
        if (natureza != null && natureza.getAliqIbsUf() != null && natureza.getAliqIbsUf().compareTo(BigDecimal.ZERO) != 0) {
            return natureza.getAliqIbsUf();
        }
        return aliquotaTeste != null ? aliquotaTeste.getAliqIbsUf() : BigDecimal.ZERO;
    }

    private BigDecimal aliqIbsMunEfetiva(NaturezaOperacao natureza, AliquotaIbsCbs aliquotaTeste) {
        if (natureza != null && natureza.getAliqIbsMun() != null && natureza.getAliqIbsMun().compareTo(BigDecimal.ZERO) != 0) {
            return natureza.getAliqIbsMun();
        }
        return aliquotaTeste != null ? aliquotaTeste.getAliqIbsMun() : BigDecimal.ZERO;
    }

    private BigDecimal aliqCbsEfetiva(NaturezaOperacao natureza, AliquotaIbsCbs aliquotaTeste) {
        if (natureza != null && natureza.getAliqCbs() != null && natureza.getAliqCbs().compareTo(BigDecimal.ZERO) != 0) {
            return natureza.getAliqCbs();
        }
        return aliquotaTeste != null ? aliquotaTeste.getAliqCbs() : BigDecimal.ZERO;
    }

    /**
     * IBS/CBS de um item, calculado uma vez só e usado no grupo IBSCBS, no vItem e nos
     * totais — a SEFAZ confere cada total contra a soma dos itens (cStat=1080 "Total de IBS
     * UF difere da soma dos itens", 2026-08-18). {@code vIbs} é a soma de vIBSUF + vIBSMun já
     * arredondados (não recalcula sobre a alíquota somada), pra vIBS = vIBSUF + vIBSMun sempre.
     */
    private record IbsCbsItem(int codClassTrib, String cst, boolean semAliquota, BigDecimal base,
                              BigDecimal pIbsUf, BigDecimal vIbsUf, BigDecimal pIbsMun, BigDecimal vIbsMun,
                              BigDecimal pCbs, BigDecimal vCbs) {
        BigDecimal vIbs() {
            return vIbsUf.add(vIbsMun);
        }
    }

    /**
     * Regime normal: base = subtotal do item (como sempre foi aceito na SEFAZ), alíquotas da
     * natureza ou do ano. CRT 2 (excesso de sublimite, manual do contador da GB para 2027):
     * <ul>
     * <li>base = vProd + frete + seguro + despesas − desconto − vICMS próprio do item
     * (rateados como no ICMSTot) — "sem imposto sobre imposto";</li>
     * <li>IBS UF/Mun pelas alíquotas do ano (0,05% + 0,05% em 2027) ou da natureza;</li>
     * <li>CBS zerada: continua no DAS, não se destaca;</li>
     * <li>item fora do total (retorno do material do cliente na industrialização) sai como
     * operação não onerosa, cClassTrib 410999 sem alíquota — não é fato gerador.</li>
     * </ul>
     * Remessas sem IBS (5901/5915/5923…) dependem do cClassTrib "sem alíquota" na natureza,
     * como no regime normal.
     */
    private IbsCbsItem calcularIbsCbs(ItemNotaSaida item, NaturezaOperacao natureza, AliquotaIbsCbs aliquotaTeste,
                                      RateioItem rateio, boolean crt2) {
        // Default "1" (000001, tributação integral) quando o item não tem cClassTrib — ver
        // construirIbsCbs sobre o cStat=1023 com "0".
        int codClassTrib = crt2 && Boolean.TRUE.equals(item.getForaDoTotal())
                ? CLASS_TRIB_NAO_ONEROSA
                : item.getCodClassTrib() != null ? item.getCodClassTrib() : 1;
        ClassTrib classTrib = buscarClassTrib(codClassTrib);
        String cst = classTrib != null ? String.format("%03d", classTrib.getCst()) : "000";
        boolean semAliquota = classTrib != null && "Sem alíquota".equals(classTrib.getTipoAliquota());
        BigDecimal subTotal = item.getSubTotal() == null ? BigDecimal.ZERO : item.getSubTotal();

        BigDecimal base;
        if (semAliquota) {
            base = BigDecimal.ZERO;
        } else if (crt2) {
            base = subTotal.add(rateio.frete()).add(rateio.seguro()).add(rateio.despesas())
                    .subtract(rateio.desconto()).subtract(rateio.valorIcms())
                    .max(BigDecimal.ZERO);
        } else {
            base = subTotal;
        }
        BigDecimal pIbsUf = aliqIbsUfEfetiva(natureza, aliquotaTeste);
        BigDecimal pIbsMun = aliqIbsMunEfetiva(natureza, aliquotaTeste);
        BigDecimal pCbs = crt2 ? BigDecimal.ZERO : aliqCbsEfetiva(natureza, aliquotaTeste);
        return new IbsCbsItem(codClassTrib, cst, semAliquota, base,
                pIbsUf, valorPercentual(base, pIbsUf),
                pIbsMun, valorPercentual(base, pIbsMun),
                pCbs, valorPercentual(base, pCbs));
    }

    // "Operações não onerosas sem previsão de tributação" (CST 410, sem alíquota) — o mesmo
    // já aceito pela SEFAZ-SP na nota de doação (homologação, 2026-09-24).
    private static final int CLASS_TRIB_NAO_ONEROSA = 410999;

    private Element construirIbsCbs(Document doc, IbsCbsItem ibsCbs) {
        Element ibsCbsEl = doc.createElementNS(NS_NFE, "IBSCBS");
        // cClassTrib sem associação no item cai em "000001" (tributação integral, CST 000),
        // não "000000", que a SEFAZ rejeita com cStat=1023 "Classificação Tributária do
        // IBS/CBS informada inexistente" (2026-08-17; "000001" é o código mais usado nas 176
        // notas reais de referência, 838/1175 itens) — ver calcularIbsCbs.
        text(doc, ibsCbsEl, "CST", ibsCbs.cst());
        text(doc, ibsCbsEl, "cClassTrib", String.format("%06d", ibsCbs.codClassTrib()));

        // ClassTrib.tipoAliquota "Sem alíquota" (CST 4xx/5xx/8xx — imunidade, não
        // incidência, suspensão etc.) não preenche gIBSCBS: o XML oficial pra esse grupo é
        // só CST+cClassTrib (2026-09-06, investigando o cStat=225 — gIBSCBS zerado junto de
        // CST 000 foi rejeitado como "Falha no Schema XML"; o cClassTrib pra "tributação só
        // de ICMS" é 410029, ver NfeEmissaoService.gerarItemComplementar). A base desses
        // itens é zero em calcularIbsCbs, então os totais (cStat=1076, doação 410999 em
        // 2026-09-24) continuam batendo com a soma dos itens.
        if (ibsCbs.semAliquota()) {
            return ibsCbsEl;
        }

        Element gIbsCbs = doc.createElementNS(NS_NFE, "gIBSCBS");
        text(doc, gIbsCbs, "vBC", dec(ibsCbs.base(), 2));

        Element gIbsUf = doc.createElementNS(NS_NFE, "gIBSUF");
        text(doc, gIbsUf, "pIBSUF", dec(ibsCbs.pIbsUf(), 4));
        text(doc, gIbsUf, "vIBSUF", dec(ibsCbs.vIbsUf(), 2));
        gIbsCbs.appendChild(gIbsUf);

        Element gIbsMun = doc.createElementNS(NS_NFE, "gIBSMun");
        text(doc, gIbsMun, "pIBSMun", dec(ibsCbs.pIbsMun(), 4));
        text(doc, gIbsMun, "vIBSMun", dec(ibsCbs.vIbsMun(), 2));
        gIbsCbs.appendChild(gIbsMun);

        text(doc, gIbsCbs, "vIBS", dec(ibsCbs.vIbs(), 2));

        Element gCbs = doc.createElementNS(NS_NFE, "gCBS");
        text(doc, gCbs, "pCBS", dec(ibsCbs.pCbs(), 4));
        text(doc, gCbs, "vCBS", dec(ibsCbs.vCbs(), 2));
        gIbsCbs.appendChild(gCbs);

        ibsCbsEl.appendChild(gIbsCbs);
        return ibsCbsEl;
    }

    private BigDecimal valorPercentual(BigDecimal base, BigDecimal aliq) {
        return base.multiply(aliq).divide(new BigDecimal(100), 2, RoundingMode.HALF_UP);
    }

    private ClassTrib buscarClassTrib(Integer codigo) {
        return dataManager.load(ClassTrib.class)
                .query("select e from ClassTrib e where e.codigo = :codigo")
                .parameter("codigo", codigo)
                .optional()
                .orElse(null);
    }

    /** Alíquota-teste nacional (LC 214/2025) do ano de emissão — fallback pras alíquotas
     * de IBS/CBS quando {@code NaturezaOperacao} não tem valor próprio configurado (ver
     * [[aliquota-ibs-cbs-base]]: a tabela é só "informativa" por design, mas usá-la como
     * fallback aqui é diferente de fazer a UI ler dela automaticamente). Sem isso a SEFAZ
     * rejeita com cStat=1026 "Alíquota do IBS da UF inválida" (confirmado 2026-08-18: pIBSUF
     * tem que ser exatamente 0,1 e pIBSMun exatamente 0 pra 2026 — não a divisão 0,05/0,05
     * que o changelog original assumiu, corrigida em changeset separado). */
    private AliquotaIbsCbs buscarAliquotaIbsCbs(Integer ano) {
        return dataManager.load(AliquotaIbsCbs.class)
                .query("select e from AliquotaIbsCbs e where e.ano = :ano")
                .parameter("ano", ano)
                .optional()
                .orElse(null);
    }

    // ---- total ----

    private Element construirTotal(Document doc, NotaSaida notaSaida, boolean reformaTributaria, BigDecimal totalVIbs, BigDecimal totalVIbsUf,
                                    BigDecimal totalVIbsMun, BigDecimal totalVCbs, RateioItem totalRateio,
                                    BigDecimal totalVTotTrib, BigDecimal totalBaseIbsCbs) {
        Element total = doc.createElementNS(NS_NFE, "total");
        Element icmsTot = doc.createElementNS(NS_NFE, "ICMSTot");
        // vBC/vICMS/vFrete/vSeg/vDesc/vOutro vêm da SOMA do rateio por item (totalRateio),
        // não direto dos campos do cabeçalho — garante por construção que o total bate com
        // a soma dos itens (mesma classe de rejeição que o cStat=535 de 2026-08-18, agora
        // impossível de reproduzir porque os dois lados usam a mesma conta).
        text(doc, icmsTot, "vBC", dec(totalRateio.baseIcms(), 2));
        text(doc, icmsTot, "vICMS", dec(totalRateio.valorIcms(), 2));
        text(doc, icmsTot, "vICMSDeson", "0.00");
        text(doc, icmsTot, "vFCP", "0.00");
        text(doc, icmsTot, "vBCST", dec(notaSaida.getBaseSt(), 2));
        text(doc, icmsTot, "vST", dec(notaSaida.getValorSt(), 2));
        text(doc, icmsTot, "vFCPST", "0.00");
        text(doc, icmsTot, "vFCPSTRet", "0.00");
        text(doc, icmsTot, "vProd", dec(notaSaida.getValorMercadoria(), 2));
        text(doc, icmsTot, "vFrete", dec(totalRateio.frete(), 2));
        text(doc, icmsTot, "vSeg", dec(totalRateio.seguro(), 2));
        text(doc, icmsTot, "vDesc", dec(totalRateio.desconto(), 2));
        text(doc, icmsTot, "vII", "0.00");
        text(doc, icmsTot, "vIPI", dec(notaSaida.getValorIpi(), 2));
        text(doc, icmsTot, "vIPIDevol", "0.00");
        text(doc, icmsTot, "vPIS", "0.00");
        text(doc, icmsTot, "vCOFINS", "0.00");
        text(doc, icmsTot, "vOutro", dec(totalRateio.despesas(), 2));
        text(doc, icmsTot, "vNF", dec(notaSaida.getValor(), 2));
        text(doc, icmsTot, "vTotTrib", dec(totalVTotTrib, 2));
        total.appendChild(icmsTot);

        if (reformaTributaria) {
            // IBSCBSTot: grupos vDif/vDevTrib (diferimento/devolução) e
            // vCredPres/vCredPresCondSus (crédito presumido) confirmados obrigatórios contra
            // 30 notas reais de teste com IBSCBS (ver conversa 2026-08-17) — zerados aqui,
            // mesma simplificação já documentada em docs/EMISSAO-NFE.md (sem
            // diferimento/devolução/crédito presumido nesta versão).
            Element ibsCbsTot = doc.createElementNS(NS_NFE, "IBSCBSTot");
            text(doc, ibsCbsTot, "vBCIBSCBS", dec(totalBaseIbsCbs, 2));
            Element gIbs = doc.createElementNS(NS_NFE, "gIBS");
            Element gIbsUf = doc.createElementNS(NS_NFE, "gIBSUF");
            text(doc, gIbsUf, "vDif", "0.00");
            text(doc, gIbsUf, "vDevTrib", "0.00");
            text(doc, gIbsUf, "vIBSUF", dec(totalVIbsUf, 2));
            gIbs.appendChild(gIbsUf);
            Element gIbsMun = doc.createElementNS(NS_NFE, "gIBSMun");
            text(doc, gIbsMun, "vDif", "0.00");
            text(doc, gIbsMun, "vDevTrib", "0.00");
            text(doc, gIbsMun, "vIBSMun", dec(totalVIbsMun, 2));
            gIbs.appendChild(gIbsMun);
            text(doc, gIbs, "vIBS", dec(totalVIbs, 2));
            text(doc, gIbs, "vCredPres", "0.00");
            text(doc, gIbs, "vCredPresCondSus", "0.00");
            ibsCbsTot.appendChild(gIbs);
            Element gCbs = doc.createElementNS(NS_NFE, "gCBS");
            text(doc, gCbs, "vDif", "0.00");
            text(doc, gCbs, "vDevTrib", "0.00");
            text(doc, gCbs, "vCBS", dec(totalVCbs, 2));
            text(doc, gCbs, "vCredPres", "0.00");
            text(doc, gCbs, "vCredPresCondSus", "0.00");
            ibsCbsTot.appendChild(gCbs);
            total.appendChild(ibsCbsTot);

            // vNFTot também é grupo novo da Reforma (não existe no TTotal clássico) — só faz
            // sentido junto com IBSCBSTot, por isso dentro do mesmo if.
            text(doc, total, "vNFTot", dec(notaSaida.getValor().add(totalVIbs).add(totalVCbs), 2));
        }

        return total;
    }

    // ---- transp ----

    private Element construirTransp(Document doc, NotaSaida notaSaida) {
        Element transp = doc.createElementNS(NS_NFE, "transp");
        // modFrete vem de NotaSaida.modFrete (pré-preenchido de Empresa.modFretePadrao,
        // ver NotaSaidaDetailView); nota antiga sem o campo preenchido cai no mesmo
        // SEM_TRANSPORTE (9) que era cravado incondicionalmente antes deste campo existir.
        ModFrete modFrete = notaSaida.getModFrete();
        text(doc, transp, "modFrete", modFrete == null ? ModFrete.SEM_TRANSPORTE.getId() : modFrete.getId());

        // transporta: só faz sentido informar quando há de fato uma transportadora
        // (mesmo quando modFrete indica "sem transporte" por engano de cadastro, não
        // inventa dado — só emite o que o operador de fato lançou). Ordem dos campos
        // (CNPJ/CPF, xNome, IE, xEnder, xMun, UF) confirmada contra NFe complementar real
        // aceita (ver nfe-xmls-reais-teste); Transportadora não tem campo de IE.
        Transportadora transportadora = notaSaida.getTransportadora();
        if (transportadora != null) {
            Element transporta = doc.createElementNS(NS_NFE, "transporta");
            if (transportadora.getCnpj() != null && !transportadora.getCnpj().isBlank()) {
                // Transportadora.cnpj guarda CNPJ OU CPF (transportador pessoa física é
                // comum — confirmado 2026-09-15, cStat=225 real com um CPF de 11 dígitos
                // gravado dentro de <CNPJ>, que exige exatamente 14). Mesma escolha por
                // tamanho já usada em construirDest.
                String cnpjOuCpf = somenteDigitos(transportadora.getCnpj());
                if (cnpjOuCpf.length() == 11) {
                    text(doc, transporta, "CPF", cnpjOuCpf);
                } else {
                    text(doc, transporta, "CNPJ", cnpjOuCpf);
                }
            }
            // trim: mesmo dado migrado do legado com espaço de sobra (coluna CHAR de
            // largura fixa no Firebird) já visto em Produto.descricao — schema rejeita
            // texto com espaço em branco à frente/atrás.
            text(doc, transporta, "xNome", trimOuNull(transportadora.getNome()));
            text(doc, transporta, "xEnder", trimOuNull(transportadora.getEndereco()));
            text(doc, transporta, "xMun", trimOuNull(transportadora.getCidade()));
            text(doc, transporta, "UF", trimOuNull(transportadora.getEstado()));
            transp.appendChild(transporta);
        }

        BigDecimal pesoLiquido = notaSaida.getPesoLiquido();
        BigDecimal pesoBruto = notaSaida.getPesoBruto();
        if ((pesoLiquido != null && pesoLiquido.compareTo(BigDecimal.ZERO) > 0)
                || (pesoBruto != null && pesoBruto.compareTo(BigDecimal.ZERO) > 0)) {
            Element vol = doc.createElementNS(NS_NFE, "vol");
            text(doc, vol, "pesoL", dec(pesoLiquido, 3));
            text(doc, vol, "pesoB", dec(pesoBruto, 3));
            transp.appendChild(vol);
        }
        return transp;
    }

    // ---- cobr/pag ----

    private List<TituloReceber> buscarTitulos(NotaSaida notaSaida) {
        return dataManager.load(TituloReceber.class)
                .query("select e from TituloReceber e where e.notaSaida = :notaSaida order by e.dataVencimento")
                .parameter("notaSaida", notaSaida)
                .list();
    }

    private Element construirCobr(Document doc, NotaSaida notaSaida, List<TituloReceber> titulos,
                                  BigDecimal valorFatura) {
        if (titulos.isEmpty()) {
            return null;
        }
        Element cobr = doc.createElementNS(NS_NFE, "cobr");
        Element fat = doc.createElementNS(NS_NFE, "fat");
        text(doc, fat, "nFat", notaSaida.getNumero());
        text(doc, fat, "vOrig", dec(valorFatura, 2));
        text(doc, fat, "vLiq", dec(valorFatura, 2));
        cobr.appendChild(fat);
        // nDup: posição sequencial da parcela no lote ("001", "002"...) — especificação da
        // NFe, NÃO o número do título (TituloReceber.numero, que carrega o "/" + letra pro
        // controle interno). Confirmado com o usuário 2026-09-14: não trocar por
        // titulo.getNumero(), mesmo esse sendo o número "de verdade" do título.
        int n = 1;
        for (TituloReceber titulo : titulos) {
            Element dup = doc.createElementNS(NS_NFE, "dup");
            text(doc, dup, "nDup", String.format("%03d", n));
            text(doc, dup, "dVenc", titulo.getDataVencimento().toString());
            text(doc, dup, "vDup", dec(titulo.getValor(), 2));
            cobr.appendChild(dup);
            n++;
        }
        return cobr;
    }

    private Element construirPag(Document doc, List<TituloReceber> titulos) {
        Element pag = doc.createElementNS(NS_NFE, "pag");
        if (titulos.isEmpty()) {
            Element detPag = doc.createElementNS(NS_NFE, "detPag");
            // indPag: presente em 173/173 notas reais de teste com IBSCBS conferidas em
            // 2026-08-17 — mandatório na sequência do schema atual, antes de tPag.
            text(doc, detPag, "indPag", 0);
            text(doc, detPag, "tPag", "90");
            text(doc, detPag, "vPag", "0.00");
            pag.appendChild(detPag);
        } else {
            for (TituloReceber titulo : titulos) {
                Element detPag = doc.createElementNS(NS_NFE, "detPag");
                text(doc, detPag, "indPag", 1);
                text(doc, detPag, "tPag", "15");
                text(doc, detPag, "vPag", dec(titulo.getValor(), 2));
                pag.appendChild(detPag);
            }
        }
        return pag;
    }

    // ---- infAdic ----

    /** Texto obrigatório do optante do Simples (mesmos incisos que o legado da GB emite);
     * o inciso III só quando há crédito de ICMS (CSOSN 101), com o valor somado dos itens.
     * No CRT 2 não há crédito do art. 23 (o ICMS vai destacado), e entra a frase do
     * estabelecimento impedido de recolher o ICMS pelo Simples (art. 20 §1º da LC 123). */
    private String textoSimplesNacional(NotaSaida notaSaida, boolean incisosIeII, CodRegimeTributario crt) {
        StringBuilder texto = new StringBuilder(incisosIeII
                ? "I - Documento emitido por ME ou EPP optante pelo Simples Nacional. "
                        + "II - Não gera direito a crédito fiscal de IPI."
                : "");
        BigDecimal credito = BigDecimal.ZERO;
        BigDecimal aliquota = null;
        for (ItemNotaSaida item : notaSaida.getItens()) {
            if ("101".equals(item.getCst() == null ? null : item.getCst().trim())) {
                credito = credito.add(item.getValorIcms() == null ? BigDecimal.ZERO : item.getValorIcms());
                aliquota = item.getAliqIcms();
            }
        }
        if (crt == CodRegimeTributario.SIMPLES_NACIONAL_EXCESSO_SUBLIMITE) {
            texto.append(texto.isEmpty() ? "" : " ").append(TEXTO_IMPEDIDO_SUBLIMITE);
        }
        if (credito.signum() != 0) {
            java.text.NumberFormat formato = java.text.NumberFormat.getNumberInstance(java.util.Locale.of("pt", "BR"));
            formato.setMinimumFractionDigits(2);
            formato.setMaximumFractionDigits(2);
            texto.append(texto.isEmpty() ? "" : " ").append("III - Permite o aproveitamento do crédito de ICMS no valor de R$ ")
                    .append(formato.format(credito))
                    .append(", correspondente à alíquota de ")
                    .append(formato.format(aliquota))
                    .append("%, nos termos do art. 23 da LC 123/2006.");
        }
        return texto.toString();
    }

    static final String TEXTO_IMPEDIDO_SUBLIMITE = "Estabelecimento impedido de recolher o ICMS/ISS pelo "
            + "Simples Nacional, nos termos do § 1º do art. 20 da LC 123/2006.";

    /** A mensagem padrão já traz o texto do Simples (a GB tem uma assim): os incisos I/II não se repetem. */
    private boolean falaDoSimples(String textoMensagem) {
        return textoMensagem != null && textoMensagem.toUpperCase().contains("SIMPLES NACIONAL");
    }

    // infCpl é TString: quebra de linha (comum nas mensagens digitadas) rejeita o lote com
    // cStat=225 — vira espaço, como no NfeXmlSerializer. Até 5000 caracteres.
    private String juntarTextos(String... textos) {
        String junto = java.util.Arrays.stream(textos)
                .filter(t -> t != null && !t.isBlank())
                .map(t -> t.replaceAll("\\s+", " ").trim())
                .collect(java.util.stream.Collectors.joining(" "));
        return junto.isEmpty() ? null : junto.length() > 5000 ? junto.substring(0, 5000).trim() : junto;
    }

    // Leva a observação da nota (complemento da mensagem), o texto do Simples Nacional, o da
    // mensagem padrão e o dos tributos aproximados. Sem texto, o grupo inteiro fica de fora (é opcional no schema).
    private Element construirInfAdic(Document doc, String infCpl) {
        if (infCpl == null) {
            return null;
        }
        Element infAdic = doc.createElementNS(NS_NFE, "infAdic");
        text(doc, infAdic, "infCpl", infCpl);
        return infAdic;
    }

    // ---- utilitários ----

    // namespace/texto/decimal compartilhados com NfeXmlSerializer — ver NfeXml
    private Document novoDocumento() {
        return NfeXml.novoDocumento();
    }

    private void text(Document doc, Element parent, String tag, Object valor) {
        NfeXml.text(doc, parent, tag, valor);
    }

    private String dec(BigDecimal valor, int scale) {
        return NfeXml.dec(valor, scale);
    }

    private String somenteDigitos(String texto) {
        return NfeXml.somenteDigitos(texto);
    }

    // trim retornando null (não string vazia) pra text() continuar omitindo a tag quando
    // não há valor — texto == "" depois do trim também vira null, mesmo tratamento.
    private String trimOuNull(String texto) {
        if (texto == null) {
            return null;
        }
        String aparado = texto.trim();
        return aparado.isEmpty() ? null : aparado;
    }

    // TIe aceita dígitos OU o literal "ISENTO" — somenteDigitos() sozinho zeraria "ISENTO"
    // (nenhum dígito sobra), voltando pro mesmo <IE/> vazio inválido contra o schema.
    private String inscEstOuIsento(String texto) {
        if (texto != null && texto.trim().equalsIgnoreCase("ISENTO")) {
            return "ISENTO";
        }
        return somenteDigitos(texto);
    }

    private String vazioComo(String valor, String padrao) {
        return valor == null || valor.isBlank() ? padrao : valor;
    }
}
