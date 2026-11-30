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
import stroom.svg.shared.SvgImage;
import stroom.widget.button.client.Button;
import stroom.widget.button.client.InlineSvgButton;
import stroom.widget.tickbox.client.view.CustomCheckBox;

import com.google.gwt.user.client.ui.FlowPanel;
import com.google.gwt.user.client.ui.Widget;
import com.gwtplatform.mvp.client.ViewImpl;

import java.util.List;
import java.util.function.BiConsumer;

/// The Columns popup's view: a row a column (its tick and name, then its up and down buttons, for those shown),
/// scrolled where there are many, and "Reset to default" below them.
public class AiSpanEventColumnsViewImpl extends ViewImpl implements AiSpanEventColumnsView {

    /// The reset button's text.
    static final String RESET = "Reset to default";

    private final FlowPanel panel = new FlowPanel();
    private final FlowPanel rows = new FlowPanel();
    private BiConsumer<String, Boolean> onShow = (id, show) -> {
    };
    private BiConsumer<String, Integer> onMove = (id, by) -> {
    };
    private Runnable onReset = () -> {
    };

    /// Makes the popup's panel.
    public AiSpanEventColumnsViewImpl() {
        panel.setStyleName("ai-span-event-columns");
        rows.setStyleName("ai-span-event-columns-list");
        final Button reset = new Button();
        reset.setText(RESET);
        reset.addStyleName("ai-span-event-columns-reset");
        reset.addClickHandler(event -> onReset.run());
        panel.add(rows);
        panel.add(reset);
    }

    @Override
    public Widget asWidget() {
        return panel;
    }

    @Override
    public void setColumns(final List<AiSpanEventsGrid.ColumnOption> options) {
        rows.clear();
        for (final AiSpanEventsGrid.ColumnOption option : options) {
            rows.add(row(option));
        }
    }

    @Override
    public void setOnShow(final BiConsumer<String, Boolean> onShow) {
        this.onShow = onShow;
    }

    @Override
    public void setOnMove(final BiConsumer<String, Integer> onMove) {
        this.onMove = onMove;
    }

    @Override
    public void setOnReset(final Runnable onReset) {
        this.onReset = onReset;
    }

    // A column's row: its tick (the last shown can't be unticked), and up and down for one shown.
    private Widget row(final AiSpanEventsGrid.ColumnOption option) {
        final FlowPanel row = new FlowPanel();
        row.setStyleName("ai-span-event-columns-row");
        final CustomCheckBox tick = new CustomCheckBox();
        tick.setLabel(option.name());
        tick.setValue(option.shown());
        tick.setEnabled(!option.shown() || option.canHide());
        tick.setTitle(option.shown() && !option.canHide()
                ? "At least one column is shown"
                : option.name());
        tick.addStyleName("ai-span-event-columns-tick");
        tick.addValueChangeHandler(event -> onShow.accept(option.id(), Boolean.TRUE.equals(event.getValue())));
        row.add(tick);
        if (option.shown()) {
            row.add(button(SvgImage.UP, "Move up", option.canMoveUp(), () -> onMove.accept(option.id(), -1)));
            row.add(button(SvgImage.DOWN, "Move down", option.canMoveDown(), () -> onMove.accept(option.id(), 1)));
        }
        return row;
    }

    private static InlineSvgButton button(final SvgImage icon,
                                          final String title,
                                          final boolean enabled,
                                          final Runnable onClick) {
        final InlineSvgButton button = new InlineSvgButton();
        button.setSvg(icon);
        button.setTitle(title);
        button.setEnabled(enabled);
        button.addStyleName("ai-span-event-columns-move");
        button.addClickHandler(event -> onClick.run());
        return button;
    }
}
