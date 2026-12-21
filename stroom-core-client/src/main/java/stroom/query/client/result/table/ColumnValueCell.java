/*
 * Copyright 2025 Crown Copyright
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

package stroom.query.client.result.table;

import stroom.cell.tickbox.client.TickBoxCell;
import stroom.cell.tickbox.client.TickBoxState;
import stroom.dashboard.shared.ColumnValue;
import stroom.query.api.ColumnValueSelection;
import stroom.widget.util.client.HtmlBuilder;
import stroom.widget.util.client.HtmlBuilder.Attribute;

import com.google.gwt.cell.client.AbstractCell;
import com.google.gwt.safehtml.shared.SafeHtmlBuilder;

public class ColumnValueCell extends AbstractCell<ColumnValue> {

    private static final TickBoxCell.DefaultAppearance TICK_BOX = new TickBoxCell.DefaultAppearance();
    // What the entry of rows with no value says
    private static final String NO_VALUE = "No value";

    private final ColumnValueSelection.Builder columnValueSelection;

    public ColumnValueCell(final ColumnValueSelection.Builder columnValueSelection) {
        this.columnValueSelection = columnValueSelection;
    }

    @Override
    public void render(final Context context, final ColumnValue item, final SafeHtmlBuilder sb) {
        if (item != null) {
            final HtmlBuilder hb = new HtmlBuilder(sb);
            hb.div(outer -> {

                // The tick box (tick-box.css), showing whether the value is chosen, as a picture: the
                // list's option says it (aria-checked), and is what is clicked to change it
                outer.append(TICK_BOX.getPicture(stateOf(columnValueSelection, item)));

                // No value is one of the values, named as no value can be
                if (item.getValue() == null) {
                    outer.div(NO_VALUE,
                            Attribute.className("column-value-cell__text column-value-cell__text--none"));
                } else {
                    outer.div(item.getValue(), Attribute.className("column-value-cell__text"));
                }
            }, Attribute.className(item.isAvailable()
                    ? "column-value-cell"
                    // A value no row in the table has, given its other filters: faded, but it can still be ticked
                    : "column-value-cell column-value-cell--unavailable"));
        }
    }

    /// @param columnValueSelection The values chosen.
    /// @param item                 A value.
    /// @return Whether the value is chosen, as a tick box shows it.
    public static TickBoxState stateOf(final ColumnValueSelection.Builder columnValueSelection,
                                       final ColumnValue item) {
        final ColumnValueSelection selection = columnValueSelection.build();
        // No value, whose text is null, is ticked as the values are
        final boolean selected = selection.isSelected(item.getValue()) != selection.isInvert();
        return selected
                ? TickBoxState.TICK
                : TickBoxState.UNTICK;
    }
}
