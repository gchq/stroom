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

package stroom.ai.impl.tools.timeline;

import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/// What a `create_timeline_dashboard` button writes, as kept in it (see [ProposeTimelineDashboardTool]): which
/// timeline table of the chat's workspace, as it was when the button was offered (its hash), and the chart it is
/// drawn with. The table is read again when the button is clicked, and written only if it is unchanged.
///
/// @param entity      The user (or entity).
/// @param table       [TimelineDataConnection#SPANS] or [TimelineDataConnection#LEVELS].
/// @param path        The table's path in the chat's workspace.
/// @param hash        The SHA-256 of the table's CSV when the button was offered, as hex.
/// @param rows        Its rows.
/// @param fromMs      The period's start, the dashboard's time range.
/// @param toMs        The period's end.
/// @param description The Data Connection's description.
/// @param mappings    The column the timeline chart draws for each of its roles, by role id.
/// @param laneTitle   What the lanes are, the chart's lane axis title and the table's lane column header (e.g.
///                    `Device host name (host.name)`), or null for the lane column's name.
/// @param incomplete  Why the timeline is incomplete ([TimelineCompleteness]): the chart's title says so; empty if
///                    it is whole.
/// @param detail      For the levels, which of them the Data Connection holds ([TimelineDataConnection#DETAILS]),
///                    chosen when the button was offered; null for the spans (and in a button offered before it was
///                    chosen, read as [TimelineDataConnection#DEFAULT_DETAIL]).
/// @param zone        The timeline's zone, its days', which the chart's title names; null for UTC.
/// @param eventsPath  The timeline's events table's path in the chat's workspace, written as a Data Connection of
///                    its own beside the table so the dashboard lists a clicked bar's events; null for none.
/// @param eventsHash  The SHA-256 of the events table's CSV when the button was offered, as hex; null for none.
public record TimelineDashboardPlan(String entity,
                                    String table,
                                    String path,
                                    String hash,
                                    int rows,
                                    long fromMs,
                                    long toMs,
                                    String description,
                                    Map<String, String> mappings,
                                    String laneTitle,
                                    List<String> incomplete,
                                    String detail,
                                    String zone,
                                    String eventsPath,
                                    String eventsHash) {

    /// Copies the mappings and the reasons.
    public TimelineDashboardPlan {
        mappings = Map.copyOf(NullSafe.map(mappings));
        incomplete = List.copyOf(NullSafe.list(incomplete));
    }

    /// A whole timeline's plan.
    ///
    /// @param entity      The user (or entity).
    /// @param table       [TimelineDataConnection#SPANS] or [TimelineDataConnection#LEVELS].
    /// @param path        The table's path in the chat's workspace.
    /// @param hash        The SHA-256 of the table's CSV when the button was offered, as hex.
    /// @param rows        Its rows.
    /// @param fromMs      The period's start.
    /// @param toMs        The period's end.
    /// @param description The Data Connection's description.
    /// @param mappings    The column the timeline chart draws for each of its roles, by role id.
    /// @param laneTitle   What the lanes are, or null.
    public TimelineDashboardPlan(final String entity,
                                 final String table,
                                 final String path,
                                 final String hash,
                                 final int rows,
                                 final long fromMs,
                                 final long toMs,
                                 final String description,
                                 final Map<String, String> mappings,
                                 final String laneTitle) {
        this(entity, table, path, hash, rows, fromMs, toMs, description, mappings, laneTitle, List.of());
    }

    /// A plan of the spans, or of the levels at the default detail, with no events written beside it.
    ///
    /// @param entity      The user (or entity).
    /// @param table       [TimelineDataConnection#SPANS] or [TimelineDataConnection#LEVELS].
    /// @param path        The table's path in the chat's workspace.
    /// @param hash        The SHA-256 of the table's CSV when the button was offered, as hex.
    /// @param rows        Its rows.
    /// @param fromMs      The period's start.
    /// @param toMs        The period's end.
    /// @param description The Data Connection's description.
    /// @param mappings    The column the timeline chart draws for each of its roles, by role id.
    /// @param laneTitle   What the lanes are, or null.
    /// @param incomplete  Why the timeline is incomplete; empty if it is whole.
    public TimelineDashboardPlan(final String entity,
                                 final String table,
                                 final String path,
                                 final String hash,
                                 final int rows,
                                 final long fromMs,
                                 final long toMs,
                                 final String description,
                                 final Map<String, String> mappings,
                                 final String laneTitle,
                                 final List<String> incomplete) {
        this(entity, table, path, hash, rows, fromMs, toMs, description, mappings, laneTitle, incomplete, null, null,
                null, null);
    }

    /// @return True for a plan of the levels, which holds them at a detail ([#levelDetail]). Named as no bean
    /// property is, so it isn't written with the plan.
    public boolean levelsTable() {
        return !TimelineDataConnection.SPANS.equals(table);
    }

    /// @return The detail of the levels the Data Connection holds ([TimelineDataConnection#DETAILS]), the default
    /// where none was chosen; null for the spans.
    public String levelDetail() {
        return levelsTable()
                ? TimelineDataConnection.detail(detail)
                : null;
    }

    /// @return True if the timeline's events are written beside its table, for the dashboard to list a bar's.
    public boolean eventsWritten() {
        return NullSafe.isNonBlankString(eventsPath) && NullSafe.isNonBlankString(eventsHash);
    }

    /// @return The chart's title, saying what it draws, the period's days and their zone, e.g. `Timeline: Tasks,
    /// 2026-11-09 to 2026-11-13 (Europe/London)`, marked where the timeline is incomplete.
    public String chartTitle() {
        final ZoneId zoneId = TimelineDataConnection.zone(zone);
        return TimelineCompleteness.title("Timeline: " + (levelsTable()
                ? TimelineDataConnection.detailName(levelDetail())
                : "Spans") + ", " + TimelineDataConnection.days(fromMs, toMs, zoneId) + " (" + zoneId.getId() + ")",
                incomplete);
    }

    /// @return It as JSON, as the button keeps it.
    public String toJson() {
        return JsonUtil.writeValueAsString(this, false);
    }

    /// Reads a plan a button kept.
    ///
    /// @param json The plan's JSON.
    /// @return The plan.
    /// @throws IllegalArgumentException If it can't be read, or isn't a whole plan.
    public static TimelineDashboardPlan fromJson(final String json) {
        final TimelineDashboardPlan plan;
        try {
            plan = JsonUtil.readValue(json, TimelineDashboardPlan.class);
        } catch (final RuntimeException e) {
            throw new IllegalArgumentException("The timeline dashboard's plan can't be read: " + e.getMessage(), e);
        }
        if (plan == null || NullSafe.isBlankString(plan.entity()) || plan.table() == null
            || !TimelineDataConnection.TABLES.contains(plan.table()) || NullSafe.isBlankString(plan.path())
            || NullSafe.isBlankString(plan.hash()) || plan.mappings().isEmpty()) {
            throw new IllegalArgumentException("The timeline dashboard's plan isn't whole.");
        }
        return plan;
    }
}
