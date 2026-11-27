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

package stroom.ai.api;

import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/// Reads a grouped aggregate of an Elastic Index document's events a page at a time, in key order, as the user: a
/// composite aggregation (terms on fields, and the time field by hour or day) with metrics in each group, paged by
/// its `after_key`, so a caller reads every group however many there are (never bounded by ES|QL's 10,000 rows or
/// Elasticsearch's `max_buckets`), holding a page at a time; and an approximate count of a field's distinct values,
/// to say how large a read will be before it starts. It only reads: nothing in Elasticsearch is changed.
/// Implemented by Stroom's Elasticsearch module, which needs Use on the Elastic Index document (as a search does) and
/// queries with its cluster's connection.
///
/// Paged and stateless: each call takes and gives its own position, so the caller drives the paging and stops at any
/// page. Every call checks Use on its document again, takes its own time limit and a stop flag (a request in flight
/// when the flag is set is cancelled in Elasticsearch). The caller audits what it reads, as Stroom audits a search
/// where it is asked for.
///
/// As with [ElasticEsql], the events' streams aren't looked up: the counts come straight from Elasticsearch, and may
/// be of streams the user can't see, or that are no longer in Stroom. The caller says so.
public interface ElasticAggregatePages {

    /// The most groups one page may hold.
    int MAX_PAGE = 10_000;

    /// The most values a terms condition may hold, as Elasticsearch's own default (`index.max_terms_count`).
    int MAX_TERMS = 65_536;

    /// Reads a page of groups, in the order of the groups' keys (each key field ascending, in the order given).
    ///
    /// @param request What is read, the groups and metrics, the key to read after, the page's size and time limit.
    /// @return The groups, each with its events and metrics, and the key to read the next page after (null at the
    /// end).
    /// @throws Refusal saying why it wasn't read, or why Elasticsearch refused it.
    /// @throws stroom.util.shared.PermissionException if the user may not use the document.
    Page page(PageRequest request);

    /// Counts a field's distinct values over what is read (approximately, as Elasticsearch's `cardinality` does:
    /// exact to a few thousand, within a few percent past that), with the events counted.
    ///
    /// @param request What is read, the field, the time limit and the stop flag.
    /// @return The count of distinct values and of events.
    /// @throws Refusal saying why it wasn't counted.
    /// @throws stroom.util.shared.PermissionException if the user may not use the document.
    Count distinct(CountRequest request);


    // --------------------------------------------------------------------------------


    /// Why a read wasn't made, or failed.
    enum Reason {
        /// The document doesn't exist.
        NOT_FOUND,
        /// The document has no index name or cluster.
        NOT_QUERYABLE,
        /// The document has no time field, which the time range and a time group read.
        NO_TIME_FIELD,
        /// A field can't be grouped by: e.g. a text field without a keyword subfield, or a nested field.
        FIELD_NOT_USABLE,
        /// Elasticsearch doesn't know a field the request names.
        UNKNOWN_FIELD,
        /// The filter can't be used, e.g. it has a vector search.
        FILTER_NOT_SUPPORTED,
        /// The request can't be read: e.g. no group, a metric without a field, more terms than allowed.
        INVALID,
        /// The read took longer than it may.
        TIMEOUT,
        /// The caller stopped the read while it ran (e.g. the user stopped the chat): it was cancelled in
        /// Elasticsearch.
        STOPPED,
        /// The cluster is short of memory or overloaded right now: the same read may work shortly.
        CLUSTER_BUSY,
        /// The read needs more memory than Elasticsearch allows it: it must ask for less.
        TOO_MUCH_MEMORY,
        /// Elasticsearch refused the read for another reason, given in its own words.
        REFUSED,
        /// The cluster couldn't be reached, or its answer couldn't be read.
        CLUSTER_ERROR
    }


    // --------------------------------------------------------------------------------


    /// The time bucket of a time group: the document's time field cut into hours or days.
    enum Interval {
        /// The hour: its key is the hour's start, in milliseconds since the epoch (a `Long`).
        HOUR,
        /// The day in the request's time zone: its key is the date, `yyyy-MM-dd` (a `String`).
        DAY
    }


    // --------------------------------------------------------------------------------


    /// What a metric is. Every group also gives its events (its `doc_count`).
    enum MetricKind {
        /// The sum of a numeric field: a `Double`.
        SUM,
        /// The distinct values of a field (approximately, as `cardinality` counts them): a `Long`.
        DISTINCT,
        /// The earliest value of a field (the time field for the earliest time): a date as an ISO 8601 instant
        /// (`String`), a number as a `Double`; null where no event has one.
        MIN,
        /// The latest value of a field, as [#MIN].
        MAX,
        /// The centroid of a geo point field: a list of the longitude then the latitude (`Double`s); null where no
        /// event has one.
        CENTROID,
        /// The fields named of the group's earliest event (by the time field): a map of each field's first value
        /// (`String`, `Long`, `Double` or `Boolean`), a field the event lacks left out.
        FIRST_EVENT
    }


    // --------------------------------------------------------------------------------


    /// One key field of the groups.
    ///
    /// @param name     Its name in the key (letters, digits and underscores).
    /// @param field    The field grouped by, as the document's mapping names it; null for the time field.
    /// @param interval The time bucket where it groups by the time field; null for a field's values (`terms`).
    record Group(String name, String field, Interval interval) {

        /// A group by a field's values.
        ///
        /// @param name  Its name in the key.
        /// @param field The field.
        /// @return The group.
        public static Group terms(final String name, final String field) {
            return new Group(name, field, null);
        }

        /// A group by the time field.
        ///
        /// @param name     Its name in the key.
        /// @param interval The bucket.
        /// @return The group.
        public static Group time(final String name, final Interval interval) {
            return new Group(name, null, interval);
        }
    }


    // --------------------------------------------------------------------------------


    /// A metric each group gives.
    ///
    /// @param name   Its name in the group's values (letters, digits and underscores).
    /// @param kind   What it is.
    /// @param fields The field it is of (one); for [MetricKind#FIRST_EVENT] the fields to give; empty for
    ///               [MetricKind#MIN] and [MetricKind#MAX] of the time field.
    record Metric(String name, MetricKind kind, List<String> fields) {

        /// Copies the list.
        public Metric {
            fields = fields == null
                    ? List.of()
                    : List.copyOf(fields);
        }

        /// @param name  Its name.
        /// @param kind  What it is.
        /// @param field The field it is of, or null for the time field.
        /// @return The metric.
        public static Metric of(final String name, final MetricKind kind, final String field) {
            return new Metric(name, kind, field == null
                    ? List.of()
                    : List.of(field));
        }
    }


    // --------------------------------------------------------------------------------


    /// The events read.
    ///
    /// @param index  The Elastic Index document.
    /// @param filter A Stroom expression the events must match (as a search's expression is), or null.
    /// @param terms  Each field's values an event must hold one of (exact terms), all fields together; empty for
    ///               none. At most [#MAX_TERMS] values a field.
    /// @param from   The time range's start on the document's time field (inclusive), or null for none.
    /// @param to     Its end (exclusive), or null for none.
    /// @param within Times on the document's time field an event must fall in one of, as well as the time range
    ///               (e.g. part of an hour on each of some days); empty for any time in the range.
    record Scope(DocRef index,
                 ExpressionOperator filter,
                 Map<String, List<Object>> terms,
                 Instant from,
                 Instant to,
                 List<TimeRange> within) {

        /// Copies the terms and the times.
        public Scope {
            final Map<String, List<Object>> copied = new LinkedHashMap<>();
            if (terms != null) {
                terms.forEach((field, values) -> copied.put(field, values == null
                        ? List.of()
                        : Collections.unmodifiableList(new ArrayList<>(values))));
            }
            terms = Collections.unmodifiableMap(copied);
            within = within == null
                    ? List.of()
                    : List.copyOf(within);
        }

        /// Any time in the range.
        ///
        /// @param index  The Elastic Index document.
        /// @param filter A Stroom expression the events must match, or null.
        /// @param terms  Each field's values an event must hold one of; empty for none.
        /// @param from   The time range's start (inclusive), or null for none.
        /// @param to     Its end (exclusive), or null for none.
        public Scope(final DocRef index,
                     final ExpressionOperator filter,
                     final Map<String, List<Object>> terms,
                     final Instant from,
                     final Instant to) {
            this(index, filter, terms, from, to, List.of());
        }
    }


    // --------------------------------------------------------------------------------


    /// A range of times on the document's time field.
    ///
    /// @param from Its start (inclusive).
    /// @param to   Its end (exclusive).
    record TimeRange(Instant from, Instant to) {

    }


    // --------------------------------------------------------------------------------


    /// A page of groups to read.
    ///
    /// @param scope     The events read.
    /// @param groups    The key fields, in the order the groups are sorted by (at least one).
    /// @param metrics   What each group gives besides its events; empty for its events alone.
    /// @param timeZone  The zone a day group's days are in (a zone id or an offset), or null for UTC.
    /// @param after     The key the page starts after (a value by group name), as the last page gave it; null for
    ///                  the first page.
    /// @param size      The most groups; at most [#MAX_PAGE].
    /// @param timeLimit How long the page may take, or null for none.
    /// @param stopped   True once the caller wants the read stopped; null for never.
    record PageRequest(Scope scope,
                       List<Group> groups,
                       List<Metric> metrics,
                       String timeZone,
                       Map<String, Object> after,
                       int size,
                       Duration timeLimit,
                       BooleanSupplier stopped) {

        /// Copies the lists and the key; a null `stopped` is never stopped.
        public PageRequest {
            groups = groups == null
                    ? List.of()
                    : List.copyOf(groups);
            metrics = metrics == null
                    ? List.of()
                    : List.copyOf(metrics);
            after = after == null
                    ? null
                    : Collections.unmodifiableMap(new LinkedHashMap<>(after));
            stopped = stopped == null
                    ? () -> false
                    : stopped;
        }
    }


    // --------------------------------------------------------------------------------


    /// One group of a page.
    ///
    /// @param key    Its key: a value by group name (a `String`, `Long`, `Double` or `Boolean`; a day as
    ///               `yyyy-MM-dd`, an hour in milliseconds since the epoch).
    /// @param events Its events.
    /// @param values Each metric's value by name (see [MetricKind]); a metric with no value is null.
    record Bucket(Map<String, Object> key, long events, Map<String, Object> values) {

        /// Copies the maps.
        public Bucket {
            key = key == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(key));
            values = values == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }
    }


    // --------------------------------------------------------------------------------


    /// A page of groups.
    ///
    /// @param buckets The groups, in key order.
    /// @param after   The key to read the next page after, or null if there are no more.
    /// @param query   The request's body as sent, for the caller's audit.
    /// @param tookMs  How long Elasticsearch took, in milliseconds.
    record Page(List<Bucket> buckets, Map<String, Object> after, String query, long tookMs) {

        /// Copies the list and the key.
        public Page {
            buckets = buckets == null
                    ? List.of()
                    : List.copyOf(buckets);
            after = after == null
                    ? null
                    : Collections.unmodifiableMap(new LinkedHashMap<>(after));
        }
    }


    // --------------------------------------------------------------------------------


    /// A count of a field's distinct values.
    ///
    /// @param scope     The events read.
    /// @param field     The field.
    /// @param timeLimit How long the count may take, or null for none.
    /// @param stopped   True once the caller wants the count stopped; null for never.
    record CountRequest(Scope scope, String field, Duration timeLimit, BooleanSupplier stopped) {

        /// A null `stopped` is never stopped.
        public CountRequest {
            stopped = stopped == null
                    ? () -> false
                    : stopped;
        }
    }


    // --------------------------------------------------------------------------------


    /// What a count gave.
    ///
    /// @param distinct The field's distinct values (approximate past a few thousand).
    /// @param events   The events read (exact).
    /// @param query    The request's body as sent, for the caller's audit.
    /// @param tookMs   How long Elasticsearch took, in milliseconds.
    record Count(long distinct, long events, String query, long tookMs) {

    }


    // --------------------------------------------------------------------------------


    /// A read that wasn't made, or that Elasticsearch refused, with why.
    class Refusal extends RuntimeException {

        private final Reason reason;
        private final List<String> names;

        /// @param reason  Why.
        /// @param message What to tell the caller.
        /// @param names   What the refusal is about, e.g. the unknown fields; null for none.
        public Refusal(final Reason reason, final String message, final List<String> names) {
            super(message);
            this.reason = reason;
            this.names = names == null
                    ? List.of()
                    : List.copyOf(names);
        }

        /// @param reason  Why.
        /// @param message What to tell the caller.
        public Refusal(final Reason reason, final String message) {
            this(reason, message, null);
        }

        /// @return Why.
        public Reason reason() {
            return reason;
        }

        /// @return What the refusal is about; empty for none.
        public List<String> names() {
            return names;
        }
    }
}
