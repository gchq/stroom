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

import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/// What a timeline run was, written beside its tables (`timeline.json`) so its tables can be written elsewhere later
/// as they are, e.g. as a CSV Data Connection ([ProposeTimelineDashboardTool]): whose it is, the period, the user's
/// zone, the view and lanes asked for, the sources read and those left out, whether its themes were found, and when
/// it was built.
///
/// @param entity        The user (or entity).
/// @param fromMs        The period's start.
/// @param toMs          The period's end.
/// @param zone          The user's zone, e.g. `UTC`.
/// @param view          The view asked for (levels, spans or both).
/// @param lanes         The lanes asked for, or null for the view's default.
/// @param sources       The sources read, by their names in the result.
/// @param characterised True if the themes were found, so `theme_label` is filled.
/// @param builtMs       When it was built.
/// @param laneTitles    What each table's lanes are, by table ([TimelineDataConnection#SPANS],
///                      [TimelineDataConnection#LEVELS]), e.g. `Device host name (host.name)`
///                      ([TimelineLaneTitles]); empty for a snapshot from before they were written.
/// @param incomplete    Why the timeline is incomplete ([TimelineCompleteness]), each with how to complete it, for
///                      whatever is made from it later (a skill's findings: their confidence at most medium, their
///                      `why` naming it); empty if it is whole (or from before this was written).
/// @param leftOut       The sources the run was given or found but left out (one with no events of the entity in
///                      the period, say), by their names and their indexes' names, so a redraw naming the sources
///                      of the call that built it is of the same run; empty if none was (or from before this was
///                      written).
public record TimelineSnapshot(String entity,
                               long fromMs,
                               long toMs,
                               String zone,
                               String view,
                               String lanes,
                               List<String> sources,
                               boolean characterised,
                               long builtMs,
                               Map<String, String> laneTitles,
                               List<String> incomplete,
                               List<String> leftOut) {

    /// The file it is written to, in the timeline's folder.
    public static final String FILE = "timeline.json";

    /// Copies the sources, the titles, the reasons and the sources left out.
    public TimelineSnapshot {
        sources = NullSafe.list(sources).stream().filter(NullSafe::isNonBlankString).toList();
        laneTitles = Map.copyOf(NullSafe.map(laneTitles));
        incomplete = NullSafe.list(incomplete).stream().filter(NullSafe::isNonBlankString).toList();
        leftOut = NullSafe.list(leftOut).stream().filter(NullSafe::isNonBlankString).distinct().toList();
    }

    /// A snapshot with no sources left out.
    ///
    /// @param entity        The user (or entity).
    /// @param fromMs        The period's start.
    /// @param toMs          The period's end.
    /// @param zone          The user's zone.
    /// @param view          The view asked for.
    /// @param lanes         The lanes asked for, or null.
    /// @param sources       The sources read.
    /// @param characterised True if the themes were found.
    /// @param builtMs       When it was built.
    /// @param laneTitles    What each table's lanes are, by table.
    /// @param incomplete    Why the timeline is incomplete; empty if it is whole.
    public TimelineSnapshot(final String entity,
                            final long fromMs,
                            final long toMs,
                            final String zone,
                            final String view,
                            final String lanes,
                            final List<String> sources,
                            final boolean characterised,
                            final long builtMs,
                            final Map<String, String> laneTitles,
                            final List<String> incomplete) {
        this(entity, fromMs, toMs, zone, view, lanes, sources, characterised, builtMs, laneTitles, incomplete,
                List.of());
    }

    /// A whole timeline's snapshot.
    ///
    /// @param entity        The user (or entity).
    /// @param fromMs        The period's start.
    /// @param toMs          The period's end.
    /// @param zone          The user's zone.
    /// @param view          The view asked for.
    /// @param lanes         The lanes asked for, or null.
    /// @param sources       The sources read.
    /// @param characterised True if the themes were found.
    /// @param builtMs       When it was built.
    /// @param laneTitles    What each table's lanes are, by table.
    public TimelineSnapshot(final String entity,
                            final long fromMs,
                            final long toMs,
                            final String zone,
                            final String view,
                            final String lanes,
                            final List<String> sources,
                            final boolean characterised,
                            final long builtMs,
                            final Map<String, String> laneTitles) {
        this(entity, fromMs, toMs, zone, view, lanes, sources, characterised, builtMs, laneTitles, List.of(),
                List.of());
    }

    /// The snapshot of a run.
    ///
    /// @param run     The run.
    /// @param builtMs When it was built.
    /// @return Its snapshot.
    static TimelineSnapshot of(final TimelineRun run, final long builtMs) {
        return new TimelineSnapshot(run.entity(), run.period().fromMs(), run.period().toMs(),
                run.zone().zone().getId(), run.view().argName(), run.lanes(), run.names(),
                run.characterised() != null, builtMs, Map.of(TimelineDataConnection.SPANS, run.spanLaneTitle(),
                        TimelineDataConnection.LEVELS, run.activityLaneTitle()),
                TimelineCompleteness.reasons(run), run.notes().stream()
                        .filter(note -> note.leftOut() != null)
                        .flatMap(note -> Stream.of(note.name(), note.index()))
                        .toList());
    }

    /// Writes it to the timeline's folder.
    ///
    /// @param workspace The chat's workspace.
    /// @param folder    The timeline's folder, e.g. `/outputs/timelines/jsmith/`.
    void write(final SessionWorkspace workspace, final String folder) {
        workspace.write(WorkspacePath.parse(folder + FILE), JsonUtil.writeValueAsString(this, true), null);
    }

    /// Reads the snapshot in a timeline's folder.
    ///
    /// @param workspace The chat's workspace.
    /// @param folder    The timeline's folder.
    /// @return The snapshot, or empty if there is none (no run, or one from before snapshots were written) or it
    /// can't be read.
    static Optional<TimelineSnapshot> read(final SessionWorkspace workspace, final String folder) {
        final WorkspacePath path = WorkspacePath.parse(folder + FILE);
        if (workspace.find(path).isEmpty()) {
            return Optional.empty();
        }
        try {
            final String json = Files.readString(workspace.localFile(path), StandardCharsets.UTF_8);
            return Optional.ofNullable(JsonUtil.readValue(json, TimelineSnapshot.class));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }

    /// @return When it was built, as an ISO 8601 instant (UTC), as the Data Connection's description says it.
    String built() {
        return Instant.ofEpochMilli(builtMs).toString();
    }

    /// @return When it was built, as a result shows it: in the timeline's zone, with its offset.
    String builtShown() {
        return new ToolTimeZone(TimelineDataConnection.zone(zone), ToolTimeZone.Source.GIVEN, null)
                .format(Instant.ofEpochMilli(builtMs));
    }
}
