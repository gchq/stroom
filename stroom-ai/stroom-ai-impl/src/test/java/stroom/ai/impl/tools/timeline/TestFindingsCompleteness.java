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
import stroom.ai.impl.workspace.ChatWorkspace.Entry;
import stroom.ai.impl.workspace.Findings;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// The confidence cap on a skill's findings (DESIGN item 9): a row citing an event of an incomplete timeline is at
/// most medium, its `why` naming what is missing; a row from a whole timeline, or citing no such event, is left.
class TestFindingsCompleteness {

    private static final String EVENTS_HEADER = String.join(",", TimelineTables.EVENT_COLUMNS);
    private static final String REASON = "not every event of the period was read (reading stopped at the events cap)";

    @TempDir
    Path tempDir;

    private final Map<String, String> files = new LinkedHashMap<>();
    private SessionWorkspace workspace;

    @BeforeEach
    void setUp() {
        workspace = new SessionWorkspace(memoryWorkspace(), 1);
    }

    @Test
    void aFindingCitingAnIncompleteTimelinesEventIsCappedAtMediumAndSaysWhy() {
        timeline("/outputs/timelines/jsmith/", List.of(REASON), "7", "1", "7", "2");

        final FindingsCompleteness.Capped capped = FindingsCompleteness.of(workspace).cap(Findings.COLUMNS,
                List.of(row("8:1;7:2", "large upload", "high"), row("7:1", "", "low")));

        assertThat(capped.rows().getFirst()).containsExactly("staging", "jsmith", "2026-11-20T10:00:00Z", "", "Proxy",
                "8:1;7:2", "large upload; the timeline is incomplete (" + REASON + ")", "medium", "Data moved");
        // A low finding stays low, and an empty why is the reason alone.
        assertThat(capped.rows().get(1).get(6)).isEqualTo("The timeline is incomplete (" + REASON + ")");
        assertThat(capped.rows().get(1).get(7)).isEqualTo("low");
        assertThat(capped.marked()).isEqualTo(2);
        assertThat(capped.lowered()).isEqualTo(1);
        assertThat(capped.note()).hasValue("2 finding(s) cite events of an incomplete timeline "
                                           + "(/outputs/timelines/jsmith/), so their confidence is at most medium (1 "
                                           + "lowered from high) and their why names what is missing.");
    }

    @Test
    void aFindingOfAnAbsenceCitingAnIncompleteTimelineIsCappedByItsIncompleteList() {
        timeline("/outputs/timelines/akhan/", List.of(REASON), "7", "1");
        timeline("/outputs/timelines/rfox/", List.of(), "9", "1");

        final FindingsCompleteness.Capped capped = FindingsCompleteness.of(workspace).cap(Findings.COLUMNS,
                List.of(row("timeline:/outputs/timelines/akhan", "never badged in", "high"),
                        row("timeline:/outputs/timelines/rfox/", "never badged in", "high")));

        assertThat(capped.rows().getFirst().get(7)).isEqualTo("medium");
        assertThat(capped.rows().getFirst().get(6)).isEqualTo("never badged in; the timeline is incomplete ("
                                                              + REASON + ")");
        // A whole timeline's absence stays as written.
        assertThat(capped.rows().get(1).get(7)).isEqualTo("high");
        assertThat(capped.timelines()).containsExactly("/outputs/timelines/akhan/");
    }

    @Test
    void aFindingFromACompleteTimelineOrCitingNoIncompleteEventIsUntouched() {
        timeline("/outputs/timelines/jsmith/", List.of(), "7", "1");
        timeline("/outputs/timelines/rfox/", List.of(REASON), "9", "1");
        final List<List<String>> rows = List.of(row("7:1", "large upload", "high"), row("", "no evidence", "high"),
                row("12:4", "another source", "high"));

        final FindingsCompleteness.Capped capped = FindingsCompleteness.of(workspace).cap(Findings.COLUMNS, rows);

        assertThat(capped.rows()).isEqualTo(rows);
        assertThat(capped.marked()).isZero();
        assertThat(capped.note()).isEmpty();
    }

    @Test
    void aRowAlreadyNamingTheIncompletenessIsNotSaidTwiceAndColumnsMayBeInAnyOrder() {
        timeline("/outputs/timelines/jsmith/", List.of(REASON), "7", "1");
        final List<String> columns = List.of("confidence", "why", "evidence");
        final FindingsCompleteness cap = FindingsCompleteness.of(workspace);

        final List<String> once = cap.cap(columns, List.of(List.of("High", "x", "7:1"))).rows().getFirst();
        final List<String> twice = cap.cap(columns, List.of(once)).rows().getFirst();

        assertThat(once).containsExactly("medium", "x; the timeline is incomplete (" + REASON + ")", "7:1");
        assertThat(twice).isEqualTo(once);
    }

    @Test
    void invalidInputIsLeftAsGiven() {
        timeline("/outputs/timelines/jsmith/", List.of(REASON), "7", "1");
        // A timeline.json that can't be read, and one with no events file, cap nothing.
        files.put("/outputs/timelines/broken/timeline.json", "{not json");
        files.put("/outputs/timelines/empty/timeline.json", JsonUtil.writeValueAsString(snapshot(List.of(REASON)),
                false));
        final FindingsCompleteness cap = FindingsCompleteness.of(workspace);

        // No evidence column: nothing to tie a row to a timeline.
        assertThat(cap.cap(List.of("indicator", "why", "confidence"), List.of(List.of("x", "y", "high"))).marked())
                .isZero();
        assertThat(cap.cap(Findings.COLUMNS, null).rows()).isEmpty();
        assertThat(cap.cap(null, List.of(row("7:1", "x", "high"))).marked()).isZero();
        // A short row is padded where the cap writes to it.
        assertThat(cap.cap(List.of("evidence", "confidence", "why"), List.of(List.of("7:1"))).rows().getFirst())
                .containsExactly("7:1", "", "The timeline is incomplete (" + REASON + ")");
    }

    private static List<String> row(final String evidence, final String why, final String confidence) {
        return List.of("staging", "jsmith", "2026-11-20T10:00:00Z", "", "Proxy", evidence, why, confidence,
                "Data moved");
    }

    // A timeline's snapshot and events file: its events given as StreamId, EventId pairs.
    private void timeline(final String folder, final List<String> incomplete, final String... ids) {
        files.put(folder + TimelineSnapshot.FILE, JsonUtil.writeValueAsString(snapshot(incomplete), false));
        final StringBuilder events = new StringBuilder(EVENTS_HEADER).append('\n');
        final int stream = TimelineTables.EVENT_COLUMNS.indexOf("StreamId");
        for (int i = 0; i < ids.length; i += 2) {
            final String[] cells = new String[TimelineTables.EVENT_COLUMNS.size()];
            Arrays.fill(cells, "");
            cells[stream] = ids[i];
            cells[stream + 1] = ids[i + 1];
            events.append(String.join(",", cells)).append('\n');
        }
        files.put(folder + ActivityTimelineTool.EVENTS_FILE, events.toString());
    }

    private static TimelineSnapshot snapshot(final List<String> incomplete) {
        return new TimelineSnapshot("jsmith", 0, 1, "UTC", "detail", null, List.of("Proxy"), false, 2, Map.of(),
                incomplete);
    }

    // A workspace held in the map of files.
    private ChatWorkspace memoryWorkspace() {
        final ChatWorkspace chat = Mockito.mock(ChatWorkspace.class);
        Mockito.when(chat.find(Mockito.anyInt(), Mockito.any(WorkspacePath.class))).thenAnswer(invocation ->
                files.containsKey(invocation.<WorkspacePath>getArgument(1).path())
                        ? Optional.of(1)
                        : Optional.empty());
        Mockito.when(chat.list(Mockito.anyInt(), Mockito.any(WorkspacePath.class))).thenAnswer(invocation -> {
            final WorkspacePath under = invocation.getArgument(1);
            return files.entrySet().stream()
                    .filter(file -> under.contains(WorkspacePath.parse(file.getKey())))
                    .map(file -> new Entry(WorkspacePath.parse(file.getKey()), file.getValue().length(), null))
                    .toList();
        });
        Mockito.when(chat.localFile(Mockito.anyInt(), Mockito.any(WorkspacePath.class))).thenAnswer(invocation -> {
            final Path file = Files.createTempFile(tempDir, "file", ".tmp");
            Files.writeString(file, files.get(invocation.<WorkspacePath>getArgument(1).path()),
                    StandardCharsets.UTF_8);
            return file;
        });
        return chat;
    }
}
