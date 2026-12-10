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

import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestThemeFigures {

    private static final List<String> EVENT_COLUMNS = List.of("time", "theme");

    @Test
    void aThemesFiguresAreTheSumsOfItsRowsAndItsEventsTheMostActiveFirst() {
        final List<List<String>> rows = List.of(
                row("a2", "Ledger tests", "2026-10-01T06:24:00Z", "2026-10-01T08:07:58Z", "81.1", "s1 s2"),
                row("a10", "Build", "2026-09-30T23:45:00Z", "2026-10-01T03:40:59Z", "212.2", "s3"),
                row("a2", "Ledger tests", "2026-10-05T22:29:00Z", "2026-10-05T23:26:08Z", "47.7", "s2 s4"),
                // A minor part's marker: no minutes of its own, its span already in the theme's.
                row("a10", "Build", "2026-10-01T01:00:00Z", "2026-10-01T01:00:00Z", "", "s3"),
                // A period's band is no theme.
                row("pr1", "Remote session", "2026-10-01T00:00:00Z", "2026-10-02T00:00:00Z", "", ""));
        final List<List<String>> events = List.of(List.of("2026-10-01T06:24:00Z", "a2"),
                List.of("2026-10-01T06:30:00Z", "a2"), List.of("2026-09-30T23:45:00Z", "a10"),
                List.of("2026-10-01T00:00:00Z", "pr1"), List.of("2026-10-01T00:00:00Z", ""));

        final List<ThemeFigures.Figure> figures = ThemeFigures.of(TimelineTables.ACTIVITY_COLUMNS, rows,
                EVENT_COLUMNS, events);

        assertThat(figures).extracting(ThemeFigures.Figure::id).containsExactly("a10", "a2");
        final ThemeFigures.Figure tests = figures.get(1);
        // 81.1 + 47.7, exactly, as a table step's sum over the same rows gives it.
        assertThat(tests.activeMinutes()).isEqualTo(128.8);
        assertThat(tests.spans()).isEqualTo(3);
        assertThat(tests.events()).isEqualTo(2);
        final ToolTimeZone sydney = new ToolTimeZone(ZoneId.of("Australia/Sydney"), ToolTimeZone.Source.GIVEN,
                null);
        assertThat(ThemeFigures.line(tests, sydney)).isEqualTo("a2 \"Ledger tests\": 128.8 active minutes, 3 "
                                                               + "span(s), 2 event(s), first "
                                                               + "2026-10-01T16:24:00+10:00, last "
                                                               + "2026-10-06T10:26:08+11:00");
        assertThat(ThemeFigures.structured(figures.getFirst(), sydney)).containsEntry("active_minutes", 212.2)
                .containsEntry("spans", 1).containsEntry("events", 1)
                .containsEntry("first", "2026-10-01T09:45:00+10:00");
    }

    @Test
    void cellsThatCantBeReadCountForNothingAndMissingColumnsGiveNone() {
        final List<List<String>> rows = List.of(row("a1", "Mail", "not a time", "", "lots", ""));

        final List<ThemeFigures.Figure> figures = ThemeFigures.of(TimelineTables.ACTIVITY_COLUMNS, rows,
                List.of("time"), List.of(List.of("2026-10-01T00:00:00Z")));

        assertThat(figures).singleElement().satisfies(figure -> {
            assertThat(figure.activeMinutes()).isZero();
            assertThat(figure.events()).isZero();
            assertThat(figure.first()).isNull();
        });
        assertThat(ThemeFigures.line(figures.getFirst(), ToolTimeZone.UTC))
                .isEqualTo("a1 \"Mail\": 0.0 active minutes, 0 span(s), 0 event(s)");
        assertThat(ThemeFigures.of(TimelineTables.ACTIVITY_COLUMNS, List.of(), EVENT_COLUMNS, List.of())).isEmpty();
    }

    @Test
    void atMostTheCapAreListedTheMostActiveFirst() {
        final List<List<String>> rows = new ArrayList<>();
        for (int i = 1; i <= ThemeFigures.SHOWN + 2; i++) {
            rows.add(row("a" + i, "Theme " + i, "2026-10-01T00:00:00Z", "2026-10-01T01:00:00Z", String.valueOf(i),
                    "s" + i));
        }
        final List<ThemeFigures.Figure> figures = ThemeFigures.of(TimelineTables.ACTIVITY_COLUMNS, rows,
                EVENT_COLUMNS, List.of());

        assertThat(ThemeFigures.lines(figures, ToolTimeZone.UTC)).hasSize(ThemeFigures.SHOWN).first().asString()
                .startsWith("a17 ");
    }

    // A themes.csv row, its other columns empty.
    private static List<String> row(final String theme,
                                    final String label,
                                    final String start,
                                    final String end,
                                    final String minutes,
                                    final String spans) {
        final List<String> row = new ArrayList<>();
        for (final String column : TimelineTables.ACTIVITY_COLUMNS) {
            row.add(switch (column) {
                case "theme" -> theme;
                case "theme_label" -> label;
                case "start" -> start;
                case "end" -> end;
                case "active_minutes" -> minutes;
                case "spans" -> spans;
                default -> "";
            });
        }
        return row;
    }
}
