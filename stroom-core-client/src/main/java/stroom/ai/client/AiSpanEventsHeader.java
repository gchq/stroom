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

import stroom.dashboard.client.table.FilterCell;
import stroom.dashboard.client.table.FilterCellManager;
import stroom.query.api.Column;
import stroom.query.client.presenter.ColumnHeaderHtmlUtil;
import stroom.svg.shared.SvgImage;
import stroom.widget.util.client.HtmlBuilder;
import stroom.widget.util.client.HtmlBuilder.Attribute;
import stroom.widget.util.client.SvgImageUtil;

import com.google.gwt.cell.client.AbstractCell;
import com.google.gwt.cell.client.CompositeCell;
import com.google.gwt.cell.client.HasCell;
import com.google.gwt.safehtml.shared.SafeHtmlBuilder;
import com.google.gwt.user.cellview.client.Header;

import java.util.List;
import java.util.function.Supplier;

/// The heading of a column of the grid of a bar's events ([AiSpanEventsPresenter]), as a dashboard table's: its name
/// with its sort and the button of its list of values on one line (the name cut short where narrow, whole in its
/// tooltip), and its text filter below while the filter row is shown (Stroom's own [FilterCell]); without
/// the dashboard's tooltip of a column's expression, which these columns don't have. Its column is the grid's as it
/// is now, so it is drawn again with its sort and name without making the grid's columns again.
final class AiSpanEventsHeader extends Header<Column> {

    private final Supplier<Column> column;

    /// @param column            Gives the column as the grid holds it now.
    /// @param filterCellManager Told of a change to its text filter.
    AiSpanEventsHeader(final Supplier<Column> column, final FilterCellManager filterCellManager) {
        super(new CompositeCell<>(List.<HasCell<Column, ?>>of(
                part(new TitleCell()),
                part(new FilterCell(filterCellManager)))));
        this.column = column;
    }

    @Override
    public Column getValue() {
        return column.get();
    }

    private static HasCell<Column, Column> part(final AbstractCell<Column> cell) {
        return new com.google.gwt.user.cellview.client.Column<Column, Column>(cell) {
            @Override
            public Column getValue(final Column column) {
                return column;
            }
        };
    }


    // --------------------------------------------------------------------------------


    // Its name and sort, as a dashboard table's heading writes them, then its list of values' button, blue where it
    // leaves values out.
    private static final class TitleCell extends AbstractCell<Column> {

        @Override
        public void render(final Context context, final Column column, final SafeHtmlBuilder sb) {
            final HtmlBuilder hb = new HtmlBuilder(sb);
            // Its name cut short with an ellipsis where the column is narrow, so whole in its tooltip.
            hb.div(div -> ColumnHeaderHtmlUtil.writeHeader(column, div), Attribute.className("column-top"),
                    Attribute.title(column.getName()));
            hb.div(div -> {
                String className = "svgIcon column-valueFilterIcon";
                if (column.getColumnValueSelection() != null && column.getColumnValueSelection().isEnabled()) {
                    className += " icon-colour__blue";
                }
                div.append(SvgImageUtil.toSafeHtml(SvgImage.VALUE_FILTER, className));
            }, Attribute.className("column-valueFilter"), Attribute.title("Filter by its values"));
        }
    }
}
