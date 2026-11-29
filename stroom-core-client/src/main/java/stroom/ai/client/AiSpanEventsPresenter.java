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
import stroom.ai.shared.AiSpanEvents;
import stroom.ai.shared.GetAiSpanEventsRequest;
import stroom.widget.popup.client.event.ShowPopupEvent;
import stroom.widget.popup.client.presenter.PopupSize;
import stroom.widget.popup.client.presenter.PopupType;

import com.google.gwt.safehtml.shared.SafeHtml;
import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;
import com.gwtplatform.mvp.client.MyPresenterWidget;
import com.gwtplatform.mvp.client.View;

import java.util.function.Consumer;

/// The events a bar of a chat's chart is made of, in a dialog of their own (asked for by the user 2026-11-29, chat
/// 197: a bar's count of events in its pinned tooltip opens it): a scrolled table of them in time order
/// ([AiSpanEventsTable]), read from the chat's workspace by the server, each opening in Stroom as the chart's
/// markers do, the dialog kept open.
public class AiSpanEventsPresenter extends MyPresenterWidget<AiSpanEventsView> {

    private static final int INITIAL_WIDTH = 1100;
    private static final int INITIAL_HEIGHT = 600;

    private final AskStroomAiClient client;
    private Consumer<String> onLink = href -> {
    };

    /// @param eventBus The event bus.
    /// @param view     The dialog's view.
    /// @param client   The chat's REST client.
    @Inject
    public AiSpanEventsPresenter(final EventBus eventBus,
                                 final AiSpanEventsView view,
                                 final AskStroomAiClient client) {
        super(eventBus, view);
        this.client = client;
        view.setOnLink(this::onOpen);
    }

    /// Reads a bar's events and shows them.
    ///
    /// @param chatId The chat the chart is in.
    /// @param of     The bar: its chart's table, id, name and count of events.
    /// @param onLink Opens an event's link, as the chat opens a link in an answer.
    public void show(final int chatId, final AiGanttInteraction.EventsOf of, final Consumer<String> onLink) {
        this.onLink = onLink;
        client.getSpanEvents(new GetAiSpanEventsRequest(chatId, of.table(), of.id()), events -> {
            getView().setContent(AiSpanEventsTable.html(events));
            ShowPopupEvent.builder(this)
                    .popupType(PopupType.CLOSE_DIALOG)
                    .popupSize(PopupSize.resizable(INITIAL_WIDTH, INITIAL_HEIGHT))
                    .caption(caption(of, events))
                    .fire();
        }, this);
    }

    /// @param of     The bar.
    /// @param events Its events.
    /// @return The dialog's caption: the bar's events by name, with their count, e.g.
    /// "Events of View mail.pst: 11 events" (the events tier, one per event in Stroom).
    static String caption(final AiGanttInteraction.EventsOf of, final AiSpanEvents events) {
        return "Events of " + of.name() + ": "
               + AiGanttTooltips.eventCount(Math.max(events.getTotal(), events.getEvents().size()));
    }

    // An event opened from the table, the dialog kept open (decided by the user 2026-11-29: it closed, so each event
    // meant opening the dialog again from its bar); it is not modal, so the data it opens in can be used beside it.
    private void onOpen(final String href) {
        onLink.accept(href);
    }


    // --------------------------------------------------------------------------------


    /// The dialog's view: the table, scrolled.
    public interface AiSpanEventsView extends View {

        /// @param content The table, as [AiSpanEventsTable#html] makes it.
        void setContent(SafeHtml content);

        /// @param onLink Opens a link clicked in the table (its `href`), never followed.
        void setOnLink(Consumer<String> onLink);
    }
}
