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

import stroom.alert.client.event.ConfirmEvent;
import stroom.content.client.component.ContentTabController;
import stroom.dispatch.client.RestFactory;
import stroom.docref.DocRef;
import stroom.document.client.event.OpenDocumentEvent;
import stroom.preferences.client.DateTimeFormatter;
import stroom.query.client.component.SavedQueryProblemsTab.Action;
import stroom.query.shared.SavedQueryProblem;
import stroom.query.shared.SavedQueryProblem.Kind;
import stroom.query.shared.SavedQueryProblems;
import stroom.query.shared.SavedQueryProblemsResource;
import stroom.svg.shared.SvgImage;
import stroom.widget.datagrid.client.ListDataProvider;

import com.google.gwt.core.client.GWT;
import com.google.gwt.user.client.Timer;
import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/// Shows what the last check of everything saved for StroomQL found, for administrators: it checks everything
/// again, fixes the selected rows' documents or every document, after asking, and opens a row's document. A check
/// or fix runs on the server; while one runs, this asks every two seconds how far it has got, until it has ended.
public class SavedQueryProblemsTabController extends ContentTabController {

    public static final String TAB_TYPE = "SavedQueryProblems";

    private static final SavedQueryProblemsResource RESOURCE = GWT.create(SavedQueryProblemsResource.class);

    /// How often, in milliseconds, it asks how far a check or fix has got.
    static final int POLL_MS = 2_000;

    private final SavedQueryProblemsTab view;
    private final RestFactory restFactory;
    private final Function<Long, String> formatTime;
    private final ListDataProvider<SavedQueryProblem> dataProvider = new ListDataProvider<>();
    private final Timer pollTimer;

    private SavedQueryProblems latest = SavedQueryProblems.notChecked();
    private String filter;
    // The rows being fixed, the row in place of the first of which is selected once they are gone.
    private List<SavedQueryProblem> fixedRows;

    /// Made by GIN, with its screen.
    ///
    /// @param eventBus          The application's event bus.
    /// @param view              Its component.
    /// @param restFactory       Asks the server.
    /// @param dateTimeFormatter Formats times as the user prefers.
    @Inject
    public SavedQueryProblemsTabController(final EventBus eventBus,
                                           final SavedQueryProblemsTab view,
                                           final RestFactory restFactory,
                                           final DateTimeFormatter dateTimeFormatter) {
        super(eventBus);
        this.view = view;
        this.restFactory = restFactory;
        this.formatTime = dateTimeFormatter::format;
        initWidget(view);
        pollTimer = new Timer() {
            @Override
            public void run() {
                fetch();
            }
        };
        onDispose(pollTimer::cancel);

        // The pager's refresh, a page change, and a poll fetch what was found again
        dataProvider.setListUpdater(range -> fetch());
        view.setDataProvider(dataProvider);
        view.setOnFilterChange(text -> {
            filter = text;
            showRows();
        });
        view.setOnSelectionChange(this::enableActions);
        view.setOnAction(this::onAction);
        view.focusFilter();
    }

    @Override
    public String getLabel() {
        return "Saved Query Problems";
    }

    @Override
    public SvgImage getIcon() {
        return SvgImage.WARNING;
    }

    @Override
    public String getType() {
        return TAB_TYPE;
    }

    private void onAction(final Action action) {
        switch (action) {
            case CHECK -> start(Call.CHECK, null, null);
            case FIX -> confirmFix(selectedFixRows());
            case FIX_ALL -> confirmFix(null);
            case OPEN -> open();
        }
    }

    private void fetch() {
        restFactory
                .create(RESOURCE)
                .method(SavedQueryProblemsResource::get)
                .onSuccess(this::show)
                .onFailure(error -> {
                    // Shown on the screen, not as an alert that would come every poll, and polled again while
                    // something is running, so the screen doesn't stay as it was when one poll fails.
                    view.setError("Unable to fetch what was found: " + error.getMessage());
                    if (latest.isRunning()) {
                        pollTimer.schedule(POLL_MS);
                    }
                })
                .owner(this)
                .taskMonitorFactory(view.getTaskMonitor())
                .exec();
    }

    // Asks before fixing the given rows' documents, or every document if null.
    private void confirmFix(final List<SavedQueryProblem> rows) {
        final List<SavedQueryProblem> toFix = rows == null
                ? fixRows(latest.getProblems())
                : rows;
        final List<DocRef> docs = SavedQueryProblemRows.docsToFix(toFix);
        if (docs.isEmpty()) {
            return;
        }
        // Every fix of a document is made, not only those of the rows chosen.
        final List<SavedQueryProblem> changed = SavedQueryProblemRows.fixesIn(latest.getProblems(), docs);
        final String message = (rows == null
                ? "Fix everything that can be fixed: "
                : "Fix every part that can be fixed in the selected rows' documents: ")
                               + SavedQueryProblemRows.plural(changed.size(), "part") + " in "
                               + SavedQueryProblemRows.plural(docs.size(), "document")
                               + ". Each document is saved with its fixes, which mean the same as what they "
                               + "replace, and the fix is audited. Go on?";
        ConfirmEvent.fire(this, message, ok -> {
            if (ok) {
                start(rows == null
                        ? Call.FIX_ALL
                        : Call.FIX, docs, changed);
            }
        });
    }

    // Starts a check or fix on the server, and shows what is then running. Once a fix that started has ended, the
    // row in place of the first of the rows it changed is selected.
    private void start(final Call call, final List<DocRef> docs, final List<SavedQueryProblem> changed) {
        restFactory
                .create(RESOURCE)
                .method(resource -> switch (call) {
                    case CHECK -> resource.refresh();
                    case FIX -> resource.fix(docs);
                    case FIX_ALL -> resource.fixAll();
                })
                .onSuccess(result -> {
                    // Set only once the fix has started, so that a refused or failed start selects nothing later.
                    fixedRows = result != null && result.isRunning()
                            ? changed
                            : null;
                    show(result);
                })
                .owner(this)
                .taskMonitorFactory(view.getTaskMonitor())
                .exec();
    }

    private void open() {
        final List<SavedQueryProblem> selected = view.getSelectionModel().getSelectedItems();
        if (selected.size() == 1 && selected.get(0).getDocRef() != null) {
            OpenDocumentEvent.fire(this, selected.get(0).getDocRef(), true);
        }
    }

    // Shows a result, and asks again soon if something is running.
    private void show(final SavedQueryProblems result) {
        if (result == null) {
            return;
        }
        latest = result;
        view.setStatus(SavedQueryProblemRows.status(result, formatTime));
        view.setProgress(SavedQueryProblemRows.progress(result));
        view.setError(result.getError());
        if (result.getProblems() != null) {
            view.setEmptyMessage(SavedQueryProblemRows.NO_PROBLEMS);
        } else if (result.isRunning()) {
            view.setEmptyMessage(SavedQueryProblemRows.FIRST_CHECK_RUNNING);
        } else {
            view.setEmptyMessage(SavedQueryProblemRows.NOT_CHECKED);
        }
        if (!result.isRunning() && fixedRows != null) {
            view.getSelectionModel().selectNextAfterRemove(fixedRows);
            fixedRows = null;
        }
        showRows();
        if (result.isRunning()) {
            pollTimer.schedule(POLL_MS);
        } else {
            pollTimer.cancel();
        }
    }

    private void showRows() {
        dataProvider.setCompleteList(SavedQueryProblemRows.filter(latest.getProblems(), filter));
        enableActions();
    }

    private void enableActions() {
        final Set<Action> actions = Action.none();
        if (!latest.isRunning()) {
            actions.add(Action.CHECK);
            if (!selectedFixRows().isEmpty()) {
                actions.add(Action.FIX);
            }
            if (SavedQueryProblemRows.count(latest.getProblems(), Kind.FIX) > 0) {
                actions.add(Action.FIX_ALL);
            }
        }
        final List<SavedQueryProblem> selected = view.getSelectionModel().getSelectedItems();
        if (selected.size() == 1 && selected.get(0).getDocRef() != null) {
            actions.add(Action.OPEN);
        }
        view.setAvailableActions(actions);
    }

    private List<SavedQueryProblem> selectedFixRows() {
        return fixRows(view.getSelectionModel().getSelectedItems());
    }

    private static List<SavedQueryProblem> fixRows(final List<SavedQueryProblem> rows) {
        final List<SavedQueryProblem> fixes = new ArrayList<>();
        if (rows != null) {
            for (final SavedQueryProblem row : rows) {
                if (row.getKind() == Kind.FIX && row.getDocRef() != null) {
                    fixes.add(row);
                }
            }
        }
        return fixes;
    }

    // The calls that start work on the server.
    private enum Call {
        CHECK,
        FIX,
        FIX_ALL
    }
}
