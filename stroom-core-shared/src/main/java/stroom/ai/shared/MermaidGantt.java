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

package stroom.ai.shared;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/// A Mermaid `gantt` chart of the subset Stroom AI writes (the `gantt_chart` tool) and its chat draws: a title, the
/// date format its tasks' times are written in, the format of its axis's ticks, and its sections, each with its
/// tasks. Read by [MermaidGanttParser], on the server and in the browser alike (GWT), so it holds no `java.time`.
///
/// A task's times are wall-clock times (as written, in whatever time zone the title names), held as milliseconds
/// since 1970-01-01 00:00 on that clock ([#wallClock]): what the chart draws, with no zone to convert from.
public final class MermaidGantt {

    private static final long MILLIS_PER_SECOND = 1_000L;
    private static final long MILLIS_PER_MINUTE = 60 * MILLIS_PER_SECOND;
    private static final long MILLIS_PER_HOUR = 60 * MILLIS_PER_MINUTE;
    /// The milliseconds in a day.
    public static final long MILLIS_PER_DAY = 24 * MILLIS_PER_HOUR;

    private final String title;
    private final String dateFormat;
    private final String axisFormat;
    private final List<Section> sections;
    private final String table;

    /// @param title      The chart's title, or null.
    /// @param dateFormat The format its tasks' times are written in.
    /// @param axisFormat The format of its axis's ticks (d3's), or null for Mermaid's default.
    /// @param sections   Its sections, in order.
    public MermaidGantt(final String title,
                        final String dateFormat,
                        final String axisFormat,
                        final List<Section> sections) {
        this(title, dateFormat, axisFormat, sections, null);
    }

    /// @param title      The chart's title, or null.
    /// @param dateFormat The format its tasks' times are written in.
    /// @param axisFormat The format of its axis's ticks (d3's), or null for Mermaid's default.
    /// @param sections   Its sections, in order.
    /// @param table      The chat workspace table it was drawn from (`%% table`), or null.
    public MermaidGantt(final String title,
                        final String dateFormat,
                        final String axisFormat,
                        final List<Section> sections,
                        final String table) {
        this.title = title;
        this.dateFormat = dateFormat;
        this.axisFormat = axisFormat;
        this.sections = Collections.unmodifiableList(new ArrayList<>(sections));
        this.table = table;
    }

    /// @return The chat workspace table it was drawn from (`%% table`), e.g.
    /// `/outputs/timelines/pat/levels.csv`, for the chat to list a bar's events from; or null.
    public String getTable() {
        return table;
    }

    /// @return The chart's title, or null.
    public String getTitle() {
        return title;
    }

    /// @return The format its tasks' times are written in (dayjs tokens, e.g. `YYYY-MM-DD HH:mm:ss`).
    public String getDateFormat() {
        return dateFormat;
    }

    /// @return The format of its axis's ticks (d3 tokens, e.g. `%H:%M`), or null for Mermaid's default.
    public String getAxisFormat() {
        return axisFormat;
    }

    /// @return Its sections, in order.
    public List<Section> getSections() {
        return sections;
    }

    /// @return Its deepest level of detail: 0 where no task has a level (it is drawn whole).
    public int maxLevel() {
        int max = 0;
        for (final Section section : sections) {
            for (final Task task : section.tasks()) {
                max = Math.max(max, task.level());
            }
        }
        return max;
    }

    /// @param level A level of detail, from 1.
    /// @return It drawn at that level: the tasks of that level or broader; a section left with none left out. A
    /// task of no level in a chart with levels is held to be of its deepest (an activity, never a theme: chat 197's
    /// answer had a span's line copied without its comments, 2026-11-28).
    public MermaidGantt atLevel(final int level) {
        final int deepest = maxLevel();
        final List<Section> kept = new ArrayList<>();
        for (final Section section : sections) {
            final List<Task> tasks = new ArrayList<>();
            for (final Task task : section.tasks()) {
                final int own = task.level() == 0
                        ? deepest
                        : task.level();
                if (own <= level) {
                    tasks.add(task);
                }
            }
            if (!tasks.isEmpty()) {
                kept.add(new Section(section.name(), tasks));
            }
        }
        return new MermaidGantt(title, dateFormat, axisFormat, kept, table);
    }

    /// @return How many tasks it has, in all its sections.
    public int taskCount() {
        int count = 0;
        for (final Section section : sections) {
            count += section.tasks().size();
        }
        return count;
    }

    /// @param year   The year.
    /// @param month  The month, 1 to 12.
    /// @param day    The day of the month, from 1.
    /// @param hour   The hour, 0 to 23.
    /// @param minute The minute, 0 to 59.
    /// @param second The second, 0 to 59.
    /// @param millis The millisecond, 0 to 999.
    /// @return The time as milliseconds since 1970-01-01 00:00 on the same clock.
    public static long wallClock(final int year,
                                 final int month,
                                 final int day,
                                 final int hour,
                                 final int minute,
                                 final int second,
                                 final int millis) {
        return daysFromCivil(year, month, day) * MILLIS_PER_DAY
               + hour * MILLIS_PER_HOUR
               + minute * MILLIS_PER_MINUTE
               + second * MILLIS_PER_SECOND
               + millis;
    }

    /// @param offset An offset from UTC as a `%% offset` comment holds one ([MermaidGanttParser#isOffset]), e.g.
    ///               `+11:00` or `-05:30`.
    /// @return It in milliseconds, e.g. 39,600,000 for `+11:00`.
    public static long offsetMillis(final String offset) {
        final int hours = Integer.parseInt(offset.substring(1, 3));
        final int minutes = Integer.parseInt(offset.substring(4, 6));
        final long millis = (hours * 60L + minutes) * MILLIS_PER_MINUTE;
        return offset.charAt(0) == '-'
                ? -millis
                : millis;
    }

    /// @param wallClock A time as [#wallClock] gives it.
    /// @return Its fields: year, month (1 to 12), day, hour, minute, second, millisecond, and day of the week
    /// (0 Sunday to 6 Saturday).
    public static int[] fieldsOf(final long wallClock) {
        final long days = floorDiv(wallClock, MILLIS_PER_DAY);
        final long ofDay = wallClock - days * MILLIS_PER_DAY;
        final int[] date = civilFromDays(days);
        return new int[]{
                date[0],
                date[1],
                date[2],
                (int) (ofDay / MILLIS_PER_HOUR),
                (int) (ofDay % MILLIS_PER_HOUR / MILLIS_PER_MINUTE),
                (int) (ofDay % MILLIS_PER_MINUTE / MILLIS_PER_SECOND),
                (int) (ofDay % MILLIS_PER_SECOND),
                (int) floorMod(days + 4, 7)};
    }

    /// @param year  The year.
    /// @param month The month, 1 to 12.
    /// @return How many days the month has.
    public static int daysInMonth(final int year, final int month) {
        if (month == 2) {
            final boolean leap = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0;
            return leap
                    ? 29
                    : 28;
        }
        return month == 4 || month == 6 || month == 9 || month == 11
                ? 30
                : 31;
    }

    /// @param name A task's name, or null.
    /// @return Where the count of events it ends in starts, ` (1 event)` or ` (N events)` (as a timeline's span is
    /// labelled, e.g. `Download Finance portal (5 events)`), its index at the space before it; -1 where it ends in
    /// none, or is nothing but one.
    public static int countSuffixStart(final String name) {
        if (name == null) {
            return -1;
        }
        final String suffix = name.endsWith(" events)")
                ? " events)"
                : name.endsWith(" event)")
                        ? " event)"
                        : null;
        if (suffix == null) {
            return -1;
        }
        final int digitsEnd = name.length() - suffix.length();
        int digitsStart = digitsEnd;
        // ASCII digits, as the server writes the count: GWT's Character.isDigit knows only those, the JVM's more.
        while (digitsStart > 0 && name.charAt(digitsStart - 1) >= '0' && name.charAt(digitsStart - 1) <= '9') {
            digitsStart--;
        }
        final int open = digitsStart - 1;
        if (digitsStart == digitsEnd || open < 1 || name.charAt(open) != '(' || name.charAt(open - 1) != ' '
            || open - 1 == 0) {
            return -1;
        }
        return open - 1;
    }

    /// @param name A task's name, or null.
    /// @return Its series, what it is coloured by and kept as one label by: its name without the count of events it
    /// ends in ([#countSuffixStart]), so `Network example.com (2 events)` and `Network example.com (4 events)` are
    /// one; the name itself where it ends in none; null for null.
    public static String withoutCount(final String name) {
        final int at = countSuffixStart(name);
        return at < 0
                ? name
                : name.substring(0, at);
    }

    // Days since 1970-01-01 of a date in the proleptic Gregorian calendar (Howard Hinnant's days_from_civil).
    private static long daysFromCivil(final int year, final int month, final int day) {
        final long y = month <= 2
                ? year - 1
                : year;
        final long era = floorDiv(y, 400);
        final long yearOfEra = y - era * 400;
        final long dayOfYear = (153L * (month + (month > 2
                ? -3
                : 9)) + 2) / 5 + day - 1;
        final long dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear;
        return era * 146_097 + dayOfEra - 719_468;
    }

    // The year, month and day of a count of days since 1970-01-01 (Howard Hinnant's civil_from_days).
    private static int[] civilFromDays(final long days) {
        final long z = days + 719_468;
        final long era = floorDiv(z, 146_097);
        final long dayOfEra = z - era * 146_097;
        final long yearOfEra = (dayOfEra - dayOfEra / 1_460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365;
        final long dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100);
        final long mp = (5 * dayOfYear + 2) / 153;
        final int day = (int) (dayOfYear - (153 * mp + 2) / 5 + 1);
        final int month = (int) (mp < 10
                ? mp + 3
                : mp - 9);
        final int year = (int) (yearOfEra + era * 400 + (month <= 2
                ? 1
                : 0));
        return new int[]{year, month, day};
    }

    // As Math.floorDiv, written out so the browser's build needs no emulation of it.
    private static long floorDiv(final long a, final long b) {
        final long quotient = a / b;
        return (a % b != 0 && ((a < 0) != (b < 0)))
                ? quotient - 1
                : quotient;
    }

    private static long floorMod(final long a, final long b) {
        return a - floorDiv(a, b) * b;
    }


    // --------------------------------------------------------------------------------


    /// A section of the chart: a lane of tasks, e.g. a host or a day.
    ///
    /// @param name  Its name, or empty for the tasks before the first section.
    /// @param tasks Its tasks, in order.
    public record Section(String name, List<Task> tasks) {

        /// @param name  Its name, or empty for the tasks before the first section.
        /// @param tasks Its tasks, in order.
        public Section {
            tasks = Collections.unmodifiableList(new ArrayList<>(tasks));
        }
    }


    // --------------------------------------------------------------------------------


    /// A task: a bar from its start to its end, or a marker at its start if it is a milestone or has no length.
    ///
    /// @param name       What it is called.
    /// @param id         Its id, or null.
    /// @param tags       Its tags (`done`, `active`, `crit`, `milestone`), in the order given.
    /// @param start      When it starts, as [MermaidGantt#wallClock] gives it.
    /// @param end        When it ends, the same way, not before its start ([#length]): across a change of clocks its
    ///                   wall-clock time may read before its start's where its offsets put it after.
    /// @param startEvent The name of the event it starts at (e.g. `Logon-User`), or null.
    /// @param endEvent   The name of the event it ends at (e.g. `Logoff-User`), or null.
    /// @param level      Its level of detail, from 1 (the broadest), or 0 for none: a chart with levels is drawn at
    ///                   one level at a time, its tasks of that level and broader.
    /// @param parent     The id of the task one level broader it belongs to, or null.
    /// @param about      What more is known of it (`%% about`): what it is or how it was made, how many events it
    ///                   holds, and what its start and end events were of; null for nothing.
    /// @param kind       What kind of span it is (`%% level`'s third part, e.g. `task` or `focus session`), for
    ///                   the chat to colour it by, or null.
    /// @param startRef   The event it starts at in Stroom (`%% refs`), for the chat to open, or null.
    /// @param endRef     The event it ends at in Stroom, or null; none for a marker.
    /// @param series     The series it is part of (`%% series`, e.g. the theme a day's piece of it is of), which it
    ///                   is coloured by in place of its name, so the pieces of one theme share a colour; or null.
    /// @param action     What was done in it (`%% action`, e.g. `View`): a marker's event's action, a span's
    ///                   events' commonest, for the chat to colour it by; or null.
    /// @param fullName   Its whole name where [#name] was cut short to fit (`%% name`), for the chat's pinned
    ///                   tooltip and its copy button; or null where its name is whole.
    /// @param startOffset Its start's offset from UTC (`%% offset`, e.g. `+11:00`), where the chart's zone has more
    ///                    than one over the chart, so its wall-clock time alone doesn't say which; or null.
    /// @param endOffset   Its end's offset from UTC, the same way, or null.
    public record Task(String name, String id, List<String> tags, long start, long end, String startEvent,
                       String endEvent, int level, String parent, About about, String kind, Ref startRef,
                       Ref endRef, String series, String action, String fullName, String startOffset,
                       String endOffset) {

        /// The tag that makes a task a marker.
        public static final String MILESTONE = "milestone";

        /// @param name       What it is called.
        /// @param id         Its id, or null.
        /// @param tags       Its tags, in the order given.
        /// @param start      When it starts.
        /// @param end        When it ends, not before its start by [#length].
        /// @param startEvent The name of the event it starts at, or null (empty is held as null).
        /// @param endEvent   The name of the event it ends at, or null (empty is held as null).
        /// @param level      Its level of detail, or 0 for none.
        /// @param parent     The id of its parent task, or null (empty is held as null).
        /// @param about      What more is known of it, or null (one that says nothing is held as null).
        /// @param kind       What kind of span it is, or null (empty is held as null).
        /// @param startRef   The event it starts at in Stroom, or null.
        /// @param endRef     The event it ends at in Stroom, or null.
        /// @param series     The series it is part of, or null (empty is held as null).
        /// @param action     What was done in it, or null (empty is held as null).
        /// @param fullName   Its whole name where its name was cut, or null (empty is held as null).
        /// @param startOffset Its start's offset from UTC, e.g. `+11:00`, or null (empty is held as null).
        /// @param endOffset   Its end's offset from UTC, or null (empty is held as null).
        public Task {
            tags = Collections.unmodifiableList(new ArrayList<>(tags));
            startEvent = startEvent == null || startEvent.isEmpty()
                    ? null
                    : startEvent;
            endEvent = endEvent == null || endEvent.isEmpty()
                    ? null
                    : endEvent;
            parent = parent == null || parent.isEmpty()
                    ? null
                    : parent;
            about = about == null || about.isEmpty()
                    ? null
                    : about;
            kind = kind == null || kind.isEmpty()
                    ? null
                    : kind;
            series = series == null || series.isEmpty()
                    ? null
                    : series;
            action = action == null || action.isEmpty()
                    ? null
                    : action;
            fullName = fullName == null || fullName.isEmpty()
                    ? null
                    : fullName;
            startOffset = startOffset == null || startOffset.isEmpty()
                    ? null
                    : startOffset;
            endOffset = endOffset == null || endOffset.isEmpty()
                    ? null
                    : endOffset;
        }

        /// A task with no offsets of its own: its chart's zone has one offset over it, or the chart is older.
        ///
        /// @param name       What it is called.
        /// @param id         Its id, or null.
        /// @param tags       Its tags, in the order given.
        /// @param start      When it starts.
        /// @param end        When it ends, not before its start.
        /// @param startEvent The name of the event it starts at, or null.
        /// @param endEvent   The name of the event it ends at, or null.
        /// @param level      Its level of detail, or 0 for none.
        /// @param parent     The id of its parent task, or null.
        /// @param about      What more is known of it, or null.
        /// @param kind       What kind of span it is, or null.
        /// @param startRef   The event it starts at in Stroom, or null.
        /// @param endRef     The event it ends at in Stroom, or null.
        /// @param series     The series it is part of, or null.
        /// @param action     What was done in it, or null.
        /// @param fullName   Its whole name where its name was cut, or null.
        public Task(final String name,
                    final String id,
                    final List<String> tags,
                    final long start,
                    final long end,
                    final String startEvent,
                    final String endEvent,
                    final int level,
                    final String parent,
                    final About about,
                    final String kind,
                    final Ref startRef,
                    final Ref endRef,
                    final String series,
                    final String action,
                    final String fullName) {
            this(name, id, tags, start, end, startEvent, endEvent, level, parent, about, kind, startRef, endRef,
                    series, action, fullName, null, null);
        }

        /// A task of no series and no action.
        ///
        /// @param name       What it is called.
        /// @param id         Its id, or null.
        /// @param tags       Its tags, in the order given.
        /// @param start      When it starts.
        /// @param end        When it ends, not before its start.
        /// @param startEvent The name of the event it starts at, or null.
        /// @param endEvent   The name of the event it ends at, or null.
        /// @param level      Its level of detail, or 0 for none.
        /// @param parent     The id of its parent task, or null.
        /// @param about      What more is known of it, or null.
        /// @param kind       What kind of span it is, or null.
        /// @param startRef   The event it starts at in Stroom, or null.
        /// @param endRef     The event it ends at in Stroom, or null.
        public Task(final String name,
                    final String id,
                    final List<String> tags,
                    final long start,
                    final long end,
                    final String startEvent,
                    final String endEvent,
                    final int level,
                    final String parent,
                    final About about,
                    final String kind,
                    final Ref startRef,
                    final Ref endRef) {
            this(name, id, tags, start, end, startEvent, endEvent, level, parent, about, kind, startRef, endRef, null,
                    null, null);
        }

        /// A task with no events in Stroom to open.
        ///
        /// @param name       What it is called.
        /// @param id         Its id, or null.
        /// @param tags       Its tags, in the order given.
        /// @param start      When it starts.
        /// @param end        When it ends, not before its start.
        /// @param startEvent The name of the event it starts at, or null.
        /// @param endEvent   The name of the event it ends at, or null.
        /// @param level      Its level of detail, or 0 for none.
        /// @param parent     The id of its parent task, or null.
        /// @param about      What more is known of it, or null.
        /// @param kind       What kind of span it is, or null.
        public Task(final String name,
                    final String id,
                    final List<String> tags,
                    final long start,
                    final long end,
                    final String startEvent,
                    final String endEvent,
                    final int level,
                    final String parent,
                    final About about,
                    final String kind) {
            this(name, id, tags, start, end, startEvent, endEvent, level, parent, about, kind, null, null);
        }

        /// A task of no kind.
        ///
        /// @param name       What it is called.
        /// @param id         Its id, or null.
        /// @param tags       Its tags, in the order given.
        /// @param start      When it starts.
        /// @param end        When it ends, not before its start.
        /// @param startEvent The name of the event it starts at, or null.
        /// @param endEvent   The name of the event it ends at, or null.
        /// @param level      Its level of detail, or 0 for none.
        /// @param parent     The id of its parent task, or null.
        /// @param about      What more is known of it, or null.
        public Task(final String name,
                    final String id,
                    final List<String> tags,
                    final long start,
                    final long end,
                    final String startEvent,
                    final String endEvent,
                    final int level,
                    final String parent,
                    final About about) {
            this(name, id, tags, start, end, startEvent, endEvent, level, parent, about, null, null, null);
        }

        /// A task with no level.
        ///
        /// @param name       What it is called.
        /// @param id         Its id, or null.
        /// @param tags       Its tags, in the order given.
        /// @param start      When it starts.
        /// @param end        When it ends, not before its start.
        /// @param startEvent The name of the event it starts at, or null.
        /// @param endEvent   The name of the event it ends at, or null.
        public Task(final String name,
                    final String id,
                    final List<String> tags,
                    final long start,
                    final long end,
                    final String startEvent,
                    final String endEvent) {
            this(name, id, tags, start, end, startEvent, endEvent, 0, null, null, null, null, null);
        }

        /// A task with no events named.
        ///
        /// @param name  What it is called.
        /// @param id    Its id, or null.
        /// @param tags  Its tags, in the order given.
        /// @param start When it starts.
        /// @param end   When it ends, not before its start.
        public Task(final String name, final String id, final List<String> tags, final long start, final long end) {
            this(name, id, tags, start, end, null, null, 0, null, null, null, null, null);
        }

        /// @return True if it is drawn as a marker at its start: a milestone, or a task with no length
        /// ([#length]).
        public boolean isMarker() {
            return tags.contains(MILESTONE) || length() == 0;
        }

        /// @return How long it lasts, in milliseconds: from its start to its end by UTC where it carries both their
        /// offsets (`%% offset`), so across a change of clocks a bar whose end reads earlier on the clock than its
        /// start (02:45 +11:00 to 02:30 +10:00) is 45 minutes long, and one whose times read the same an hour;
        /// else as its wall-clock times read. Negative only for a task that ends before it starts, which
        /// [MermaidGanttParser] refuses.
        public long length() {
            if (startOffset == null || endOffset == null) {
                return end - start;
            }
            return (end - offsetMillis(endOffset)) - (start - offsetMillis(startOffset));
        }

        /// @return Where its end is drawn on the chart's clock: its start and its [#length] (by UTC across a change
        /// of clocks, decided by the user 2026-11-30), so a bar is drawn for as long as it lasted; its [#end] where
        /// it carries no offsets.
        public long drawnEnd() {
            return start + length();
        }

        /// @param otherStartEvent The name of the event it starts at, or null.
        /// @param otherEndEvent   The name of the event it ends at, or null.
        /// @return It with those events.
        public Task withEvents(final String otherStartEvent, final String otherEndEvent) {
            return new Task(name, id, tags, start, end, otherStartEvent, otherEndEvent, level, parent, about, kind,
                    startRef, endRef, series, action, fullName, startOffset, endOffset);
        }

        /// @param otherLevel  Its level of detail, from 1.
        /// @param otherParent The id of its parent task, or null.
        /// @return It at that level.
        public Task withLevel(final int otherLevel, final String otherParent) {
            return new Task(name, id, tags, start, end, startEvent, endEvent, otherLevel, otherParent, about, kind,
                    startRef, endRef, series, action, fullName, startOffset, endOffset);
        }

        /// @param otherKind What kind of span it is, or null.
        /// @return It of that kind.
        public Task withKind(final String otherKind) {
            return new Task(name, id, tags, start, end, startEvent, endEvent, level, parent, about, otherKind,
                    startRef, endRef, series, action, fullName, startOffset, endOffset);
        }

        /// @param otherAbout What more is known of it, or null.
        /// @return It with that.
        public Task withAbout(final About otherAbout) {
            return new Task(name, id, tags, start, end, startEvent, endEvent, level, parent, otherAbout, kind,
                    startRef, endRef, series, action, fullName, startOffset, endOffset);
        }

        /// @param otherStartRef The event it starts at in Stroom, or null.
        /// @param otherEndRef   The event it ends at in Stroom, or null.
        /// @return It with those events to open.
        public Task withRefs(final Ref otherStartRef, final Ref otherEndRef) {
            return new Task(name, id, tags, start, end, startEvent, endEvent, level, parent, about, kind,
                    otherStartRef, otherEndRef, series, action, fullName, startOffset, endOffset);
        }

        /// @param otherSeries The series it is part of, or null.
        /// @return It in that series.
        public Task withSeries(final String otherSeries) {
            return new Task(name, id, tags, start, end, startEvent, endEvent, level, parent, about, kind, startRef,
                    endRef, otherSeries, action, fullName, startOffset, endOffset);
        }

        /// @param otherAction What was done in it, or null.
        /// @return It with that action.
        public Task withAction(final String otherAction) {
            return new Task(name, id, tags, start, end, startEvent, endEvent, level, parent, about, kind, startRef,
                    endRef, series, otherAction, fullName, startOffset, endOffset);
        }

        /// @param otherFullName Its whole name where its name was cut, or null.
        /// @return It with that whole name.
        public Task withFullName(final String otherFullName) {
            return new Task(name, id, tags, start, end, startEvent, endEvent, level, parent, about, kind, startRef,
                    endRef, series, action, otherFullName, startOffset, endOffset);
        }

        /// @param otherStartOffset Its start's offset from UTC, e.g. `+11:00`, or null.
        /// @param otherEndOffset   Its end's offset from UTC, or null.
        /// @return It with those offsets.
        public Task withOffsets(final String otherStartOffset, final String otherEndOffset) {
            return new Task(name, id, tags, start, end, startEvent, endEvent, level, parent, about, kind, startRef,
                    endRef, series, action, fullName, otherStartOffset, otherEndOffset);
        }

        /// @param start True for its start (a marker's time), false for its end.
        /// @return That time's offset from UTC as the chart carries it (`%% offset`, e.g. `+11:00`), or null where
        /// it carries none.
        public String offsetOf(final boolean start) {
            return start
                    ? startOffset
                    : endOffset;
        }

        /// @return Its whole name: [#fullName] where its name was cut, else [#name].
        public String wholeName() {
            return fullName == null
                    ? name
                    : fullName;
        }

        /// @param start True for the event it starts at (a marker's own), false for the one it ends at.
        /// @return That event in Stroom, or null if it has none to open (a marker has no end).
        public Ref refOf(final boolean start) {
            return start
                    ? startRef
                    : isMarker()
                            ? null
                            : endRef;
        }
    }


    // --------------------------------------------------------------------------------


    /// What more is known of a task than its name and times (a `%% about` comment), for the chat to show when it is
    /// pointed at.
    ///
    /// @param text          What it is, or how it was made (e.g. `the same domain: search.example`), or null.
    /// @param events        How many events it holds, or -1 if not known.
    /// @param startDetail   What the event it starts at was of (its object or title), or null.
    /// @param endDetail     What the event it ends at was of, or null.
    /// @param activeSeconds How much of its time was active (e.g. a theme's spans' time, from its first to its
    ///                      last), in seconds, or -1 if not known.
    /// @param during        How many events fell during it, for a span of a state from its start event to its end
    ///                      (a period, e.g. a remote session), which holds those two but lists every event in its
    ///                      time; -1 for none or not known.
    public record About(String text,
                        int events,
                        String startDetail,
                        String endDetail,
                        long activeSeconds,
                        int during) {

        /// Holds empty texts as null.
        ///
        /// @param text          What it is, or how it was made, or null.
        /// @param events        How many events it holds, or -1 if not known.
        /// @param startDetail   What the event it starts at was of, or null.
        /// @param endDetail     What the event it ends at was of, or null.
        /// @param activeSeconds How much of its time was active, in seconds, or -1 if not known.
        /// @param during        How many events fell during it, or -1 for none or not known.
        public About {
            text = text == null || text.isEmpty()
                    ? null
                    : text;
            startDetail = startDetail == null || startDetail.isEmpty()
                    ? null
                    : startDetail;
            endDetail = endDetail == null || endDetail.isEmpty()
                    ? null
                    : endDetail;
            events = Math.max(-1, events);
            activeSeconds = Math.max(-1, activeSeconds);
            during = Math.max(-1, during);
        }

        /// What more is known of a task, no count of events during it.
        ///
        /// @param text          What it is, or how it was made, or null.
        /// @param events        How many events it holds, or -1 if not known.
        /// @param startDetail   What the event it starts at was of, or null.
        /// @param endDetail     What the event it ends at was of, or null.
        /// @param activeSeconds How much of its time was active, in seconds, or -1 if not known.
        public About(final String text,
                     final int events,
                     final String startDetail,
                     final String endDetail,
                     final long activeSeconds) {
            this(text, events, startDetail, endDetail, activeSeconds, -1);
        }

        /// What more is known of a task, its active time not known.
        ///
        /// @param text        What it is, or how it was made, or null.
        /// @param events      How many events it holds, or -1 if not known.
        /// @param startDetail What the event it starts at was of, or null.
        /// @param endDetail   What the event it ends at was of, or null.
        public About(final String text, final int events, final String startDetail, final String endDetail) {
            this(text, events, startDetail, endDetail, -1);
        }

        /// @return True if it says nothing.
        public boolean isEmpty() {
            return text == null && events < 0 && startDetail == null && endDetail == null && activeSeconds < 0
                   && during < 0;
        }
    }


    // --------------------------------------------------------------------------------


    /// An event in Stroom: its stream's id and its event id (its record's number in the stream, from 1), as a
    /// `StreamId:EventId` text in a `%% refs` comment, e.g. `1234:5`. The chat opens it in Stroom's data viewer.
    ///
    /// @param streamId Its stream's id, from 1.
    /// @param eventId  Its event id in the stream, from 1.
    public record Ref(long streamId, long eventId) {

        /// The most digits either id may have.
        public static final int MAX_DIGITS = 18;

        /// @param text A `StreamId:EventId` text, or null.
        /// @return The event it names, or null if it isn't one: two numbers of digits only, each from 1 and of at
        /// most [#MAX_DIGITS] digits, a `:` between them.
        public static Ref parse(final String text) {
            if (text == null) {
                return null;
            }
            final String trimmed = text.trim();
            final int colon = trimmed.indexOf(':');
            if (colon < 0) {
                return null;
            }
            final long streamId = number(trimmed.substring(0, colon));
            final long eventId = number(trimmed.substring(colon + 1));
            return streamId > 0 && eventId > 0
                    ? new Ref(streamId, eventId)
                    : null;
        }

        /// @return It as a `%% refs` comment holds it: `StreamId:EventId`.
        public String text() {
            return streamId + ":" + eventId;
        }

        // A number of digits only, or -1 if it isn't one.
        private static long number(final String text) {
            if (text.isEmpty() || text.length() > MAX_DIGITS) {
                return -1;
            }
            long value = 0;
            for (int i = 0; i < text.length(); i++) {
                final char c = text.charAt(i);
                if (c < '0' || c > '9') {
                    return -1;
                }
                value = value * 10 + (c - '0');
            }
            return value;
        }
    }
}
