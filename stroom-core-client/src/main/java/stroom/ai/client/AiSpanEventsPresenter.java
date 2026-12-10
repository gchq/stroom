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

import stroom.ai.client.AiSpanEventsPresenter.AiSpanEventsView;
import stroom.ai.shared.AiSpanEvent;
import stroom.ai.shared.AiSpanEvents;
import stroom.ai.shared.GetAiSpanEventValuesRequest;
import stroom.ai.shared.MermaidGantt;
import stroom.dashboard.client.table.ColumnValuesDataSupplier;
import stroom.dashboard.client.table.ColumnValuesFilterPresenter;
import stroom.dashboard.client.table.FilterCellManager;
import stroom.dashboard.shared.ColumnValues;
import stroom.data.client.presenter.RestDataProvider;
import stroom.data.grid.client.ColSpec;
import stroom.data.grid.client.Heading;
import stroom.data.grid.client.HeadingListener;
import stroom.data.grid.client.MyDataGrid;
import stroom.data.grid.client.PagerView;
import stroom.dispatch.client.RestErrorHandler;
import stroom.query.api.Column;
import stroom.query.api.ColumnFilter;
import stroom.query.api.ColumnValueSelection;
import stroom.query.api.Sort.SortDirection;
import stroom.svg.shared.SvgImage;
import stroom.util.client.DataGridUtil;
import stroom.util.shared.PageRequest;
import stroom.util.shared.PageResponse;
import stroom.util.shared.ResultPage;
import stroom.widget.button.client.InlineSvgButton;
import stroom.widget.button.client.InlineSvgToggleButton;
import stroom.widget.menu.client.presenter.HideMenuEvent;
import stroom.widget.menu.client.presenter.IconMenuItem;
import stroom.widget.menu.client.presenter.Item;
import stroom.widget.menu.client.presenter.ShowMenuEvent;
import stroom.widget.popup.client.event.HidePopupRequestEvent;
import stroom.widget.popup.client.event.ShowPopupEvent;
import stroom.widget.popup.client.presenter.PopupPosition;
import stroom.widget.popup.client.presenter.PopupPosition.PopupLocation;
import stroom.widget.popup.client.presenter.PopupSize;
import stroom.widget.popup.client.presenter.PopupType;
import stroom.widget.util.client.ElementUtil;
import stroom.widget.util.client.Rect;

import com.google.gwt.cell.client.AbstractCell;
import com.google.gwt.core.client.Scheduler;
import com.google.gwt.dom.client.Element;
import com.google.gwt.dom.client.NativeEvent;
import com.google.gwt.safehtml.shared.SafeHtmlBuilder;
import com.google.gwt.safehtml.shared.SafeHtmlUtils;
import com.google.gwt.user.cellview.client.SortIcon;
import com.google.gwt.user.client.Timer;
import com.google.gwt.view.client.Range;
import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;
import com.gwtplatform.mvp.client.MyPresenterWidget;
import com.gwtplatform.mvp.client.View;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/// The events a bar of a chat's chart is made of, in a dialog of their own (asked for by the user 2026-11-29, chat
/// 197: a bar's count of events in its pinned tooltip opens it): Stroom's own paged grid of them (a page of
/// [AiSpanEventsGrid#PAGE_SIZE]), each column sorted from its heading's menu and filtered as a dashboard table's
/// are (the text its values contain, typed below its name once the toolbar's filter button shows the filter row,
/// and the values ticked in its list of values, Stroom's own [ColumnValuesFilterPresenter]), paged, sorted and
/// filtered by the server, the pager saying how many there are; their times in the chart's zone. Each cell's value
/// is copied from the copy icon shown on hover, as in Stroom's other grids
/// ([stroom.data.client.presenter.CopyTextCell], asked for by the user 2026-12-01). Each event opens in Stroom as
/// the chart's markers do, the dialog kept open. Its columns are the user's choice of every column the events have
/// (decided by the user 2026-11-30), from the Columns button beside the filter button
/// ([AiSpanEventColumnsPresenter]), ordered by dragging their headings as a dashboard table's are (asked for by the
/// user 2026-12-01), with the widths they gave them, remembered for every chat ([AiSpanEventColumnChoice]).
public class AiSpanEventsPresenter extends MyPresenterWidget<AiSpanEventsView> {

    private static final int INITIAL_WIDTH = 1100;
    private static final int INITIAL_HEIGHT = 600;
    private static final int OPEN_WIDTH = 110;

    private final AskStroomAiClient client;
    private final PagerView pagerView;
    private final ColumnValuesFilterPresenter valuesFilterPresenter;
    private final MyDataGrid<AiSpanEvent> dataGrid;
    private final InlineSvgToggleButton filterButton = new InlineSvgToggleButton();
    private final InlineSvgButton columnsButton = new InlineSvgButton();
    private final AiSpanEventColumnsPresenter columnsPresenter;
    private final AiSpanEventColumnChoice choice = new AiSpanEventColumnChoice(
            new AiSpanEventColumnChoice.BrowserStore());
    private final Headings headings = new Headings();
    // The grid's columns as drawn, in its order, the events' links' last.
    private final List<com.google.gwt.user.cellview.client.Column<AiSpanEvent, ?>> drawn = new ArrayList<>();
    private AiSpanEventsGrid grid = new AiSpanEventsGrid(choice);
    private RestDataProvider<AiSpanEvent, ResultPage<AiSpanEvent>> dataProvider;
    private int chatId;
    private AiGanttInteraction.EventsOf of;
    private Consumer<String> onLink = href -> {
    };

    /// @param eventBus              The event bus.
    /// @param view                  The dialog's view.
    /// @param client                The chat's REST client.
    /// @param pagerView             The grid's pager.
    /// @param valuesFilterPresenter A column's list of values, as a dashboard table's.
    /// @param columnsPresenter      The Columns popup.
    @Inject
    public AiSpanEventsPresenter(final EventBus eventBus,
                                 final AiSpanEventsView view,
                                 final AskStroomAiClient client,
                                 final PagerView pagerView,
                                 final ColumnValuesFilterPresenter valuesFilterPresenter,
                                 final AiSpanEventColumnsPresenter columnsPresenter) {
        super(eventBus, view);
        this.client = client;
        this.pagerView = pagerView;
        this.valuesFilterPresenter = valuesFilterPresenter;
        this.columnsPresenter = columnsPresenter;
        dataGrid = new MyDataGrid<>(this, AiSpanEventsGrid.PAGE_SIZE);
        dataGrid.addStyleName("ai-span-events-grid");
        dataGrid.setHeadingListener(headings);
        dataGrid.setAllowHeaderSelection(true);
        // The columns chosen are ordered by dragging their headings, as a dashboard table's are (asked for by the
        // user 2026-12-01).
        dataGrid.setAllowMove(true);
        drawColumns();
        // The dashboard table's button showing or hiding the row of its columns' text filters, in the toolbar above
        // the grid (asked for by the user 2026-11-29: shown by default they crowded the headings).
        filterButton.setSvg(SvgImage.FILTER);
        pagerView.addButton(filterButton);
        // Beside it, the button choosing the columns shown (decided by the user 2026-11-30).
        columnsButton.setSvg(SvgImage.TABLE);
        columnsButton.setTitle(AiSpanEventsGrid.CHOOSE_COLUMNS);
        pagerView.addButton(columnsButton);
        showFilters();
        pagerView.setDataWidget(dataGrid);
        view.setDataView(pagerView);
        view.setOnLink(this::onOpen);
    }

    @Override
    protected void onBind() {
        super.onBind();
        registerHandler(filterButton.addClickHandler(event -> {
            grid.toggleFilters();
            showFilters();
        }));
        registerHandler(columnsButton.addClickHandler(event ->
                columnsPresenter.toggle(columnsButton.getElement(), grid, this::onColumnsChosen)));
    }

    /// Shows a bar's events, the first page in time order, none filtered, the filter row hidden, the columns the
    /// user chose (the defaults until they do).
    ///
    /// @param chatId The chat the chart is in.
    /// @param of     The bar: its chart's table, id, name, count of events and the chart's zone.
    /// @param onLink Opens an event's link, as the chat opens a link in an answer.
    public void show(final int chatId, final AiGanttInteraction.EventsOf of, final Consumer<String> onLink) {
        this.chatId = chatId;
        this.of = of;
        this.onLink = onLink;
        grid = new AiSpanEventsGrid(choice);
        showFilters();
        drawColumns();
        getView().setNote("");
        if (dataProvider == null) {
            dataProvider = new RestDataProvider<AiSpanEvent, ResultPage<AiSpanEvent>>(getEventBus()) {
                @Override
                protected void exec(final Range range,
                                    final Consumer<ResultPage<AiSpanEvent>> dataConsumer,
                                    final RestErrorHandler errorHandler) {
                    fetch(range, dataConsumer, errorHandler);
                }
            };
            dataProvider.addDataDisplay(dataGrid);
        } else {
            firstPage();
        }
        ShowPopupEvent.builder(this)
                .popupType(PopupType.CLOSE_DIALOG)
                .popupSize(PopupSize.resizable(INITIAL_WIDTH, INITIAL_HEIGHT))
                .caption(caption(of))
                .onHide(event -> {
                    valuesFilterPresenter.hide();
                    columnsPresenter.hide();
                })
                .fire();
    }

    /// @param of The bar.
    /// @return The dialog's caption: the bar's events by its name, without the count of events the name ends in,
    /// e.g. "Events of View mail.pst" for the bar `View mail.pst (11 events)` (asked for by the user 2026-12-01: the
    /// caption said the count twice, and the pager says it).
    static String caption(final AiGanttInteraction.EventsOf of) {
        return "Events of " + MermaidGantt.withoutCount(of.name());
    }

    // Reads a page, as the grid asks for it: its note and the times' heading from what it says.
    private void fetch(final Range range,
                       final Consumer<ResultPage<AiSpanEvent>> dataConsumer,
                       final RestErrorHandler errorHandler) {
        if (of == null) {
            dataConsumer.accept(new ResultPage<>(List.of(), PageResponse.empty()));
            return;
        }
        client.getSpanEvents(grid.request(chatId, of, range.getStart(), range.getLength()), events -> {
            getView().setNote(AiSpanEventsGrid.note(events));
            final boolean zoned = grid.zone(events.getZone());
            if (grid.setAvailable(events.getColumns())) {
                // The events' columns, the user's choice applied to them (none filtered yet, so none cleared).
                grid.takeCleared();
                drawColumns();
            } else if (zoned) {
                dataGrid.redrawHeaders();
            }
            if (events.getOffset() != dataGrid.getPageStart()) {
                dataGrid.setPageStart(events.getOffset());
            }
            dataConsumer.accept(page(events));
        }, errorHandler, pagerView);
    }

    // The page as the grid's data: its events, where it starts, and how many pass the filters.
    private static ResultPage<AiSpanEvent> page(final AiSpanEvents events) {
        return new ResultPage<>(events.getEvents(), new PageResponse((long) events.getOffset(),
                events.getEvents().size(), (long) events.getFiltered(), true));
    }

    // The filter row shown or hidden as the grid holds it, with the button's state and tooltip; hidden, its filters
    // still apply, as a dashboard table's do.
    private void showFilters() {
        filterButton.setState(grid.showFilters());
        filterButton.setTitle(grid.filtersTitle());
        if (grid.showFilters()) {
            dataGrid.addStyleName("showValueFilters");
        } else {
            dataGrid.removeStyleName("showValueFilters");
        }
    }

    // The first page again, as sorted and filtered now.
    private void firstPage() {
        if (dataGrid.getPageStart() != 0) {
            dataGrid.setPageStart(0);
        } else if (dataProvider != null) {
            dataProvider.refresh();
        }
    }

    // The grid's columns made again as the grid holds them: those shown, in order, at their widths, each value with
    // its copy icon shown on hover; then the events' links, not moved by a drag (they aren't a column chosen) and
    // with no copy icon.
    private void drawColumns() {
        for (final com.google.gwt.user.cellview.client.Column<AiSpanEvent, ?> column : drawn) {
            dataGrid.removeColumn(column);
        }
        drawn.clear();
        for (final String id : grid.shownIds()) {
            final com.google.gwt.user.cellview.client.Column<AiSpanEvent, String> column =
                    DataGridUtil.copyTextColumnBuilder((AiSpanEvent event) -> event.get(id), getEventBus())
                            .build();
            dataGrid.addResizableColumn(column, new AiSpanEventsHeader(() -> grid.column(id), headings),
                    grid.width(id));
            drawn.add(column);
        }
        final com.google.gwt.user.cellview.client.Column<AiSpanEvent, AiSpanEvent> open =
                new com.google.gwt.user.cellview.client.Column<AiSpanEvent, AiSpanEvent>(new LinkCell()) {
                    @Override
                    public AiSpanEvent getValue(final AiSpanEvent event) {
                        return event;
                    }
                };
        dataGrid.addColumn(ColSpec.<AiSpanEvent>builder()
                .column(open)
                .name(AiSpanEventsGrid.OPEN_HEADING)
                .resizable(true)
                .movable(false)
                .width(OPEN_WIDTH)
                .build());
        drawn.add(open);
        dataGrid.redrawHeaders();
        dataGrid.redraw();
    }

    // A change in the Columns popup: the grid drawn again; the first page again where hiding a column cleared its
    // filters or sort.
    private void onColumnsChosen() {
        drawColumns();
        if (grid.takeCleared()) {
            firstPage();
        }
    }

    // An event opened from the grid, the dialog kept open (decided by the user 2026-11-29: it closed, so each event
    // meant opening the dialog again from its bar); it is not modal, so the data it opens in can be used beside it.
    private void onOpen(final String href) {
        onLink.accept(href);
    }

    // The heading's menu: a sort option a direction, and none.
    private List<Item> sortItems(final String field) {
        final Column column = grid.column(field);
        final List<Item> items = new ArrayList<>();
        items.add(sortItem(field, column, 0, SortIcon.SORT_ASCENDING_ICON, SortIcon.SORT_ASCENDING,
                SortDirection.ASCENDING));
        items.add(sortItem(field, column, 1, SortIcon.SORT_DESCENDING_ICON, SortIcon.SORT_DESCENDING,
                SortDirection.DESCENDING));
        items.add(sortItem(field, column, 2, SortIcon.SORT_NONE, SortIcon.UNSORTED, null));
        return items;
    }

    private Item sortItem(final String field,
                          final Column column,
                          final int priority,
                          final SvgImage icon,
                          final String text,
                          final SortDirection direction) {
        return new IconMenuItem.Builder()
                .priority(priority)
                .icon(icon)
                .text(text)
                .command(() -> {
                    if (grid.sort(field, direction)) {
                        dataGrid.redrawHeaders();
                        firstPage();
                    }
                })
                .highlight(direction == null
                        ? column.getSort() == null
                        : column.getSort() != null && column.getSort().getDirection() == direction)
                .build();
    }


    // --------------------------------------------------------------------------------


    /// The dialog's view: the note of why there are no events or why their times are in UTC, where there is one, and
    /// the grid's pager below it.
    public interface AiSpanEventsView extends View {

        /// @param view The grid, in its pager.
        void setDataView(View view);

        /// @param note Why there are no events or why their times are in UTC ([AiSpanEventsGrid#note]), or empty for
        ///             none.
        void setNote(String note);

        /// @param onLink Opens a link clicked in the grid (its `href`), never followed.
        void setOnLink(Consumer<String> onLink);
    }


    // --------------------------------------------------------------------------------


    // An event's link opening it in Stroom, or nothing where it has no stream and event.
    private static final class LinkCell extends AbstractCell<AiSpanEvent> {

        @Override
        public void render(final Context context, final AiSpanEvent event, final SafeHtmlBuilder sb) {
            final String href = event == null
                    ? null
                    : AiSpanEventsGrid.link(event);
            if (href != null) {
                sb.appendHtmlConstant("<a class=\"" + AiSpanEventsGrid.LINK_CLASS + "\" href=\""
                                      + SafeHtmlUtils.htmlEscape(href) + "\">")
                        .appendEscaped(event.getStreamId() + ":" + event.getEventId())
                        .appendHtmlConstant("</a>");
            }
        }
    }


    // --------------------------------------------------------------------------------


    // The headings' clicks, as a dashboard table's: the button of a column's list of values shows it, its text
    // filter's button turns it off or on, anywhere else its menu of sorts; and the changes to its filters.
    private final class Headings implements HeadingListener, FilterCellManager {

        private int menuColumn = -1;
        private int valuesColumn = -1;

        @Override
        public void onMoveStart(final NativeEvent event, final Supplier<Heading> headingSupplier) {
            // A heading dragged (or a column resized), as a dashboard table's: its menu and list of values hidden,
            // as the columns they are for may move.
            if (menuColumn != -1) {
                HideMenuEvent.builder().fire(AiSpanEventsPresenter.this);
            }
            if (valuesColumn != -1) {
                valuesFilterPresenter.hide();
            }
        }

        @Override
        public void onMoveEnd(final NativeEvent event, final Supplier<Heading> headingSupplier) {
            // The move itself is told by moveColumn.
        }

        @Override
        public void onShowMenu(final NativeEvent event, final Supplier<Heading> headingSupplier) {
            final Heading heading = headingSupplier.get();
            final List<String> shown = grid.shownIds();
            if (heading == null || heading.getColIndex() < 0 || heading.getColIndex() >= shown.size()) {
                return;
            }
            final int index = heading.getColIndex();
            final String field = shown.get(index);
            new Timer() {
                @Override
                public void run() {
                    onHeading(event, heading.getElement(), index, field);
                }
            }.schedule(0);
        }

        private void onHeading(final NativeEvent event,
                               final Element th,
                               final int index,
                               final String field) {
            final Element target = event.getEventTarget().cast();
            final Element valuesButton = ElementUtil.findChild(th, "column-valueFilterIcon");
            final Element disableButton = ElementUtil.findChild(th, "dashboard-table-filter-cell-disable-button");
            final boolean onValues = valuesButton != null && valuesButton.isOrHasChild(target);
            final boolean onDisable = disableButton != null && disableButton.isOrHasChild(target);
            if (valuesColumn == index) {
                HidePopupRequestEvent.builder(valuesFilterPresenter).fire();
            } else if (onValues) {
                valuesColumn = index;
                final Column column = grid.column(field);
                final ColumnValuesDataSupplier supplier = new ValuesSupplier(column, field);
                valuesFilterPresenter.show(() -> valuesButton, th, column, () -> supplier,
                        hide -> valuesColumn = -1, column.getColumnValueSelection(), this);
            } else if (onDisable) {
                final Column column = grid.column(field);
                final ColumnFilter.Builder builder = ColumnFilter.fromColumn(column);
                setColumnFilter(column, builder.enabled(!builder.build().isEnabled()).build());
                dataGrid.redrawHeaders();
            }
            if (menuColumn == index) {
                HideMenuEvent.builder().fire(AiSpanEventsPresenter.this);
            } else if (!onValues && !onDisable) {
                menuColumn = index;
                ShowMenuEvent.builder()
                        .items(sortItems(field))
                        .popupPosition(new PopupPosition(new Rect(th).grow(3), PopupLocation.BELOW))
                        .addAutoHidePartner(th)
                        .onHide(hide -> menuColumn = -1)
                        .fire(AiSpanEventsPresenter.this);
            }
        }

        @Override
        public void moveColumn(final int fromIndex, final int toIndex) {
            // A heading dropped, as a dashboard table's (MyDataGrid's MoveHandle): the order saved for every chat. The
            // grid moves its own column after this, so its columns are drawn again once it has, as the grid holds
            // them: a column dropped after the events' links goes before them.
            grid.move(fromIndex, toIndex);
            Scheduler.get().scheduleDeferred(AiSpanEventsPresenter.this::drawColumns);
        }

        @Override
        public void resizeColumn(final int colIndex, final int size) {
            // Remembered for every chat, with the columns chosen (decided by the user 2026-11-30).
            final List<String> shown = grid.shownIds();
            if (colIndex >= 0 && colIndex < shown.size()) {
                grid.resize(shown.get(colIndex), size);
            }
        }

        @Override
        public void setColumnFilter(final Column column, final ColumnFilter columnFilter) {
            final String field = AiSpanEventsGrid.fieldOf(column);
            if (field != null && grid.filter(field, columnFilter)) {
                firstPage();
            }
        }

        @Override
        public void setValueSelection(final Column column, final ColumnValueSelection columnValueSelection) {
            final String field = AiSpanEventsGrid.fieldOf(column);
            if (field != null && grid.select(field, columnValueSelection)) {
                firstPage();
            }
        }
    }


    // --------------------------------------------------------------------------------


    // A column's distinct values, read from the server for its list of values, with how many events have each.
    private final class ValuesSupplier extends ColumnValuesDataSupplier {

        private final String field;

        private ValuesSupplier(final Column column, final String field) {
            super(column, null);
            this.field = field;
        }

        @Override
        protected void exec(final Range range,
                            final Consumer<ColumnValues> dataConsumer,
                            final RestErrorHandler errorHandler) {
            if (of == null) {
                dataConsumer.accept(ColumnValues.empty());
                return;
            }
            client.getSpanEventValues(new GetAiSpanEventValuesRequest(grid.request(chatId, of, 0, 0), field,
                            getNameFilter(), new PageRequest(range.getStart(), range.getLength())), dataConsumer,
                    errorHandler, getTaskMonitorFactory());
        }
    }
}
