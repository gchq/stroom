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

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
                      Map<String, String> prefixes) {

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
                transformed, prefixes);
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
                more, prefixes);
    }

    /// @param field  A field.
    /// @param prefix What its value must start with.
    /// @return The same query, its documents only those whose field starts with the prefix.
    AggregateQuery withPrefix(final String field, final String prefix) {
        final Map<String, String> more = new LinkedHashMap<>(prefixes);
        more.put(field, prefix);
        return new AggregateQuery(source, filters, from, to, bucket, groups, metrics, limit, excludes, differing,
                transformed, more);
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
}
