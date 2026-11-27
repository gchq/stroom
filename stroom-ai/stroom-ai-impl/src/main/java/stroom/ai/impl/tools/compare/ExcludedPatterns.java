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

import stroom.ai.impl.tools.compare.ActivityProfiles.Scope;
import stroom.ai.impl.tools.compare.ActivityScoring.SourceData;
import stroom.ai.impl.tools.compare.AggregateQuery.Bucket;
import stroom.ai.impl.tools.compare.AggregateQuery.Kind;
import stroom.ai.impl.tools.compare.AggregateQuery.Metric;
import stroom.ai.impl.tools.compare.AggregateQuery.Source;
import stroom.ai.impl.tools.compare.AggregateRunner.Table;
import stroom.ai.impl.tools.instructions.InstructionRules.ExclusionRule;
import stroom.util.shared.NullSafe;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/// Exclusions watched ("Guards in the tools", the user 2026-11-27): every pattern an AGENTS doc's `## Exclusions`
/// leaves out of a timeline keeps its own daily counts in `compare_activity`'s aggregates (the person's events it
/// leaves out each day, the distinct objects under a prefix, and the day's first and last of them), scored as any
/// other feature with the same robust scores, so an excluded pattern whose volume, hours or spread of objects departs
/// from its own baseline is a finding of its own, never hidden by the exclusion. One aggregate a line: the person's
/// events at the line's object (or under its prefix) by day and event type, the type matched to the line's (whatever
/// its case) in code. The features are [#EVENTS], [#OBJECTS] (a prefix only), [#FIRST] and [#LAST], each followed by
/// the line (`type: object`).
final class ExcludedPatterns {

    /// The events a pattern left out each day.
    static final String EVENTS = "excluded:";
    /// The distinct objects under a prefix each day.
    static final String OBJECTS = "excluded_objects:";
    /// The first of a pattern's events each day, a minute of the day.
    static final String FIRST = "excluded_first:";
    /// The last of a pattern's events each day, a minute of the day.
    static final String LAST = "excluded_last:";
    /// The most lines watched a source.
    static final int MAX_LINES = 10;

    private static final String COUNT = "events";
    private static final String DISTINCT = "objects";
    private static final String MIN = "first";
    private static final String MAX = "last";

    private ExcludedPatterns() {
        // Static only.
    }

    /// The aggregates of each source's excluded patterns.
    ///
    /// @param targets Each usable source, by its place among them, with its `## Exclusions` lines and fields.
    /// @param from    The baseline's start.
    /// @param to      The window's end.
    /// @return The aggregates to run, and what can't be watched.
    static Plan plan(final List<Target> targets, final Instant from, final Instant to) {
        final List<Watched> watched = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        for (int i = 0; i < NullSafe.list(targets).size(); i++) {
            final Target target = targets.get(i);
            final List<ExclusionRule> lines = NullSafe.list(target.lines());
            if (lines.isEmpty()) {
                continue;
            }
            if (target.typeField() == null || target.objectField() == null) {
                notes.add(target.source().name() + ": its ## Exclusions lines aren't watched: it has no "
                          + (target.typeField() == null
                        ? "event type"
                        : "object") + " field to count them by.");
                continue;
            }
            for (final ExclusionRule line : lines.stream().limit(MAX_LINES).toList()) {
                watched.add(new Watched(i, line, query(target, line, from, to)));
            }
            if (lines.size() > MAX_LINES) {
                notes.add(target.source().name() + ": only the first " + MAX_LINES + " of its " + lines.size()
                          + " ## Exclusions lines are watched.");
            }
        }
        return new Plan(watched, notes);
    }

    /// The person's events of one line by day and event type: at its object, or under its prefix.
    ///
    /// @param target The source.
    /// @param line   The line.
    /// @param from   The start.
    /// @param to     The end.
    /// @return The aggregate.
    static AggregateQuery query(final Target target, final ExclusionRule line, final Instant from, final Instant to) {
        final boolean prefix = isPrefix(line);
        final Map<String, List<String>> filters = new LinkedHashMap<>(target.scope().filter());
        if (!prefix) {
            filters.put(target.objectField(), List.of(line.object()));
        }
        final List<Metric> metrics = new ArrayList<>();
        metrics.add(new Metric(Kind.COUNT, null, COUNT));
        if (prefix) {
            metrics.add(new Metric(Kind.DISTINCT, target.objectField(), DISTINCT));
        }
        metrics.add(new Metric(Kind.MIN_TIME, null, MIN));
        metrics.add(new Metric(Kind.MAX_TIME, null, MAX));
        AggregateQuery query = new AggregateQuery(target.source(), filters, from, to, Bucket.DAY,
                List.of(target.typeField()), metrics, ActivityProfiles.MAX_ROWS);
        if (prefix) {
            query = query.withPrefix(target.objectField(), line.object().substring(0, line.object().length() - 1));
        }
        return query.withTransformed(target.scope().field(), target.scope().transforms());
    }

    /// The excluded patterns' daily features, each added to its source's.
    ///
    /// @param plan   The aggregates planned.
    /// @param tables Their tables, in the plan's order.
    /// @param data   Each usable source's aggregates, by its place.
    /// @param zone   The person's zone.
    /// @param notes  Where what was cut short is said.
    /// @return The sources' aggregates with the features added.
    static List<SourceData> apply(final Plan plan,
                                  final List<Table> tables,
                                  final List<SourceData> data,
                                  final ZoneId zone,
                                  final List<String> notes) {
        final List<SourceData> out = new ArrayList<>(data);
        for (int i = 0; i < plan.watched().size() && i < tables.size(); i++) {
            final Watched watched = plan.watched().get(i);
            if (watched.source() >= out.size()) {
                continue;
            }
            final Table table = tables.get(i);
            final SourceData source = out.get(watched.source());
            if (table.cutShort()) {
                notes.add(source.source() + ": the excluded pattern '" + name(watched.line()) + "' was cut short at "
                          + ActivityProfiles.MAX_ROWS + " rows a month: approximate.");
            }
            final Map<String, SortedMap<LocalDate, Double>> extra = new LinkedHashMap<>(source.extra());
            extra.putAll(features(watched.line(), table, zone));
            out.set(watched.source(), source.withExtra(extra));
        }
        return out;
    }

    /// One line's daily features from its aggregate: the rows of its type (whatever its case) summed by day.
    ///
    /// @param line  The line.
    /// @param table Its aggregate's table.
    /// @param zone  The person's zone.
    /// @return Its features by name, each by day.
    static Map<String, SortedMap<LocalDate, Double>> features(final ExclusionRule line,
                                                             final Table table,
                                                             final ZoneId zone) {
        final SortedMap<LocalDate, Double> events = new TreeMap<>();
        final SortedMap<LocalDate, Double> objects = new TreeMap<>();
        final SortedMap<LocalDate, Double> first = new TreeMap<>();
        final SortedMap<LocalDate, Double> last = new TreeMap<>();
        for (final Map<String, String> row : table.rows()) {
            final String type = row.get(AggregateQuery.groupColumn(0));
            final LocalDate date = date(row.get(AggregateQuery.BUCKET_COLUMN));
            if (date == null || type == null || !line.type().equalsIgnoreCase(type.strip())) {
                continue;
            }
            events.merge(date, number(row.get(COUNT)), Double::sum);
            if (row.containsKey(DISTINCT)) {
                objects.merge(date, number(row.get(DISTINCT)), Double::sum);
            }
            NullSafe.consume(minute(row.get(MIN), zone), minute -> first.merge(date, minute, Math::min));
            NullSafe.consume(minute(row.get(MAX), zone), minute -> last.merge(date, minute, Math::max));
        }
        final String name = name(line);
        final Map<String, SortedMap<LocalDate, Double>> out = new LinkedHashMap<>();
        out.put(EVENTS + name, events);
        if (isPrefix(line)) {
            out.put(OBJECTS + name, objects);
        }
        out.put(FIRST + name, first);
        out.put(LAST + name, last);
        return out;
    }

    /// @param feature A feature's name.
    /// @return True if it is an excluded pattern's.
    static boolean isExcluded(final String feature) {
        return feature != null && (feature.startsWith(EVENTS) || feature.startsWith(OBJECTS)
                                   || feature.startsWith(FIRST) || feature.startsWith(LAST));
    }

    /// @param feature A feature's name.
    /// @return True if it is an excluded pattern's first or last event of the day: held only on days it has events.
    static boolean isTime(final String feature) {
        return feature != null && (feature.startsWith(FIRST) || feature.startsWith(LAST));
    }

    /// @param feature An excluded pattern's feature.
    /// @return How the result names it.
    static String label(final String feature) {
        if (feature.startsWith(OBJECTS)) {
            return "Distinct objects under the excluded pattern '" + feature.substring(OBJECTS.length()) + "'";
        } else if (feature.startsWith(FIRST)) {
            return "First event of the day of the excluded pattern '" + feature.substring(FIRST.length()) + "'";
        } else if (feature.startsWith(LAST)) {
            return "Last event of the day of the excluded pattern '" + feature.substring(LAST.length()) + "'";
        }
        return "Events left out by the excluded pattern '" + feature.substring(EVENTS.length()) + "'";
    }

    /// @param feature   An excluded pattern's feature.
    /// @param direction The change's direction.
    /// @return The obvious other reading of a change of it.
    static String alternative(final String feature, final double direction) {
        if (isTime(feature)) {
            return "A new schedule or configuration of what the exclusion hides, or someone running it by hand; look "
                   + "at its events, which the timeline leaves out.";
        }
        return direction > 0
                ? "A change in the software or configuration behind what the exclusion hides, or activity hidden "
                  + "among it; look at its events, which the timeline leaves out."
                : "The software behind it changed or was removed, or the line no longer matches its events; check "
                  + "the ## Exclusions line.";
    }

    /// @param feature An excluded pattern's feature.
    /// @return The least change in it worth a finding: as the person's events (10) for events, one object.
    static double minimum(final String feature) {
        return feature.startsWith(OBJECTS)
                ? 1
                : feature.startsWith(EVENTS)
                        ? 10
                        : 0;
    }

    /// @param line An `## Exclusions` line.
    /// @return It as the features name it, `type: object`.
    static String name(final ExclusionRule line) {
        return line.type() + ": " + line.object();
    }

    private static boolean isPrefix(final ExclusionRule line) {
        return line.object().endsWith("*") && line.object().length() > 1;
    }

    private static LocalDate date(final String value) {
        if (NullSafe.isBlankString(value)) {
            return null;
        }
        try {
            return LocalDate.parse(value.strip());
        } catch (final DateTimeParseException e) {
            return null;
        }
    }

    private static Double minute(final String value, final ZoneId zone) {
        if (NullSafe.isBlankString(value)) {
            return null;
        }
        try {
            final ZonedDateTime time = ZonedDateTime.ofInstant(Instant.parse(value.strip()), zone);
            return (double) (time.getHour() * 60 + time.getMinute());
        } catch (final DateTimeParseException e) {
            return null;
        }
    }

    private static double number(final String value) {
        if (NullSafe.isBlankString(value)) {
            return 0;
        }
        try {
            return Double.parseDouble(value.strip());
        } catch (final NumberFormatException e) {
            return 0;
        }
    }


    // --------------------------------------------------------------------------------


    /// A source whose excluded patterns are watched.
    ///
    /// @param source      The index aggregated.
    /// @param scope       Whose events.
    /// @param lines       The `## Exclusions` lines of the AGENTS docs where it is.
    /// @param typeField   Its event type field, or null.
    /// @param objectField Its object field, or null.
    record Target(Source source, Scope scope, List<ExclusionRule> lines, String typeField, String objectField) {

    }


    // --------------------------------------------------------------------------------


    /// One line watched.
    ///
    /// @param source The source, by its place among the usable ones.
    /// @param line   The line.
    /// @param query  Its aggregate.
    record Watched(int source, ExclusionRule line, AggregateQuery query) {

    }


    // --------------------------------------------------------------------------------


    /// The aggregates planned.
    ///
    /// @param watched The lines watched, in order.
    /// @param notes   What can't be watched, as the result says it.
    record Plan(List<Watched> watched, List<String> notes) {

        /// Copies the lists.
        Plan {
            watched = List.copyOf(watched);
            notes = List.copyOf(notes);
        }

        /// @return The aggregates, in order.
        List<AggregateQuery> queries() {
            return watched.stream().map(Watched::query).toList();
        }
    }
}
