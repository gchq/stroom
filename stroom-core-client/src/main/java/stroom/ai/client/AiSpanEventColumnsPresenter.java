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

package stroom.ai.client;

import stroom.ai.client.AiSpanEventColumnsPresenter.AiSpanEventColumnsView;
import stroom.widget.popup.client.event.HidePopupRequestEvent;
import stroom.widget.popup.client.event.ShowPopupEvent;
import stroom.widget.popup.client.presenter.PopupPosition;
import stroom.widget.popup.client.presenter.PopupPosition.PopupLocation;
import stroom.widget.popup.client.presenter.PopupType;
import stroom.widget.util.client.Rect;

import com.google.gwt.dom.client.Element;
import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;
import com.gwtplatform.mvp.client.MyPresenterWidget;
import com.gwtplatform.mvp.client.View;

import java.util.List;
import java.util.function.BiConsumer;

/// The Columns popup of the grid of a bar's events (decided by the user 2026-11-30), below its toolbar's Columns
/// button: every column the events have, a tick to show or hide each and up and down to move those shown, and
/// "Reset to default" back to the six default columns in their order and widths. Its changes are the grid's
/// ([AiSpanEventsGrid#show], [AiSpanEventsGrid#move], [AiSpanEventsGrid#reset]), remembered for every chat, the
/// grid drawn again after each.
public class AiSpanEventColumnsPresenter extends MyPresenterWidget<AiSpanEventColumnsView> {

    private AiSpanEventsGrid grid;
    private Runnable onChange = () -> {
    };
    private boolean shown;

    /// @param eventBus The event bus.
    /// @param view     The popup's view.
    @Inject
    public AiSpanEventColumnsPresenter(final EventBus eventBus, final AiSpanEventColumnsView view) {
        super(eventBus, view);
        view.setOnShow(this::onShow);
        view.setOnMove(this::onMove);
        view.setOnReset(this::onResetToDefault);
    }

    /// Shows the popup below its button, or hides it where it is shown.
    ///
    /// @param anchor   The Columns button.
    /// @param grid     The grid whose columns it chooses.
    /// @param onChange Draws the grid again after a change.
    void toggle(final Element anchor, final AiSpanEventsGrid grid, final Runnable onChange) {
        if (shown) {
            hide();
            return;
        }
        this.grid = grid;
        this.onChange = onChange;
        getView().setColumns(grid.options());
        shown = true;
        ShowPopupEvent.builder(this)
                .popupType(PopupType.POPUP)
                .popupPosition(new PopupPosition(new Rect(anchor).grow(3), PopupLocation.BELOW))
                .addAutoHidePartner(anchor)
                .onHide(event -> shown = false)
                .fire();
    }

    /// Hides the popup, where it is shown.
    void hide() {
        if (shown) {
            HidePopupRequestEvent.builder(this).fire();
        }
    }

    private void onShow(final String id, final boolean show) {
        if (grid != null && grid.show(id, show)) {
            changed();
        } else if (grid != null) {
            // Refused (the last column shown): its tick back as it was.
            getView().setColumns(grid.options());
        }
    }

    private void onMove(final String id, final int by) {
        if (grid != null && grid.move(id, by)) {
            changed();
        }
    }

    private void onResetToDefault() {
        if (grid != null) {
            grid.reset();
            changed();
        }
    }

    private void changed() {
        getView().setColumns(grid.options());
        onChange.run();
    }


    // --------------------------------------------------------------------------------


    /// The popup's view: a row a column, with its tick and its up and down buttons, and the reset button.
    public interface AiSpanEventColumnsView extends View {

        /// @param options The columns, as the popup lists them ([AiSpanEventsGrid#options]).
        void setColumns(List<AiSpanEventsGrid.ColumnOption> options);

        /// @param onShow Told of a column ticked (true) or unticked (false), by its id.
        void setOnShow(BiConsumer<String, Boolean> onShow);

        /// @param onMove Told of a column to move up (-1) or down (1), by its id.
        void setOnMove(BiConsumer<String, Integer> onMove);

        /// @param onReset Told of "Reset to default".
        void setOnReset(Runnable onReset);
    }
}
