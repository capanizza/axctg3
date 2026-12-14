package br.com.axialsoftware.axctg3.view.fiscal.naturezaoperacao;

import br.com.axialsoftware.axctg3.entity.fiscal.NaturezaOperacao;
import br.com.axialsoftware.axctg3.entity.tabelas.ClassTrib;
import br.com.axialsoftware.axctg3.entity.tabelas.Cst;
import br.com.axialsoftware.axctg3.service.UtilGeralService;
import br.com.axialsoftware.axctg3.view.main.MainView;

import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.data.renderer.ComponentRenderer;
import com.vaadin.flow.data.renderer.Renderer;
import com.vaadin.flow.router.Route;
import io.jmix.core.DataManager;
import io.jmix.core.SaveContext;
import io.jmix.flowui.Dialogs;
import io.jmix.flowui.UiComponents;
import io.jmix.flowui.app.inputdialog.DialogActions;
import io.jmix.flowui.app.inputdialog.DialogOutcome;
import io.jmix.flowui.component.grid.DataGrid;
import io.jmix.flowui.kit.action.ActionPerformedEvent;
import io.jmix.flowui.component.UiComponentUtils;
import io.jmix.flowui.component.checkbox.JmixCheckbox;
import io.jmix.flowui.model.CollectionLoader;
import io.jmix.flowui.view.*;

import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.Set;

import static io.jmix.flowui.app.inputdialog.InputParameter.bigDecimalParameter;
import static io.jmix.flowui.app.inputdialog.InputParameter.entityParameter;

@Route(value = "natureza-operacaos", layout = MainView.class)
@ViewController(id = "NaturezaOperacao.list")
@ViewDescriptor(path = "natureza-operacao-list-view.xml")
@LookupComponent("naturezaOperacaosDataGrid")
@DialogMode(width = "64em")
public class NaturezaOperacaoListView extends StandardListView<NaturezaOperacao> {

    @ViewComponent
    private CollectionLoader<NaturezaOperacao> naturezaOperacaosDl;
    @Autowired
    private UtilGeralService utilGeralService;
    @Autowired
    private UiComponents uiComponents;
    @ViewComponent
    private HorizontalLayout buttonsPanel;
    @ViewComponent
    private DataGrid<NaturezaOperacao> naturezaOperacaosDataGrid;
    @ViewComponent
    private MessageBundle messageBundle;
    @Autowired
    private Dialogs dialogs;
    @Autowired
    private DataManager dataManager;

    @Subscribe
    public void onBeforeShow(final BeforeShowEvent event) {
        naturezaOperacaosDl.setParameter("codEmpresa", utilGeralService.getCodEmpresa());
        naturezaOperacaosDl.load();

        Dialog dialog = UiComponentUtils.findDialog(this);
        buttonsPanel.setVisible(dialog == null);
        // seleção múltipla só na tela normal (alteração em lote); como lookup, uma natureza só
        if (dialog == null) {
            naturezaOperacaosDataGrid.setSelectionMode(Grid.SelectionMode.MULTI);
        }
    }

    /**
     * Grava CST, alíquota de ICMS e/ou cClassTrib nas naturezas marcadas — só os campos
     * preenchidos no diálogo; os vazios ficam como estão. Feito para a virada da GB para o
     * CRT 2 (2026-12-14: as naturezas vêm do legado com CSOSN e a alíquota de crédito do
     * Simples), mas serve a qualquer ajuste em massa.
     */
    @Subscribe("naturezaOperacaosDataGrid.alterarEmLoteAction")
    public void onNaturezaOperacaosDataGridAlterarEmLoteAction(final ActionPerformedEvent event) {
        Set<NaturezaOperacao> selecionadas = naturezaOperacaosDataGrid.getSelectedItems();
        if (selecionadas.isEmpty()) {
            return;
        }
        dialogs.createInputDialog(this)
                .withHeader(messageBundle.formatMessage("alterarEmLote.header", selecionadas.size()))
                .withParameters(
                        entityParameter("cst", Cst.class)
                                .withLabel(messageBundle.getMessage("alterarEmLote.cst")),
                        bigDecimalParameter("aliqIcms")
                                .withLabel(messageBundle.getMessage("alterarEmLote.aliqIcms")),
                        entityParameter("classTrib", ClassTrib.class)
                                .withLabel(messageBundle.getMessage("alterarEmLote.classTrib")))
                .withActions(DialogActions.OK_CANCEL)
                .withCloseListener(closeEvent -> {
                    if (!closeEvent.closedWith(DialogOutcome.OK)) {
                        return;
                    }
                    Cst cst = closeEvent.getValue("cst");
                    BigDecimal aliqIcms = closeEvent.getValue("aliqIcms");
                    ClassTrib classTrib = closeEvent.getValue("classTrib");
                    if (cst == null && aliqIcms == null && classTrib == null) {
                        dialogs.createMessageDialog()
                                .withHeader(messageBundle.getMessage("alterarEmLote.text"))
                                .withText(messageBundle.getMessage("alterarEmLote.nada"))
                                .open();
                        return;
                    }
                    SaveContext saveContext = new SaveContext();
                    for (NaturezaOperacao selecionada : selecionadas) {
                        NaturezaOperacao natureza = dataManager.load(NaturezaOperacao.class)
                                .id(selecionada.getId()).one();
                        if (cst != null) {
                            natureza.setCst(cst);
                        }
                        if (aliqIcms != null) {
                            natureza.setAliqIcms(aliqIcms);
                        }
                        if (classTrib != null) {
                            natureza.setClassTrib(classTrib);
                        }
                        saveContext.saving(natureza);
                    }
                    dataManager.save(saveContext);
                    naturezaOperacaosDl.load();
                    dialogs.createMessageDialog()
                            .withHeader(messageBundle.getMessage("alterarEmLote.text"))
                            .withText(messageBundle.formatMessage("alterarEmLote.feito", selecionadas.size()))
                            .open();
                })
                .open();
    }

    @Supply(to = "naturezaOperacaosDataGrid.venda", subject = "renderer")
    private Renderer<NaturezaOperacao> naturezaOperacaosDataGridVendaRenderer() {
        return new ComponentRenderer<>(naturezaOperacao -> {
            JmixCheckbox checkbox = uiComponents.create(JmixCheckbox.class);
            checkbox.setValue(Boolean.TRUE.equals(naturezaOperacao.getVenda()));
            checkbox.setReadOnly(true);
            checkbox.addClassName("grid-value-checkbox");
            return checkbox;
        });
    }
}
