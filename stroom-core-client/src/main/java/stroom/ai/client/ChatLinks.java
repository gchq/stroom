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

import stroom.core.client.UrlParameters;
import stroom.docref.DocRef;

import java.util.HashMap;
import java.util.Map;

/// Works out what a link in the chat points at.
///
/// A link to Stroom's own `?action=open-doc&docType=…&docUuid=…` (as the FastMCP server returns, and as the
/// model may write) is opened in the current Stroom session rather than followed, which would reload Stroom. It
/// is matched on its query alone, as the server may know Stroom by an internal address. No other `action` is
/// acted on.
public final class ChatLinks {

    /// The action of a link to a stream (and optionally one of its events), as the model is told to write them.
    static final String OPEN_STREAM_ACTION = "open-stream";
    static final String STREAM_ID_PARAM = "id";
    static final String RECORD_NO_PARAM = "recordNo";
    /// The action of a link listing the events a bar of a chart is made of, which the chart's own handling opens.
    static final String SPAN_EVENTS_ACTION = "span-events";
    static final String SPAN_ID_PARAM = "id";
    static final String COUNT_PARAM = "count";
    // A doc type is a short name, e.g. 'Pipeline' or 'XMLSchema'.
    private static final String SPAN_ID_PATTERN = "[A-Za-z0-9_.:-]{1,64}";
    private static final String DOC_TYPE_PATTERN = "[A-Za-z][A-Za-z0-9]{0,63}";
    private static final String UUID_PATTERN =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    private ChatLinks() {
        // Static methods only.
    }

    /// @param href A link's `href`.
    /// @return The document the link opens, if it is a Stroom open-doc link with a well-formed doc type and UUID,
    /// or null otherwise. Whether the type is one Stroom knows is for the caller to check.
    public static DocRef openDocTarget(final String href) {
        if (href == null) {
            return null;
        }
        final Map<String, String> query = query(href.trim());
        if (query == null || !UrlParameters.OPEN_DOC_ACTION.equals(query.get(UrlParameters.ACTION))) {
            return null;
        }
        final String type = query.get(UrlParameters.DOC_TYPE_QUERY_PARAM);
        final String uuid = query.get(UrlParameters.DOC_UUID_QUERY_PARAM);
        if (type == null || uuid == null || !type.matches(DOC_TYPE_PATTERN) || !uuid.matches(UUID_PATTERN)) {
            return null;
        }
        return new DocRef(type, uuid.toLowerCase());
    }

    /// @param href A link's `href`.
    /// @return The stream (and event) the link opens, if it is a chat open-stream link
    /// (`?action=open-stream&id=…`, with an optional 1-based `recordNo`), or null otherwise.
    public static StreamTarget openStreamTarget(final String href) {
        if (href == null) {
            return null;
        }
        final Map<String, String> query = query(href.trim());
        if (query == null || !OPEN_STREAM_ACTION.equals(query.get(UrlParameters.ACTION))) {
            return null;
        }
        final Long id = positive(query.get(STREAM_ID_PARAM));
        if (id == null) {
            return null;
        }
        final String recordNo = query.get(RECORD_NO_PARAM);
        final Long record = positive(recordNo);
        if (recordNo != null && record == null) {
            return null;
        }
        return new StreamTarget(id, record);
    }

    /// @param streamId A stream's id, from 1.
    /// @param recordNo The number of one of its events, from 1.
    /// @return The chat's link opening the event in Stroom's data viewer, as the model is told to write one
    /// (`?action=open-stream&id=…&recordNo=…`), for [#openStreamTarget] to read.
    public static String openStreamLink(final long streamId, final long recordNo) {
        return "?" + UrlParameters.ACTION + "=" + OPEN_STREAM_ACTION + "&" + STREAM_ID_PARAM + "=" + streamId + "&"
               + RECORD_NO_PARAM + "=" + recordNo;
    }

    /// @param id     A bar's id (letters, digits, `_`, `-`, `:` and `.`).
    /// @param events How many events it is made of.
    /// @return The link listing them (`?action=span-events&id=…&count=…`), for [#spanEventsTarget] to read; null
    /// for an id that can't be one.
    public static String spanEventsLink(final String id, final int events) {
        if (id == null || !id.matches(SPAN_ID_PATTERN)) {
            return null;
        }
        return "?" + UrlParameters.ACTION + "=" + SPAN_EVENTS_ACTION + "&" + SPAN_ID_PARAM + "=" + id + "&"
               + COUNT_PARAM + "=" + Math.max(0, events);
    }

    /// @param href A link's `href`.
    /// @return The bar whose events the link lists, if it is a chart's span-events link ([#spanEventsLink]), or
    /// null.
    public static SpanEventsTarget spanEventsTarget(final String href) {
        if (href == null) {
            return null;
        }
        final Map<String, String> query = query(href.trim());
        if (query == null || !SPAN_EVENTS_ACTION.equals(query.get(UrlParameters.ACTION))) {
            return null;
        }
        final String id = query.get(SPAN_ID_PARAM);
        final String count = query.get(COUNT_PARAM);
        if (id == null || !id.matches(SPAN_ID_PATTERN) || count == null || !count.matches("[0-9]{1,9}")) {
            return null;
        }
        return new SpanEventsTarget(id, Integer.parseInt(count));
    }

    /// @return True if the link opens something in Stroom: a document or a stream.
    public static boolean isStroomLink(final String href) {
        return openDocTarget(href) != null || openStreamTarget(href) != null;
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

    /// @param href A link's `href`.
    /// @return True if the link can be opened in a new browser tab: an absolute http, https or mailto link.
    public static boolean isExternal(final String href) {
        if (href == null) {
            return false;
        }
        final String lower = href.trim().toLowerCase();
        return lower.startsWith("https://") || lower.startsWith("http://") || lower.startsWith("mailto:");
    }

    /// @return The link's query parameters, or null if it has none, or names one more than once (so it cannot be
    /// read two ways).
    private static Map<String, String> query(final String href) {
        final int start = href.indexOf('?');
        if (start < 0) {
            return null;
        }
        final int hash = href.indexOf('#', start);
        final String queryString = hash < 0
                ? href.substring(start + 1)
                : href.substring(start + 1, hash);
        final Map<String, String> params = new HashMap<>();
        for (final String pair : queryString.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            final int equals = pair.indexOf('=');
            final String name = equals < 0
                    ? pair
                    : pair.substring(0, equals);
            final String value = equals < 0
                    ? ""
                    : pair.substring(equals + 1);
            if (params.put(name, value) != null) {
                return null;
            }
        }
        return params;
    }

    /// A stream, and optionally one of its events, that a chat link opens.
    ///
    /// @param streamId The stream's id.
    /// @param recordNo The event's number in the stream, from 1, or null for the stream as a whole.
    public record StreamTarget(long streamId, Long recordNo) {

    }


    // --------------------------------------------------------------------------------


    /// A bar of a chart whose events a chat link lists.
    ///
    /// @param id     The bar's id.
    /// @param events How many events it is made of, as the chart says.
    public record SpanEventsTarget(String id, int events) {

    }
}
