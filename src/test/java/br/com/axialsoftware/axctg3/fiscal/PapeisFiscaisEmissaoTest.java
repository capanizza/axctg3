package br.com.axialsoftware.axctg3.fiscal;

import br.com.axialsoftware.axctg3.entity.User;
import br.com.axialsoftware.axctg3.entity.cadastros.Grupo;
import br.com.axialsoftware.axctg3.entity.financeiro.HistoricoFinanceiro;
import br.com.axialsoftware.axctg3.entity.tabelas.AliquotaIbsCbs;
import br.com.axialsoftware.axctg3.security.GerenteFiscalRole;
import br.com.axialsoftware.axctg3.security.OperadorFiscalRole;
import br.com.axialsoftware.axctg3.security.UiMinimalRole;
import br.com.axialsoftware.axctg3.test_support.AuthenticatedAsAdmin;
import io.jmix.core.DataManager;
import io.jmix.core.SaveContext;
import io.jmix.core.security.SystemAuthenticator;
import io.jmix.data.PersistenceHints;
import io.jmix.security.role.assignment.RoleAssignmentRoleType;
import io.jmix.securitydata.entity.RoleAssignmentEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A emissão de NF-e roda sob a sessão de quem clica em Emitir, e o DataManager devolve
 * vazio (sem erro) para entidade sem permissão de leitura. Dois pontos da emissão leem
 * tabelas fora do módulo fiscal: {@code NfeXmlBuilder.buscarAliquotaIbsCbs} (sem ela o
 * IBS/CBS de 2026 sai zerado em silêncio, e o CRT 2 de 2027 para dizendo que não há
 * alíquota) e {@code TituloReceberEventListener} (histórico financeiro 1, ao gerar os
 * títulos da nota de venda). Confere que os dois papéis fiscais enxergam as duas.
 */
@SpringBootTest
@ActiveProfiles("test")
@ExtendWith(AuthenticatedAsAdmin.class)
class PapeisFiscaisEmissaoTest {

    // Valores variam por execução: o HSQLDB de teste é persistente (ver GrupoIsolamentoTest).
    // Faixa própria (1.200.000+): na de 800.000 o histórico codigo=1 colidia com o do
    // TituloReceberGeracaoTest no índice único; o tearDown apaga de verdade, sem deixar sobra.
    private static final int BASE = 1_200_000 + (int) (System.currentTimeMillis() % 100_000) * 2;
    private static final java.util.concurrent.atomic.AtomicInteger CASO = new java.util.concurrent.atomic.AtomicInteger();

    @Autowired
    DataManager dataManager;
    @Autowired
    SystemAuthenticator systemAuthenticator;

    private HistoricoFinanceiro historico;
    private String username;
    private int codEmpresa;

    @BeforeEach
    void setUp() {
        codEmpresa = BASE + CASO.getAndIncrement();
        historico = dataManager.create(HistoricoFinanceiro.class);
        historico.setCodigo(1);
        historico.setCodEmpresa(codEmpresa);
        historico.setNome("Emissão de teste");
        historico.setEmissao(true);
        historico = dataManager.save(historico);
    }

    @AfterEach
    void tearDown() {
        SaveContext remover = new SaveContext().removing(historico)
                .setHint(PersistenceHints.SOFT_DELETION, false);
        if (username != null) {
            dataManager.load(RoleAssignmentEntity.class)
                    .query("select r from sec_RoleAssignmentEntity r where r.username = :username")
                    .parameter("username", username)
                    .list().forEach(remover::removing);
            dataManager.load(User.class)
                    .query("select u from User u where u.username = :username")
                    .parameter("username", username)
                    .list().forEach(remover::removing);
        }
        dataManager.save(remover);
    }

    @ParameterizedTest
    @ValueSource(strings = {OperadorFiscalRole.CODE, GerenteFiscalRole.CODE})
    void papelFiscalLeAsTabelasQueAEmissaoUsa(String papel) {
        username = "fiscal_" + papel + "_" + codEmpresa;
        criarUsuario(username, papel);

        systemAuthenticator.withUser(username, () -> {
            // alíquota-teste de 2026 vem do changelog
            AliquotaIbsCbs aliquota2026 = dataManager.load(AliquotaIbsCbs.class)
                    .query("select e from AliquotaIbsCbs e where e.ano = :ano")
                    .parameter("ano", 2026)
                    .optional().orElse(null);
            assertThat(aliquota2026).as("AliquotaIbsCbs de 2026 visível para " + papel).isNotNull();

            HistoricoFinanceiro lido = dataManager.load(HistoricoFinanceiro.class)
                    .query("select e from HistoricoFinanceiro e where e.codigo = 1 and e.codEmpresa = :codEmpresa")
                    .parameter("codEmpresa", codEmpresa)
                    .optional().orElse(null);
            assertThat(lido).as("HistoricoFinanceiro 1 visível para " + papel).isNotNull();
            return null;
        });
    }

    private void criarUsuario(String username, String papel) {
        User user = dataManager.create(User.class);
        user.setUsername(username);
        user.setCodGrupo(Grupo.CODIGO_AXIAL);
        SaveContext salvar = new SaveContext().saving(user)
                .saving(atribuicao(username, papel))
                .saving(atribuicao(username, UiMinimalRole.CODE));
        dataManager.save(salvar);
    }

    private RoleAssignmentEntity atribuicao(String username, String papel) {
        RoleAssignmentEntity atribuicao = dataManager.create(RoleAssignmentEntity.class);
        atribuicao.setUsername(username);
        atribuicao.setRoleCode(papel);
        atribuicao.setRoleType(RoleAssignmentRoleType.RESOURCE);
        return atribuicao;
    }
}
