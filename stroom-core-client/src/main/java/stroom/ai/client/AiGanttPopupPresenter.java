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

import stroom.ai.client.AiGanttPopupPresenter.AiGanttPopupView;
import stroom.ai.shared.MermaidGantt;
import stroom.widget.popup.client.event.HidePopupEvent;
import stroom.widget.popup.client.event.ShowPopupEvent;
import stroom.widget.popup.client.presenter.PopupSize;
import stroom.widget.popup.client.presenter.PopupType;

import com.google.gwt.dom.client.Element;
import com.google.gwt.event.shared.HandlerRegistration;
import com.google.gwt.user.client.ui.Widget;
import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;
import com.gwtplatform.mvp.client.MyPresenterWidget;
import com.gwtplatform.mvp.client.View;

import java.util.function.Consumer;
import java.util.function.IntConsumer;

/// A chart from the chat shown larger, in a dialog of its own (Stroom's popup, as the chat's other dialogs are):
/// drawn at the dialog's width, again as the dialog is resized, starting at the span the chat's chart shows, and
/// zoomed and reset as it is in the chat ([AiGanttInteraction]). Closing it leaves the chat's chart as it was. An
/// event opened from it is opened by the chat's link handling, the dialog kept open.
public class AiGanttPopupPresenter extends MyPresenterWidget<AiGanttPopupView> {

    private static final int INITIAL_WIDTH = 1200;
    private static final int INITIAL_HEIGHT = 700;

    private final AiGanttTooltip tooltip;
    // Opens a link to an event, as the chat does; nothing until a chart is shown.
    private Consumer<String> onLink = href -> {
    };
    // Lists a bar's events, as the chat does; nothing until a chart is shown.
    private Consumer<AiGanttInteraction.EventsOf> onEvents = of -> {
    };

    /// @param eventBus The event bus.
    /// @param view     The dialog's view.
    /// @param tooltip  The tooltip of what is pointed at in the chart.
    @Inject
    public AiGanttPopupPresenter(final EventBus eventBus,
                                 final AiGanttPopupView view,
                                 final AiGanttTooltip tooltip) {
        super(eventBus, view);
        this.tooltip = tooltip;
        view.setOnResize(this::onResize);
    }

    @Override
    protected void onBind() {
        super.onBind();
        // Nothing to maximise in the dialog itself.
        for (final HandlerRegistration registration : new AiGanttInteraction(chart -> {
        }, tooltip, this::onOpen, this::onEventsOf).bind(getView().getContainer())) {
            registerHandler(registration);
        }
    }

    /// Shows a chart from the chat in the dialog.
    ///
    /// @param chatChart The chart's element in the chat (of [AiMermaidCharts#CHART_CLASS]).
    /// @param onLink    Opens a link to one of its events, as the chat opens a link in an answer.
    /// @param onEvents  Lists the events one of its bars is made of, as the chat does.
    public void show(final Element chatChart,
                     final Consumer<String> onLink,
                     final Consumer<AiGanttInteraction.EventsOf> onEvents) {
        this.onLink = onLink;
        this.onEvents = onEvents;
        final String text = chatChart.getAttribute(AiMermaidCharts.SOURCE_ATTRIBUTE);
        final MermaidGantt gantt = AiMermaidCharts.parse(text);
        if (gantt == null) {
            return;
        }
        // At the chat's chart's level of detail and colour scheme, where it has levels, zoomed as it is (its span and
        // the lane it shows alone).
        getView().setChart(AiMermaidCharts.zoomedChart(text, gantt, AiGanttInteraction.zoomOf(chatChart),
                AiGanttChart.WIDTH, false, AiGanttInteraction.levelOf(chatChart),
                AiGanttInteraction.schemeOf(chatChart)));
        final String caption = gantt.getTitle() == null || gantt.getTitle().isEmpty()
                ? "Timeline"
                : gantt.getTitle();
        ShowPopupEvent.builder(this)
                .popupType(PopupType.CLOSE_DIALOG)
                .popupSize(PopupSize.resizable(INITIAL_WIDTH, INITIAL_HEIGHT))
                .caption(caption)
                .onShow(event -> onResize(getView().getChartWidth()))
                .fire();
    }

    // A bar's events listed from the chart: the dialog closed, so their dialog is seen.
    private void onEventsOf(final AiGanttInteraction.EventsOf of) {
        HidePopupEvent.builder(this).fire();
        onEvents.accept(of);
    }

    // An event opened from the chart (a bar's end, or a link in a pinned tooltip), the dialog kept open and the task
    // kept pinned with its tooltip (decided by the user 2026-11-29: closing the dialog closed the pinned tooltip
    // with it); it is not modal, so the data it opens in can be used beside it.
    private void onOpen(final String href) {
        onLink.accept(href);
    }

    // Draws the chart again at the dialog's width, keeping its span.
    private void onResize(final int width) {
        final Element chart = getView().getChart();
        if (chart == null) {
            return;
        }
        final int drawnWidth = Math.max(AiGanttChart.MIN_WIDTH, width);
        if (drawnWidth != AiGanttInteraction.widthOf(chart)) {
            chart.setAttribute(AiMermaidCharts.WIDTH_ATTRIBUTE, String.valueOf(drawnWidth));
            AiGanttInteraction.draw(chart, AiGanttInteraction.viewOf(chart), drawnWidth);
        }
    }


    // --------------------------------------------------------------------------------


    /// The dialog's view: the chart, scrolled when it is taller than the dialog.
    public interface AiGanttPopupView extends View {

        /// @param chartHtml The chart's element, as [AiMermaidCharts#chart] writes it.
        void setChart(String chartHtml);

        /// @return The chart's element, or null if none is shown.
        Element getChart();

        /// @return The width a chart has to be drawn in, in pixels.
        int getChartWidth();

        /// @return The widget the chart is in, for its handlers.
        Widget getContainer();

        /// @param onResize Called with [#getChartWidth] as the dialog is resized.
        void setOnResize(IntConsumer onResize);
    }
}
