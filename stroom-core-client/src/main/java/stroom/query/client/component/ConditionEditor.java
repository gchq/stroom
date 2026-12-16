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

import stroom.query.client.ConditionItem;
import stroom.util.shared.StringUtil;
import stroom.widget.component.client.Component;
import stroom.widget.form.client.InvalidInputs;
import stroom.widget.form.client.PendingInputs;
import stroom.widget.form.client.TextBox;

import com.google.gwt.core.client.GWT;
import com.google.gwt.core.client.Scheduler;
import com.google.gwt.dom.client.Element;
import com.google.gwt.event.dom.client.KeyCodes;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.client.Timer;
import com.google.gwt.user.client.ui.FlowPanel;
import com.google.gwt.user.client.ui.Widget;

import java.util.Objects;
import java.util.function.Consumer;

/// Edits a condition of an expression in place, as a term is edited: its text, written in StroomQL, as
/// `lowerCase(Feed) = 'x'`. What is typed is written to the condition once typing stops, and when its editing ends,
/// and its controller ([ConditionEditorController]) has the server read it. Its markup is `ConditionEditor.ui.xml`.
public class ConditionEditor extends Component {

    private static final Binder BINDER = GWT.create(Binder.class);
    // How long after typing stops what is typed is read
    private static final int READ_AFTER_MILLIS = 400;

    @UiField
    FlowPanel layout;
    // The row of its field
    @UiField
    FlowPanel inner;
    @UiField
    TextBox textBox;

    // Has the server read what is typed once typing stops, so that it is read before it is kept
    private final Timer readTimer = new Timer() {
        @Override
        public void run() {
            write();
        }
    };
    private ConditionItem condition;
    private boolean editing;
    // Removes this as a writer of what is typed, which a search, OK or save writes before waiting for its read
    private Runnable removeWriter = () -> {
    };
    private Consumer<ConditionItem> onWritten = condition -> {
    };
    private Runnable onSearch = () -> {
    };

    /// Makes the editor, hidden until [#startEdit] shows it.
    public ConditionEditor() {
        initWidget(BINDER.createAndBindUi(this));
        // The reason the server gave, while the text is what it read
        textBox.setInvalidReason(text -> condition != null && Objects.equals(clean(text), condition.getExpression())
                ? condition.getInvalidReason()
                : null);
        textBox.addKeyDownHandler(event -> {
            if (event.getNativeKeyCode() == KeyCodes.KEY_ENTER) {
                writeOrRetry();
                onSearch.run();
            }
        });
        textBox.addKeyUpHandler(event -> {
            if (editing) {
                readTimer.schedule(READ_AFTER_MILLIS);
            }
        });
    }

    /// Shows the editor for a condition, with its text. Does nothing while it is already editing one.
    ///
    /// @param condition The condition to edit.
    public void startEdit(final ConditionItem condition) {
        if (!editing) {
            this.condition = condition;
            textBox.setText(condition.getExpression());
            showValidity();
            Scheduler.get().scheduleDeferred(() -> layout.setVisible(true));
            editing = true;
            removeWriter = PendingInputs.addWriter(this::writeOrRetry);
        }
    }

    /// Writes what is typed to the condition being edited, if one is, telling its owner if it changed, for the
    /// server to read it.
    public void write() {
        readTimer.cancel();
        if (editing && condition.write(clean(textBox.getText()))) {
            onWritten.accept(condition);
        }
    }

    // Writes what is typed, and has the server read it again if it couldn't be asked to before, as when it couldn't
    // be reached: for the user's own asking, as pressing Enter, or OK
    private void writeOrRetry() {
        readTimer.cancel();
        if (editing && (condition.write(clean(textBox.getText())) || condition.retryRead())) {
            onWritten.accept(condition);
        }
    }

    /// Writes what is typed and hides the editor, if it is editing.
    public void endEdit() {
        if (editing) {
            write();
            layout.setVisible(false);
            editing = false;
            removeWriter.run();
        }
    }

    @Override
    protected void onUnload() {
        // Not left as a writer once gone, while editing
        removeWriter.run();
        super.onUnload();
    }

    /// Marks the box if the server can't read the condition, with the reason as its tooltip, or clears that, as
    /// once the server has read it.
    public void showValidity() {
        InvalidInputs.showReason(textBox);
    }

    /// @return The row of its fields, on which the item it edits draws its looks (e.g. being selected).
    public Element getRow() {
        return inner.getElement();
    }

    /// @param onWritten Given the condition when its text changes, for the server to read it.
    public void setOnWritten(final Consumer<ConditionItem> onWritten) {
        this.onWritten = onWritten;
    }

    /// @param onSearch Run when Enter is pressed in the condition, to run the query.
    public void setOnSearch(final Runnable onSearch) {
        this.onSearch = onSearch;
    }

    private static String clean(final String text) {
        return StringUtil.trimWhitespace(text);
    }


    // --------------------------------------------------------------------------------


    interface Binder extends UiBinder<Widget, ConditionEditor> {

    }
}
