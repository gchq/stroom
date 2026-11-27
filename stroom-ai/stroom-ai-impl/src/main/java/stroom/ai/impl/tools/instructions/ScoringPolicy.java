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

package stroom.ai.impl.tools.instructions;

import stroom.util.shared.NullSafe;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A skill's `## Scoring` section (decided by the user 2026-11-27): what `compare_activity` scores and how it ranks,
/// for one person and for the population screen. The methodology (robust z-scores, change points, drifts, rhythm)
/// and the guards (leave, data gaps, quiet runs, source-wide and population-wide change, coverage, excluded patterns
/// watched) stay in code: a skill chooses only what is scored and how it ranks, and can never turn a guard off. Each
/// line is one of:
///
/// - `- features: volume, novelty, rhythm`: the feature groups scored (default all, [#FEATURES]);
/// - `- weight <feature>: <n>`: a group's weight in ranking (default 1);
/// - `- threshold: <z>`: the finding threshold (default [#DEFAULT_THRESHOLD], at least [#MIN_THRESHOLD]);
/// - `- window: <n> days against <m>`: the window, the last n days of m (the window and its baseline together);
/// - `- extra: <field>:<value>, ...`: extra daily features (the events a day holding the value), scored as volume;
/// - `- working hours: <days> <from>-<to>`, e.g. `Mon-Fri 08:00-18:00` (several lines for several days' hours): a
///   daily feature, the person's events outside them in the call's zone, scored as rhythm ([#hours]);
/// - `- exception: <from>..<to>: <reason>`: approved exceptions, as the call's;
/// - `- rank: top <n> features` or `- rank: any over <z>`: the ranking rule (default the top
///   [#DEFAULT_TOP] different features);
/// - `- peers: <field>`: the indexed field of each person's peer group.
public final class ScoringPolicy {

    /// The section's heading, as a skill's sections are keyed (lower case).
    public static final String SECTION = "scoring";
    /// The finding threshold by default (the code's, `ActivityScoring.Z_THRESHOLD`; a test holds them together).
    public static final double DEFAULT_THRESHOLD = 3.5;
    /// The lowest finding threshold a skill may set: below it, chance departures would read as indicators.
    public static final double MIN_THRESHOLD = 2.5;
    /// The different features a person's rank sums by default (the code's, `PopulationScreen.RANKED_FINDINGS`).
    public static final int DEFAULT_TOP = 3;
    /// The most different features a rank may sum.
    public static final int MAX_TOP = 10;
    /// The largest weight a feature group may have.
    public static final double MAX_WEIGHT = 10;
    /// The most extra features a skill may add.
    public static final int MAX_EXTRAS = 10;
    /// The longest period a window and its baseline may span, in days (as the call's).
    public static final int MAX_DAYS = 3 * 366;

    public static final String VOLUME = "volume";
    public static final String RHYTHM = "rhythm";
    public static final String BREADTH = "breadth";
    public static final String NOVELTY = "novelty";
    public static final String PEERS = "peers";
    public static final String PERIODS = "periods";
    public static final String LOCATION = "location";
    public static final String ACCESS = "access";
    public static final String TARGETS = "targets";
    /// The feature groups a skill may choose, in order.
    public static final List<String> FEATURES = List.of(VOLUME, RHYTHM, BREADTH, NOVELTY, PEERS, PERIODS, LOCATION,
            ACCESS, TARGETS);
    /// The guards, as a line naming one would: always applied, never a skill's to turn off.
    public static final List<String> GUARDS = List.of("leave", "data gaps", "quiet runs", "source-wide change",
            "population-wide change", "coverage", "exclusions watched");

    static final String FEATURES_KEY = "features";
    static final String WEIGHT_KEY = "weight";
    static final String THRESHOLD_KEY = "threshold";
    static final String WINDOW_KEY = "window";
    static final String EXTRA_KEY = "extra";
    static final String WORKING_HOURS_KEY = "working hours";
    static final String EXCEPTION_KEY = "exception";
    static final String RANK_KEY = "rank";
    static final String PEERS_KEY = "peers";
    private static final List<String> KEYS = List.of(FEATURES_KEY, WEIGHT_KEY + " <feature>", THRESHOLD_KEY,
            WINDOW_KEY, EXTRA_KEY, WORKING_HOURS_KEY, EXCEPTION_KEY, RANK_KEY, PEERS_KEY);
    // The words a line turning a guard off would use, as its key or one of its features.
    private static final Set<String> GUARD_WORDS = Set.of("guard", "guards", "leave", "gap", "gaps", "data gaps",
            "quiet", "quiet run", "quiet runs", "source-wide", "source wide", "source-wide change", "population-wide",
            "population wide", "population-wide change", "coverage", "exclusion", "exclusions", "excluded",
            "exclusions watched", "shared", "orphan", "accounts");

    private static final Pattern WEIGHT = Pattern.compile("^weight\\s+(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern WINDOW = Pattern.compile("^(\\d+)\\s*days?\\s+against\\s+(\\d+)(?:\\s*days?)?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TOP = Pattern.compile("^top\\s+(\\d+)(?:\\s+(?:different\\s+)?features?)?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ANY_OVER = Pattern.compile("^any\\s+over\\s+(\\d+(?:\\.\\d+)?)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EXCEPTION = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2})\\s*\\.\\.\\s*"
                                                             + "(\\d{4}-\\d{2}-\\d{2})\\s*:\\s*(\\S.*)$");
    private static final Pattern HOURS = Pattern.compile("^(.+?)\\s+(\\d{1,2}:\\d{2})\\s*-\\s*(\\d{1,2}:\\d{2})$");
    private static final List<String> DAYS = List.of("mon", "tue", "wed", "thu", "fri", "sat", "sun");

    /// No skill's policy: every default.
    public static final ScoringPolicy DEFAULT = new ScoringPolicy(null, List.of(), Map.of(), null, null,
            List.of(), List.of(), List.of(), null, null, List.of());

    private final String from;
    private final List<String> features;
    private final Map<String, Double> weights;
    private final Double threshold;
    private final Window window;
    private final List<Extra> extras;
    private final List<String> workingHours;
    private final List<WorkingHours> hours;
    private final List<String> exceptions;
    private final Rank rank;
    private final String peers;
    private final List<String> problems;

    private ScoringPolicy(final String from,
                          final List<String> features,
                          final Map<String, Double> weights,
                          final Double threshold,
                          final Window window,
                          final List<Extra> extras,
                          final List<String> workingHours,
                          final List<String> exceptions,
                          final Rank rank,
                          final String peers,
                          final List<String> problems) {
        this.from = from;
        this.features = List.copyOf(features);
        this.weights = Map.copyOf(weights);
        this.threshold = threshold;
        this.window = window;
        this.extras = List.copyOf(extras);
        this.workingHours = List.copyOf(workingHours);
        this.hours = this.workingHours.stream().map(WorkingHours::parse).filter(Objects::nonNull).toList();
        this.exceptions = List.copyOf(exceptions);
        this.rank = rank;
        this.peers = peers;
        this.problems = List.copyOf(problems);
    }

    /// Reads a skill's `## Scoring` section; a line the tools can't read, or one that would turn a guard off, is
    /// left out, with why ([#problems]).
    ///
    /// @param lines The section's lines, below its heading; null or blank for none.
    /// @param from  Where it is written, as a result names it (e.g. "the skill 'Leaver review'").
    /// @return The policy.
    public static ScoringPolicy parse(final String lines, final String from) {
        final Builder builder = new Builder();
        for (final String line : NullSafe.string(lines).split("\\R")) {
            if (isBullet(line)) {
                NullSafe.consume(builder.read(line.strip()), why -> builder.problems.add(why));
            }
        }
        return new ScoringPolicy(from, builder.features, builder.weights, builder.threshold, builder.window,
                builder.extras, builder.workingHours, builder.exceptions, builder.rank, builder.peers,
                builder.problems);
    }

    /// @param lines A section's lines, below its heading.
    /// @return Each line the tools leave out, with why and how to write it.
    public static List<String> unread(final String lines) {
        return parse(lines, null).problems();
    }

    /// @return Where the policy is written, or null for the default.
    public String from() {
        return from;
    }

    /// @return True if no line sets anything: every default applies.
    public boolean isDefault() {
        return features.isEmpty() && weights.isEmpty() && threshold == null && window == null && extras.isEmpty()
               && workingHours.isEmpty() && exceptions.isEmpty() && rank == null && peers == null;
    }

    /// @return The feature groups scored, of [#FEATURES]; empty for all.
    public List<String> features() {
        return features;
    }

    /// @param group A feature group, of [#FEATURES].
    /// @return True if it is scored.
    public boolean scores(final String group) {
        return features.isEmpty() || features.contains(group);
    }

    /// @param group A feature group, of [#FEATURES].
    /// @return Its weight in ranking (1 unless a line sets it).
    public double weight(final String group) {
        return weights.getOrDefault(group, 1.0);
    }

    /// @return Each feature group's weight a line sets.
    public Map<String, Double> weights() {
        return weights;
    }

    /// @return The finding threshold: the line's, else [#DEFAULT_THRESHOLD].
    public double threshold() {
        return threshold == null
                ? DEFAULT_THRESHOLD
                : threshold;
    }

    /// @return The window a line sets, or null for the call's default.
    public Window window() {
        return window;
    }

    /// @return The extra daily features, each a field and a value.
    public List<Extra> extras() {
        return extras;
    }

    /// @return The working hours lines as written.
    public List<String> workingHours() {
        return workingHours;
    }

    /// @return The working hours lines read, each its days and times; empty for none.
    public List<WorkingHours> hours() {
        return hours;
    }

    /// @param time A time, in the person's zone.
    /// @return True if it falls within any of the working hours lines (always false without any).
    public boolean working(final ZonedDateTime time) {
        return working(time.getDayOfWeek(), time.toLocalTime());
    }

    /// @param day  A day of the week.
    /// @param time A time of day on it.
    /// @return True if it falls within any of the working hours lines for the day (always false without any).
    public boolean working(final DayOfWeek day, final LocalTime time) {
        return hours.stream().anyMatch(line -> line.contains(day, time));
    }

    /// @return The working hours lines' times not on the hour (e.g. 08:30), each once, in order: the hours they fall
    /// in are counted to the minute; empty where every time is on the hour.
    public List<LocalTime> offTheHour() {
        return hours.stream()
                .flatMap(line -> line.offTheHour().stream())
                .distinct()
                .sorted()
                .toList();
    }

    /// @return The approved exceptions, each `yyyy-MM-dd..yyyy-MM-dd: reason`, as the call's are written.
    public List<String> exceptions() {
        return exceptions;
    }

    /// @return The ranking rule a line sets, or null for the top [#DEFAULT_TOP] different features.
    public Rank rank() {
        return rank;
    }

    /// @return The peer group's field a line sets, or null.
    public String peers() {
        return peers;
    }

    /// @return Each line left out, with why.
    public List<String> problems() {
        return problems;
    }

    /// How the policy differs from the default, in words, each a part, e.g. `threshold 4.5, not 3.5`.
    ///
    /// @param windowDays The window's days by default where the policy is applied.
    /// @param totalDays  The window's and baseline's days together by default there.
    /// @return The parts; empty where it is the default.
    public List<String> differences(final int windowDays, final int totalDays) {
        final List<String> out = new ArrayList<>();
        if (threshold != null && threshold != DEFAULT_THRESHOLD) {
            out.add("threshold " + number(threshold) + ", not " + number(DEFAULT_THRESHOLD));
        }
        if (!features.isEmpty()) {
            final List<String> left = FEATURES.stream().filter(group -> !features.contains(group)).toList();
            if (!left.isEmpty()) {
                out.add(String.join(", ", left) + " not scored");
            }
        }
        weights.forEach((group, weight) -> out.add("weight " + group + " " + number(weight) + ", not 1"));
        if (window != null && (window.days() != windowDays || window.total() != totalDays)) {
            out.add("window the last " + window.days() + " days of " + window.total() + ", not " + windowDays
                    + " of " + totalDays);
        }
        if (!extras.isEmpty()) {
            out.add("extra " + String.join(", ", extras.stream().map(Extra::text).toList()) + " scored as volume");
        }
        if (!workingHours.isEmpty()) {
            final List<String> minutes = offTheHour().stream().map(LocalTime::toString).toList();
            out.add("events outside working hours " + String.join("; ", workingHours) + " scored as rhythm"
                    + (minutes.isEmpty()
                    ? ""
                    : ", the hours of " + String.join(", ", minutes) + " counted to the minute"));
        }
        if (!exceptions.isEmpty()) {
            out.add(exceptions.size() + " exception(s) not scored");
        }
        if (rank != null && !(rank.top() == DEFAULT_TOP && rank.over() == null)) {
            out.add("rank " + rank.text() + ", not the top " + DEFAULT_TOP + " different features");
        }
        if (peers != null) {
            out.add("peers by " + peers);
        }
        return out;
    }

    private static boolean isBullet(final String line) {
        return line.stripLeading().startsWith("- ") || line.stripLeading().startsWith("* ");
    }

    private static String number(final double value) {
        return value == Math.rint(value)
                ? String.valueOf((long) value)
                : String.valueOf(value);
    }

    private static Double parseNumber(final String text) {
        try {
            final double value = Double.parseDouble(text.strip());
            return Double.isFinite(value)
                    ? value
                    : null;
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    private static String normalise(final String text) {
        return InstructionRules.stripChars(NullSafe.string(text).strip(), "`*").strip().toLowerCase(Locale.ROOT);
    }

    private static String guardProblem(final String line, final String word) {
        return "'" + line + "' would change a guard (" + word + "): the guards (" + String.join(", ", GUARDS)
               + ") always apply and a skill only adds to them";
    }

    private static String featureProblem(final String line, final String name) {
        return "'" + line + "' names '" + name + "', no feature group the tools know (" + String.join(", ", FEATURES)
               + ")";
    }

    // Whether a working hours value reads: days (Mon-Fri, Mon,Wed or one day) and a from-to time of day.
    private static boolean readsAsHours(final String value) {
        return WorkingHours.parse(value) != null;
    }

    // The days a working hours value's days part names (Mon-Fri, Mon,Wed, Sat-Mon or one day), or null if it doesn't
    // read.
    private static Set<DayOfWeek> days(final String text) {
        final Set<DayOfWeek> out = EnumSet.noneOf(DayOfWeek.class);
        for (final String part : text.toLowerCase(Locale.ROOT).split(",")) {
            final String[] range = part.strip().split("\\s*-\\s*");
            if (range.length > 2) {
                return null;
            }
            final List<DayOfWeek> ends = new ArrayList<>();
            for (final String day : range) {
                final int at = DAYS.indexOf(day.length() >= 3
                        ? day.substring(0, 3)
                        : day);
                if (at < 0) {
                    return null;
                }
                ends.add(DayOfWeek.of(at + 1));
            }
            // A range runs forward from its first day to its last, round the week where it must (Sat-Mon).
            DayOfWeek day = ends.getFirst();
            out.add(day);
            while (day != ends.getLast()) {
                day = day.plus(1);
                out.add(day);
            }
        }
        return out;
    }

    private static String pad(final String time) {
        return time.length() == 4
                ? "0" + time
                : time;
    }


    // --------------------------------------------------------------------------------


    /// A `- working hours:` line read: the days it names and the time of day from (inclusive) and to (exclusive; null
    /// for 24:00, the day's end).
    ///
    /// @param days The days of the week.
    /// @param from The time the hours start.
    /// @param to   The time they end, or null for the day's end.
    /// @param text The value as written.
    public record WorkingHours(Set<DayOfWeek> days, LocalTime from, LocalTime to, String text) {

        /// Copies the set.
        public WorkingHours {
            days = Set.copyOf(days);
        }

        /// @param value A working hours value, e.g. `Mon-Fri 08:00-18:00`.
        /// @return It read, or null if it doesn't read (no days, an unknown day, a time that isn't one, or an end
        /// not after the start).
        static WorkingHours parse(final String value) {
            final Matcher hours = HOURS.matcher(NullSafe.string(value).strip());
            if (!hours.matches()) {
                return null;
            }
            final Set<DayOfWeek> days = ScoringPolicy.days(hours.group(1));
            if (days == null) {
                return null;
            }
            try {
                final LocalTime start = LocalTime.parse(pad(hours.group(2)));
                final String endText = pad(hours.group(3));
                if ("24:00".equals(endText)) {
                    return new WorkingHours(days, start, null, value.strip());
                }
                final LocalTime end = LocalTime.parse(endText);
                return start.isBefore(end)
                        ? new WorkingHours(days, start, end, value.strip())
                        : null;
            } catch (final DateTimeParseException e) {
                return null;
            }
        }

        /// @param time A time, in the person's zone.
        /// @return True if it falls on one of the days, at or after the start and before the end.
        public boolean contains(final ZonedDateTime time) {
            return contains(time.getDayOfWeek(), time.toLocalTime());
        }

        /// @param day  A day of the week.
        /// @param time A time of day on it.
        /// @return True if the day is one of the days and the time at or after the start and before the end.
        public boolean contains(final DayOfWeek day, final LocalTime time) {
            return days.contains(day) && !time.isBefore(from) && (to == null || time.isBefore(to));
        }

        /// @return Its start and end where they aren't on the hour (e.g. 08:30), in order; empty for neither.
        public List<LocalTime> offTheHour() {
            final List<LocalTime> out = new ArrayList<>();
            if (from.getMinute() != 0) {
                out.add(from);
            }
            if (to != null && to.getMinute() != 0) {
                out.add(to);
            }
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// A window and its baseline: the last `days` of `total` (decided by the design's default, 182 of 365).
    ///
    /// @param days  The window's days.
    /// @param total The window's and its baseline's days together.
    public record Window(int days, int total) {

        /// @return The baseline's days: those of the total before the window.
        public int baselineDays() {
            return total - days;
        }
    }


    // --------------------------------------------------------------------------------


    /// An extra daily feature: the events a day whose field holds the value.
    ///
    /// @param field The index's field.
    /// @param value The value.
    public record Extra(String field, String value) {

        /// @return It as written, `field:value`.
        public String text() {
            return field + ":" + value;
        }
    }


    // --------------------------------------------------------------------------------


    /// The ranking rule: a person's score the sum of their largest `top` different features, or, with `over`, of
    /// every different feature whose weighted score is at least it (those with none not ranked).
    ///
    /// @param top  The different features summed, where `over` is null.
    /// @param over The weighted score a feature must reach to count, or null.
    public record Rank(int top, Double over) {

        /// @return It as written, e.g. `top 3 features` or `any over 5`.
        public String text() {
            return over == null
                    ? "top " + top + " features"
                    : "any over " + number(over);
        }
    }


    // --------------------------------------------------------------------------------


    // The lines read so far.
    private static final class Builder {

        private final List<String> features = new ArrayList<>();
        private final Map<String, Double> weights = new LinkedHashMap<>();
        private Double threshold;
        private Window window;
        private final List<Extra> extras = new ArrayList<>();
        private final List<String> workingHours = new ArrayList<>();
        private final List<String> exceptions = new ArrayList<>();
        private Rank rank;
        private String peers;
        private final List<String> problems = new ArrayList<>();

        // Reads a line; why it is left out, or null.
        private String read(final String line) {
            final Matcher bullet = InstructionRules.BULLET.matcher(line);
            if (!bullet.matches()) {
                return "'" + line + "' isn't '- <key>: <value>'";
            }
            final String key = normalise(bullet.group(1));
            final String value = InstructionRules.stripChars(bullet.group(2).strip(), "`").strip();
            if (GUARD_WORDS.contains(key) || GUARD_WORDS.contains(key.replaceFirst("^no\\s+", ""))) {
                return guardProblem(line, key);
            }
            final Matcher weight = WEIGHT.matcher(key);
            if (weight.matches()) {
                return weight(line, normalise(weight.group(1)), value);
            }
            return switch (key) {
                case FEATURES_KEY -> features(line, value);
                case THRESHOLD_KEY -> threshold(line, value);
                case WINDOW_KEY -> window(line, value);
                case EXTRA_KEY -> extra(line, value);
                case WORKING_HOURS_KEY -> hours(line, value);
                case EXCEPTION_KEY, "exceptions" -> exception(line, value);
                case RANK_KEY -> rank(line, value);
                case PEERS_KEY -> peers(line, value);
                default -> "'" + line + "' names no key the tools know (" + String.join(", ", KEYS) + ")";
            };
        }

        private String features(final String line, final String value) {
            final Set<String> named = new LinkedHashSet<>();
            for (final String item : value.split(",")) {
                final String name = normalise(item);
                if (name.isEmpty()) {
                    continue;
                }
                if (GUARD_WORDS.contains(name) || name.startsWith("no ") || name.startsWith("-")) {
                    return GUARD_WORDS.contains(name)
                            ? "'" + line + "' names " + name + ", a guard: guards are always scored, so name only "
                              + "feature groups (" + String.join(", ", FEATURES) + ")"
                            : "'" + line + "' leaves a feature out by name: list the groups scored instead ("
                              + String.join(", ", FEATURES) + ")";
                }
                if (!FEATURES.contains(name)) {
                    return featureProblem(line, name);
                }
                named.add(name);
            }
            if (named.isEmpty()) {
                return "'" + line + "' names no feature group: list those scored (" + String.join(", ", FEATURES)
                       + "), or leave the line out for all";
            }
            if (!features.isEmpty()) {
                problems.add("'" + line + "': features given twice; the last line is used");
            }
            features.clear();
            features.addAll(named);
            return null;
        }

        private String weight(final String line, final String group, final String value) {
            if (GUARD_WORDS.contains(group)) {
                return guardProblem(line, group);
            }
            if (!FEATURES.contains(group)) {
                return featureProblem(line, group);
            }
            final Double weight = parseNumber(value);
            if (weight == null || weight <= 0 || weight > MAX_WEIGHT) {
                return "'" + line + "' needs a weight above 0 and at most " + number(MAX_WEIGHT) + " (a group not "
                       + "scored is left out of features instead)";
            }
            weights.put(group, weight);
            return null;
        }

        private String threshold(final String line, final String value) {
            final Double z = parseNumber(value);
            if (z == null) {
                return "'" + line + "' needs a number, e.g. '- " + THRESHOLD_KEY + ": 4.5' (default "
                       + number(DEFAULT_THRESHOLD) + ")";
            }
            if (z < MIN_THRESHOLD) {
                return "'" + line + "' is under the least threshold of " + number(MIN_THRESHOLD) + " (chance "
                       + "departures would read as indicators): give " + number(MIN_THRESHOLD) + " or more";
            }
            threshold = z;
            return null;
        }

        private String window(final String line, final String value) {
            final Matcher matcher = WINDOW.matcher(value);
            if (!matcher.matches()) {
                return "'" + line + "' isn't '<n> days against <m>' (the window the last n days of m, e.g. '182 "
                       + "days against 365')";
            }
            final int days;
            final int total;
            try {
                days = Integer.parseInt(matcher.group(1));
                total = Integer.parseInt(matcher.group(2));
            } catch (final NumberFormatException e) {
                return "'" + line + "' has a number too large";
            }
            if (days < 1 || total <= days || total > MAX_DAYS) {
                return "'" + line + "' needs a window of at least a day inside a longer period of at most "
                       + MAX_DAYS + " days (m, the window and its baseline together, more than n)";
            }
            window = new Window(days, total);
            return null;
        }

        private String extra(final String line, final String value) {
            final List<Extra> read = new ArrayList<>();
            for (final String item : value.split(",")) {
                final String text = item.strip();
                if (text.isEmpty()) {
                    continue;
                }
                final int colon = text.lastIndexOf(':');
                final String field = colon > 0
                        ? InstructionRules.stripChars(text.substring(0, colon).strip(), "`").strip()
                        : "";
                final String one = colon > 0
                        ? InstructionRules.stripChars(text.substring(colon + 1).strip(), "`").strip()
                        : "";
                if (field.isEmpty() || one.isEmpty()) {
                    return "'" + line + "': '" + text + "' isn't '<field>:<value>' (e.g. category:webmail)";
                }
                read.add(new Extra(field, one));
            }
            if (read.isEmpty()) {
                return "'" + line + "' names no '<field>:<value>'";
            }
            if (extras.size() + read.size() > MAX_EXTRAS) {
                return "'" + line + "' would make more than " + MAX_EXTRAS + " extra features: keep those that "
                       + "matter most";
            }
            read.stream().filter(one -> !extras.contains(one)).forEach(extras::add);
            return null;
        }

        private String hours(final String line, final String value) {
            if (!readsAsHours(value)) {
                return "'" + line + "' isn't '<days> <from>-<to>' (e.g. Mon-Fri 08:00-18:00)";
            }
            workingHours.add(value);
            return null;
        }

        private String exception(final String line, final String value) {
            final Matcher matcher = EXCEPTION.matcher(value);
            if (!matcher.matches()) {
                return "'" + line + "' isn't '<yyyy-MM-dd>..<yyyy-MM-dd>: <reason>'";
            }
            try {
                if (LocalDate.parse(matcher.group(2)).isBefore(LocalDate.parse(matcher.group(1)))) {
                    return "'" + line + "' ends before it starts";
                }
            } catch (final DateTimeParseException e) {
                return "'" + line + "' has a date that isn't one";
            }
            exceptions.add(matcher.group(1) + ".." + matcher.group(2) + ": " + matcher.group(3).strip());
            return null;
        }

        private String rank(final String line, final String value) {
            final Matcher top = TOP.matcher(value);
            if (top.matches()) {
                final int n = Integer.parseInt(top.group(1));
                if (n < 1 || n > MAX_TOP) {
                    return "'" + line + "' needs from 1 to " + MAX_TOP + " features";
                }
                rank = new Rank(n, null);
                return null;
            }
            final Matcher over = ANY_OVER.matcher(value);
            if (over.matches()) {
                final double z = Double.parseDouble(over.group(1));
                if (z <= 0) {
                    return "'" + line + "' needs a score above 0";
                }
                rank = new Rank(DEFAULT_TOP, z);
                return null;
            }
            return "'" + line + "' isn't 'top <n> features' or 'any over <z>'";
        }

        private String peers(final String line, final String value) {
            final List<String> fields = InstructionRules.fieldNames(value);
            if (fields.size() != 1) {
                return "'" + line + "' needs one indexed field (the peer group's, e.g. user.department)";
            }
            peers = fields.getFirst();
            return null;
        }
    }
}
