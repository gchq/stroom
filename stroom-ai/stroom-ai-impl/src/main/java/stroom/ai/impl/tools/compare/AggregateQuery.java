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

import stroom.ai.api.ElasticKeyStreams.Transform;
import stroom.docref.DocRef;
import stroom.util.shared.NullSafe;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// One aggregate `compare_activity` asks of an index, whatever runs it (ES|QL on an Elastic Index, StroomQL on any
/// other): the documents matching some fields' values in a time range, grouped by a time bucket and fields, with
/// counts, sums, distinct counts, first and last times and one event's ids per group. Never the documents
/// themselves.
///
/// @param source    The index.
/// @param filters   Each field's values, a document matching one of them for every field; empty for all.
/// @param from      The range's start (inclusive).
/// @param to        The range's end (exclusive).
/// @param bucket    The time bucket grouped by, if any.
/// @param groups    The fields grouped by, besides the bucket: their columns are `g0`, `g1`, ...
/// @param metrics   What each group gives.
/// @param limit     The most rows.
/// @param excludes  Each field's values a document must not hold (one without the field is kept), e.g. the
///                  person's own acts on themselves left out of what was done to them; empty for none.
/// @param differing Fields a document must hold a value of, each other than its paired field's (a document whose
///                  paired field has no value is kept; a null pair, any value), e.g. events done to someone by
///                  someone else; empty for none. ES|QL only: StroomQL can't compare two fields.
/// @param transformed Filter fields whose values are transformed before they are compared with the filter's values
///                  (already transformed), e.g. a logon id with its domain stripped and lower case, as the user's
///                  logonForms ask: a scripted field over every event in the range, slower; empty for none. ES|QL
///                  only.
/// @param prefixes  Fields whose value must start with a prefix, e.g. an `## Exclusions` line's object ending `*`;
///                  empty for none.
/// @param times     Times of day (in a zone, on some days of the week) a document's time must fall in, as well as the
///                  range, e.g. the part of an hour outside working hours; null for any time.
record AggregateQuery(Source source,
                      Map<String, List<String>> filters,
                      Instant from,
                      Instant to,
                      Bucket bucket,
                      List<String> groups,
                      List<Metric> metrics,
                      int limit,
                      Map<String, List<String>> excludes,
                      Map<String, String> differing,
                      Map<String, List<Transform>> transformed,
                      Map<String, String> prefixes,
                      TimesOfDay times) {

    /// The bucket's column.
    static final String BUCKET_COLUMN = "b";
    /// The prefix of a group field's column.
    static final String GROUP_PREFIX = "g";

    /// Copies the collections.
    AggregateQuery {
        filters = new LinkedHashMap<>(NullSafe.map(filters));
        groups = List.copyOf(NullSafe.list(groups));
        metrics = List.copyOf(NullSafe.list(metrics));
        excludes = new LinkedHashMap<>(NullSafe.map(excludes));
        differing = new LinkedHashMap<>(NullSafe.map(differing));
        transformed = new LinkedHashMap<>(NullSafe.map(transformed));
        prefixes = new LinkedHashMap<>(NullSafe.map(prefixes));
    }

    /// At any time of day.
    ///
    /// @param source      The index.
    /// @param filters     Each field's values, a document matching one of them for every field; empty for all.
    /// @param from        The range's start (inclusive).
    /// @param to          The range's end (exclusive).
    /// @param bucket      The time bucket grouped by, if any.
    /// @param groups      The fields grouped by, besides the bucket.
    /// @param metrics     What each group gives.
    /// @param limit       The most rows.
    /// @param excludes    Each field's values a document must not hold.
    /// @param differing   Fields a document must hold a value of, each other than its paired field's.
    /// @param transformed Filter fields whose values are transformed before they are compared.
    /// @param prefixes    Fields whose value must start with a prefix.
    AggregateQuery(final Source source,
                   final Map<String, List<String>> filters,
                   final Instant from,
                   final Instant to,
                   final Bucket bucket,
                   final List<String> groups,
                   final List<Metric> metrics,
                   final int limit,
                   final Map<String, List<String>> excludes,
                   final Map<String, String> differing,
                   final Map<String, List<Transform>> transformed,
                   final Map<String, String> prefixes) {
        this(source, filters, from, to, bucket, groups, metrics, limit, excludes, differing, transformed, prefixes,
                null);
    }

    /// With no prefix.
    ///
    /// @param source      The index.
    /// @param filters     Each field's values, a document matching one of them for every field; empty for all.
    /// @param from        The range's start (inclusive).
    /// @param to          The range's end (exclusive).
    /// @param bucket      The time bucket grouped by, if any.
    /// @param groups      The fields grouped by, besides the bucket.
    /// @param metrics     What each group gives.
    /// @param limit       The most rows.
    /// @param excludes    Each field's values a document must not hold.
    /// @param differing   Fields a document must hold a value of, each other than its paired field's.
    /// @param transformed Filter fields whose values are transformed before they are compared.
    AggregateQuery(final Source source,
                   final Map<String, List<String>> filters,
                   final Instant from,
                   final Instant to,
                   final Bucket bucket,
                   final List<String> groups,
                   final List<Metric> metrics,
                   final int limit,
                   final Map<String, List<String>> excludes,
                   final Map<String, String> differing,
                   final Map<String, List<Transform>> transformed) {
        this(source, filters, from, to, bucket, groups, metrics, limit, excludes, differing, transformed, Map.of());
    }

    /// With no field transformed.
    ///
    /// @param source    The index.
    /// @param filters   Each field's values, a document matching one of them for every field; empty for all.
    /// @param from      The range's start (inclusive).
    /// @param to        The range's end (exclusive).
    /// @param bucket    The time bucket grouped by, if any.
    /// @param groups    The fields grouped by, besides the bucket.
    /// @param metrics   What each group gives.
    /// @param limit     The most rows.
    /// @param excludes  Each field's values a document must not hold.
    /// @param differing Fields a document must hold a value of, each other than its paired field's.
    AggregateQuery(final Source source,
                   final Map<String, List<String>> filters,
                   final Instant from,
                   final Instant to,
                   final Bucket bucket,
                   final List<String> groups,
                   final List<Metric> metrics,
                   final int limit,
                   final Map<String, List<String>> excludes,
                   final Map<String, String> differing) {
        this(source, filters, from, to, bucket, groups, metrics, limit, excludes, differing, Map.of());
    }

    /// Without exclusions or differing fields.
    ///
    /// @param source  The index.
    /// @param filters Each field's values, a document matching one of them for every field; empty for all.
    /// @param from    The range's start (inclusive).
    /// @param to      The range's end (exclusive).
    /// @param bucket  The time bucket grouped by, if any.
    /// @param groups  The fields grouped by, besides the bucket.
    /// @param metrics What each group gives.
    /// @param limit   The most rows.
    AggregateQuery(final Source source,
                   final Map<String, List<String>> filters,
                   final Instant from,
                   final Instant to,
                   final Bucket bucket,
                   final List<String> groups,
                   final List<Metric> metrics,
                   final int limit) {
        this(source, filters, from, to, bucket, groups, metrics, limit, Map.of(), Map.of());
    }

    /// @param from The new start.
    /// @param to   The new end.
    /// @return The same query over another range, e.g. a month's slice.
    AggregateQuery between(final Instant from, final Instant to) {
        return new AggregateQuery(source, filters, from, to, bucket, groups, metrics, limit, excludes, differing,
                transformed, prefixes, times);
    }

    /// @param field      A field filtered on.
    /// @param transforms What is done to its values before they are compared with the filter's (which are given
    ///                   transformed); empty for nothing.
    /// @return The same query with the field transformed, if it filters on it; else as it is.
    AggregateQuery withTransformed(final String field, final List<Transform> transforms) {
        if (NullSafe.isEmptyCollection(transforms) || !filters.containsKey(field)) {
            return this;
        }
        final Map<String, List<Transform>> more = new LinkedHashMap<>(transformed);
        more.put(field, List.copyOf(transforms));
        return new AggregateQuery(source, filters, from, to, bucket, groups, metrics, limit, excludes, differing,
                more, prefixes, times);
    }

    /// @param field  A field.
    /// @param prefix What its value must start with.
    /// @return The same query, its documents only those whose field starts with the prefix.
    AggregateQuery withPrefix(final String field, final String prefix) {
        final Map<String, String> more = new LinkedHashMap<>(prefixes);
        more.put(field, prefix);
        return new AggregateQuery(source, filters, from, to, bucket, groups, metrics, limit, excludes, differing,
                transformed, more, times);
    }

    /// @param within The times of day a document's time must fall in.
    /// @return The same query, its documents only those at those times.
    AggregateQuery withTimes(final TimesOfDay within) {
        return new AggregateQuery(source, filters, from, to, bucket, groups, metrics, limit, excludes, differing,
                transformed, prefixes, within);
    }

    /// @return The times within the range its documents must fall in, as ranges of time, in order: those of its
    /// times of day ([TimesOfDay#ranges]); null where any time in the range will do.
    List<TimesOfDay.Range> timeRanges() {
        return times == null
                ? null
                : times.ranges(from, to);
    }

    /// @param index A group field's place.
    /// @return Its column's name.
    static String groupColumn(final int index) {
        return GROUP_PREFIX + index;
    }


    // --------------------------------------------------------------------------------


    /// A time bucket, in the person's zone.
    enum Bucket {
        /// No bucket.
        NONE,
        /// The hour: its column holds the hour's start as an ISO instant (UTC).
        HOUR,
        /// The day in the person's zone: its column holds the date, `yyyy-MM-dd`.
        DAY
    }


    // --------------------------------------------------------------------------------


    /// What a metric is.
    enum Kind {
        /// The documents.
        COUNT,
        /// The sum of a numeric field.
        SUM,
        /// The distinct values of a field.
        DISTINCT,
        /// The earliest time (an ISO instant, UTC).
        MIN_TIME,
        /// The latest time (an ISO instant, UTC).
        MAX_TIME,
        /// One document's `StreamId:EventId`.
        ONE_EVENT,
        /// The centroid of a geo point field, `POINT (longitude latitude)` (ES|QL only).
        CENTROID
    }


    // --------------------------------------------------------------------------------


    /// A metric each group gives.
    ///
    /// @param kind  What it is.
    /// @param field The field it is of; null for a count or times (the time field), or the ids.
    /// @param name  Its column's name: letters, digits and underscores.
    record Metric(Kind kind, String field, String name) {

    }


    // --------------------------------------------------------------------------------


    /// An index aggregated.
    ///
    /// @param doc       Its document.
    /// @param timeField Its time field.
    /// @param elastic   True for an Elastic Index (ES|QL), false for any other (StroomQL).
    record Source(DocRef doc, String timeField, boolean elastic) {

        /// @return Its name, or uuid if it has none.
        String name() {
            return NullSafe.nonBlankStringElse(doc.getName(), doc.getUuid());
        }
    }


    // --------------------------------------------------------------------------------


    /// Times of day in a zone, each on some days of the week, e.g. 08:00 to 08:30 on Monday to Friday.
    ///
    /// @param zone  The zone the times of day are in.
    /// @param parts The times, each on its days; together, a document at any of them.
    record TimesOfDay(ZoneId zone, List<Part> parts) {

        /// Copies the list.
        TimesOfDay {
            parts = List.copyOf(NullSafe.list(parts));
        }

        /// The times as ranges of time between two instants: a range for each part on each day of its days, in the
        /// zone, clipped to the instants; ranges that meet or overlap joined, in order.
        ///
        /// @param from The start (inclusive).
        /// @param to   The end (exclusive).
        /// @return The ranges; empty where no part falls between them.
        List<Range> ranges(final Instant from, final Instant to) {
            final List<Range> ranges = new ArrayList<>();
            final LocalDate last = ZonedDateTime.ofInstant(to, zone).toLocalDate();
            for (LocalDate date = ZonedDateTime.ofInstant(from, zone).toLocalDate(); !date.isAfter(last);
                    date = date.plusDays(1)) {
                for (final Part part : parts) {
                    if (!part.days().contains(date.getDayOfWeek())) {
                        continue;
                    }
                    final Instant start = max(from, date.atTime(part.from()).atZone(zone).toInstant());
                    final Instant end = min(to, part.to() == null
                            ? date.plusDays(1).atStartOfDay(zone).toInstant()
                            : date.atTime(part.to()).atZone(zone).toInstant());
                    if (start.isBefore(end)) {
                        ranges.add(new Range(start, end));
                    }
                }
            }
            ranges.sort(Comparator.comparing(Range::from));
            final List<Range> joined = new ArrayList<>();
            for (final Range range : ranges) {
                if (!joined.isEmpty() && !joined.getLast().to().isBefore(range.from())) {
                    final Range previous = joined.removeLast();
                    joined.add(new Range(previous.from(), max(previous.to(), range.to())));
                } else {
                    joined.add(range);
                }
            }
            return joined;
        }

        /// @return The times as a cache key's part: the zone and each part.
        String key() {
            return zone.getId() + " " + parts.stream().map(Part::text).toList();
        }

        private static Instant max(final Instant a, final Instant b) {
            return a.isAfter(b)
                    ? a
                    : b;
        }

        private static Instant min(final Instant a, final Instant b) {
            return a.isBefore(b)
                    ? a
                    : b;
        }


        // --------------------------------------------------------------------------------


        /// A time of day on some days of the week.
        ///
        /// @param days The days.
        /// @param from The time it starts (inclusive).
        /// @param to   The time it ends (exclusive), after the start; null for the day's end.
        record Part(Set<DayOfWeek> days, LocalTime from, LocalTime to) {

            /// Copies the days, in order.
            Part {
                days = Collections.unmodifiableSet(EnumSet.copyOf(days));
            }

            /// @return It as written, e.g. `[MONDAY, TUESDAY] 08:00-08:30`.
            String text() {
                return days + " " + from + "-" + (to == null
                        ? "24:00"
                        : to);
            }
        }


        // --------------------------------------------------------------------------------


        /// A range of time.
        ///
        /// @param from Its start (inclusive).
        /// @param to   Its end (exclusive).
        record Range(Instant from, Instant to) {

        }
    }
}
