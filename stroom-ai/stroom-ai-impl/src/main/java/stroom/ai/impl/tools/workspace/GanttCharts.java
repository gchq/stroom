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

package stroom.ai.impl.tools.workspace;

import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.shared.MermaidGantt;
import stroom.ai.shared.MermaidGanttParser;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/// Writes rows of times as a Mermaid `gantt` block of the subset [MermaidGanttParser] reads (what the chat draws),
/// the same layout every time: a bar from each row's start to its end, a marker where it has none, a section per
/// lane (or per day), each bar's start and end events named after it where the rows name them (a `%% events`
/// comment), and every value from the data stripped of what Mermaid reads as syntax. Never `click`,
/// callbacks or `%%{init}%%`. Large inputs are folded to stay readable, saying how: consecutive bars of one label
/// in a lane merged, bars under a minimum length left out, the top labels kept and the rest shown as "Other", and
/// at most [#MAX_BARS] bars and markers. Rows with a level of detail (a table's `level`, `id` and `parent` columns)
/// are written with a `%% level` comment each, for the chat to draw a level at a time: they keep their own labels
/// and ids (never merged, nor shown as "Other"), and the deepest level is left out first, its markers and bars
/// alike, before any of a shallower one; the levels written have none missing between them (a table's levels 1 and
/// 3 are written 1 and 2). What more a row says of itself
/// (what it is or how it was made, how many events it holds, what its start and end events were of) is written
/// after it as a `%% about` comment, cut to fit, for the chat to show when its bar is pointed at; a bar merged from
/// several has none. The events in Stroom a row starts and ends at (a marker's own), where it names them, are
/// written as a `%% refs` comment, for the chat to open them from the chart; a bar merged from several starts at the
/// first's and ends at the last's. Where the chart's zone has more than one offset over it (a change of clocks in
/// its range, or among its tasks' times), each task is written with a `%% offset` comment of its start's and end's
/// offsets from UTC, as a wall-clock time alone doesn't say which (an hour is repeated when the clocks go back).
/// Every block written is read back by the parser (a round trip).
public final class GanttCharts {

    /// The most labels kept, each with its own colour (the chat's chart has eight); the rest are "Other".
    static final int MAX_TOP = 8;
    /// The most bars and markers in a chart.
    static final int MAX_BARS = 200;
    /// The most sections (lanes) in a chart; the rest are "Other".
    static final int MAX_SECTIONS = 20;
    /// The longest a label or section name is written.
    static final int MAX_LABEL_CHARS = 40;
    // The fewest characters of a label kept beside its count of events when it is cut; with fewer room, the whole
    // is cut from the middle.
    private static final int MIN_CUT_CHARS = 9;
    /// What the labels, and lanes, past the top ones are shown as.
    static final String OTHER = "Other";
    /// What a row with no label, or no lane, is shown as.
    static final String NONE = "(none)";
    /// The date format the block's times are written in.
    static final String DATE_FORMAT = "YYYY-MM-DD HH:mm:ss";
    // What goes before a label Mermaid would read as a statement or a date, so it is read as a task's name.
    private static final String NEUTRAL_PREFIX = "\u00b7 ";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd EEE", Locale.ROOT);
    private static final String INDENT = "    ";
    private static final int MAX_NAMED = 5;
    /// The longest an about comment's text is written.
    static final int MAX_ABOUT_TEXT_CHARS = 160;
    /// The longest an about comment's start or end detail is written.
    static final int MAX_ABOUT_DETAIL_CHARS = 60;

    private GanttCharts() {
        // Static only.
    }

    /// @param rows    The rows to draw.
    /// @param options How to draw and fold them.
    /// @return The block, with what was folded.
    /// @throws IllegalStateException if the block written doesn't read back (a bug, never the data's doing).
    static Chart write(final List<Row> rows, final Options options) {
        final List<String> folded = new ArrayList<>();
        final List<Item> items = labelled(rows, options, folded);
        final Map<String, List<Item>> bySection = sections(items, options, folded);
        final Map<String, List<Item>> merged = new LinkedHashMap<>();
        final int[] merges = {0};
        final int[] shortOnes = {0};
        bySection.forEach((section, sectionItems) -> merged.put(section,
                merge(sectionItems, options, merges, shortOnes)));
        if (merges[0] > 0) {
            folded.add("Merged " + merges[0] + " bar(s) into the bar before of the same label in the same lane "
                       + "(gaps of up to " + human(options.mergeSeconds()) + ").");
        }
        if (shortOnes[0] > 0) {
            folded.add("Left out " + shortOnes[0] + " bar(s) shorter than " + human(options.minSeconds()) + ".");
        }
        capped(merged, folded);

        final String text = text(merged, options);
        check(text, merged);
        int bars = 0;
        int markers = 0;
        for (final List<Item> sectionItems : merged.values()) {
            for (final Item item : sectionItems) {
                if (item.isMarker()) {
                    markers++;
                } else {
                    bars++;
                }
            }
        }
        return new Chart(text, folded, bars, markers, merged.size());
    }

    /// @param text A value from the data, or null.
    /// @return It as a Mermaid gantt chart may hold it in a task's name or a section's name: Mermaid's syntax
    /// characters ([MermaidGanttParser#SYNTAX_CHARACTERS], `:`, `,`) and line breaks taken out, its spaces
    /// collapsed, and cut to [#MAX_LABEL_CHARS] ([#cut]). Empty if nothing is left.
    static String clean(final String text) {
        return cut(flat(text), MAX_LABEL_CHARS);
    }

    /// @param text A title from the call, or null.
    /// @return It as [#clean(String)] gives it, but cut at its end (a title reads from its start).
    static String cleanTitle(final String text) {
        final String flat = flat(text);
        return flat.length() > MAX_LABEL_CHARS
                ? flat.substring(0, MAX_LABEL_CHARS - 1).strip() + "\u2026"
                : flat;
    }

    /// @param text     A label, already clean of syntax.
    /// @param maxChars The longest it is written.
    /// @return It cut to fit where it is longer: a count of events it ends in (` (5 events)`,
    /// [MermaidGantt#countSuffixStart]) kept whole and the rest cut from the middle, keeping its start and its end
    /// (each often what tells two labels apart, e.g. `CONNECT/GET jobs.se…ke.example (4 events)`), an ellipsis
    /// between them.
    static String cut(final String text, final int maxChars) {
        if (text.length() <= maxChars) {
            return text;
        }
        final int at = MermaidGantt.countSuffixStart(text);
        final int room = at < 0
                ? 0
                : maxChars - (text.length() - at);
        if (room < MIN_CUT_CHARS) {
            return cutMiddle(text, maxChars);
        }
        return cutMiddle(text.substring(0, at), room) + text.substring(at);
    }

    // A text cut to the chars given from the middle, its start and end kept with an ellipsis between.
    private static String cutMiddle(final String text, final int chars) {
        if (text.length() <= chars) {
            return text;
        }
        final int end = (chars - 1) / 2;
        final int start = chars - 1 - end;
        return text.substring(0, start).stripTrailing() + "\u2026" + text.substring(text.length() - end)
                .stripLeading();
    }

    // A value with Mermaid's syntax characters, `:`, `,` and line breaks taken out and its spaces collapsed; empty
    // for null.
    private static String flat(final String text) {
        if (text == null) {
            return "";
        }
        final StringBuilder sb = new StringBuilder();
        boolean space = false;
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c) || c == '\u2028' || c == '\u2029'
                || c == '\u0085') {
                space = !sb.isEmpty();
            } else if (MermaidGanttParser.SYNTAX_CHARACTERS.indexOf(c) < 0 && c != ':' && c != ',') {
                if (space) {
                    sb.append(' ');
                    space = false;
                }
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /// @param text     A value from the data, or null.
    /// @param maxChars The longest it is written.
    /// @return It as a `%% about` comment may hold it: Mermaid's syntax characters
    /// ([MermaidGanttParser#SYNTAX_CHARACTERS]), the `|` between the comment's parts and line breaks taken out, its
    /// spaces collapsed, and cut to `maxChars` (ending in an ellipsis). Empty if nothing is left.
    static String aboutText(final String text, final int maxChars) {
        if (text == null) {
            return "";
        }
        final StringBuilder sb = new StringBuilder();
        boolean space = false;
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c) || c == '\u2028' || c == '\u2029'
                || c == '\u0085') {
                space = !sb.isEmpty();
            } else if (MermaidGanttParser.SYNTAX_CHARACTERS.indexOf(c) < 0 && c != '|') {
                if (space) {
                    sb.append(' ');
                    space = false;
                }
                sb.append(c);
            }
        }
        final String cleaned = sb.toString();
        return cleaned.length() > maxChars
                ? cleaned.substring(0, maxChars - 1).strip() + "\u2026"
                : cleaned;
    }

    /// @param text An event's name from the data, or null.
    /// @return It as a `%% events` comment may hold it: [#clean(String)] with the `|` between the two names taken
    /// out too.
    static String eventName(final String text) {
        return text == null
                ? ""
                : clean(text.replace('|', ' '));
    }

    /// @param text What kind of span a row is, from the data, or null.
    /// @return It as a `%% level` comment may hold it: the characters [MermaidGanttParser#isKindCharacter] allows
    /// (the same rule as the chat's, anything else as a space), its spaces collapsed, cut to 40 characters; empty
    /// for none.
    static String kindName(final String text) {
        if (text == null) {
            return "";
        }
        final StringBuilder sb = new StringBuilder();
        for (final char c : text.toCharArray()) {
            sb.append(MermaidGanttParser.isKindCharacter(c)
                    ? c
                    : ' ');
        }
        final String kind = sb.toString().strip().replaceAll(" +", " ");
        return kind.length() > 40
                ? kind.substring(0, 40).strip()
                : kind;
    }

    /// @param text A value from the data, or null.
    /// @return It as a task's name: [#clean(String)], [#NONE] if nothing is left, and prefixed if Mermaid would
    /// read it as a statement or a date (e.g. one starting "click" or "2026-11-23"), so it is read as a name.
    static String taskName(final String text) {
        final String cleaned = clean(text);
        if (cleaned.isEmpty()) {
            return NONE;
        }
        return MermaidGanttParser.startsLikeAStatement(cleaned)
                ? NEUTRAL_PREFIX + cleaned
                : cleaned;
    }

    /// @param text A row's label from the data, or null.
    /// @return Its whole name as a `%% name` comment holds it, where its task's name ([#taskName]) was cut short
    /// (decided by the user 2026-11-29: the chat's pinned tooltip and its copy button show it): Mermaid's syntax
    /// characters ([MermaidGanttParser#SYNTAX_CHARACTERS]) and line breaks taken out, its spaces collapsed (`:` and
    /// `,` kept, which a comment may hold), and cut from the middle to [MermaidGanttParser#MAX_NAME_CHARS]; empty
    /// where its name wasn't cut.
    static String fullName(final String text) {
        if (flat(text).length() <= MAX_LABEL_CHARS) {
            return "";
        }
        final String whole = aboutText(text, Integer.MAX_VALUE);
        return cutMiddle(whole, MermaidGanttParser.MAX_NAME_CHARS);
    }

    /// @param text An id from the data, or null.
    /// @return It as a task's id may be written: letters, digits, `_` and `-`, anything else as `_`; null for none.
    static String taskId(final String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        final String id = text.strip().replaceAll("[^A-Za-z0-9_-]", "_");
        return Character.isLetter(id.charAt(0))
                ? id
                : "t" + id;
    }

    /// The ids the chart gives a table's rows, as the chat sends them back (e.g. a bar's events, found in the
    /// invariants audit of 2026-11-30: a run's event `73369:9` is drawn as `t73369_9`, and its events dialog had
    /// looked for that id in the table): each as [#taskId] writes it, a second row of one numbered after it
    /// (`_2`), in the rows' order.
    ///
    /// @param ids The rows' ids, in the table's order; null or blank for a row without one.
    /// @return The chart's id of each, in the same order; null for a row without one.
    public static List<String> chartIds(final List<String> ids) {
        final Map<String, Integer> seen = new HashMap<>();
        final List<String> out = new ArrayList<>(ids.size());
        ids.forEach(id -> out.add(uniqueId(id, seen)));
        return out;
    }

    // An id once in the chart: a second row of one (an activity's next day) numbered after it.
    private static String uniqueId(final String text, final Map<String, Integer> seen) {
        final String id = taskId(text);
        if (id == null) {
            return null;
        }
        final int times = seen.merge(id, 1, Integer::sum);
        return times == 1
                ? id
                : id + "_" + times;
    }

    /// @param seconds A length of time in seconds.
    /// @return It for people, e.g. "90 s", "5 min", "2 h".
    static String human(final long seconds) {
        if (seconds != 0 && seconds % 3_600 == 0) {
            return seconds / 3_600 + " h";
        } else if (seconds != 0 && seconds % 60 == 0) {
            return seconds / 60 + " min";
        }
        return seconds + " s";
    }

    // The rows as items, each label past the top ones as Other. Labels of bars are kept by the most time (bars'
    // lengths), then the most rows, then by name, so the same rows always keep the same labels; labels only of
    // markers (e.g. a file copied), which have no time, by the most rows, then by name, up to half the labels kept
    // where there are bars too, so a chart of long sessions keeps its markers' labels. A label is kept, and
    // coloured, by its series (MermaidGantt.withoutCount): labels differing only in their counts of events are one,
    // each bar still shown with its own count; rows naming a series (a theme's pieces, each labelled by its own
    // children) are kept, and coloured, by it instead, as one label (decided by the user 2026-11-29).
    private static List<Item> labelled(final List<Row> rows, final Options options, final List<String> folded) {
        final Map<String, long[]> totals = new HashMap<>();
        for (final Row row : rows.stream().filter(row -> row.level() <= 1).toList()) {
            final long[] total = totals.computeIfAbsent(seriesOf(row), label -> new long[2]);
            total[0] += row.end() == null
                    ? 0
                    : row.end() - row.start();
            total[1]++;
        }
        final List<String> ranked = ranked(totals);
        final List<String> barLabels = ranked.stream().filter(label -> totals.get(label)[0] > 0).toList();
        final List<String> markerLabels = ranked.stream().filter(label -> totals.get(label)[0] == 0).toList();
        final int top = Math.max(1, Math.min(options.top(), MAX_TOP));
        final int markerShare = barLabels.isEmpty()
                ? top
                : Math.min(markerLabels.size(), top / 2);
        final int barSlots = Math.min(barLabels.size(), top - markerShare);
        final int markerSlots = Math.min(markerLabels.size(), top - barSlots);
        final List<String> kept = new ArrayList<>(barLabels.subList(0, barSlots));
        kept.addAll(markerLabels.subList(0, markerSlots));
        if (ranked.size() > kept.size()) {
            final List<String> others = new ArrayList<>(barLabels.subList(barSlots, barLabels.size()));
            others.addAll(markerLabels.subList(markerSlots, markerLabels.size()));
            folded.add("Kept " + kept.size() + " label(s) (those with the most time, and of markers the most "
                       + "rows); the other " + others.size() + " (" + named(others) + ") are shown as " + OTHER
                       + ".");
        }
        final List<Item> items = new ArrayList<>(rows.size());
        final Map<String, Integer> ids = new HashMap<>();
        for (final Row row : rows) {
            final String label = taskName(row.label());
            // A finer level's row keeps its own label: it is what the user drills down to.
            final boolean own = kept.contains(seriesOf(row)) || row.level() > 1;
            items.add(new Item(own
                    ? label
                    : OTHER, lane(row, options), row.start(), row.end() == null
                    ? row.start()
                    : row.end(), eventName(row.startEvent()), row.end() == null
                    ? ""
                    : eventName(row.endEvent()), row.level(), uniqueId(row.id(), ids), taskId(row.parent()),
                    row.open(), row.about(), kindName(row.kind()), row.startRef(), row.end() == null
                    ? null
                    : row.endRef(), clean(row.series()), clean(row.action()), own
                    ? fullName(row.label())
                    : ""));
        }
        return items;
    }

    // What a row is kept, and coloured, by: the series it names, else its label less its count of events.
    private static String seriesOf(final Row row) {
        final String series = clean(row.series());
        return series.isEmpty()
                ? MermaidGantt.withoutCount(taskName(row.label()))
                : series;
    }

    // The items by section, in the order the sections start (then by name), the lanes past the most a chart has
    // (those with the least time) as Other.
    private static Map<String, List<Item>> sections(final List<Item> items,
                                                    final Options options,
                                                    final List<String> folded) {
        final Map<String, long[]> totals = new HashMap<>();
        for (final Item item : items) {
            final long[] total = totals.computeIfAbsent(item.section(), section -> new long[2]);
            total[0] += item.end() - item.start();
            total[1]++;
        }
        final List<String> ranked = ranked(totals);
        final List<String> kept = ranked.subList(0, Math.min(MAX_SECTIONS, ranked.size()));
        if (ranked.size() > MAX_SECTIONS) {
            final List<String> others = ranked.subList(MAX_SECTIONS, ranked.size());
            folded.add("Kept the " + MAX_SECTIONS + " " + (options.byLane()
                    ? "lanes"
                    : "days") + " with the most time; the other " + others.size() + " (" + named(others)
                       + ") are in the section " + OTHER + ".");
        }
        final List<Item> sorted = new ArrayList<>(items);
        sorted.sort(Comparator.comparingLong(Item::start).thenComparingLong(Item::end)
                .thenComparing(Item::label));
        final Map<String, List<Item>> bySection = new LinkedHashMap<>();
        for (final Item item : sorted) {
            final String section = kept.contains(item.section())
                    ? item.section()
                    : OTHER;
            bySection.computeIfAbsent(section, name -> new ArrayList<>()).add(item.in(section));
        }
        return bySection;
    }

    // A section's items in order with each bar that follows a bar of its label (no other bar between them) within
    // the gap merged into it, the same marker at the same second once, then the bars under the minimum left out.
    private static List<Item> merge(final List<Item> items,
                                    final Options options,
                                    final int[] merges,
                                    final int[] shortOnes) {
        final List<Item> kept = new ArrayList<>();
        int lastBar = -1;
        Item lastMarker = null;
        final long gap = options.mergeSeconds() * 1_000;
        for (final Item item : items) {
            if (item.level() > 0) {
                // A row of a level keeps its id for its children: never merged.
                kept.add(item);
            } else if (item.isMarker()) {
                if (lastMarker != null && lastMarker.label().equals(item.label())
                    && lastMarker.start() / 1_000 == item.start() / 1_000) {
                    continue;
                }
                kept.add(item);
                lastMarker = item;
            } else if (lastBar >= 0 && kept.get(lastBar).label().equals(item.label()) && !OTHER.equals(item.label())
                       && item.start() - kept.get(lastBar).end() <= gap) {
                // (Bars shown as Other are of different labels: each keeps its own time, so a lane's day isn't one
                // grey bar; the headless checks of 2026-11-29.)
                final Item before = kept.get(lastBar);
                // What either said of itself is no longer true of the two together.
                kept.set(lastBar, (item.end() > before.end()
                        ? before.endingAt(item.end(), item.endEvent(), item.endRef())
                        : before).withoutAbout());
                merges[0]++;
            } else {
                kept.add(item);
                lastBar = kept.size() - 1;
            }
        }
        final long shortest = options.minSeconds() * 1_000;
        final List<Item> result = new ArrayList<>();
        for (final Item item : kept) {
            if (!item.isMarker() && item.level() == 0 && item.end() - item.start() < shortest) {
                shortOnes[0]++;
            } else {
                result.add(item);
            }
        }
        return result;
    }

    // At most MAX_BARS. A chart with levels loses its deepest level first, bars and markers alike (its markers, of
    // no length, and then its shortest bars), and a shallower level only once the deeper are gone, so it is never
    // left with markers of a level whose parents were all left out (a 10-day chat lost all its tasks while 41
    // activity markers stayed: the headless round of 2026-11-30); each level left out is said, by the name the
    // chat's Detail drop-down gave it. A chart without levels loses its shortest bars first, then its latest markers.
    private static void capped(final Map<String, List<Item>> bySection, final List<String> folded) {
        final List<Item> all = bySection.values().stream().flatMap(List::stream).toList();
        int over = all.size() - MAX_BARS;
        if (over <= 0) {
            return;
        }
        final Map<Integer, Integer> numbers = levelNumbers(bySection);
        final int deepest = numbers.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        final List<Integer> deepestFirst = numbers.keySet().stream().sorted(Comparator.reverseOrder()).toList();
        final Set<Item> leftOut = Collections.newSetFromMap(new IdentityHashMap<>());
        for (final int level : deepestFirst) {
            if (over <= 0) {
                break;
            }
            final List<Item> ofLevel = all.stream()
                    .filter(item -> item.level() == level)
                    .sorted(Comparator.comparingLong((Item item) -> item.end() - item.start())
                            .thenComparing(Comparator.comparingLong(Item::start).reversed()))
                    .toList();
            final List<Item> out = ofLevel.subList(0, Math.min(over, ofLevel.size()));
            final String name = levelName(numbers.get(level), deepest);
            if (out.size() == ofLevel.size()) {
                folded.add("Left out the " + name + " level (" + counted(out) + ") to keep the chart within "
                           + MAX_BARS + " bars.");
            } else {
                final Item longest = out.getLast();
                folded.add("Left out " + counted(out) + " of the " + name + " level (" + (longest.isMarker()
                        ? "the latest"
                        : "the shortest, each " + human((longest.end() - longest.start()) / 1_000) + " or shorter")
                           + ") to keep the chart within " + MAX_BARS + " bars.");
            }
            leftOut.addAll(out);
            over -= out.size();
        }
        if (over > 0) {
            capWithoutLevels(all, over, leftOut, folded);
        }
        bySection.values().forEach(items -> items.removeIf(leftOut::contains));
        bySection.values().removeIf(List::isEmpty);
    }

    // The items of no level over the most: the shortest bars, then the latest markers, added to those left out.
    private static void capWithoutLevels(final List<Item> all,
                                         final int over,
                                         final Set<Item> leftOut,
                                         final List<String> folded) {
        final List<Item> bars = all.stream()
                .filter(item -> item.level() == 0 && !item.isMarker())
                .sorted(Comparator.comparingLong((Item item) -> item.end() - item.start())
                        .thenComparingLong(Item::start))
                .toList();
        final List<Item> shortest = bars.subList(0, Math.min(over, bars.size()));
        if (!shortest.isEmpty()) {
            final long longest = shortest.getLast().end() - shortest.getLast().start();
            folded.add("Left out the " + shortest.size() + " shortest bar(s) (each " + human(longest / 1_000)
                       + " or shorter) to keep to " + MAX_BARS + ".");
            leftOut.addAll(shortest);
        }
        final int stillOver = over - shortest.size();
        if (stillOver > 0) {
            final List<Item> markers = all.stream()
                    .filter(item -> item.level() == 0 && item.isMarker())
                    .sorted(Comparator.comparingLong(Item::start).reversed())
                    .limit(stillOver)
                    .toList();
            folded.add("Left out the " + markers.size() + " latest marker(s) to keep to " + MAX_BARS + ".");
            leftOut.addAll(markers);
        }
    }

    // How many bars and markers the items are, e.g. "930 bar(s) and 41 marker(s)", "17 bar(s)".
    private static String counted(final List<Item> items) {
        final long markers = items.stream().filter(Item::isMarker).count();
        final long bars = items.size() - markers;
        if (markers == 0) {
            return bars + " bar(s)";
        } else if (bars == 0) {
            return markers + " marker(s)";
        }
        return bars + " bar(s) and " + markers + " marker(s)";
    }

    // A level as the chat's Detail drop-down names it (AiGanttChart.levelName, in lower case): the broadest themes,
    // the deepest activities, the second of three or more tasks, else "level <n>".
    private static String levelName(final int number, final int deepest) {
        if (number <= 1) {
            return "themes";
        } else if (number >= deepest) {
            return "activities";
        } else if (number == 2) {
            return "tasks";
        }
        return "level " + number;
    }

    private static String text(final Map<String, List<Item>> bySection, final Options options) {
        final StringBuilder sb = new StringBuilder("gantt\n");
        // The title cut short, but not its notes after it: whether it is incomplete, and its time zone.
        final String given = Objects.requireNonNullElse(options.title(), "Timeline");
        final boolean incomplete = given.endsWith(GanttChartTool.INCOMPLETE_NOTE);
        final String title = cleanTitle(incomplete
                ? given.substring(0, given.length() - GanttChartTool.INCOMPLETE_NOTE.length())
                : given);
        sb.append(INDENT).append("title ").append(title.isEmpty()
                        ? "Timeline"
                        : title).append(incomplete
                        ? GanttChartTool.INCOMPLETE_NOTE
                        : "").append(" (").append(range(bySection, options)).append(")\n");
        sb.append(INDENT).append("dateFormat ").append(DATE_FORMAT).append('\n');
        sb.append(INDENT).append("axisFormat ").append(axisFormat(bySection)).append('\n');
        final Map<Integer, Integer> levels = levelNumbers(bySection);
        final boolean withOffsets = changesOffset(bySection, options);
        bySection.forEach((section, items) -> {
            sb.append(INDENT).append("section ").append(section).append('\n');
            for (final Item item : items) {
                final long start = item.start() / 1_000;
                // A bar shorter than a second is drawn a second long, not as a marker.
                final long end = Math.max(start + 1, item.end() / 1_000);
                sb.append(INDENT).append(item.label()).append(" :");
                final String id = item.id() == null
                        ? ""
                        : item.id() + ", ";
                if (item.isMarker()) {
                    sb.append("milestone, ").append(id).append(time(start, options)).append(", 0d\n");
                } else if (item.open()) {
                    // Still open: drawn to the end of the data's time, tagged active (Mermaid's own tag for a task
                    // in progress).
                    sb.append("active, ").append(id).append(time(start, options)).append(", ").append(time(end,
                            options)).append('\n');
                } else {
                    sb.append(id).append(time(start, options)).append(", ").append(time(end, options))
                            .append('\n');
                }
                if (!item.startEvent().isEmpty() || !item.endEvent().isEmpty()) {
                    // No space at the end of a line.
                    sb.append(INDENT).append("%% events ").append(item.startEvent()).append(item.startEvent().isEmpty()
                            ? "|"
                            : " |").append(item.endEvent().isEmpty()
                            ? ""
                            : " " + item.endEvent()).append('\n');
                }
                final MermaidGantt.Ref endRef = item.isMarker()
                        ? null
                        : item.endRef();
                if (item.startRef() != null || endRef != null) {
                    sb.append(INDENT).append("%% refs ").append(item.startRef() == null
                            ? "|"
                            : item.startRef().text() + " |").append(endRef == null
                            ? ""
                            : " " + endRef.text()).append('\n');
                }
                if (item.level() > 0) {
                    sb.append(INDENT).append("%% level ").append(levels.get(item.level())).append(" |")
                            .append(item.parent() == null
                                    ? ""
                                    : " " + item.parent()).append(item.kind().isEmpty()
                                    ? ""
                                    : " | " + item.kind()).append('\n');
                }
                if (!item.series().isEmpty() && item.level() <= 1 && !OTHER.equals(item.label())) {
                    sb.append(INDENT).append("%% series ").append(item.series()).append('\n');
                }
                if (!item.action().isEmpty()) {
                    sb.append(INDENT).append("%% action ").append(item.action()).append('\n');
                }
                if (!item.fullName().isEmpty()) {
                    sb.append(INDENT).append("%% name ").append(item.fullName()).append('\n');
                }
                final String about = about(item.about());
                if (about != null) {
                    sb.append(INDENT).append("%% about ").append(about).append('\n');
                }
                if (withOffsets) {
                    // A bar's two offsets order its times wherever its end reads earlier on the clock than its start,
                    // or the same (02:45 or 02:30 before the clocks go back to 02:30 after), so it reads back as the
                    // bar it is (decided by the user 2026-11-30); a marker's time's alone.
                    sb.append(INDENT).append("%% offset ").append(offsets(start, item.isMarker()
                            ? start
                            : end, options)).append('\n');
                }
            }
        });
        return sb.toString();
    }

    // True where the chart's zone has more than one offset over it: a change of clocks in the range its title says,
    // or among its tasks' times. Each task then carries its own offsets (`%% offset`, decided by the user
    // 2026-11-30), as a wall-clock time alone doesn't say which; a chart of one offset says it once, in its title.
    private static boolean changesOffset(final Map<String, List<Item>> bySection, final Options options) {
        final ZoneId zone = options.zone().zone();
        if (zone.getRules().isFixedOffset()) {
            return false;
        }
        final long[] range = rangeOf(bySection, options);
        if (ChartTimeRange.zoneText(range[0], range[1], zone).contains("/")) {
            return true;
        }
        final ZoneOffset first = zone.getRules().getOffset(Instant.ofEpochMilli(range[0]));
        for (final List<Item> items : bySection.values()) {
            for (final Item item : items) {
                final long start = item.start() / 1_000;
                final long end = Math.max(start + 1, item.end() / 1_000);
                final boolean endDiffers = !item.isMarker() && !first.equals(offsetAt(end, zone));
                if (endDiffers || !first.equals(offsetAt(start, zone))) {
                    return true;
                }
            }
        }
        return false;
    }

    // A task's `%% offset` comment's text: its start's offset from UTC, then its end's where that differs.
    private static String offsets(final long startSecond, final long endSecond, final Options options) {
        final String start = offsetText(offsetAt(startSecond, options.zone().zone()));
        final String end = offsetText(offsetAt(endSecond, options.zone().zone()));
        return start.equals(end)
                ? start
                : start + " " + end;
    }

    private static ZoneOffset offsetAt(final long epochSecond, final ZoneId zone) {
        return zone.getRules().getOffset(Instant.ofEpochSecond(epochSecond));
    }

    // An offset as +HH:MM, UTC's too (never Z).
    private static String offsetText(final ZoneOffset offset) {
        return offset.getTotalSeconds() == 0
                ? "+00:00"
                : offset.getId();
    }

    // The level each item's level is written as: the levels the chart has, from its broadest, with none missing
    // between them, so a timeline with no tasks (its themes level 1, its activities level 3) has two levels, Themes
    // and Activities, in the chat's Detail drop-down, not an empty Tasks between them.
    private static Map<Integer, Integer> levelNumbers(final Map<String, List<Item>> bySection) {
        final List<Integer> present = bySection.values().stream()
                .flatMap(List::stream)
                .map(Item::level)
                .filter(level -> level > 0)
                .distinct()
                .sorted()
                .toList();
        final Map<Integer, Integer> numbers = new HashMap<>();
        for (int i = 0; i < present.size(); i++) {
            numbers.put(present.get(i), present.getFirst() + i);
        }
        return numbers;
    }

    // What more is known of an item, as its `%% about` comment's parts (`<text> | <events> | <start> | <end>`, then
    // `| <active seconds>` and `| <events during>` where known; no space at the line's end), or null for nothing.
    private static String about(final MermaidGantt.About about) {
        if (about == null) {
            return null;
        }
        final String text = aboutText(about.text(), MAX_ABOUT_TEXT_CHARS);
        final String events = about.events() < 0
                ? ""
                : String.valueOf(about.events());
        final String start = aboutText(about.startDetail(), MAX_ABOUT_DETAIL_CHARS);
        final String end = aboutText(about.endDetail(), MAX_ABOUT_DETAIL_CHARS);
        final String active = about.activeSeconds() < 0 && about.during() < 0
                ? ""
                : " | " + (about.activeSeconds() < 0
                        ? ""
                        : String.valueOf(about.activeSeconds())) + (about.during() < 0
                        ? ""
                        : " | " + about.during());
        if (text.isEmpty() && events.isEmpty() && start.isEmpty() && end.isEmpty() && active.isEmpty()) {
            return null;
        }
        return (text + " | " + events + " | " + start + " | " + end + active).strip();
    }

    // The range of time the chart is of, and its zone as an offset (asked for by the user 2026-11-29, in place of
    // "times in <zone>"), e.g. `2026-10-23 00:00 – 2026-10-31 00:00 (UTC)`: the options' range, else its rows'.
    private static String range(final Map<String, List<Item>> bySection, final Options options) {
        final long[] range = rangeOf(bySection, options);
        // Not cleaned: made here of digits, dashes, colons, brackets and the zone's offset, none Mermaid's syntax in a
        // title.
        return ChartTimeRange.text(range[0], range[1], options.zone().zone());
    }

    // The range of time the chart is of, its start and end in epoch milliseconds: the options' range, else its rows'.
    private static long[] rangeOf(final Map<String, List<Item>> bySection, final Options options) {
        final long from = options.rangeFrom() != null
                ? options.rangeFrom()
                : bySection.values().stream().flatMap(List::stream).mapToLong(Item::start).min().orElse(0);
        final long to = options.rangeTo() != null
                ? options.rangeTo()
                : bySection.values().stream().flatMap(List::stream).mapToLong(Item::end).max().orElse(from);
        return new long[]{from, to};
    }

    // The ticks' format: times of day over a day or less, with the date over a week or less, else dates.
    private static String axisFormat(final Map<String, List<Item>> bySection) {
        final long from = bySection.values().stream().flatMap(List::stream).mapToLong(Item::start).min().orElse(0);
        final long to = bySection.values().stream().flatMap(List::stream).mapToLong(Item::end).max().orElse(0);
        final Duration span = Duration.ofMillis(to - from);
        if (span.compareTo(Duration.ofDays(1)) <= 0) {
            return "%H:%M";
        } else if (span.compareTo(Duration.ofDays(7)) <= 0) {
            return "%d %b %H:%M";
        }
        return "%d %b";
    }

    private static String time(final long epochSecond, final Options options) {
        return TIME.format(Instant.ofEpochSecond(epochSecond).atZone(options.zone().zone()));
    }

    // Reads the block back: it must be of the subset, with every section and task written.
    private static void check(final String text, final Map<String, List<Item>> bySection) {
        final MermaidGantt gantt;
        try {
            gantt = MermaidGanttParser.parse(text);
        } catch (final IllegalArgumentException e) {
            throw new IllegalStateException("The gantt chart written doesn't read back: " + e.getMessage(), e);
        }
        final int written = bySection.values().stream().mapToInt(List::size).sum();
        if (gantt.taskCount() != written || gantt.getSections().size() != bySection.size()) {
            throw new IllegalStateException("The gantt chart written reads back as " + gantt.taskCount()
                                            + " tasks in " + gantt.getSections().size() + " sections, not "
                                            + written + " in " + bySection.size());
        }
    }

    private static String lane(final Row row, final Options options) {
        if (options.byLane()) {
            final String cleaned = clean(row.lane());
            return cleaned.isEmpty()
                    ? NONE
                    : cleaned;
        }
        final ZonedDateTime start = Instant.ofEpochMilli(row.start()).atZone(options.zone().zone());
        return DAY.format(start);
    }

    // Names with the most time first, then the most rows, then by name.
    private static List<String> ranked(final Map<String, long[]> totals) {
        return totals.entrySet().stream()
                .sorted(Comparator.comparingLong((Map.Entry<String, long[]> entry) -> -entry.getValue()[0])
                        .thenComparingLong(entry -> -entry.getValue()[1])
                        .thenComparing(Map.Entry::getKey))
                .map(Map.Entry::getKey)
                .toList();
    }

    private static String named(final List<String> names) {
        final String listed = names.stream().limit(MAX_NAMED).collect(Collectors.joining(", "));
        return names.size() > MAX_NAMED
                ? listed + " and " + (names.size() - MAX_NAMED) + " more"
                : listed;
    }


    // --------------------------------------------------------------------------------


    /// A row to draw.
    ///
    /// @param start When it starts, in epoch milliseconds.
    /// @param end   When it ends, in epoch milliseconds, not before its start; null (or its start) for a marker.
    /// @param label      What it is (e.g. an application), its bar's name and colour.
    /// @param lane       The lane it is in (e.g. a host), or null.
    /// @param startEvent The name of the event it starts at (e.g. `Logon-User`), or null.
    /// @param endEvent   The name of the event it ends at, or null; none for a marker.
    /// @param level      Its level of detail, from 1 (the broadest), or 0 for none.
    /// @param id         Its id, for its children to name as their parent, or null.
    /// @param parent     The id of its parent, one level broader, or null.
    /// @param open       True for a row with no end at all (an empty end: a session still open), drawn to the end
    ///                   of the data's time and tagged `active` (decided by the user 2026-11-27, as the dashboard's
    ///                   chart draws it).
    /// @param about      What more the row says of itself (its description or how it was made, how many events it
    ///                   holds, what its start and end events were of), or null for nothing.
    /// @param kind       What kind of span a row of a level is (e.g. `theme`), written with its level for the chat
    ///                   to colour it by, or null.
    /// @param startRef   The event in Stroom it starts at (a marker's own), for the chat to open, or null.
    /// @param endRef     The event in Stroom it ends at, or null; none for a marker.
    /// @param series     The series it is part of (e.g. the theme a day's piece of it is of), which it is kept (or
    ///                   shown as Other) and coloured by in place of its label, so a theme's pieces, each with a
    ///                   label of its own, take one of the top labels and one colour; or null for its label's.
    record Row(long start,
               Long end,
               String label,
               String lane,
               String startEvent,
               String endEvent,
               int level,
               String id,
               String parent,
               boolean open,
               MermaidGantt.About about,
               String kind,
               MermaidGantt.Ref startRef,
               MermaidGantt.Ref endRef,
               String series,
               String action) {

        /// A row of no series and no action.
        ///
        /// @param start      When it starts, in epoch milliseconds.
        /// @param end        When it ends, or null for a marker.
        /// @param label      What it is.
        /// @param lane       The lane it is in, or null.
        /// @param startEvent The name of the event it starts at, or null.
        /// @param endEvent   The name of the event it ends at, or null.
        /// @param level      Its level of detail, or 0 for none.
        /// @param id         Its id, or null.
        /// @param parent     The id of its parent, or null.
        /// @param open       True for a row with no end at all.
        /// @param about      What more the row says of itself, or null.
        /// @param kind       What kind of span a row of a level is, or null.
        /// @param startRef   The event in Stroom it starts at, or null.
        /// @param endRef     The event in Stroom it ends at, or null.
        Row(final long start,
            final Long end,
            final String label,
            final String lane,
            final String startEvent,
            final String endEvent,
            final int level,
            final String id,
            final String parent,
            final boolean open,
            final MermaidGantt.About about,
            final String kind,
            final MermaidGantt.Ref startRef,
            final MermaidGantt.Ref endRef) {
            this(start, end, label, lane, startEvent, endEvent, level, id, parent, open, about, kind, startRef, endRef,
                    null, null);
        }

        /// A row with no events in Stroom to open.
        ///
        /// @param start      When it starts, in epoch milliseconds.
        /// @param end        When it ends, or null for a marker.
        /// @param label      What it is.
        /// @param lane       The lane it is in, or null.
        /// @param startEvent The name of the event it starts at, or null.
        /// @param endEvent   The name of the event it ends at, or null.
        /// @param level      Its level of detail, or 0 for none.
        /// @param id         Its id, or null.
        /// @param parent     The id of its parent, or null.
        /// @param open       True for a row with no end at all.
        /// @param about      What more the row says of itself, or null.
        /// @param kind       What kind of span a row of a level is, or null.
        Row(final long start,
            final Long end,
            final String label,
            final String lane,
            final String startEvent,
            final String endEvent,
            final int level,
            final String id,
            final String parent,
            final boolean open,
            final MermaidGantt.About about,
            final String kind) {
            this(start, end, label, lane, startEvent, endEvent, level, id, parent, open, about, kind, null, null);
        }

        /// @param otherStartRef The event in Stroom it starts at, or null.
        /// @param otherEndRef   The event in Stroom it ends at, or null.
        /// @return It with those events to open.
        Row withRefs(final MermaidGantt.Ref otherStartRef, final MermaidGantt.Ref otherEndRef) {
            return new Row(start, end, label, lane, startEvent, endEvent, level, id, parent, open, about, kind,
                    otherStartRef, otherEndRef, series, action);
        }

        /// @param otherSeries The series it is part of, or null.
        /// @return It in that series.
        Row withSeries(final String otherSeries) {
            return new Row(start, end, label, lane, startEvent, endEvent, level, id, parent, open, about, kind,
                    startRef, endRef, otherSeries, action);
        }

        /// @param otherAction What was done in it, or null.
        /// @return It with that action.
        Row withAction(final String otherAction) {
            return new Row(start, end, label, lane, startEvent, endEvent, level, id, parent, open, about, kind,
                    startRef, endRef, series, otherAction);
        }

        /// A row of no kind.
        ///
        /// @param start      When it starts, in epoch milliseconds.
        /// @param end        When it ends, or null for a marker.
        /// @param label      What it is.
        /// @param lane       The lane it is in, or null.
        /// @param startEvent The name of the event it starts at, or null.
        /// @param endEvent   The name of the event it ends at, or null.
        /// @param level      Its level of detail, or 0 for none.
        /// @param id         Its id, or null.
        /// @param parent     The id of its parent, or null.
        /// @param open       True for a row with no end at all.
        /// @param about      What more the row says of itself, or null.
        Row(final long start,
            final Long end,
            final String label,
            final String lane,
            final String startEvent,
            final String endEvent,
            final int level,
            final String id,
            final String parent,
            final boolean open,
            final MermaidGantt.About about) {
            this(start, end, label, lane, startEvent, endEvent, level, id, parent, open, about, null);
        }

        /// A row with nothing more known of it.
        ///
        /// @param start      When it starts, in epoch milliseconds.
        /// @param end        When it ends, or null for a marker.
        /// @param label      What it is.
        /// @param lane       The lane it is in, or null.
        /// @param startEvent The name of the event it starts at, or null.
        /// @param endEvent   The name of the event it ends at, or null.
        /// @param level      Its level of detail, or 0 for none.
        /// @param id         Its id, or null.
        /// @param parent     The id of its parent, or null.
        /// @param open       True for a row with no end at all.
        Row(final long start,
            final Long end,
            final String label,
            final String lane,
            final String startEvent,
            final String endEvent,
            final int level,
            final String id,
            final String parent,
            final boolean open) {
            this(start, end, label, lane, startEvent, endEvent, level, id, parent, open, null);
        }

        /// A row with an end (or a marker).
        ///
        /// @param start      When it starts, in epoch milliseconds.
        /// @param end        When it ends, or null for a marker.
        /// @param label      What it is.
        /// @param lane       The lane it is in, or null.
        /// @param startEvent The name of the event it starts at, or null.
        /// @param endEvent   The name of the event it ends at, or null.
        /// @param level      Its level of detail, or 0 for none.
        /// @param id         Its id, or null.
        /// @param parent     The id of its parent, or null.
        Row(final long start,
            final Long end,
            final String label,
            final String lane,
            final String startEvent,
            final String endEvent,
            final int level,
            final String id,
            final String parent) {
            this(start, end, label, lane, startEvent, endEvent, level, id, parent, false, null);
        }

        /// A row of no level.
        ///
        /// @param start      When it starts, in epoch milliseconds.
        /// @param end        When it ends, or null for a marker.
        /// @param label      What it is.
        /// @param lane       The lane it is in, or null.
        /// @param startEvent The name of the event it starts at, or null.
        /// @param endEvent   The name of the event it ends at, or null.
        Row(final long start,
            final Long end,
            final String label,
            final String lane,
            final String startEvent,
            final String endEvent) {
            this(start, end, label, lane, startEvent, endEvent, 0, null, null);
        }

        /// A row with no events named.
        ///
        /// @param start When it starts, in epoch milliseconds.
        /// @param end   When it ends, or null for a marker.
        /// @param label What it is.
        /// @param lane  The lane it is in, or null.
        Row(final long start, final Long end, final String label, final String lane) {
            this(start, end, label, lane, null, null, 0, null, null);
        }
    }


    // --------------------------------------------------------------------------------


    /// How to draw and fold the rows.
    ///
    /// @param title        What the chart shows, or null; the time zone is named after it.
    /// @param zone         The time zone its times are shown in.
    /// @param byLane       True for a section per lane, false for one per day.
    /// @param top          The most labels kept (at most [#MAX_TOP]); the rest are "Other".
    /// @param minSeconds   Bars shorter than this, once merged, are left out.
    /// @param mergeSeconds A bar that follows one of its label in its lane, no other bar between, within this many
    ///                     seconds of its end is merged into it.
    /// @param rangeFrom    The start of the range of time the chart is of (a timeline's period), named after its
    ///                     title; null for its rows' first time.
    /// @param rangeTo      Its end; null for its rows' last time.
    record Options(String title,
                   ToolTimeZone zone,
                   boolean byLane,
                   int top,
                   long minSeconds,
                   long mergeSeconds,
                   Long rangeFrom,
                   Long rangeTo) {

        /// Of its rows' range of time.
        ///
        /// @param title        What the chart shows, or null.
        /// @param zone         The time zone its times are shown in.
        /// @param byLane       True for a section per lane, false for one per day.
        /// @param top          The most labels kept.
        /// @param minSeconds   Bars shorter than this, once merged, are left out.
        /// @param mergeSeconds Bars of a label this close are merged.
        Options(final String title,
                final ToolTimeZone zone,
                final boolean byLane,
                final int top,
                final long minSeconds,
                final long mergeSeconds) {
            this(title, zone, byLane, top, minSeconds, mergeSeconds, null, null);
        }
    }


    // --------------------------------------------------------------------------------


    /// A chart written.
    ///
    /// @param mermaid  The block's content (without its fences).
    /// @param folded   What was folded to keep it readable, a sentence each.
    /// @param bars     How many bars it has.
    /// @param markers  How many markers it has.
    /// @param sections How many sections it has.
    record Chart(String mermaid, List<String> folded, int bars, int markers, int sections) {

    }


    // --------------------------------------------------------------------------------


    // A bar or marker as it is drawn: its label (or Other) and section, its events' names (empty for none), its
    // level, id and parent (0 and nulls for none), what more is known of it (null for nothing), the events in
    // Stroom it starts and ends at (nulls for none), the series it is part of and what was done in it, as written
    // (empty for none), and its whole name where its label was cut (empty for none).
    private record Item(String label,
                        String section,
                        long start,
                        long end,
                        String startEvent,
                        String endEvent,
                        int level,
                        String id,
                        String parent,
                        boolean open,
                        MermaidGantt.About about,
                        String kind,
                        MermaidGantt.Ref startRef,
                        MermaidGantt.Ref endRef,
                        String series,
                        String action,
                        String fullName) {

        private boolean isMarker() {
            return end == start && !open;
        }

        private Item in(final String otherSection) {
            return new Item(label, otherSection, start, end, startEvent, endEvent, level, id, parent, open, about,
                    kind, startRef, endRef, series, action, fullName);
        }

        private Item endingAt(final long otherEnd, final String otherEndEvent, final MermaidGantt.Ref otherEndRef) {
            return new Item(label, section, start, otherEnd, startEvent, otherEndEvent, level, id, parent, open,
                    about, kind, startRef, otherEndRef, series, action, fullName);
        }

        private Item withoutAbout() {
            return new Item(label, section, start, end, startEvent, endEvent, level, id, parent, open, null, kind,
                    startRef, endRef, series, action, fullName);
        }
    }
}
