package br.com.axialsoftware.axctg3.fiscal;

import br.com.axialsoftware.axctg3.Axctg3Application;
import br.com.axialsoftware.axctg3.entity.fiscal.NaturezaOperacao;
import br.com.axialsoftware.axctg3.view.fiscal.naturezaoperacao.NaturezaOperacaoListView;
import com.vaadin.flow.component.grid.GridMultiSelectionModel;
import io.jmix.flowui.ViewNavigators;
import io.jmix.flowui.component.grid.DataGrid;
import io.jmix.flowui.kit.component.button.JmixButton;
import io.jmix.flowui.testassist.FlowuiTestAssistConfiguration;
import io.jmix.flowui.testassist.UiTest;
import io.jmix.flowui.testassist.UiTestUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A lista de naturezas abre (descritor válido) com seleção múltipla e o botão "Alterar em
 * lote", que só se habilita com alguma natureza marcada.
 */
@UiTest
@SpringBootTest(classes = {Axctg3Application.class, FlowuiTestAssistConfiguration.class})
@ActiveProfiles("test")
class NaturezaOperacaoListViewUiTest {

    @Autowired
    ViewNavigators viewNavigators;

    @Test
    void abreComSelecaoMultiplaEAlterarEmLote() {
        viewNavigators.view(UiTestUtils.getCurrentView(), NaturezaOperacaoListView.class).navigate();
        NaturezaOperacaoListView view = UiTestUtils.getCurrentView();

        DataGrid<NaturezaOperacao> grid = UiTestUtils.getComponent(view, "naturezaOperacaosDataGrid");
        assertThat(grid.getSelectionModel()).isInstanceOf(GridMultiSelectionModel.class);
        assertThat(grid.getColumnByKey("aliqIcms")).isNotNull();

        JmixButton alterarEmLote = UiTestUtils.getComponent(view, "alterarEmLoteButton");
        assertThat(alterarEmLote.isVisible()).isTrue();
        assertThat(alterarEmLote.getText()).isEqualTo("Alterar em lote");
        assertThat(alterarEmLote.isEnabled()).isFalse();
    }
}
