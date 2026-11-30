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

import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestTimelineRedraw {

    private static final int CHAT = 1;
    private static final String FOLDER = "/outputs/timelines/jsmith/";
    private static final TimelineSnapshot SAVED = new TimelineSnapshot("jsmith", 1_000, 2_000, "UTC", "both", null,
            List.of("Endpoint", "Proxy"), true, 3_000, Map.of());

    @TempDir
    Path tempDir;

    private FakeTabWorkspace files;
    private SessionWorkspace workspace;

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        workspace = new SessionWorkspace(files.workspace(), CHAT);
    }

    @Test
    void theThemesAndTasksAreGivenAsAListOrOneString() {
        assertThat(TimelineRedraw.asked(Map.of("themes", List.of(" Build, test ", "", "a2", "a2"))))
                .isEqualTo(new TimelineRedraw.Asked(List.of("Build, test", "a2"), List.of()));
        assertThat(TimelineRedraw.asked(Map.of("tasks", "m1")).tasks()).containsExactly("m1");
        assertThat(TimelineRedraw.asked(Map.of()).any()).isFalse();
    }

    @Test
    void theSavedTablesAreReusedOnlyForTheSameEntityPeriodAndSourcesOfARunThatFoundThemes() {
        assertThat(TimelineRedraw.sameRun(Optional.of(SAVED), "JSmith", null, null, List.of())).isSameAs(SAVED);
        assertThat(TimelineRedraw.sameRun(Optional.of(SAVED), "jsmith", 1_000L, 2_000L, List.of("proxy",
                "Endpoint"))).isSameAs(SAVED);

        assertThatThrownBy(() -> TimelineRedraw.sameRun(Optional.empty(), "jsmith", null, null, List.of()))
                .isInstanceOf(WorkspaceException.class)
                .hasMessageStartingWith("No timeline of jsmith is saved in this chat. Build it first");
        assertThatThrownBy(() -> TimelineRedraw.sameRun(Optional.of(SAVED), "bob", null, null, List.of()))
                .hasMessageStartingWith("The saved timeline is of jsmith, not bob.");
        assertThatThrownBy(() -> TimelineRedraw.sameRun(Optional.of(SAVED), "jsmith", 1_000L, 2_001L, List.of()))
                .hasMessageContaining("not the period asked for");
        assertThatThrownBy(() -> TimelineRedraw.sameRun(Optional.of(SAVED), "jsmith", null, null,
                List.of("Endpoint")))
                .hasMessageStartingWith("The saved timeline of jsmith read Endpoint, Proxy, not Endpoint");
        final TimelineSnapshot noThemes = new TimelineSnapshot("jsmith", 1_000, 2_000, "UTC", "spans", null,
                List.of("Endpoint"), false, 3_000, Map.of());
        assertThatThrownBy(() -> TimelineRedraw.sameRun(Optional.of(noThemes), "jsmith", null, null, List.of()))
                .hasMessageStartingWith("The saved timeline of jsmith has no themes.");
    }

    @Test
    void theFirstCallsSourcesAreItsSourcesAgainWithThoseItLeftOut() {
        // The headless round of 2026-11-30: a run given five sources, one of which ("Insider pam") read no events,
        // saved only the four it read, so repeating the first call's five was refused.
        final TimelineSnapshot saved = new TimelineSnapshot("jsmith", 1_000, 2_000, "UTC", "both", null,
                List.of("Endpoint", "Proxy"), true, 3_000, Map.of(), List.of(), List.of("Insider pam", "PAM"));

        assertThat(TimelineRedraw.sameRun(Optional.of(saved), "jsmith", null, null, List.of("Endpoint", "Proxy",
                "insider pam"))).isSameAs(saved);
        assertThat(TimelineRedraw.sameRun(Optional.of(saved), "jsmith", null, null, List.of("Endpoint", "Proxy",
                "PAM"))).isSameAs(saved);
        assertThat(TimelineRedraw.sameRun(Optional.of(saved), "jsmith", null, null, List.of("Endpoint", "Proxy")))
                .isSameAs(saved);
        // A source it never considered may have events it didn't read; one it read can't be left out.
        assertThatThrownBy(() -> TimelineRedraw.sameRun(Optional.of(saved), "jsmith", null, null,
                List.of("Endpoint", "Proxy", "Mail")))
                .hasMessageStartingWith("The saved timeline of jsmith read Endpoint, Proxy (and left out Insider pam, "
                                        + "PAM), not Endpoint, Proxy, Mail: give its sources");
        assertThatThrownBy(() -> TimelineRedraw.sameRun(Optional.of(saved), "jsmith", null, null,
                List.of("Endpoint", "Insider pam")))
                .isInstanceOf(WorkspaceException.class);
    }

    @Test
    void aSnapshotFromBeforeTheSourcesLeftOutWereWrittenIsStillRead() {
        workspace.write(WorkspacePath.parse(FOLDER + TimelineSnapshot.FILE), """
                {"entity":"jsmith","fromMs":1000,"toMs":2000,"zone":"UTC","view":"both","sources":["Endpoint"],
                "characterised":true,"builtMs":3000,"laneTitles":{},"incomplete":[]}""", null);

        final TimelineSnapshot read = TimelineSnapshot.read(workspace, FOLDER).orElseThrow();

        assertThat(read.sources()).containsExactly("Endpoint");
        assertThat(read.leftOut()).isEmpty();
        assertThat(TimelineRedraw.sameRun(Optional.of(read), "jsmith", null, null, List.of("Endpoint")))
                .isSameAs(read);
    }

    @Test
    void aTaskIsKeptWithAllBelowItAndTheThemePieceItIsInAndATaskIsMatchedIgnoringCase() {
        levels(List.of(
                level("a1", "1", "", "a1", "Build", "Build"),
                level("a2", "1", "", "a2", "Tests", "Tests"),
                level("m1", "2", "a1", "a1", "Build", "View build agent (4 events)"),
                level("m2", "2", "a1", "a1", "Build", "Edit build.gradle (2 events)"),
                level("s1", "3", "m1", "a1", "Build", "View build agent"),
                level("s2", "3", "m2", "a1", "Build", "Edit build.gradle"),
                level("s3", "3", "a2", "a2", "Tests", "Run tests")));
        workspace.write(WorkspacePath.parse(FOLDER + ActivityTimelineTool.SPANS_FILE), """
                span,theme,label
                s1,a1,View build agent
                s2,a1,Edit build.gradle
                s3,a2,Run tests
                """, null);

        final TimelineRedraw.Restricted restricted = TimelineRedraw.restrict(workspace, FOLDER,
                new TimelineRedraw.Asked(List.of(), List.of("view build agent (4 events)")));

        assertThat(restricted.levels().path()).isEqualTo(FOLDER + "levels-only-m1.csv");
        assertThat(files.content(FOLDER + "levels-only-m1.csv").orElseThrow().lines().skip(1)
                .map(line -> line.substring(0, line.indexOf(','))).toList()).containsExactly("a1", "m1", "s1");
        assertThat(files.content(FOLDER + "spans-only-m1.csv").orElseThrow()).contains("s1,a1").doesNotContain("s2",
                "s3");
        assertThat(restricted.tasks()).singleElement().satisfies(task -> assertThat(task.theme()).isEqualTo(
                "Build"));
        assertThat(restricted.figures()).isEmpty();
        assertThat(TimelineRedraw.redrawn(workspace, FOLDER)).extracting(WorkspacePath::path)
                .containsExactlyInAnyOrder(FOLDER + "levels-only-m1.csv", FOLDER + "spans-only-m1.csv");

        assertThatThrownBy(() -> TimelineRedraw.restrict(workspace, FOLDER, new TimelineRedraw.Asked(
                List.of("Mail"), List.of())))
                .hasMessage("No theme of the saved timeline is 'Mail' (matched by id or label, exactly, else "
                            + "ignoring case). Its themes: a1 \"Build\", a2 \"Tests\".");
    }

    @Test
    void aTaskInNoThemeIsKeptWithItsPartsPastMidnight() {
        // The headless round of 2026-11-30: a task in no theme crossing midnight is a part a day (`m1`, `m1_2`).
        levels(List.of(
                level("a1", "1", "", "a1", "Build", "Build"),
                level("m1", "2", "", "", "(no theme)", "View example.com (2 events)"),
                level("m1_2", "2", "", "", "(no theme)", "View example.com (2 events)"),
                level("m2", "2", "", "", "(no theme)", "View example.org (2 events)"),
                level("s1", "3", "m1", "", "(no theme)", "View a"),
                level("s3", "3", "m1_2", "", "(no theme)", "View a again"),
                level("s2", "3", "m2", "", "(no theme)", "View b")));

        final TimelineRedraw.Restricted restricted = TimelineRedraw.restrict(workspace, FOLDER,
                new TimelineRedraw.Asked(List.of(), List.of("m1")));

        assertThat(files.content(restricted.levels().path()).orElseThrow().lines().skip(1)
                .map(line -> line.substring(0, line.indexOf(','))).toList())
                .containsExactly("m1", "m1_2", "s1", "s3");
    }

    @Test
    void everyRowOfARedrawHasItsParentInIt() {
        // The invariants audit (2026-11-30): a theme's rows were kept by their theme, so a span of it under a task
        // of another theme was left without its parent in the file.
        levels(List.of(
                level("a1", "1", "", "a1", "Build", "Build"),
                level("a2", "1", "", "a2", "Tests", "Tests"),
                level("m1", "2", "a1", "a1", "Build", "View build agent (4 events)"),
                level("s1", "3", "m1", "a2", "Tests", "Run tests")));

        final TimelineRedraw.Restricted restricted = TimelineRedraw.restrict(workspace, FOLDER,
                new TimelineRedraw.Asked(List.of("Tests"), List.of()));

        assertThat(files.content(restricted.levels().path()).orElseThrow().lines().skip(1)
                .map(line -> line.substring(0, line.indexOf(','))).toList()).containsExactly("a1", "a2", "m1", "s1");
    }

    @Test
    void anExactMatchIsTakenBeforeOneIgnoringCaseAndARunWithNoLevelsIsRefused() {
        assertThatThrownBy(() -> TimelineRedraw.restrict(workspace, FOLDER, new TimelineRedraw.Asked(
                List.of("a1"), List.of())))
                .hasMessageStartingWith("The saved timeline has no levels.csv rows to redraw");
        levels(List.of(
                level("a1", "1", "", "a1", "build", "build"),
                level("a2", "1", "", "a2", "Build", "Build")));

        final TimelineRedraw.Restricted restricted = TimelineRedraw.restrict(workspace, FOLDER,
                new TimelineRedraw.Asked(List.of("Build"), List.of()));

        assertThat(restricted.themes()).containsExactly("a2 \"Build\"");
        assertThat(restricted.spans()).isNull();
    }

    @Test
    void manyIdsAreNamedByTheFirstAndAHash() {
        assertThat(TimelineRedraw.key(List.of("a1", "a2"), List.of("m3"))).isEqualTo("a1-a2-m3");
        final List<String> many = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            many.add("a" + i);
        }
        assertThat(TimelineRedraw.key(many, List.of())).matches("a1-a2-a3-[0-9a-f]{8}")
                .isNotEqualTo(TimelineRedraw.key(many.subList(0, 19), List.of()));
    }

    private void levels(final List<String> rows) {
        workspace.write(WorkspacePath.parse(FOLDER + ActivityTimelineTool.LEVELS_FILE),
                "id,level,parent,theme,theme_label,bar_label,start,end\n" + String.join("\n", rows) + "\n", null);
    }

    private static String level(final String id,
                                final String level,
                                final String parent,
                                final String theme,
                                final String themeLabel,
                                final String barLabel) {
        return String.join(",", id, level, parent, theme, themeLabel, "\"" + barLabel + "\"",
                "2026-10-01T00:00:00Z", "2026-10-01T01:00:00Z");
    }
}
