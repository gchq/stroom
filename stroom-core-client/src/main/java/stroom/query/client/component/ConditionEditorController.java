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

import stroom.dispatch.client.RestFactory;
import stroom.docref.DocRef;
import stroom.query.client.ConditionItem;
import stroom.query.shared.ExpressionResource;
import stroom.query.shared.ReadConditionRequest;
import stroom.widget.component.client.Controller;
import stroom.widget.form.client.PendingInputs;

import com.google.gwt.core.client.GWT;
import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/// Has the server read the condition that a [ConditionEditor] writes, giving the condition the fields that it uses,
/// or why it can't be read, and tells its owner, which shows the condition again.
public class ConditionEditorController extends Controller {

    private static final ExpressionResource EXPRESSION_RESOURCE = GWT.create(ExpressionResource.class);

    private final RestFactory restFactory;
    private ConditionEditor editor;
    private DocRef dataSource;
    private List<String> fieldNames;
    private Runnable onRead = () -> {
    };
    // Ends each read still waited for; ended if this is disposed, as its reads' answers are then dropped
    private final List<Runnable> pendingReads = new ArrayList<>();

    /// Made by GIN; [#attach(ConditionEditor)] gives it its editor.
    ///
    /// @param eventBus    The application's event bus.
    /// @param restFactory Has the server read the conditions.
    @Inject
    public ConditionEditorController(final EventBus eventBus,
                                     final RestFactory restFactory) {
        super(eventBus);
        this.restFactory = restFactory;
        onDispose(() -> new ArrayList<>(pendingReads).forEach(Runnable::run));
    }

    /// Attaches this to the editor whose conditions it has read.
    ///
    /// @param editor The editor.
    /// @return This, for its owner to keep.
    public ConditionEditorController attach(final ConditionEditor editor) {
        this.editor = Objects.requireNonNull(editor, "editor");
        editor.setOnWritten(this::read);
        return this;
    }

    /// @param dataSource The data source whose fields a condition may use, or null if they aren't known.
    public void setDataSource(final DocRef dataSource) {
        this.dataSource = dataSource;
    }

    /// @param fieldNames The names of the fields that a condition may use where there is no data source, as in a
    ///                   receipt rule, or null if any may be used.
    public void setFieldNames(final List<String> fieldNames) {
        this.fieldNames = fieldNames;
    }

    /// @param onRead Run when the server has read a condition, to show it again.
    public void setOnRead(final Runnable onRead) {
        this.onRead = onRead;
    }

    /// Has the server read a condition's text, as it is now. Until it has, what would keep the condition, as a
    /// search, a dialog's OK or a save, waits for it ([PendingInputs]).
    ///
    /// @param condition The condition.
    public void read(final ConditionItem condition) {
        final String expression = condition.getExpression();
        final Runnable end = PendingInputs.start();
        pendingReads.add(end);
        restFactory
                .create(EXPRESSION_RESOURCE)
                .method(res -> res.readCondition(new ReadConditionRequest(expression, dataSource, fieldNames)))
                .onSuccess(result -> {
                    condition.checked(expression, result.getFields(), result.getError());
                    read(end);
                })
                .onFailure(error -> {
                    // Read again when Enter is pressed in it, or a search, OK or save is asked for while it is edited
                    condition.readFailed(expression, "The condition can't be read now (" + error.getMessage()
                                                     + "); press Enter in it to try again");
                    read(end);
                })
                .owner(this)
                .exec();
    }

    private void read(final Runnable end) {
        pendingReads.remove(end);
        if (editor != null) {
            editor.showValidity();
        }
        onRead.run();
        // Last, so that what waited for it sees the condition shown as read
        end.run();
    }
}
