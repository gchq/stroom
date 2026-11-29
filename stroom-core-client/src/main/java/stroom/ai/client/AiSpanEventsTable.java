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

import stroom.ai.shared.AiSpanEvent;
import stroom.ai.shared.AiSpanEvents;
import stroom.widget.util.client.HtmlBuilder;
import stroom.widget.util.client.HtmlBuilder.Attribute;

import com.google.gwt.safehtml.shared.SafeHtml;
import com.google.gwt.safehtml.shared.SafeHtmlUtils;

import java.util.List;

/// The table of the events a bar of a chat's chart is made of ([AiSpanEventsPresenter]): in time order, a row an
/// event with its time, what was done (its label), its type, host, account and what it acted on, and its link
/// opening it in Stroom (as the chart's markers open events), or none where it has no stream and event; a note of
/// how many were left out past the cap. Every text escaped. Worked out apart from the dialog, so it can be tested.
final class AiSpanEventsTable {

    /// The class of an event's link.
    static final String LINK_CLASS = "ai-span-events-link";
    /// The columns' headings.
    static final List<String> HEADINGS = List.of("Time (UTC)", "Event", "Type", "Host", "Account", "Object",
            "Open");

    private AiSpanEventsTable() {
        // Static only.
    }

    /// @param events The bar's events.
    /// @return The dialog's content: a note of how many there are (e.g. "First 500 of 1,204 events"), then the table;
    /// or the reason there are none.
    static SafeHtml html(final AiSpanEvents events) {
        final HtmlBuilder html = new HtmlBuilder();
        html.div(note(events), Attribute.className("ai-span-events-note"));
        if (events.getEvents().isEmpty()) {
            return html.toSafeHtml();
        }
        final StringBuilder table = new StringBuilder("<table class=\"ai-span-events-table\"><thead><tr>");
        for (final String heading : HEADINGS) {
            table.append("<th>").append(SafeHtmlUtils.htmlEscape(heading)).append("</th>");
        }
        table.append("</tr></thead><tbody>");
        for (final AiSpanEvent event : events.getEvents()) {
            table.append("<tr>");
            cell(table, time(event.getTime()));
            cell(table, event.getLabel());
            cell(table, event.getType());
            cell(table, event.getHost());
            cell(table, event.getAccount());
            cell(table, event.getObject());
            final String href = link(event);
            table.append("<td>");
            if (href != null) {
                table.append("<a class=\"").append(LINK_CLASS).append("\" href=\"")
                        .append(SafeHtmlUtils.htmlEscape(href)).append("\">")
                        .append(SafeHtmlUtils.htmlEscape(event.getStreamId() + ":" + event.getEventId()))
                        .append("</a>");
            }
            table.append("</td></tr>");
        }
        table.append("</tbody></table>");
        html.appendTrustedString(table.toString());
        return html.toSafeHtml();
    }

    /// @param events The bar's events.
    /// @return How many are listed: "1 event", "12 events", "First 500 of 1204 events"; else why there are none.
    static String note(final AiSpanEvents events) {
        final int shown = events.getEvents().size();
        if (shown == 0) {
            return events.getMessage() == null
                    ? "No events."
                    : events.getMessage();
        }
        return shown < events.getTotal()
                ? "First " + shown + " of " + events.getTotal() + " events, in time order."
                : AiGanttTooltips.eventCount(shown) + ", in time order.";
    }

    /// @param event An event.
    /// @return The chat's link opening it in Stroom's data viewer ([ChatLinks#openStreamLink]), or null where it
    /// has no stream and event in Stroom (or none that reads).
    static String link(final AiSpanEvent event) {
        final Long stream = positive(event.getStreamId());
        final Long record = positive(event.getEventId());
        return stream == null || record == null
                ? null
                : ChatLinks.openStreamLink(stream, record);
    }

    // A time as the table holds it (ISO 8601, UTC) to the second, its T a space and its zone left out.
    private static String time(final String time) {
        if (time == null) {
            return null;
        }
        final String shown = time.replace('T', ' ');
        final int dot = shown.indexOf('.');
        return dot > 0
                ? shown.substring(0, dot)
                : shown.endsWith("Z")
                        ? shown.substring(0, shown.length() - 1)
                        : shown;
    }

    private static void cell(final StringBuilder table, final String value) {
        table.append("<td>").append(value == null
                ? ""
                : SafeHtmlUtils.htmlEscape(value)).append("</td>");
    }

    private static Long positive(final String value) {
        if (value == null || !value.matches("[0-9]{1,18}")) {
            return null;
        }
        final long number = Long.parseLong(value);
        return number > 0
                ? number
                : null;
    }
}
