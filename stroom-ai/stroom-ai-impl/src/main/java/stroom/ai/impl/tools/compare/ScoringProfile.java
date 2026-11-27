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

package stroom.ai.impl.tools.compare;

import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.compare.ActivityScoring.Finding;
import stroom.ai.impl.tools.instructions.ScoringPolicy;
import stroom.ai.impl.tools.skills.SkillCatalogue;
import stroom.ai.impl.tools.skills.SkillDoc;
import stroom.ai.impl.tools.timeline.EventChains;
import stroom.docref.DocRef;
import stroom.util.shared.NullSafe;

import jakarta.inject.Provider;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/// The scoring profile a `compare_activity` call scores under: a skill's `## Scoring` policy ([ScoringPolicy]) or
/// the default, as applied in code (decided by the user 2026-11-27). Which feature group each feature is of; which
/// findings the profile keeps (a group it scores, at its threshold); each finding's weight in ranking; and how the
/// profile differs from the default, named in every result ([#line], [#json]), so a weakened screen is visible
/// wherever it is read. The guards' own features (coverage, the excluded patterns watched, the shared and orphan
/// accounts) are never a profile's to leave out, and never need more than the default threshold.
final class ScoringProfile {

    /// The key of the profile in a result's JSON and in what a comparison keeps for `explain`.
    static final String KEY = "scoring";
    /// The key of the profile's one line in its JSON.
    static final String LINE_KEY = "line";
    /// The key of the groups not scored in its JSON.
    static final String NOT_SCORED_KEY = "not_scored";
    /// The profile used where no skill sets one.
    static final ScoringProfile DEFAULT = new ScoringProfile(ScoringPolicy.DEFAULT, List.of(), List.of());

    // The rounding a score may be under its threshold by and still count as reaching it.
    private static final double MARGIN = 1e-9;

    private final ScoringPolicy policy;
    private final List<String> differences;
    private final List<String> notes;
    // The hourly aggregate's hours not counted wholly, by their alignment in the zone ([#boundaries]): the same for
    // every person a screen reads, so worked out once.
    private final Map<Integer, Map<Hour, List<Minutes>>> boundaries = new ConcurrentHashMap<>();

    private ScoringProfile(final ScoringPolicy policy, final List<String> differences, final List<String> notes) {
        this.policy = policy;
        this.differences = List.copyOf(differences);
        this.notes = List.copyOf(notes);
    }

    /// @param policy     The skill's policy.
    /// @param windowDays The window's days by default where it is applied (a person's or a screen's).
    /// @param totalDays  The window's and baseline's days together by default there.
    /// @param notes      What the result says of it beyond how it differs: its lines left out, the call's own
    ///                   arguments taken over the skill's, what isn't applied.
    /// @return The profile.
    static ScoringProfile of(final ScoringPolicy policy,
                             final int windowDays,
                             final int totalDays,
                             final List<String> notes) {
        return new ScoringProfile(policy, policy.differences(windowDays, totalDays), notes);
    }

    /// @param feature A feature's name, as a finding names it.
    /// @return Its group, of [ScoringPolicy#FEATURES], or null for a guard's own feature, always scored.
    static String group(final String feature) {
        final String name = NullSafe.string(feature);
        if (isGuard(name)) {
            return null;
        } else if (name.equals(ActivityScoring.FIRST) || name.equals(ActivityScoring.LAST)
                   || name.equals(ActivityScoring.RHYTHM) || name.equals(ActivityScoring.OUTSIDE_HOURS)) {
            return ScoringPolicy.RHYTHM;
        } else if (name.startsWith(ActivityScoring.DISTINCT)) {
            return ScoringPolicy.BREADTH;
        } else if (name.startsWith(ActivityScoring.NOVEL) || name.startsWith(RareValues.FEATURE)) {
            return ScoringPolicy.NOVELTY;
        } else if (name.equals(ActivityScoring.PEERS)) {
            return ScoringPolicy.PEERS;
        } else if (ScreenRoles.isRoleFeature(name)) {
            return ScoringPolicy.PERIODS;
        } else if (name.startsWith(ActivityLocation.COUNTRY + ":") || name.startsWith(ActivityLocation.PLACE + ":")) {
            return ScoringPolicy.LOCATION;
        } else if (name.startsWith(ActivityAccess.FEATURE)) {
            return ScoringPolicy.ACCESS;
        } else if (name.startsWith(TargetScoring.PREFIX)) {
            return ScoringPolicy.TARGETS;
        }
        // Events, active hours, sums, categories and a skill's extra features (scored as volume).
        return ScoringPolicy.VOLUME;
    }

    /// @param feature A feature's name.
    /// @return True if it is a guard's own: a source's coverage of the person, an excluded pattern watched, or a
    /// shared or orphan account.
    static boolean isGuard(final String feature) {
        return SourceCoverage.FEATURE.equals(feature) || ExcludedPatterns.isExcluded(feature)
               || ScreenAccounts.SHARED.equals(feature) || ScreenAccounts.ORPHAN.equals(feature);
    }

    /// @param saved   A profile's JSON ([#json]) as a comparison kept it, or null for none (the default).
    /// @param feature A feature.
    /// @return True if the profile scores the feature.
    static boolean scoredBy(final Object saved, final String feature) {
        if (!(saved instanceof final Map<?, ?> map) || !(map.get(NOT_SCORED_KEY) instanceof final Collection<?> not)) {
            return true;
        }
        final String group = group(feature);
        return group == null || !not.contains(group);
    }

    /// @param fields The index's fields.
    /// @return The policy's extra features the index has, each field with its values, in order.
    Map<String, List<String>> extrasIn(final Collection<String> fields) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        for (final ScoringPolicy.Extra extra : policy.extras()) {
            if (fields.contains(extra.field())) {
                out.computeIfAbsent(extra.field(), k -> new ArrayList<>()).add(extra.value());
            }
        }
        return out;
    }

    /// @param source The index.
    /// @param fields The index's fields.
    /// @return A note naming the extra features whose field the index doesn't have, if any.
    Optional<String> extrasMissing(final String source, final Collection<String> fields) {
        final List<String> missing = policy.extras().stream()
                .filter(extra -> !fields.contains(extra.field()))
                .map(ScoringPolicy.Extra::text)
                .toList();
        return missing.isEmpty()
                ? Optional.empty()
                : Optional.of(source + " has no field for the scoring profile's extra " + String.join(", ", missing)
                              + ": not scored there.");
    }

    /// An extra feature's aggregate: the events a day holding each of its field's values (one person's, or each
    /// person's with the person field the first group).
    ///
    /// @param source  The index.
    /// @param filters The person's (or the screen's) filters.
    /// @param person  The person field to group by first, or null for one person.
    /// @param field   The extra features' field.
    /// @param values  Its values.
    /// @param from    The start.
    /// @param to      The end.
    /// @return The aggregate.
    static AggregateQuery extraQuery(final AggregateQuery.Source source,
                                     final Map<String, List<String>> filters,
                                     final String person,
                                     final String field,
                                     final List<String> values,
                                     final Instant from,
                                     final Instant to) {
        final Map<String, List<String>> all = new LinkedHashMap<>(NullSafe.map(filters));
        all.merge(field, values, (a, b) -> a.stream().filter(b::contains).toList());
        final List<String> groups = person == null
                ? List.of(field)
                : List.of(person, field);
        return new AggregateQuery(source, all, from, to, AggregateQuery.Bucket.DAY, groups,
                List.of(new AggregateQuery.Metric(AggregateQuery.Kind.COUNT, null, ActivityProfiles.EVENTS)),
                ActivityProfiles.MAX_ROWS);
    }

    /// @param table An extra feature's aggregate for one person (its person column, if any, removed), or null.
    /// @param field The field.
    /// @return Each value's events a day, as the features `extra:<field>:<value>`.
    static Map<String, SortedMap<LocalDate, Double>> extraDays(final AggregateRunner.Table table,
                                                               final String field) {
        final Map<String, SortedMap<LocalDate, Double>> daily = new TreeMap<>();
        if (table == null) {
            return daily;
        }
        for (final Map<String, String> row : table.rows()) {
            final String value = NullSafe.trim(row.get(AggregateQuery.groupColumn(0)));
            final String bucket = NullSafe.trim(row.get(AggregateQuery.BUCKET_COLUMN));
            if (value.isEmpty() || bucket.length() < 10) {
                continue;
            }
            final LocalDate date;
            try {
                date = LocalDate.parse(bucket.substring(0, 10));
            } catch (final DateTimeParseException e) {
                continue;
            }
            daily.computeIfAbsent(ActivityScoring.EXTRA + field + ":" + value, k -> new TreeMap<>()).merge(date,
                    ActivityProfiles.number(row.get(ActivityProfiles.EVENTS)), Double::sum);
        }
        return daily;
    }

    /// The aggregates of the events outside working hours within the hourly aggregate's hours that aren't counted
    /// wholly in or out of them ([#outsideHours]), a day in the zone, so those hours are counted to the minute. The
    /// hourly aggregate's hours are UTC's: in the zone each starts at its offset's minutes past the hour (on the hour
    /// where the offset is a whole number of hours, e.g. Australia/Sydney; at half past in Australia/Adelaide,
    /// +09:30 or +10:30, and Asia/Kolkata, +05:30; at a quarter to in Asia/Kathmandu, +05:45). An hour is counted
    /// here where an edge of the working hours falls within it, not at its start (e.g. 08:30 within 08:00-09:00 in
    /// Sydney; 08:00 within 07:30-08:30 in Adelaide), or where it spans midnight in the zone and holds time outside
    /// them, so each event is counted on its own day; the parts are the times outside them within those hours, on
    /// the days they are outside them on (e.g. 08:00-08:30 on Monday to Friday for 08:30 in Sydney, 07:30-08:00 for
    /// 08:00 in Adelaide). One person's, or each person's with the person field the first group.
    ///
    /// One aggregate for the period, unless the zone's offset changes by part of an hour within it (e.g.
    /// Australia/Lord_Howe, +10:30 and +11:00): then the period is split where the hourly aggregate's hours change
    /// alignment ([#pieces]) and each part has its own aggregate, with that alignment's times of day, its days
    /// merged with the others' by [#outsideHours]. A part none of whose hours needs it has none.
    ///
    /// @param source  The index.
    /// @param filters The person's (or the screen's) filters.
    /// @param person  The person field to group by first, or null for one person.
    /// @param from    The start.
    /// @param to      The end.
    /// @param zone    The call's zone.
    /// @return The aggregates, in time order; empty where the policy has no working hours or no hour needs them
    /// (every time on the hour in a zone whose offset is a whole number of hours: the hourly aggregate is exact for
    /// them).
    List<AggregateQuery> outsideHoursQueries(final AggregateQuery.Source source,
                                             final Map<String, List<String>> filters,
                                             final String person,
                                             final Instant from,
                                             final Instant to,
                                             final ZoneId zone) {
        if (policy.hours().isEmpty()) {
            return List.of();
        }
        final List<AggregateQuery> queries = new ArrayList<>();
        for (final Piece piece : pieces(zone, from, to)) {
            final List<AggregateQuery.TimesOfDay.Part> parts = outsideParts(piece.alignment());
            if (!parts.isEmpty()) {
                queries.add(new AggregateQuery(source, filters, piece.from(), piece.to(), AggregateQuery.Bucket.DAY,
                        person == null
                                ? List.of()
                                : List.of(person), List.of(new AggregateQuery.Metric(AggregateQuery.Kind.COUNT, null,
                        ActivityProfiles.EVENTS)), ActivityProfiles.MAX_ROWS)
                        .withTimes(new AggregateQuery.TimesOfDay(zone, parts)));
            }
        }
        return List.copyOf(queries);
    }

    /// @param part The place of one of [#outsideHoursQueries]' aggregates.
    /// @return Its key among a source's aggregates, e.g. `outside_working_hours:0`.
    static String outsideHoursKey(final int part) {
        return ActivityScoring.OUTSIDE_HOURS + ":" + part;
    }

    /// @param key A key among a source's aggregates.
    /// @return True if it is one of [#outsideHoursQueries]' aggregates' ([#outsideHoursKey]).
    static boolean isOutsideHoursKey(final String key) {
        return key != null && key.startsWith(ActivityScoring.OUTSIDE_HOURS + ":");
    }

    /// The policy's working hours feature (a skill's `- working hours:` lines): the person's events each day outside
    /// those hours, in the zone. Each of the hourly aggregate's hours is read from their events by hour, counted on
    /// the day it starts on, wholly in or out of the hours by the time it starts, except those not counted wholly
    /// ([#outsideHoursQueries]: an edge of the hours within it, or midnight where the hours don't start on the
    /// zone's), which are read from the aggregates of the events outside the hours within them: so every hour is
    /// counted to the minute, on each event's own day, in any zone. Every day with none is 0, as with any count;
    /// days not scored (leave, exceptions, outages, quiet runs) are left out by the scoring as for every feature.
    ///
    /// @param hourly The person's events by hour ([ActivityProfiles#hourly]), or null.
    /// @param within The person's events a day outside the hours within the hours not counted wholly, one table for
    ///               each of [#outsideHoursQueries]' aggregates (their days added together); empty or null where
    ///               none was read (no hour needs them).
    /// @param zone   The person's zone.
    /// @return The feature [ActivityScoring#OUTSIDE_HOURS] with its days; empty where the policy has no working
    /// hours.
    Map<String, SortedMap<LocalDate, Double>> outsideHours(final AggregateRunner.Table hourly,
                                                           final List<AggregateRunner.Table> within,
                                                           final ZoneId zone) {
        if (policy.workingHours().isEmpty()) {
            return Map.of();
        }
        final boolean read = !NullSafe.isEmptyCollection(within);
        final SortedMap<LocalDate, Double> days = new TreeMap<>();
        for (final Map<String, String> row : rows(hourly)) {
            final Instant hour = ActivityProfiles.instant(row.get(AggregateQuery.BUCKET_COLUMN));
            final double events = ActivityProfiles.number(row.get(ActivityProfiles.EVENTS));
            if (hour == null || events <= 0) {
                continue;
            }
            final ZonedDateTime local = ZonedDateTime.ofInstant(hour, zone);
            // Not counted here where its events outside the hours are read from an extra aggregate: the one for the
            // part of the period with this hour's alignment ([#pieces]).
            final boolean counted = read && boundaries(alignment(zone.getRules().getOffset(hour)))
                    .containsKey(new Hour(local.getDayOfWeek(), local.toLocalTime()));
            if (!counted && !policy.working(local)) {
                days.merge(local.toLocalDate(), events, Double::sum);
            }
        }
        for (final AggregateRunner.Table table : NullSafe.list(within)) {
            for (final Map<String, String> row : rows(table)) {
                final LocalDate date = ActivityProfiles.date(row.get(AggregateQuery.BUCKET_COLUMN));
                final double events = ActivityProfiles.number(row.get(ActivityProfiles.EVENTS));
                if (date != null && events > 0) {
                    days.merge(date, events, Double::sum);
                }
            }
        }
        return Map.of(ActivityScoring.OUTSIDE_HOURS, days);
    }

    // The minutes past the zone's hours the hourly aggregate's (UTC) hours start at, at an offset: 0 for a whole
    // number of hours, 30 for +09:30 or -03:30, 45 for +05:45.
    private static int alignment(final ZoneOffset offset) {
        return Math.floorMod(offset.getTotalSeconds() / 60, 60);
    }

    // The period split where the hourly aggregate's hours change alignment in the zone: one piece unless the offset
    // changes by part of an hour within it (a change by whole hours keeps the alignment). Each piece starts at the
    // first of the hourly aggregate's (UTC) hours at or after its change, so every hour is in the piece of the
    // alignment it is read by ([#outsideHours]: by the offset at its start); an hour holding a change itself is
    // counted by its start.
    private static List<Piece> pieces(final ZoneId zone, final Instant from, final Instant to) {
        final ZoneRules rules = zone.getRules();
        final List<Piece> pieces = new ArrayList<>();
        Instant start = from;
        int alignment = alignment(rules.getOffset(from));
        ZoneOffsetTransition next = rules.nextTransition(from);
        while (next != null && next.getInstant().isBefore(to)) {
            final int after = alignment(next.getOffsetAfter());
            final Instant hour = next.getInstant().truncatedTo(ChronoUnit.HOURS);
            final Instant change = hour.equals(next.getInstant())
                    ? hour
                    : hour.plus(1, ChronoUnit.HOURS);
            if (after != alignment && change.isAfter(start) && change.isBefore(to)) {
                pieces.add(new Piece(start, change, alignment));
                start = change;
                alignment = after;
            }
            next = rules.nextTransition(next.getInstant());
        }
        pieces.add(new Piece(start, to, alignment));
        return pieces;
    }

    // The times outside working hours within the hours not counted wholly at an alignment, each on the days it is
    // outside them on: a run of minutes outside them each, e.g. 08:00-08:30 on Monday to Friday for 08:30.
    private List<AggregateQuery.TimesOfDay.Part> outsideParts(final int alignment) {
        final Map<Run, Set<DayOfWeek>> runs = new TreeMap<>();
        boundaries(alignment).values().forEach(outside -> outside.forEach(minutes -> runs.computeIfAbsent(
                new Run(minutes.fromMinute(), minutes.toMinute()), k -> EnumSet.noneOf(DayOfWeek.class))
                .add(minutes.day())));
        final List<AggregateQuery.TimesOfDay.Part> out = new ArrayList<>();
        runs.forEach((run, days) -> out.add(new AggregateQuery.TimesOfDay.Part(days, run.from(), run.to())));
        return out;
    }

    // The hourly aggregate's hours of the week, at an alignment in the zone, not counted wholly in or out of working
    // hours: those whose minutes aren't all in or all out, and, off the zone's hours, those spanning midnight with
    // any minute out. Each with its runs of minutes outside working hours, each on its own day (split at midnight).
    private Map<Hour, List<Minutes>> boundaries(final int alignment) {
        return boundaries.computeIfAbsent(alignment, this::findBoundaries);
    }

    private Map<Hour, List<Minutes>> findBoundaries(final int alignment) {
        final Map<Hour, List<Minutes>> out = new LinkedHashMap<>();
        for (final DayOfWeek day : DayOfWeek.values()) {
            for (int hour = 0; hour < 24; hour++) {
                final int start = hour * 60 + alignment;
                final boolean spansMidnight = start + 60 > Run.DAY_MINUTES;
                final boolean startsWorking = working(day, start);
                boolean changes = false;
                final List<Minutes> outside = new ArrayList<>();
                int minute = start;
                while (minute < start + 60) {
                    final boolean working = working(day, minute);
                    changes |= working != startsWorking;
                    if (working) {
                        minute++;
                        continue;
                    }
                    final int from = minute;
                    // A run ends where the hours start, the hour ends, or at midnight.
                    while (minute < start + 60 && !working(day, minute)
                           && (minute == from || minute != Run.DAY_MINUTES)) {
                        minute++;
                    }
                    outside.add(from < Run.DAY_MINUTES
                            ? new Minutes(day, from, minute)
                            : new Minutes(day.plus(1), from - Run.DAY_MINUTES, minute - Run.DAY_MINUTES));
                }
                if (!outside.isEmpty() && (changes || spansMidnight)) {
                    out.put(new Hour(day, LocalTime.of(hour, alignment)), List.copyOf(outside));
                }
            }
        }
        return Map.copyOf(out);
    }

    // Whether a minute of a day (past its end: of the next day) is within working hours.
    private boolean working(final DayOfWeek day, final int minute) {
        return minute < Run.DAY_MINUTES
                ? policy.working(day, LocalTime.of(minute / 60, minute % 60))
                : policy.working(day.plus(1), LocalTime.of((minute - Run.DAY_MINUTES) / 60, minute % 60));
    }

    private static List<Map<String, String>> rows(final AggregateRunner.Table table) {
        return table == null
                ? List.of()
                : table.rows();
    }

    /// @return The policy.
    ScoringPolicy policy() {
        return policy;
    }

    /// @return The finding threshold.
    double threshold() {
        return policy.threshold();
    }

    /// @param finding A finding.
    /// @return True if the profile keeps it: a guard's always; any other where its group is scored and its score
    /// reaches the threshold.
    boolean keeps(final Finding finding) {
        final String group = group(finding.feature());
        return group == null
               || (policy.scores(group) && finding.score() >= policy.threshold() - MARGIN);
    }

    /// @param findings Findings.
    /// @return Those the profile keeps, in order.
    List<Finding> kept(final List<Finding> findings) {
        return NullSafe.list(findings).stream().filter(this::keeps).toList();
    }

    /// @param scored What was done to the person in one source, scored.
    /// @return It with only the findings the profile keeps.
    TargetScoring.Scored kept(final TargetScoring.Scored scored) {
        return new TargetScoring.Scored(scored.source(), scored.label(), kept(scored.findings()), scored.inWindow(),
                scored.newActors(), scored.notes());
    }

    /// @param findings Each person's findings.
    /// @return Each person's the profile keeps (every person kept, with none where none is), in order.
    Map<String, List<Finding>> kept(final Map<String, List<Finding>> findings) {
        final Map<String, List<Finding>> out = new LinkedHashMap<>();
        findings.forEach((who, own) -> out.put(who, new ArrayList<>(kept(own))));
        return out;
    }

    /// @param finding A finding.
    /// @return Its score in ranking: its score times its group's weight (a guard's weighs 1).
    double weighted(final Finding finding) {
        final String group = group(finding.feature());
        return group == null
                ? finding.score()
                : finding.score() * policy.weight(group);
    }

    /// The findings a person's rank sums, by the profile's rule: the largest (weighted) of their top N different
    /// features (a source and feature counted once), or every different feature whose weighted score reaches the
    /// rule's.
    ///
    /// @param own The person's own findings (those the ranking keeps).
    /// @return Those counted, largest weighted first.
    List<Finding> counted(final List<Finding> own) {
        final ScoringPolicy.Rank rule = rank();
        final Set<String> features = new LinkedHashSet<>();
        return NullSafe.list(own).stream()
                .sorted(Comparator.comparingDouble(this::weighted).reversed())
                .filter(finding -> (rule.over() == null
                        ? features.size() < rule.top()
                        : weighted(finding) >= rule.over() - MARGIN)
                                   && features.add(finding.source() + "|" + finding.feature()))
                .toList();
    }

    /// @return The ranking rule: the policy's, else the top [ScoringPolicy#DEFAULT_TOP] different features.
    ScoringPolicy.Rank rank() {
        return policy.rank() == null
                ? new ScoringPolicy.Rank(ScoringPolicy.DEFAULT_TOP, null)
                : policy.rank();
    }

    /// @return True if it is the default: no skill's policy, or one setting nothing.
    boolean isDefault() {
        return policy.from() == null || (policy.isDefault() && differences.isEmpty());
    }

    /// @return What else the result says of it: its lines left out, the call's arguments over the skill's.
    List<String> notes() {
        return notes;
    }

    /// @return It in one line, e.g. `Scoring profile: the skill 'Leaver review' (threshold 4.5, not 3.5; rhythm
    /// not scored); the guards always apply.`
    String line() {
        if (policy.from() == null) {
            return "Scoring profile: the default.";
        }
        return "Scoring profile: " + policy.from() + (differences.isEmpty()
                ? " (the same as the default)"
                : " (" + String.join("; ", differences) + ")") + "; the guards always apply.";
    }

    /// @return It as a result's JSON gives it, and a comparison keeps it for `explain`.
    Map<String, Object> json() {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("profile", policy.from() == null
                ? "default"
                : policy.from());
        map.put(LINE_KEY, line());
        map.put("differs", differences);
        map.put("threshold", policy.threshold());
        map.put(NOT_SCORED_KEY, ScoringPolicy.FEATURES.stream().filter(group -> !policy.scores(group)).toList());
        if (!policy.weights().isEmpty()) {
            map.put("weights", policy.weights());
        }
        map.put("rank", rank().text());
        if (!notes.isEmpty()) {
            map.put("notes", notes);
        }
        return map;
    }


    // --------------------------------------------------------------------------------


    /// Finds the skill a call names, for its `## Scoring` section.
    @FunctionalInterface
    interface Skills {

        /// No skills: every call scored under the default.
        Skills NONE = (name, context) -> Optional.empty();

        /// @param name    The skill's name, as the call's `skill` gives it.
        /// @param context The call's context, for the chat's folders.
        /// @return Its name as written and its `## Scoring` section's lines (null where it has none), or empty if
        /// no skill the user can read has the name.
        Optional<Named> find(String name, ToolCallContext context);

        /// @param catalogue The skills the user can read.
        /// @return Skills found as the timeline finds its skill: by name or slug, the nearest the chat's folders.
        static Skills of(final Provider<SkillCatalogue> catalogue) {
            return (name, context) -> {
                final List<DocRef> folders = context.session().chatId().isPresent()
                        ? catalogue.get().contextFolders(context.session().chatId().getAsInt())
                        : List.of();
                return catalogue.get().readable(folders).stream()
                        .filter(skill -> skill.skill().name().equalsIgnoreCase(name)
                                         || SkillDoc.slug(skill.skill().name()).equals(SkillDoc.slug(name)))
                        .min(Comparator.comparingInt(skill -> skill.near() < 0
                                ? Integer.MAX_VALUE
                                : skill.near()))
                        .map(skill -> new Named(skill.skill().name(), skill.skill().sections().get(
                                ScoringPolicy.SECTION), skill.skill().sections().get(EventChains.SECTION)));
            };
        }
    }


    // --------------------------------------------------------------------------------


    /// A skill found, with its `## Scoring` section and its `## Event chains` (whose chain lines a screen under it
    /// counts: [ScreenChains]).
    ///
    /// @param name   Its name.
    /// @param lines  The Scoring section's lines below its heading, or null where it has none.
    /// @param chains The Event chains section's lines below its heading, or null where it has none.
    record Named(String name, String lines, String chains) {

        /// A skill with no Event chains.
        ///
        /// @param name  Its name.
        /// @param lines The Scoring section's lines, or null.
        Named(final String name, final String lines) {
            this(name, lines, null);
        }
    }


    // --------------------------------------------------------------------------------


    // A run of minutes of the day, from (inclusive) to (exclusive), in order of its start then its end.
    private record Run(int fromMinute, int toMinute) implements Comparable<Run> {

        private static final int DAY_MINUTES = 24 * 60;

        /// @return The start as a time of day.
        LocalTime from() {
            return LocalTime.of(fromMinute / 60, fromMinute % 60);
        }

        /// @return The end as a time of day, or null for the day's end.
        LocalTime to() {
            return toMinute >= DAY_MINUTES
                    ? null
                    : LocalTime.of(toMinute / 60, toMinute % 60);
        }

        @Override
        public int compareTo(final Run other) {
            return fromMinute != other.fromMinute
                    ? Integer.compare(fromMinute, other.fromMinute)
                    : Integer.compare(toMinute, other.toMinute);
        }
    }


    // --------------------------------------------------------------------------------


    // One of the hourly aggregate's hours of the week in the zone, by the day and time it starts.
    private record Hour(DayOfWeek day, LocalTime start) {

    }


    // --------------------------------------------------------------------------------


    // A run of minutes of a day of the week, from (inclusive) to (exclusive; 1440 for the day's end).
    private record Minutes(DayOfWeek day, int fromMinute, int toMinute) {

    }


    // --------------------------------------------------------------------------------


    // A part of a period over which the hourly aggregate's hours start at the same minutes past the zone's hours,
    // from (inclusive) to (exclusive).
    private record Piece(Instant from, Instant to, int alignment) {

    }
}
