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

package stroom.ai.impl;

import stroom.ai.api.AiService;
import stroom.ai.impl.tools.time.ChatBrowserZones;
import stroom.ai.impl.tools.time.PreferredTimeZones;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.impl.tools.time.UserTimeZones.Preferred;
import stroom.ai.impl.tools.timeline.SpanEventZone;
import stroom.ai.impl.tools.timeline.SpanEvents;
import stroom.ai.impl.tools.timeline.SpanEventsView;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiSpanEvents;
import stroom.ai.shared.GetAiSpanEventValuesRequest;
import stroom.ai.shared.GetAiSpanEventsRequest;
import stroom.dashboard.shared.ColumnValues;
import stroom.query.api.UserTimeZone;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/// The events a bar of a chat's chart is made of (asked for by the user 2026-11-29, chat 197: a bar's count of
/// events opens a table of them), read from the chat's workspace: the chart's table and the timeline's events table
/// beside it ([SpanEvents]), a page of them at a time, sorted and filtered, and a column's distinct values for its
/// filter ([SpanEventsView]), their times in the chart's zone ([SpanEventZone], the user's own zone where it fits
/// the chart's offsets). Only the chat's owner may read them, and only while they may still use what the files came
/// from (the workspace's own check of each file's source).
public class AiSpanEventsService {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AiSpanEventsService.class);

    private final AiService aiService;
    private final ChatWorkspace workspace;
    private final PreferredTimeZones preferredTimeZones;
    private final ChatBrowserZones browserZones;

    /// @param aiService          Checks the chat is the user's.
    /// @param workspace          The chats' workspaces.
    /// @param preferredTimeZones The user's Stroom time zone preference.
    /// @param browserZones       The zone of the browser each chat was last asked from (for a `Local` preference).
    @Inject
    AiSpanEventsService(final AiService aiService,
                        final ChatWorkspace workspace,
                        final PreferredTimeZones preferredTimeZones,
                        final ChatBrowserZones browserZones) {
        this.aiService = aiService;
        this.workspace = workspace;
        this.preferredTimeZones = preferredTimeZones;
        this.browserZones = browserZones;
    }

    /// @param request The chat, the chart's table, the bar's id, the chart's zone, and the page, sort and filters.
    /// @return The page of the bar's events, with how many it is made of and how many pass the filters; none,
    /// saying why, where the table or its events table isn't in the chat's workspace.
    public AiSpanEvents getSpanEvents(final GetAiSpanEventsRequest request) {
        aiService.verifyOwnership(request.getChatId());
        final AiSpanEvents all = read(request);
        return SpanEventsView.page(all, request, zone(request, all));
    }

    /// @param request The column, the text its values contain, the page of values, and the table's request.
    /// @return The page of the column's distinct values (at most [SpanEventsView#MAX_VALUES]), with how many events
    /// have each; none where the table or its events table isn't in the chat's workspace.
    public ColumnValues getSpanEventValues(final GetAiSpanEventValuesRequest request) {
        final GetAiSpanEventsRequest events = request.getEvents();
        if (events == null) {
            return ColumnValues.empty();
        }
        aiService.verifyOwnership(events.getChatId());
        final AiSpanEvents all = read(events);
        return SpanEventsView.values(all, request, zone(events, all));
    }

    // Every event of the bar, in time order; none, saying why, where a table can't be had.
    private AiSpanEvents read(final GetAiSpanEventsRequest request) {
        final int chatId = request.getChatId();
        final WorkspacePath table;
        final WorkspacePath events;
        try {
            table = WorkspacePath.parse(NullSafe.string(request.getTable()));
            events = eventsBeside(table);
        } catch (final WorkspaceException e) {
            return new AiSpanEvents(List.of(), 0, "The chart's table isn't a workspace file: " + e.getMessage());
        }
        if (workspace.find(chatId, table).isEmpty()) {
            return new AiSpanEvents(List.of(), 0, "The chart's table " + table.path()
                                                  + " is no longer in the chat's workspace.");
        } else if (workspace.find(chatId, events).isEmpty()) {
            return new AiSpanEvents(List.of(), 0, "There is no events table beside " + table.path()
                                                  + ", so the bar's events can't be listed.");
        }
        try (final Reader tableReader = Files.newBufferedReader(workspace.localFile(chatId, table),
                StandardCharsets.UTF_8);
                final Reader eventsReader = Files.newBufferedReader(workspace.localFile(chatId, events),
                        StandardCharsets.UTF_8)) {
            return SpanEvents.read(tableReader, eventsReader, request.getId());
        } catch (final IOException e) {
            LOGGER.debug(() -> "Unable to read the events of " + request.getId() + " in " + table.path(), e);
            throw new UncheckedIOException(e);
        }
    }

    // The zone the events' times are shown in: the chart's, the user's own where it fits the chart's offsets.
    private SpanEventZone zone(final GetAiSpanEventsRequest request, final AiSpanEvents all) {
        return SpanEventZone.of(request.getZone(), preferred(request.getChatId()), SpanEventsView.times(all));
    }

    // The user's own zone, as their Stroom time zone preference gives it (the chat's browser's for Local), or null
    // where it can't be had.
    private ZoneId preferred(final int chatId) {
        final UserTimeZone preference = preferredTimeZones.forCurrentUser().get();
        if (preference == null) {
            return null;
        }
        final Preferred preferred = UserTimeZones.ofPreference(preference,
                Optional.ofNullable(browserZones.get(chatId)));
        return preferred.fallback() == null
                ? preferred.zone()
                : null;
    }

    // The timeline's events table, beside the chart's table.
    private static WorkspacePath eventsBeside(final WorkspacePath table) {
        final String path = table.path();
        final int slash = path.lastIndexOf('/');
        return WorkspacePath.parse(path.substring(0, slash + 1) + SpanEvents.EVENTS_FILE);
    }
}
