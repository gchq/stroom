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

import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.Findings;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/// The confidence cap on a skill's findings made from an incomplete timeline (DESIGN item 9, decided by the user
/// 2026-11-27): a finding that cites an event of a timeline whose `timeline.json` says it is incomplete
/// ([TimelineSnapshot#incomplete()]) carries at most medium confidence, and its `why` names the incompleteness, so a
/// partial answer never reads as a whole one, whichever tool wrote the row (`write_file`, `table`'s `out`,
/// `run_skill`'s gathering).
///
/// A finding is tied to a timeline by its evidence: one of its `StreamId:EventId` events is in the timeline's
/// `events.csv` (the timeline's folder is the one holding its `timeline.json`). The evidence is what a finding rests
/// on whatever the skill named its files or wherever its derived tables are, so the link holds for a table made from
/// a table made from the timeline; a finding citing no event of an incomplete timeline (none, or another source's)
/// is left as written. A finding of an absence cites the timeline itself (`timeline:<folder>`, [Findings#TIMELINE]):
/// capped where that timeline is incomplete. Only incomplete timelines' events are read, and only once a call.
public final class FindingsCompleteness {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(FindingsCompleteness.class);

    /// What a capped finding's `why` has added, before the reasons.
    static final String WHY_MARK = "the timeline is incomplete";
    /// The highest confidence a finding from an incomplete timeline may have.
    public static final String CAP = "medium";
    private static final String HIGH = "high";
    private static final String STREAM_ID = "StreamId";
    private static final String EVENT_ID = "EventId";

    private final SessionWorkspace workspace;
    private List<Incomplete> incomplete;

    private FindingsCompleteness(final SessionWorkspace workspace) {
        this.workspace = workspace;
    }

    /// @param workspace The chat's workspace, whose timelines are looked at (when a row is capped, not before).
    /// @return The cap for that workspace.
    public static FindingsCompleteness of(final SessionWorkspace workspace) {
        return new FindingsCompleteness(workspace);
    }

    /// Caps the findings that cite an incomplete timeline's events: a `high` confidence becomes `medium`, and every
    /// such row's `why` has `; the timeline is incomplete (<reasons>)` added (once: a row already saying so is left).
    ///
    /// @param columns The findings' columns (the convention's, in any order).
    /// @param rows    Its rows, a cell per column.
    /// @return The rows, capped, with what was capped.
    public Capped cap(final List<String> columns, final List<List<String>> rows) {
        final int evidence = index(columns, Findings.EVIDENCE);
        final int confidence = index(columns, Findings.CONFIDENCE);
        final int why = index(columns, Findings.WHY);
        final List<List<String>> all = NullSafe.list(rows);
        if (evidence < 0 || confidence < 0 || why < 0 || all.isEmpty()
            || all.stream().allMatch(row -> Findings.events(cell(row, evidence)).isEmpty()
                                            && Findings.timelines(cell(row, evidence)).isEmpty())) {
            return new Capped(all, 0, 0, List.of());
        }
        final List<Incomplete> timelines = incomplete();
        if (timelines.isEmpty()) {
            return new Capped(all, 0, 0, List.of());
        }
        final List<List<String>> out = new ArrayList<>();
        final Set<String> folders = new LinkedHashSet<>();
        int marked = 0;
        int lowered = 0;
        for (final List<String> row : all) {
            final Optional<Incomplete> cited = cited(timelines, Findings.events(cell(row, evidence)),
                    Findings.timelines(cell(row, evidence)));
            if (cited.isEmpty()) {
                out.add(row);
                continue;
            }
            final List<String> capped = new ArrayList<>(row);
            while (capped.size() <= Math.max(confidence, why)) {
                capped.add("");
            }
            if (HIGH.equals(NullSafe.string(capped.get(confidence)).strip().toLowerCase(Locale.ROOT))) {
                capped.set(confidence, CAP);
                lowered++;
            }
            final String given = NullSafe.string(capped.get(why)).strip();
            if (!given.contains(WHY_MARK)) {
                capped.set(why, why(given, cited.get().reasons()));
            }
            folders.add(cited.get().folder());
            marked++;
            out.add(capped);
        }
        return new Capped(out, marked, lowered, List.copyOf(folders));
    }

    // A row's `why` with the incompleteness added.
    static String why(final String given, final List<String> reasons) {
        final String said = WHY_MARK + " (" + String.join("; ", reasons) + ")";
        return given.isEmpty()
                ? said.substring(0, 1).toUpperCase(Locale.ROOT) + said.substring(1)
                : given + "; " + said;
    }

    private static Optional<Incomplete> cited(final List<Incomplete> timelines,
                                              final List<String> events,
                                              final List<String> folders) {
        for (final Incomplete timeline : timelines) {
            if (folders.contains(timeline.folder())) {
                return Optional.of(timeline);
            }
            for (final String event : events) {
                if (timeline.events().contains(event)) {
                    return Optional.of(timeline);
                }
            }
        }
        return Optional.empty();
    }

    // The workspace's incomplete timelines, each with its events, read once.
    private List<Incomplete> incomplete() {
        if (incomplete != null) {
            return incomplete;
        }
        final List<Incomplete> found = new ArrayList<>();
        for (final ChatWorkspace.Entry entry : workspace.list(WorkspacePath.ROOT)) {
            final WorkspacePath path = entry.path();
            if (!path.isFile() || !TimelineSnapshot.FILE.equals(path.segments().getLast())) {
                continue;
            }
            final String folder = path.path().substring(0, path.path().length() - TimelineSnapshot.FILE.length());
            final Optional<TimelineSnapshot> snapshot = TimelineSnapshot.read(workspace, folder);
            if (snapshot.isEmpty() || snapshot.get().incomplete().isEmpty()) {
                continue;
            }
            // Its events, for the findings citing them; kept with none too, for those citing the timeline itself.
            final Set<String> events = events(WorkspacePath.parse(folder + ActivityTimelineTool.EVENTS_FILE));
            found.add(new Incomplete(folder, snapshot.get().incomplete(), events));
        }
        incomplete = List.copyOf(found);
        return incomplete;
    }

    // A timeline's events, as `StreamId:EventId`; none if it has no events file or it can't be read.
    private Set<String> events(final WorkspacePath path) {
        final Set<String> events = new HashSet<>();
        if (workspace.find(path).isEmpty()) {
            return events;
        }
        try (final Reader reader = Files.newBufferedReader(workspace.localFile(path), StandardCharsets.UTF_8);
                final CSVParser parser = CSVParser.parse(reader, CSVFormat.DEFAULT)) {
            int stream = -1;
            int event = -1;
            boolean header = true;
            for (final CSVRecord record : parser) {
                if (header) {
                    final List<String> columns = record.toList();
                    stream = index(columns, STREAM_ID);
                    event = index(columns, EVENT_ID);
                    header = false;
                    if (stream < 0 || event < 0) {
                        return events;
                    }
                    continue;
                }
                final String streamId = stream < record.size()
                        ? record.get(stream).strip()
                        : "";
                final String eventId = event < record.size()
                        ? record.get(event).strip()
                        : "";
                if (!streamId.isEmpty() && !eventId.isEmpty()) {
                    events.add(streamId + ":" + eventId);
                }
            }
        } catch (final IOException | RuntimeException e) {
            LOGGER.debug(() -> "Unable to read the timeline events in " + path, e);
        }
        return events;
    }

    private static String cell(final List<String> row, final int index) {
        return index < 0 || index >= NullSafe.list(row).size()
                ? null
                : row.get(index);
    }

    private static int index(final List<String> columns, final String column) {
        final List<String> all = NullSafe.list(columns);
        for (int i = 0; i < all.size(); i++) {
            if (column.equalsIgnoreCase(NullSafe.string(all.get(i)).strip())) {
                return i;
            }
        }
        return -1;
    }


    // --------------------------------------------------------------------------------


    /// Findings with the cap applied.
    ///
    /// @param rows      The rows, those citing an incomplete timeline capped.
    /// @param marked    How many rows cite one (their `why` naming it).
    /// @param lowered   How many of them were `high`, now `medium`.
    /// @param timelines The incomplete timelines' folders cited, in order.
    public record Capped(List<List<String>> rows, int marked, int lowered, List<String> timelines) {

        /// Copies the lists.
        public Capped {
            rows = List.copyOf(rows);
            timelines = List.copyOf(timelines);
        }

        /// @return What a result says of the cap, e.g. ` 2 finding(s) cite events of an incomplete timeline
        /// (/outputs/timelines/jsmith/): ...`, or empty if none does.
        public Optional<String> note() {
            if (marked == 0) {
                return Optional.empty();
            }
            return Optional.of(marked + " finding(s) cite events of an incomplete timeline (" + String.join(", ",
                    timelines) + "), so their confidence is at most " + CAP + (lowered > 0
                    ? " (" + lowered + " lowered from " + HIGH + ")"
                    : "") + " and their " + Findings.WHY + " names what is missing.");
        }
    }


    // --------------------------------------------------------------------------------


    // An incomplete timeline: its folder, why it is incomplete, and its events.
    private record Incomplete(String folder, List<String> reasons, Set<String> events) {

    }
}
