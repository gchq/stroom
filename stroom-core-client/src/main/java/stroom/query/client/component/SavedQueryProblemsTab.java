/*
 * Copyright 2026 Crown Copyright
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package stroom.query.client.component;

import stroom.docref.DocRef;
import stroom.query.shared.SavedQueryProblem;
import stroom.util.shared.NullSafe;
import stroom.widget.button.client.ToolbarButton;
import stroom.widget.component.client.Component;
import stroom.widget.datagrid.client.DataGrid;
import stroom.widget.datagrid.client.PagerPanel;
import stroom.widget.quickfilter.client.QuickFilter;
import stroom.widget.task.client.TaskMonitorFactory;
import stroom.widget.text.client.Label;
import stroom.widget.util.client.MultiSelectionModelImpl;

import com.google.gwt.cell.client.TextCell;
import com.google.gwt.core.client.GWT;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.cellview.client.Column;
import com.google.gwt.user.client.ui.Widget;
import com.google.gwt.view.client.AbstractDataProvider;

import java.util.EnumSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/// The Saved Query Problems screen: a filter, a line saying what the last check found or what is running, a line
/// saying why the last check or fix failed, and the problems found in what is saved, a row each (its kind, the type
/// and name of its document, where it is in it, and what the problem or fix is), several of which can be selected.
/// Its buttons check everything again, fix the selected rows or every row, and open the selected row's document,
/// as a double click does.
public class SavedQueryProblemsTab extends Component {

    private static final Binder BINDER = GWT.create(Binder.class);

    @UiField
    QuickFilter quickFilter;
    @UiField
    Label status;
    @UiField
    Label error;
    @UiField
    Label progress;
    @UiField
    PagerPanel pager;
    @UiField
    ToolbarButton checkButton;
    @UiField
    ToolbarButton fixButton;
    @UiField
    ToolbarButton fixAllButton;
    @UiField
    ToolbarButton openButton;
    @UiField
    DataGrid<SavedQueryProblem> dataGrid;

    private final MultiSelectionModelImpl<SavedQueryProblem> selectionModel;
    private Consumer<Action> onAction = action -> {
    };
    private Consumer<String> onFilterChange = filter -> {
    };
    private Runnable onSelectionChange = () -> {
    };

    /// Makes an empty screen.
    public SavedQueryProblemsTab() {
        initWidget(BINDER.createAndBindUi(this));
        // Rows are fetched again while a check runs, so the selection follows them by key
        dataGrid.setKeyProvider(SavedQueryProblemRows::key);
        selectionModel = dataGrid.addDefaultSelectionModel(true);
        quickFilter.addFilteredGrid(dataGrid);
        quickFilter.setOnChange(text -> onFilterChange.accept(text));
        checkButton.setOnClick(() -> onAction.accept(Action.CHECK));
        fixButton.setOnClick(() -> onAction.accept(Action.FIX));
        fixAllButton.setOnClick(() -> onAction.accept(Action.FIX_ALL));
        openButton.setOnClick(() -> onAction.accept(Action.OPEN));
        selectionModel.addSelectionHandler(event -> {
            onSelectionChange.run();
            if (event.getSelectionType().isDoubleSelect()) {
                onAction.accept(Action.OPEN);
            }
        });
        setStatus(null);
        setError(null);
        setProgress(null);
        addColumns();
    }

    /// @param dataProvider Gives the list its rows.
    public void setDataProvider(final AbstractDataProvider<SavedQueryProblem> dataProvider) {
        dataProvider.addDataDisplay(dataGrid);
    }

    /// @return The task monitor that spins the pager's refresh button.
    public TaskMonitorFactory getTaskMonitor() {
        return pager;
    }

    /// @return The selection.
    public MultiSelectionModelImpl<SavedQueryProblem> getSelectionModel() {
        return selectionModel;
    }

    /// @param status What the last check found or what is running, or null to show nothing.
    public void setStatus(final String status) {
        // Set only when it changes, as it is announced each time it is set.
        setIfChanged(this.status, status);
    }

    /// @param error Why the last check or fix failed, or null to show nothing.
    public void setError(final String error) {
        // Set only when it changes, as it is announced each time it is set.
        setIfChanged(this.error, error);
    }

    /// @param progress How far what is running has got, or null to show nothing. It is kept out of what is
    ///                 announced, as it changes every few seconds.
    public void setProgress(final String progress) {
        setIfChanged(this.progress, progress);
    }

    // Sets a label's text, and hides it if there is none, unless it is already showing that text.
    private static void setIfChanged(final Label label, final String text) {
        final String now = NullSafe.string(text);
        if (!now.equals(label.getText())) {
            label.setText(now);
        }
        label.setVisible(text != null);
    }

    /// @param emptyMessage What the list says when it has no rows and no filter is set.
    public void setEmptyMessage(final String emptyMessage) {
        dataGrid.setEmptyMessage(emptyMessage);
    }

    /// @param actions The actions whose buttons are enabled; the rest are disabled.
    public void setAvailableActions(final Set<Action> actions) {
        checkButton.setEnabled(actions.contains(Action.CHECK));
        fixButton.setEnabled(actions.contains(Action.FIX));
        fixAllButton.setEnabled(actions.contains(Action.FIX_ALL));
        openButton.setEnabled(actions.contains(Action.OPEN));
    }

    /// @param onAction Given the action whose button is pressed; Open is also given on a double click.
    public void setOnAction(final Consumer<Action> onAction) {
        this.onAction = onAction;
    }

    /// @param onFilterChange Given the filter's text each time it changes.
    public void setOnFilterChange(final Consumer<String> onFilterChange) {
        this.onFilterChange = onFilterChange;
    }

    /// @param onSelectionChange Run each time the selection changes.
    public void setOnSelectionChange(final Runnable onSelectionChange) {
        this.onSelectionChange = onSelectionChange;
    }

    /// Puts the focus in the filter.
    public void focusFilter() {
        quickFilter.focus();
    }

    private void addColumns() {
        addTextColumn("Kind", 110, row -> row.getKind().getDisplayValue());
        addTextColumn("Type", 120, row -> NullSafe.get(row.getDocRef(), DocRef::getType));
        addTextColumn("Document", 220, row -> NullSafe.get(row.getDocRef(), DocRef::getName));
        addTextColumn("Part", 220, SavedQueryProblem::getPart);
        addTextColumn("Problem", 600, SavedQueryProblem::getMessage);
    }

    private void addTextColumn(final String name,
                               final int width,
                               final Function<SavedQueryProblem, String> value) {
        dataGrid.addResizableColumn(new Column<SavedQueryProblem, String>(new TextCell()) {
            @Override
            public String getValue(final SavedQueryProblem row) {
                return value.apply(row);
            }
        }, name, width);
    }

    /// What the screen's buttons do.
    public enum Action {
        /// Checks everything saved again.
        CHECK,
        /// Makes the fixes of the selected rows' documents.
        FIX,
        /// Makes every fix.
        FIX_ALL,
        /// Opens the selected row's document.
        OPEN;

        /// @return No action.
        public static Set<Action> none() {
            return EnumSet.noneOf(Action.class);
        }
    }

    interface Binder extends UiBinder<Widget, SavedQueryProblemsTab> {

    }
}
