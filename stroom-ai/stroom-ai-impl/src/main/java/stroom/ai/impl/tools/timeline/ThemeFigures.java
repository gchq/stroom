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
import stroom.util.shared.NullSafe;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Each theme's own figures, as its rows of `themes.csv` and its events in `events.csv` give them: its active
/// minutes (the sum of its rows'), its spans (those its rows were rolled up from), its events (those naming it in
/// their `theme` column) and its first and last times. Made from the tables' rows, so the result's figures are the
/// ones a table step over the same tables gives (chat 200, 2026-11-29: the answer paired the themes' names with the
/// per-application minutes, and a later sum over `themes.csv` disagreed with them).
final class ThemeFigures {

    /// The most themes a result lists, the most active first; the rest are counted.
    static final int SHOWN = 15;

    private ThemeFigures() {
        // Static only.
    }

    /// @param themeColumns `themes.csv`'s columns ([TimelineTables#ACTIVITY_COLUMNS]).
    /// @param themeRows    Its rows.
    /// @param eventColumns `events.csv`'s columns.
    /// @param eventRows    Its rows.
    /// @return Each theme's figures (not the periods' bands), the most active minutes first, then by id.
    static List<Figure> of(final List<String> themeColumns,
                           final List<List<String>> themeRows,
                           final List<String> eventColumns,
                           final List<List<String>> eventRows) {
        final int themeAt = themeColumns.indexOf("theme");
        final int labelAt = themeColumns.indexOf("theme_label");
        final int startAt = themeColumns.indexOf("start");
        final int endAt = themeColumns.indexOf("end");
        final int minutesAt = themeColumns.indexOf("active_minutes");
        final int spansAt = themeColumns.indexOf("spans");
        final Map<String, Builder> builders = new LinkedHashMap<>();
        for (final List<String> row : NullSafe.list(themeRows)) {
            final String theme = cell(row, themeAt);
            if (!isTheme(theme)) {
                continue;
            }
            final Builder builder = builders.computeIfAbsent(theme, id -> new Builder(id, cell(row, labelAt)));
            builder.tenths += tenths(cell(row, minutesAt));
            for (final String span : cell(row, spansAt).split(" ")) {
                if (!span.isBlank()) {
                    builder.spans.add(span);
                }
            }
            builder.time(millis(cell(row, startAt)));
            builder.time(millis(cell(row, endAt)));
        }
        final int eventThemeAt = eventColumns.indexOf("theme");
        final Map<String, Integer> events = new HashMap<>();
        for (final List<String> row : NullSafe.list(eventRows)) {
            final String theme = cell(row, eventThemeAt);
            if (isTheme(theme)) {
                events.merge(theme, 1, Integer::sum);
            }
        }
        final List<Figure> figures = new ArrayList<>();
        builders.values().forEach(builder -> figures.add(builder.build(events.getOrDefault(builder.id, 0))));
        figures.sort(Comparator.comparingLong(Figure::activeTenths).reversed()
                .thenComparing(Figure::id, ThemeFigures::byNumber));
        return figures;
    }

    /// @param figures The themes' figures, as [#of] orders them.
    /// @param zone    The zone their times are said in.
    /// @return A line for each of the first [#SHOWN], e.g. `a1 "Q3 proposal": 81.5 active minutes, 12 span(s), 140
    /// event(s), first 2026-10-01T09:45:00+10:00, last 2026-10-29T14:19:59+11:00`.
    static List<String> lines(final List<Figure> figures, final ToolTimeZone zone) {
        return NullSafe.list(figures).stream().limit(SHOWN).map(figure -> line(figure, zone)).toList();
    }

    /// @param figure A theme's figures.
    /// @param zone   The zone its times are said in.
    /// @return Them in a line ([#lines]).
    static String line(final Figure figure, final ToolTimeZone zone) {
        return figure.id() + " \"" + figure.label() + "\": " + figure.activeMinutes() + " active minutes, "
               + figure.spans() + " span(s), " + figure.events() + " event(s)" + (figure.first() == null
                ? ""
                : ", first " + zone.format(Instant.ofEpochMilli(figure.first())) + ", last "
                  + zone.format(Instant.ofEpochMilli(figure.last())));
    }

    /// @param figure A theme's figures.
    /// @param zone   The zone its times are said in.
    /// @return Them as a JSON result gives them.
    static Map<String, Object> structured(final Figure figure, final ToolTimeZone zone) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("active_minutes", figure.activeMinutes());
        map.put("spans", figure.spans());
        map.put("events", figure.events());
        if (figure.first() != null) {
            map.put("first", zone.format(Instant.ofEpochMilli(figure.first())));
            map.put("last", zone.format(Instant.ofEpochMilli(figure.last())));
        }
        return map;
    }

    // A theme's id (a1, a12), not a period's band (pr1) or none.
    private static boolean isTheme(final String id) {
        return id.startsWith("a");
    }

    // Ids in their numbers' order: a2 before a10.
    private static int byNumber(final String one, final String other) {
        final int compared = Integer.compare(one.length(), other.length());
        return compared != 0
                ? compared
                : one.compareTo(other);
    }

    private static String cell(final List<String> row, final int column) {
        return column < 0 || column >= row.size()
                ? ""
                : NullSafe.trim(row.get(column));
    }

    // Minutes to a tenth, as the tables write them, in tenths, so a sum is exact.
    private static long tenths(final String minutes) {
        if (minutes.isEmpty()) {
            return 0;
        }
        try {
            return Math.round(Double.parseDouble(minutes) * 10);
        } catch (final NumberFormatException e) {
            return 0;
        }
    }

    private static Long millis(final String time) {
        if (time.isEmpty()) {
            return null;
        }
        try {
            return Instant.parse(time).toEpochMilli();
        } catch (final DateTimeParseException e) {
            return null;
        }
    }


    // --------------------------------------------------------------------------------


    /// A theme's own figures.
    ///
    /// @param id           Its id, e.g. `a1`.
    /// @param label        Its label.
    /// @param activeTenths Its active minutes, in tenths of a minute.
    /// @param spans        How many spans it was rolled up from.
    /// @param events       How many events name it.
    /// @param first        Its first time, in epoch milliseconds, or null if none was read.
    /// @param last         Its last time, in epoch milliseconds, or null if none was read.
    record Figure(String id, String label, long activeTenths, int spans, int events, Long first, Long last) {

        /// @return Its active minutes, to a tenth.
        double activeMinutes() {
            return activeTenths / 10.0;
        }
    }


    // --------------------------------------------------------------------------------


    // A theme's figures, as its rows are read.
    private static final class Builder {

        private final String id;
        private final String label;
        private final Set<String> spans = new LinkedHashSet<>();
        private long tenths;
        private Long first;
        private Long last;

        private Builder(final String id, final String label) {
            this.id = id;
            this.label = label;
        }

        private void time(final Long time) {
            if (time == null) {
                return;
            }
            first = first == null
                    ? time
                    : Math.min(first, time);
            last = last == null
                    ? time
                    : Math.max(last, time);
        }

        private Figure build(final int events) {
            return new Figure(id, label, tenths, spans.size(), events, first, last);
        }
    }
}
