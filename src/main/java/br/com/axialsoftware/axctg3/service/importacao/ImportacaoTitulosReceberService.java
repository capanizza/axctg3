package br.com.axialsoftware.axctg3.service.importacao;

import br.com.axialsoftware.axctg3.entity.enums.SituacaoLote;
import br.com.axialsoftware.axctg3.entity.enums.TipoLote;
import br.com.axialsoftware.axctg3.entity.importacao.ImpLote;
import io.jmix.core.DataManager;
import io.jmix.core.UuidProvider;
import io.jmix.data.Sequence;
import io.jmix.data.Sequences;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Importa um {@link ImpLote} de títulos a receber do legado (RECEBER, com todos os movimentos de
 * MOVRECEBER: emissão e baixas) para a empresa do lote. Um lote por ano de emissão — ou por mês,
 * quando o lote tem mês: há empresa com mais de 100 mil títulos por ano. O período só delimita
 * os títulos que contam como "existem no axctg3 e não vieram no lote".
 * <p>
 * Pelo volume, lê e grava por JDBC em lote, sem passar pelo DataManager nem pelos listeners de
 * {@code TituloReceber} (que trocariam a empresa pela da sessão e criariam o item de emissão
 * sozinhos). Os títulos e itens gravados aqui levam {@code CREATED_BY = }{@value #IMPORTACAO}.
 * <p>
 * Tudo entra como contabilizado: o título importado é histórico, a contabilidade desses
 * períodos vem da importação de lançamentos. O movimento de emissão do legado vira o item 1; as
 * baixas, os itens seguintes, pela data. O banco fica só no título (o item do axctg3 não tem
 * banco): baixa com banco diferente do título vira aviso.
 * <p>
 * Reimportação: título que já veio do legado recebe os dados de novo e, se os movimentos
 * mudaram, os itens antigos são apagados (soft delete) e os do legado gravados no lugar. Título
 * com o mesmo número criado no próprio axctg3, ou título importado que ganhou movimento feito
 * aqui, fica de fora — para não apagar o que foi feito no axctg3.
 * <p>
 * Problema de um título só (parceiro ou banco inexistente, movimento sem data ou sem valor, etc.)
 * não impede o lote desde 2026-12-17: o título fica de fora, listado em NÃO IMPORTADOS com o
 * motivo, e o resto é importado. Só problemas do lote inteiro (empresa, cadastros vazios) impedem.
 * <p>
 * Conferência: o valor de emissão tem de bater com o do título, e a soma das baixas com o
 * RECEBIDO do legado; diferença vira divergência, não impede. Emissão diferente do título entra
 * com o valor do título (o item 1 acompanha o título, como no axctg3).
 * <p>
 * Título marcado "Cancelada" no legado e sem nenhuma baixa é nota cancelada (NFCom: o XML de
 * cancelamento segue o da emissão, o título nunca chega a ter baixa — o Axial só marca a
 * observação e mantém o título em aberto): não é importado e, se já tinha sido, é excluído (soft
 * delete), como faz a importação de NFCom do axctg3 (decisão do usuário 2026-10-20). Cancelado com
 * baixa não é esse caso e entra normalmente, com a observação. Movimento sem histórico e sem valor
 * (linha em branco digitada no legado) é ignorado, com aviso.
 */
@Service
public class ImportacaoTitulosReceberService {

    /** Marca em CREATED_BY dos títulos e itens gravados pela importação. */
    public static final String IMPORTACAO = "importacao-legado";

    private static final int TAMANHO_NUMERO = 10;
    private static final int LIMITE_LINHAS_SECAO = 300;
    private static final int TAMANHO_LOTE_JDBC = 1000;

    /** Prefixo da Sequence da numeração própria de títulos (ver TituloReceberService.numeroBaseTitulo). */
    static final String SEQUENCE_NUMERO_TITULO = "numerotitulo";

    private final DataManager dataManager;
    private final JdbcTemplate jdbc;
    private final Sequences sequences;

    public ImportacaoTitulosReceberService(DataManager dataManager, DataSource dataSource, Sequences sequences) {
        this.dataManager = dataManager;
        this.jdbc = new JdbcTemplate(dataSource);
        this.sequences = sequences;
    }

    /** Confere o lote e o compara com os títulos da empresa. Só grava o relatório no lote. */
    @Transactional
    public ImportacaoPlanoContasService.Relatorio conferir(UUID loteId) {
        return executar(loteId, false);
    }

    /** Confere e, sem erro de lote, cria os novos e atualiza os alterados; título com problema fica de fora. */
    @Transactional
    public ImportacaoPlanoContasService.Relatorio importar(UUID loteId) {
        return executar(loteId, true);
    }

    private ImportacaoPlanoContasService.Relatorio executar(UUID loteId, boolean paraImportar) {
        ImpLote lote = dataManager.load(ImpLote.class).id(loteId).one();
        ImportacaoPlanoContasService.Relatorio relatorio = new ImportacaoPlanoContasService.Relatorio();
        Execucao execucao = null;
        validarLote(lote, relatorio, paraImportar);
        if (relatorio.erros.isEmpty()) {
            execucao = new Execucao(lote, relatorio);
            execucao.conferir();
        }
        boolean importado = paraImportar && relatorio.erros.isEmpty();
        if (importado) {
            execucao.gravar();
            relatorio.importadas = execucao.novos.size() + execucao.alterados.size() + execucao.excluidos.size();
            ajustarNumeracaoTitulos(lote, relatorio);
        }
        gravarRelatorio(lote, relatorio, execucao, importado);
        return relatorio;
    }

    /**
     * A GB numera as duplicatas no legado por um generator próprio (PROXIMADUPLICATA_GEN, lido
     * pela procedure NUMERODUPLICATA na GRAVATITULORECEBER), não pelo número da nota; as outras
     * empresas usam o número da nota. No axctg3 isso é a numeração alternativa
     * (Empresa.numTitAlt), e só para essas empresas a Sequence "numerotitulo" + empresa é
     * acertada. O exportador grava em IMP_LOTE.PROXIMA_DUPLICATA o valor do generator, que é o
     * PRÓXIMO número ainda não usado; a Sequence fica com ele menos 1, para o próximo título
     * continuar exatamente de onde o legado parou. Usa o maior valor entre todos os lotes de
     * títulos da empresa (o generator só cresce), para reimportar um lote antigo não fazer a
     * numeração voltar.
     */
    private void ajustarNumeracaoTitulos(ImpLote lote, ImportacaoPlanoContasService.Relatorio relatorio) {
        Integer marcada = jdbc.queryForObject("select max(case when NUM_TIT_ALT then 1 else 0 end) from EMPRESA "
                + "where CODIGO = ? and DELETED_DATE is null", Integer.class, lote.getCodEmpresa());
        Integer proxima = jdbc.queryForObject("select max(PROXIMA_DUPLICATA) from IMP_LOTE "
                        + "where TIPO = ? and COD_EMPRESA = ? and DELETED_DATE is null", Integer.class,
                TipoLote.TITULOS_RECEBER.getId(), lote.getCodEmpresa());
        String nome = SEQUENCE_NUMERO_TITULO + lote.getCodEmpresa();
        if (marcada == null || marcada != 1) {
            // título com o número da nota: nada a acertar. Mas avisa, porque esquecer de marcar a
            // empresa que numera pela duplicata (a GB) deixava a numeração sem acerto e sem aviso.
            if (proxima != null && proxima > 1) {
                relatorio.avisos.add("A empresa não está com Numeração alternativa de título marcada: a numeração "
                        + "de duplicatas não foi acertada (o legado informa próxima duplicata " + proxima + "). Se a "
                        + "empresa numera os títulos pela duplicata, e não pelo número da nota, marque-a no cadastro "
                        + "da empresa e ponha " + nome + " em " + (proxima - 1) + " em Administração > Sequência.");
            }
            return;
        }
        if (proxima == null || proxima <= 1) {
            relatorio.avisos.add("A empresa usa numeração alternativa de título, mas o lote não trouxe a próxima "
                    + "duplicata do legado: confira " + nome + " em Administração > Sequência.");
            return;
        }
        try {
            sequences.setCurrentValue(Sequence.withName(nome), proxima - 1);
        } catch (RuntimeException ex) {
            relatorio.avisos.add("Sequence " + nome + " não foi ajustada para " + (proxima - 1)
                    + " (ajuste em Administração > Sequência): " + ex.getMessage());
            return;
        }
        relatorio.avisos.add("Numeração alternativa de título (" + nome + ") acertada: o próximo título será "
                + String.format("%06d", proxima) + ", como no legado.");
    }

    private void validarLote(ImpLote lote, ImportacaoPlanoContasService.Relatorio relatorio, boolean paraImportar) {
        if (lote.getTipo() != TipoLote.TITULOS_RECEBER) {
            relatorio.erros.add("O lote não é de títulos a receber.");
            return;
        }
        if (lote.getSituacao() == SituacaoLote.EXPORTANDO) {
            relatorio.erros.add("A exportação deste lote não terminou (situação EXPORTANDO). Exporte de novo.");
            return;
        }
        if (lote.getAno() == null) {
            relatorio.erros.add("O lote não tem ano. Exporte de novo.");
            return;
        }
        if (lote.getMes() != null && (lote.getMes() < 1 || lote.getMes() > 12)) {
            relatorio.erros.add("O lote informa o mês " + lote.getMes() + ", inválido. Exporte de novo.");
            return;
        }
        Integer empresas = jdbc.queryForObject(
                "select count(*) from EMPRESA where CODIGO = ? and DELETED_DATE is null", Integer.class,
                lote.getCodEmpresa());
        if (empresas == null || empresas == 0) {
            relatorio.erros.add("A empresa " + lote.getCodEmpresa() + " não está cadastrada no axctg3.");
            return;
        }
        if (paraImportar && lote.getSituacao() == SituacaoLote.IMPORTADO) {
            relatorio.erros.add("Este lote já foi importado. Exporte de novo para trazer o que mudou no legado.");
        }
    }

    /** Conferência e gravação de um lote; guarda o que a conferência montou para a gravação. */
    private class Execucao {
        private final ImpLote lote;
        private final ImportacaoPlanoContasService.Relatorio relatorio;
        private final Integer codEmpresa;

        private final Map<Long, UUID> parceiros = new HashMap<>();
        private final Map<Integer, UUID> bancos = new HashMap<>();
        private final Map<Integer, Historico> historicos = new HashMap<>();
        private final Map<String, UUID> contas = new HashMap<>();
        private Integer anoPlano;

        final List<Titulo> novos = new ArrayList<>();
        final List<Titulo> alterados = new ArrayList<>();
        /** Cancelados sem baixa no legado: não entram. */
        final List<String> cancelados = new ArrayList<>();
        /** Dos cancelados, os que já estavam no axctg3 (importados antes): são excluídos. */
        final List<UUID> excluir = new ArrayList<>();
        final List<String> excluidos = new ArrayList<>();
        int iguais;
        int titulos;
        BigDecimal totalValor = BigDecimal.ZERO;
        BigDecimal totalBaixado = BigDecimal.ZERO;
        int abertos;
        BigDecimal totalAberto = BigDecimal.ZERO;

        Execucao(ImpLote lote, ImportacaoPlanoContasService.Relatorio relatorio) {
            this.lote = lote;
            this.relatorio = relatorio;
            this.codEmpresa = lote.getCodEmpresa();
        }

        void conferir() {
            carregarCadastros();
            if (!relatorio.erros.isEmpty()) {
                return;
            }
            List<ImpTitulo> linhas = jdbc.query("select REGISTRO, NUMERO, PARCEIRO, DATA_EMISSAO, DATA_VENCIMENTO, "
                            + "BANCO, NUM_BANCO, VALOR, RECEBIDO, COD_CONTABIL, OBS, OBSERVACAO "
                            + "from IMP_TITULO_RECEBER where LOTE_ID = ? order by NUMERO",
                    (rs, i) -> new ImpTitulo(inteiro(rs, 1), rs.getString(2), inteiro(rs, 3), data(rs, 4), data(rs, 5),
                            inteiro(rs, 6), rs.getString(7), rs.getBigDecimal(8), rs.getBigDecimal(9),
                            rs.getString(10), rs.getString(11), rs.getString(12)),
                    lote.getId());
            if (linhas.isEmpty()) {
                relatorio.erros.add("O lote não tem nenhum título.");
                return;
            }
            Map<Integer, List<ImpMovimento>> movimentos = new HashMap<>();
            jdbc.query("select REGISTRO, PAI, DATA, HISTORICO, VALOR, JUROS, DESCONTO, BANCO "
                            + "from IMP_ITEM_RECEBER where LOTE_ID = ?",
                    rs -> {
                        ImpMovimento m = new ImpMovimento(inteiro(rs, 1), inteiro(rs, 2), data(rs, 3), inteiro(rs, 4),
                                rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7), inteiro(rs, 8));
                        movimentos.computeIfAbsent(m.pai(), k -> new ArrayList<>()).add(m);
                    },
                    lote.getId());

            Map<String, Titulo> doLote = new LinkedHashMap<>();
            Map<String, Integer> contasNaoAchadas = new TreeMap<>();
            int baixasOutroBanco = 0;
            int vazios = 0;
            for (ImpTitulo linha : linhas) {
                Titulo t = converter(linha, movimentos.getOrDefault(linha.registro(), List.of()), contasNaoAchadas);
                if (t == null) {
                    continue;
                }
                if (doLote.containsKey(t.numero) || cancelados.contains(t.numero)) {
                    relatorio.naoImportados.add("Título " + t.numero + ": repetido no lote (fica o primeiro).");
                    continue;
                }
                vazios += t.movimentosVazios;
                if (t.cancelado && t.itens.size() == 1) {
                    cancelados.add(t.numero);
                    continue;
                }
                doLote.put(t.numero, t);
                baixasOutroBanco += t.baixasOutroBanco;
                titulos++;
                totalValor = totalValor.add(t.valor);
                totalBaixado = totalBaixado.add(t.baixado);
                if (t.baixado.compareTo(t.valor) < 0) {
                    abertos++;
                    totalAberto = totalAberto.add(t.valor.subtract(t.baixado));
                }
            }
            if (anoPlano == null) {
                // empresa sem contabilidade no axctg3 (ex.: José): um aviso só, não um por conta
                if (!contasNaoAchadas.isEmpty()) {
                    relatorio.avisos.add("A empresa " + codEmpresa + " não tem plano de contas: as contas ficam "
                            + "vazias. Importe o plano de contas e reimporte para ligá-las.");
                }
            } else {
                contasNaoAchadas.forEach((codigo, qtd) -> relatorio.avisos.add("Conta contábil " + codigo
                        + " não existe no plano de " + anoPlano + " (" + qtd + " títulos): ficam sem conta."));
            }
            if (vazios > 0) {
                relatorio.avisos.add(vazios + " movimento(s) sem histórico e sem valor (linha em branco no legado) "
                        + "ignorado(s).");
            }
            if (baixasOutroBanco > 0) {
                relatorio.avisos.add(baixasOutroBanco + " baixa(s) feitas no legado por banco diferente do banco do "
                        + "título; o axctg3 guarda o banco só no título.");
            }
            if (!relatorio.erros.isEmpty()) {
                return;
            }
            comparar(doLote);
            if (novos.isEmpty() && alterados.isEmpty() && iguais == 0 && excluidos.isEmpty()
                    && !relatorio.naoImportados.isEmpty()) {
                relatorio.erros.add("Nenhum título do lote pode ser importado (veja NÃO IMPORTADOS).");
            }
        }

        private void carregarCadastros() {
            jdbc.query("select CODIGO, ID from PARCEIRO where COD_EMPRESA = ? and DELETED_DATE is null",
                    rs -> { parceiros.put(rs.getLong(1), uuid(rs, 2)); }, codEmpresa);
            jdbc.query("select CODIGO, ID from BANCO where COD_EMPRESA = ? and DELETED_DATE is null",
                    rs -> { bancos.put(rs.getInt(1), uuid(rs, 2)); }, codEmpresa);
            jdbc.query("select CODIGO, ID, EMISSAO, BAIXA from HISTORICO_FINANCEIRO "
                            + "where COD_EMPRESA = ? and DELETED_DATE is null",
                    rs -> {
                        historicos.put(rs.getInt(1), new Historico(rs.getInt(1), uuid(rs, 2),
                                rs.getBoolean(3), rs.getBoolean(4)));
                    }, codEmpresa);
            // conta do plano do ano do lote; sem plano nesse ano, do mais recente
            Integer comPlano = jdbc.queryForObject("select count(*) from CONTA_CONTABIL "
                            + "where COD_EMPRESA = ? and ANO = ? and DELETED_DATE is null", Integer.class,
                    codEmpresa, lote.getAno());
            anoPlano = comPlano != null && comPlano > 0 ? lote.getAno()
                    : jdbc.queryForObject("select max(ANO) from CONTA_CONTABIL "
                    + "where COD_EMPRESA = ? and DELETED_DATE is null", Integer.class, codEmpresa);
            if (anoPlano != null) {
                jdbc.query("select CODIGO, ID from CONTA_CONTABIL where COD_EMPRESA = ? and ANO = ? and DELETED_DATE is null",
                        rs -> { contas.put(rs.getString(1), uuid(rs, 2)); }, codEmpresa, anoPlano);
            }
            if (parceiros.isEmpty()) {
                relatorio.erros.add("A empresa " + codEmpresa + " não tem parceiros. Importe antes os parceiros.");
            }
            if (bancos.isEmpty()) {
                relatorio.erros.add("A empresa " + codEmpresa + " não tem bancos. Importe antes os bancos.");
            }
            if (historicos.isEmpty()) {
                relatorio.erros.add("A empresa " + codEmpresa
                        + " não tem históricos financeiros. Importe antes os históricos financeiros.");
            }
        }

        /**
         * Título do legado já traduzido para os ids do axctg3; null se tiver problema — aí ele fica de
         * fora (em {@code naoImportados}, com o motivo) e o resto do lote é importado.
         */
        private Titulo converter(ImpTitulo l, List<ImpMovimento> movimentos, Map<String, Integer> contasNaoAchadas) {
            String numero = texto(l.numero());
            String titulo = "Título " + (numero == null ? "(registro " + l.registro() + ")" : numero);
            List<String> problemas = new ArrayList<>();
            if (numero == null) {
                problemas.add("sem número");
            } else if (numero.length() > TAMANHO_NUMERO) {
                problemas.add("número com mais de " + TAMANHO_NUMERO + " caracteres");
            }
            UUID parceiro = l.parceiro() == null ? null : parceiros.get(l.parceiro().longValue());
            if (parceiro == null) {
                problemas.add("parceiro " + l.parceiro() + " não existe na empresa");
            }
            UUID banco = l.banco() == null ? null : bancos.get(l.banco());
            if (banco == null) {
                problemas.add("banco " + l.banco() + " não existe na empresa");
            }
            if (l.dataEmissao() == null || l.dataVencimento() == null) {
                problemas.add("sem data de emissão ou de vencimento");
            }
            if (l.valor() == null) {
                problemas.add("sem valor");
            }
            String codContabil = texto(l.codContabil());
            UUID conta = codContabil == null ? null : contas.get(codContabil);
            if (codContabil != null && conta == null) {
                contasNaoAchadas.merge(codContabil, 1, Integer::sum);
            }

            List<ImpMovimento> ordenados = new ArrayList<>(movimentos);
            ordenados.sort(Comparator.comparing(ImpMovimento::data, Comparator.nullsFirst(Comparator.naturalOrder()))
                    .thenComparing(ImpMovimento::registro, Comparator.nullsFirst(Comparator.naturalOrder())));
            List<Item> itens = new ArrayList<>();
            Item emissao = null;
            boolean emissaoSemValor = false;
            boolean emissaoSemData = false;
            int emissoes = 0;
            int outroBanco = 0;
            int vazios = 0;
            BigDecimal baixado = BigDecimal.ZERO;
            for (ImpMovimento m : ordenados) {
                if (m.historico() == null && (m.valor() == null || m.valor().signum() == 0)) {
                    vazios++;
                    continue;
                }
                Historico h = m.historico() == null ? null : historicos.get(m.historico());
                if (h == null) {
                    problemas.add("movimento com histórico financeiro " + m.historico() + ", que não existe na empresa");
                    continue;
                }
                // emissão sem valor ou sem data no legado: entra com o valor/data do título (ver abaixo)
                if ((m.data() == null && !h.emissao()) || (m.valor() == null && !h.emissao())) {
                    problemas.add("movimento sem data ou sem valor (histórico " + h.codigo() + ")");
                    continue;
                }
                LocalDate data = m.data() != null ? m.data() : l.dataEmissao();
                Item item = new Item(0, data, h.id(), zero(m.valor()), zero(m.juros()), zero(m.desconto()));
                if (h.emissao()) {
                    emissoes++;
                    emissao = item;
                    emissaoSemValor = m.valor() == null;
                    emissaoSemData = m.data() == null;
                    continue;
                }
                itens.add(item);
                if (h.baixa()) {
                    baixado = baixado.add(m.valor());
                }
                if (m.banco() != null && !m.banco().equals(l.banco())) {
                    outroBanco++;
                }
            }
            if (emissoes > 1) {
                problemas.add("mais de um movimento de emissão no legado");
            }
            if (emissao == null && problemas.isEmpty() && historicoEmissao() == null) {
                problemas.add("sem movimento de emissão no legado e a empresa não tem histórico financeiro de emissão");
            }
            if (!problemas.isEmpty()) {
                relatorio.naoImportados.add(titulo + ": " + String.join("; ", problemas) + ".");
                return null;
            }
            if (emissaoSemData) {
                relatorio.divergencias.add(titulo + ": emissão sem data no movimento; importada com a data do título ("
                        + l.dataEmissao() + ").");
            }
            if (emissao == null) {
                Historico h = historicoEmissao();
                relatorio.avisos.add(titulo + ": sem movimento de emissão no legado; criado com a data e o valor do título.");
                emissao = new Item(0, l.dataEmissao(), h.id(), l.valor(), BigDecimal.ZERO, BigDecimal.ZERO);
            } else if (emissaoSemValor) {
                relatorio.divergencias.add(titulo + ": emissão sem valor no movimento; importada com o valor do título ("
                        + l.valor() + ").");
                emissao = emissao.comValor(l.valor());
            } else if (emissao.valor().compareTo(l.valor()) != 0) {
                // o item 1 acompanha o valor do título, como no axctg3 ao editar um título
                relatorio.divergencias.add(titulo + ": emissão de " + emissao.valor() + " no movimento e "
                        + l.valor() + " no título; importada com o valor do título.");
                emissao = emissao.comValor(l.valor());
            }
            BigDecimal recebido = zero(l.recebido());
            if (baixado.compareTo(recebido) != 0) {
                relatorio.divergencias.add(titulo + ": baixas somam " + baixado + " e o legado diz recebido "
                        + recebido + ".");
            }
            List<Item> numerados = new ArrayList<>();
            numerados.add(emissao.comItem(1));
            for (int i = 0; i < itens.size(); i++) {
                numerados.add(itens.get(i).comItem(i + 2));
            }
            for (Item item : numerados) {
                if (item.data().getYear() < 1990 || item.data().getYear() > lote.getAno() + 10) {
                    relatorio.avisos.add(titulo + ": movimento com data " + item.data() + " (digitada errada no legado?).");
                }
            }

            String observacao = texto(l.obs());
            if (observacao == null) {
                observacao = texto(l.observacao());
            }
            Titulo t = new Titulo(numero, l.dataEmissao(), l.dataVencimento(), parceiro, banco,
                    texto(l.numBanco()), l.valor(), conta, observacao, numerados);
            t.baixasOutroBanco = outroBanco;
            t.movimentosVazios = vazios;
            t.baixado = baixado;
            t.cancelado = cancelado(l.obs()) || cancelado(l.observacao());
            return t;
        }

        /** Tira do lote um título já contado (e das somas do relatório), com o motivo. */
        private void naoImportar(Titulo t, String motivo) {
            relatorio.naoImportados.add(motivo);
            titulos--;
            totalValor = totalValor.subtract(t.valor);
            totalBaixado = totalBaixado.subtract(t.baixado);
            if (t.baixado.compareTo(t.valor) < 0) {
                abertos--;
                totalAberto = totalAberto.subtract(t.valor.subtract(t.baixado));
            }
        }

        private Historico historicoEmissao() {
            Historico h = historicos.get(1);
            if (h != null && h.emissao()) {
                return h;
            }
            return historicos.values().stream().filter(Historico::emissao)
                    .min(Comparator.comparing(Historico::codigo)).orElse(null);
        }

        /** Separa novos, alterados e iguais; título do axctg3 que não veio do legado fica de fora. */
        private void comparar(Map<String, Titulo> doLote) {
            Map<String, Gravado> gravados = new HashMap<>();
            jdbc.query("select t.ID, t.NUMERO, t.CREATED_BY, t.DATA_EMISSAO, t.DATA_VENCIMENTO, t.PARCEIRO_ID, "
                            + "t.BANCO_ID, t.NUM_BANCO, t.VALOR, t.CONTA_CONTABIL_ID, t.OBSERVACAO "
                            + "from TITULO_RECEBER t where t.COD_EMPRESA = ? and t.DELETED_DATE is null "
                            + "and t.NUMERO in (select i.NUMERO from IMP_TITULO_RECEBER i where i.LOTE_ID = ?)",
                    rs -> {
                        Gravado g = new Gravado(uuid(rs, 1), rs.getString(2), rs.getString(3),
                                new Titulo(rs.getString(2), data(rs, 4), data(rs, 5), uuid(rs, 6), uuid(rs, 7),
                                        rs.getString(8), rs.getBigDecimal(9), uuid(rs, 10), rs.getString(11),
                                        new ArrayList<>()));
                        gravados.put(g.numero(), g);
                    },
                    codEmpresa, lote.getId());
            Map<UUID, Gravado> porId = new HashMap<>();
            gravados.values().forEach(g -> porId.put(g.id(), g));
            Set<UUID> comItemDoAxctg3 = new HashSet<>();
            jdbc.query("select ir.TITULO_RECEBER_ID, ir.ITEM, ir.DATA, ir.HISTORICO_FINANCEIRO_ID, ir.VALOR, "
                            + "ir.JUROS, ir.DESCONTO, ir.CREATED_BY "
                            + "from ITEM_RECEBER ir join TITULO_RECEBER t on t.ID = ir.TITULO_RECEBER_ID "
                            + "where t.COD_EMPRESA = ? and t.DELETED_DATE is null and ir.DELETED_DATE is null "
                            + "and t.NUMERO in (select i.NUMERO from IMP_TITULO_RECEBER i where i.LOTE_ID = ?)",
                    rs -> {
                        Gravado g = porId.get(uuid(rs, 1));
                        if (g == null) {
                            return;
                        }
                        g.titulo().itens.add(new Item(rs.getInt(2), data(rs, 3), uuid(rs, 4), rs.getBigDecimal(5),
                                rs.getBigDecimal(6), rs.getBigDecimal(7)));
                        if (!IMPORTACAO.equals(rs.getString(8))) {
                            comItemDoAxctg3.add(g.id());
                        }
                    },
                    codEmpresa, lote.getId());

            List<String> alteracoes = new ArrayList<>();
            for (Titulo t : doLote.values()) {
                Gravado g = gravados.get(t.numero);
                if (g == null) {
                    novos.add(t);
                    continue;
                }
                if (!IMPORTACAO.equals(g.criadoPor())) {
                    naoImportar(t, "Título " + t.numero + ": já existe no axctg3 e não veio da importação do legado.");
                    continue;
                }
                if (comItemDoAxctg3.contains(g.id())) {
                    naoImportar(t, "Título " + t.numero + ": tem movimento feito no axctg3; a importação "
                            + "apagaria esse movimento.");
                    continue;
                }
                List<String> mudancas = t.diferencas(g.titulo());
                if (mudancas.isEmpty()) {
                    iguais++;
                } else {
                    t.id = g.id();
                    t.trocarItens = !t.mesmosItens(g.titulo());
                    alteracoes.add("Título " + t.numero + ": " + String.join("; ", mudancas) + ".");
                    alterados.add(t);
                }
            }
            relatorio.avisos.addAll(alteracoes);

            List<String> ficam = new ArrayList<>();
            for (String numero : cancelados) {
                Gravado g = gravados.get(numero);
                if (g == null) {
                    continue;
                }
                if (IMPORTACAO.equals(g.criadoPor()) && !comItemDoAxctg3.contains(g.id())) {
                    excluir.add(g.id());
                    excluidos.add(numero);
                } else {
                    ficam.add(numero);
                }
            }
            if (!cancelados.isEmpty()) {
                relatorio.avisos.add(cancelados.size() + " título(s) cancelado(s) no legado, sem baixa, não entram"
                        + (excluidos.isEmpty() ? "" : " (" + excluidos.size() + " já importado(s) antes, excluído(s) "
                        + "do axctg3)") + ": " + String.join(", ", cancelados) + ".");
            }
            if (!ficam.isEmpty()) {
                relatorio.avisos.add("Cancelado(s) no legado que existem no axctg3 com movimento feito aqui ou criados "
                        + "aqui, e ficam como estão: " + String.join(", ", ficam) + ".");
            }

            LocalDate inicio = LocalDate.of(lote.getAno(), lote.getMes() == null ? 1 : lote.getMes(), 1);
            LocalDate fim = lote.getMes() == null ? inicio.plusYears(1) : inicio.plusMonths(1);
            List<String> soNoAxctg3 = jdbc.queryForList("select t.NUMERO from TITULO_RECEBER t "
                            + "where t.COD_EMPRESA = ? and t.DELETED_DATE is null "
                            + "and t.DATA_EMISSAO >= ? and t.DATA_EMISSAO < ? "
                            + "and t.NUMERO not in (select i.NUMERO from IMP_TITULO_RECEBER i where i.LOTE_ID = ?) "
                            + "order by t.NUMERO", String.class,
                    codEmpresa, inicio, fim, lote.getId());
            if (!soNoAxctg3.isEmpty()) {
                relatorio.avisos.add(soNoAxctg3.size() + " título(s) de " + lote.getPeriodo()
                        + " existem no axctg3 e não vieram no lote (ficam como estão): "
                        + String.join(", ", soNoAxctg3.subList(0, Math.min(50, soNoAxctg3.size())))
                        + (soNoAxctg3.size() > 50 ? "..." : "") + ".");
            }
        }

        void gravar() {
            OffsetDateTime agora = OffsetDateTime.now();
            List<Object[]> apagar = new ArrayList<>();
            for (UUID id : excluir) {
                apagar.add(new Object[]{IMPORTACAO, agora, id});
            }
            emLotes("update ITEM_RECEBER set DELETED_BY = ?, DELETED_DATE = ? "
                    + "where TITULO_RECEBER_ID = ? and DELETED_DATE is null", apagar);
            emLotes("update TITULO_RECEBER set DELETED_BY = ?, DELETED_DATE = ? "
                    + "where ID = ? and DELETED_DATE is null", apagar);
            List<Object[]> titulosNovos = new ArrayList<>();
            List<Object[]> itensNovos = new ArrayList<>();
            for (Titulo t : novos) {
                t.id = UuidProvider.createUuid();
                titulosNovos.add(new Object[]{t.id, IMPORTACAO, agora, t.numero, codEmpresa, t.dataEmissao,
                        t.dataVencimento, t.parceiro, t.banco, t.numBanco, t.valor, t.conta, t.observacao});
                t.itens.forEach(item -> itensNovos.add(linhaItem(t.id, item, agora)));
            }
            List<Object[]> titulosAlterados = new ArrayList<>();
            List<Object[]> itensApagados = new ArrayList<>();
            for (Titulo t : alterados) {
                titulosAlterados.add(new Object[]{t.dataEmissao, t.dataVencimento, t.parceiro, t.banco, t.numBanco,
                        t.valor, t.conta, t.observacao, IMPORTACAO, agora, t.id});
                if (t.trocarItens) {
                    itensApagados.add(new Object[]{IMPORTACAO, agora, t.id});
                    t.itens.forEach(item -> itensNovos.add(linhaItem(t.id, item, agora)));
                }
            }
            emLotes("insert into TITULO_RECEBER (ID, VERSION, CREATED_BY, CREATED_DATE, NUMERO, COD_EMPRESA, "
                    + "DATA_EMISSAO, DATA_VENCIMENTO, PARCEIRO_ID, BANCO_ID, NUM_BANCO, VALOR, CONTA_CONTABIL_ID, "
                    + "OBSERVACAO) values (?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", titulosNovos);
            emLotes("update TITULO_RECEBER set DATA_EMISSAO = ?, DATA_VENCIMENTO = ?, PARCEIRO_ID = ?, BANCO_ID = ?, "
                    + "NUM_BANCO = ?, VALOR = ?, CONTA_CONTABIL_ID = ?, OBSERVACAO = ?, LAST_MODIFIED_BY = ?, "
                    + "LAST_MODIFIED_DATE = ?, VERSION = VERSION + 1 where ID = ?", titulosAlterados);
            emLotes("update ITEM_RECEBER set DELETED_BY = ?, DELETED_DATE = ? "
                    + "where TITULO_RECEBER_ID = ? and DELETED_DATE is null", itensApagados);
            emLotes("insert into ITEM_RECEBER (ID, VERSION, CREATED_BY, CREATED_DATE, TITULO_RECEBER_ID, ITEM, DATA, "
                    + "HISTORICO_FINANCEIRO_ID, VALOR, JUROS, DESCONTO, CONTABILIZADO) "
                    + "values (?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", itensNovos);
        }

        private Object[] linhaItem(UUID titulo, Item item, OffsetDateTime agora) {
            return new Object[]{UuidProvider.createUuid(), IMPORTACAO, agora, titulo, item.item(), item.data(),
                    item.historico(), item.valor(), item.juros(), item.desconto(), Boolean.TRUE};
        }

        private void emLotes(String sql, List<Object[]> linhas) {
            for (int i = 0; i < linhas.size(); i += TAMANHO_LOTE_JDBC) {
                jdbc.batchUpdate(sql, linhas.subList(i, Math.min(i + TAMANHO_LOTE_JDBC, linhas.size())));
            }
        }
    }

    private void gravarRelatorio(ImpLote lote, ImportacaoPlanoContasService.Relatorio relatorio, Execucao e,
                                 boolean importado) {
        StringBuilder sb = new StringBuilder();
        sb.append(importado ? "IMPORTADO em " : "Conferido em ").append(OffsetDateTime.now().withNano(0)).append('\n');
        if (e != null && relatorio.erros.isEmpty()) {
            sb.append(e.novos.size()).append(importado ? " criados, " : " a criar, ")
                    .append(e.alterados.size()).append(importado ? " alterados, " : " a alterar, ")
                    .append(e.iguais).append(" iguais")
                    .append(e.excluidos.isEmpty() ? "" : ", " + e.excluidos.size()
                            + (importado ? " excluídos (cancelados)" : " a excluir (cancelados)"))
                    .append(".\n");
            sb.append(e.titulos).append(" títulos de ").append(lote.getPeriodo()).append(": valor ").append(e.totalValor)
                    .append(", baixado ").append(e.totalBaixado).append(", em aberto ").append(e.totalAberto)
                    .append(" (").append(e.abertos).append(" títulos).\n");
        }
        secao(sb, "ERROS (impedem a importação)", relatorio.erros);
        secao(sb, "NÃO IMPORTADOS (corrija no legado e exporte de novo)", relatorio.naoImportados);
        secao(sb, "DIVERGÊNCIAS (não impedem)", relatorio.divergencias);
        secao(sb, "AVISOS", relatorio.avisos);
        lote.setMensagem(sb.toString());
        if (importado) {
            lote.setSituacao(SituacaoLote.IMPORTADO);
            lote.setDataImportacao(OffsetDateTime.now());
        }
        dataManager.saveWithoutReload(lote);
    }

    private void secao(StringBuilder sb, String titulo, List<String> linhas) {
        if (linhas.isEmpty()) {
            return;
        }
        sb.append('\n').append(titulo).append(" (").append(linhas.size()).append(")\n");
        linhas.stream().limit(LIMITE_LINHAS_SECAO).forEach(linha -> sb.append("  - ").append(linha).append('\n'));
        if (linhas.size() > LIMITE_LINHAS_SECAO) {
            sb.append("  ... e mais ").append(linhas.size() - LIMITE_LINHAS_SECAO).append('\n');
        }
    }

    private static String texto(String valor) {
        if (valor == null) {
            return null;
        }
        String t = valor.trim();
        return t.isEmpty() ? null : t;
    }

    /** O Axial marca a nota cancelada gravando "Cancelada" na observação do título. */
    private static boolean cancelado(String observacao) {
        return observacao != null && observacao.toUpperCase().contains("CANCELAD");
    }

    private static BigDecimal zero(BigDecimal valor) {
        return valor == null ? BigDecimal.ZERO : valor;
    }

    private static Integer inteiro(ResultSet rs, int coluna) throws SQLException {
        int v = rs.getInt(coluna);
        return rs.wasNull() ? null : v;
    }

    private static LocalDate data(ResultSet rs, int coluna) throws SQLException {
        java.sql.Date d = rs.getDate(coluna);
        return d == null ? null : d.toLocalDate();
    }

    /** UUID lido do banco: o driver do Postgres devolve UUID, o HSQLDB dos testes pode devolver outro tipo. */
    private static UUID uuid(ResultSet rs, int coluna) throws SQLException {
        Object v = rs.getObject(coluna);
        if (v == null || v instanceof UUID) {
            return (UUID) v;
        }
        if (v instanceof byte[] b && b.length == 16) {
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(b);
            return new UUID(bb.getLong(), bb.getLong());
        }
        return UUID.fromString(v.toString());
    }

    private record ImpTitulo(Integer registro, String numero, Integer parceiro, LocalDate dataEmissao,
                             LocalDate dataVencimento, Integer banco, String numBanco, BigDecimal valor,
                             BigDecimal recebido, String codContabil, String obs, String observacao) {
    }

    private record ImpMovimento(Integer registro, Integer pai, LocalDate data, Integer historico, BigDecimal valor,
                                BigDecimal juros, BigDecimal desconto, Integer banco) {
    }

    private record Historico(int codigo, UUID id, boolean emissao, boolean baixa) {
    }

    private record Item(int item, LocalDate data, UUID historico, BigDecimal valor, BigDecimal juros,
                        BigDecimal desconto) {
        Item comItem(int numero) {
            return new Item(numero, data, historico, valor, juros, desconto);
        }

        Item comValor(BigDecimal novo) {
            return new Item(item, data, historico, novo, juros, desconto);
        }

        boolean mesmo(Item o) {
            return item == o.item && Objects.equals(data, o.data) && Objects.equals(historico, o.historico)
                    && igual(valor, o.valor) && igual(juros, o.juros) && igual(desconto, o.desconto);
        }
    }

    private record Gravado(UUID id, String numero, String criadoPor, Titulo titulo) {
    }

    /** Título já com os ids do axctg3 — o do lote ou o gravado. */
    private static class Titulo {
        final String numero;
        final LocalDate dataEmissao;
        final LocalDate dataVencimento;
        final UUID parceiro;
        final UUID banco;
        final String numBanco;
        final BigDecimal valor;
        final UUID conta;
        final String observacao;
        final List<Item> itens;
        UUID id;
        boolean trocarItens;
        int baixasOutroBanco;
        int movimentosVazios;
        BigDecimal baixado = BigDecimal.ZERO;
        boolean cancelado;

        Titulo(String numero, LocalDate dataEmissao, LocalDate dataVencimento, UUID parceiro, UUID banco,
               String numBanco, BigDecimal valor, UUID conta, String observacao, List<Item> itens) {
            this.numero = numero;
            this.dataEmissao = dataEmissao;
            this.dataVencimento = dataVencimento;
            this.parceiro = parceiro;
            this.banco = banco;
            this.numBanco = numBanco;
            this.valor = valor;
            this.conta = conta;
            this.observacao = observacao;
            this.itens = itens;
        }

        List<String> diferencas(Titulo gravado) {
            List<String> d = new ArrayList<>();
            if (!Objects.equals(dataEmissao, gravado.dataEmissao)) {
                d.add("emissão " + gravado.dataEmissao + " passa a " + dataEmissao);
            }
            if (!Objects.equals(dataVencimento, gravado.dataVencimento)) {
                d.add("vencimento " + gravado.dataVencimento + " passa a " + dataVencimento);
            }
            if (!Objects.equals(parceiro, gravado.parceiro)) {
                d.add("parceiro trocado");
            }
            if (!Objects.equals(banco, gravado.banco)) {
                d.add("banco trocado");
            }
            if (!Objects.equals(numBanco, texto(gravado.numBanco))) {
                d.add("nosso número " + gravado.numBanco + " passa a " + numBanco);
            }
            if (!igual(valor, gravado.valor)) {
                d.add("valor " + gravado.valor + " passa a " + valor);
            }
            if (!Objects.equals(conta, gravado.conta)) {
                d.add("conta contábil trocada");
            }
            if (!Objects.equals(observacao, texto(gravado.observacao))) {
                d.add("observação trocada");
            }
            if (!mesmosItens(gravado)) {
                d.add("movimentos substituídos (" + gravado.itens.size() + " → " + itens.size() + ")");
            }
            return d;
        }

        boolean mesmosItens(Titulo gravado) {
            if (itens.size() != gravado.itens.size()) {
                return false;
            }
            List<Item> outros = new ArrayList<>(gravado.itens);
            outros.sort(Comparator.comparingInt(Item::item));
            for (int i = 0; i < itens.size(); i++) {
                if (!itens.get(i).mesmo(outros.get(i))) {
                    return false;
                }
            }
            return true;
        }
    }

    private static boolean igual(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) {
            return a == b;
        }
        return a.compareTo(b) == 0;
    }
}
