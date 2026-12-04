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
import stroom.query.api.TimeRange;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/// Runs an ES|QL query on the index of an Elastic Index document, as the user: totals, top N and grouped questions
/// answered by Elasticsearch itself, rather than by scrolling every document through Stroom. It only reads: nothing
/// in Elasticsearch is changed. Implemented by Stroom's Elasticsearch module, which needs Use on the Elastic Index
/// document (as a search does) and queries with its cluster's connection.
///
/// The caller gives only the commands after `FROM` (e.g. `| WHERE ... | STATS ... BY ...`): `FROM` and the index
/// are written from the document, so a query can't reach another index. Only commands that work on the rows already
/// read are allowed. A query reads only the fields the document lists, as a Stroom search does: one naming any other
/// field (e.g. one of a type Stroom doesn't support) is refused with [Reason#UNKNOWN_FIELD]. The caller audits the
/// query, as Stroom audits a search where it is asked for.
///
/// Unlike a Stroom search, which drops the hits of streams the user can't see or that are no longer in Stroom, a
/// query doesn't look its documents' streams up (for speed, as agents ask many in turn): its counts and sums come
/// straight from Elasticsearch, so they can differ from a search's or a dashboard's. The caller says so.
public interface ElasticEsql {

    /// The most rows a query may return, as Elasticsearch's own cap (`esql.query.result_truncation_max_size`).
    int MAX_ROWS = 10_000;

    /// Runs a query.
    ///
    /// @param request The index, the commands after `FROM`, and any filter, time range, row limit and time limit.
    /// @return The columns and rows, how long it took, the query run, and whether the rows were cut short.
    /// @throws Refusal saying why it wasn't run, or why Elasticsearch refused it, with what to do instead.
    /// @throws stroom.util.shared.PermissionException if the user may not use the Elastic Index document.
    Result query(Request request);

    /// Whether ES|QL can be used on an Elastic Index document's index, for saying so before a query: the user may
    /// use the document and its cluster is 8.14 or later. Never fails: a document that can't be read or a cluster
    /// that can't be reached is empty.
    ///
    /// @param index The Elastic Index document.
    /// @return The cluster's version, or empty if ES|QL can't be used on it, or that isn't known.
    Optional<String> esqlVersion(DocRef index);


    // --------------------------------------------------------------------------------


    /// Why a query wasn't run, or failed.
    enum Reason {
        /// The Elastic Index document doesn't exist.
        NOT_FOUND,
        /// The document has no index name or cluster, its index name can't be written in `FROM`, or it lists no
        /// fields (or none ES|QL reads).
        NOT_QUERYABLE,
        /// A command that isn't allowed, or isn't known: e.g. `FROM` naming an index, `ENRICH` or `LOOKUP JOIN`.
        COMMAND_NOT_ALLOWED,
        /// The commands can't be read: e.g. an unterminated string or comment, or a `LIMIT` that isn't a number.
        INVALID,
        /// The caller stopped the query while it ran (e.g. the user stopped the chat): it was cancelled in
        /// Elasticsearch.
        STOPPED,
        /// The cluster is short of memory or overloaded right now (a transient circuit breaker, or a rejected
        /// execution): the same query may work shortly.
        CLUSTER_BUSY,
        /// The query needs more memory than Elasticsearch allows it (a permanent circuit breaker, or the request
        /// breaker): it must ask for less, not be run again as it is.
        TOO_MUCH_MEMORY,
        /// A column the query names isn't one of the fields the document lists, nor made by the query
        /// ([Refusal#names()] has them).
        UNKNOWN_FIELD,
        /// The query groups by a text field that has a keyword sub-field to group by instead ([Refusal#names()]
        /// has the text field, then the sub-field).
        TEXT_GROUPING,
        /// The filter can't be used: e.g. it has a vector search, which ES|QL's filter can't take.
        FILTER_NOT_SUPPORTED,
        /// The cluster is older than 8.14, the first with ES|QL generally available.
        CLUSTER_TOO_OLD,
        /// The query took longer than it may.
        TIMEOUT,
        /// Elasticsearch refused the query for another reason, given in its own words.
        REFUSED,
        /// The cluster couldn't be reached, or its answer couldn't be read.
        CLUSTER_ERROR
    }


    // --------------------------------------------------------------------------------


    /// A query to run.
    ///
    /// @param index      The Elastic Index document.
    /// @param pipeline   The ES|QL commands after `FROM`, e.g. `| STATS n = COUNT(*) BY user.name | SORT n DESC`;
    ///                   the leading `|` may be left out. Empty for the rows as they are.
    /// @param filter     A Stroom expression the documents must match, as a search's expression is, or null.
    /// @param timeRange  A time range on the document's time field, or null.
    /// @param limit      The most rows to return, or null for the configured default; at most [#MAX_ROWS].
    /// @param timeLimit  How long the query may take, or null for the configured limit (never longer).
    /// @param countTotal True to count, when the rows are cut short by the limit, how many rows the query gives
    ///                   without its limits (for `STATS ... BY`, the number of groups), with a second query.
    /// @param stopped    True once the caller wants the query stopped (e.g. the user stopped the chat), asked
    ///                   while it runs; null for never. A query stopped is cancelled in Elasticsearch, and refused
    ///                   with [Reason#STOPPED].
    /// @param timeZone   The time zone the query's own date work is in (Elasticsearch's `time_zone`: what
    ///                   `DATE_TRUNC`, `DATE_EXTRACT`, a date without an offset and the rows' dates are in), a zone
    ///                   id or an offset, e.g. `Australia/Canberra`; null for UTC. A cluster that refuses it runs the
    ///                   query in UTC, as [Result#timeZone] says.
    record Request(DocRef index,
                   String pipeline,
                   ExpressionOperator filter,
                   TimeRange timeRange,
                   Integer limit,
                   Duration timeLimit,
                   boolean countTotal,
                   BooleanSupplier stopped,
                   String timeZone) {

        /// A null `stopped` is never stopped.
        public Request {
            stopped = stopped == null
                    ? () -> false
                    : stopped;
        }

        /// @return A builder for a query in UTC, never stopped by its caller (only by its time limit), with no
        ///         filter, time range, row limit or time limit of its own, that doesn't count its total.
        public static Builder builder() {
            return new Builder();
        }

        /// @return A builder holding this query's values, to derive another query from it.
        public Builder copy() {
            return new Builder()
                    .index(index)
                    .pipeline(pipeline)
                    .filter(filter)
                    .timeRange(timeRange)
                    .limit(limit)
                    .timeLimit(timeLimit)
                    .countTotal(countTotal)
                    .stopped(stopped)
                    .timeZone(timeZone);
        }


        // --------------------------------------------------------------------------------


        /// Builds a [Request]; each value starts at its default (null, or false for `countTotal`).
        public static final class Builder {

            private DocRef index;
            private String pipeline;
            private ExpressionOperator filter;
            private TimeRange timeRange;
            private Integer limit;
            private Duration timeLimit;
            private boolean countTotal;
            private BooleanSupplier stopped;
            private String timeZone;

            private Builder() {
            }

            /// @param index The Elastic Index document.
            /// @return This builder.
            public Builder index(final DocRef index) {
                this.index = index;
                return this;
            }

            /// @param pipeline The ES|QL commands after `FROM`.
            /// @return This builder.
            public Builder pipeline(final String pipeline) {
                this.pipeline = pipeline;
                return this;
            }

            /// @param filter A Stroom expression the documents must match, or null.
            /// @return This builder.
            public Builder filter(final ExpressionOperator filter) {
                this.filter = filter;
                return this;
            }

            /// @param timeRange A time range on the document's time field, or null.
            /// @return This builder.
            public Builder timeRange(final TimeRange timeRange) {
                this.timeRange = timeRange;
                return this;
            }

            /// @param limit The most rows to return, or null for the configured default.
            /// @return This builder.
            public Builder limit(final Integer limit) {
                this.limit = limit;
                return this;
            }

            /// @param timeLimit How long the query may take, or null for the configured limit.
            /// @return This builder.
            public Builder timeLimit(final Duration timeLimit) {
                this.timeLimit = timeLimit;
                return this;
            }

            /// @param countTotal True to count the rows without the limits when they are cut short.
            /// @return This builder.
            public Builder countTotal(final boolean countTotal) {
                this.countTotal = countTotal;
                return this;
            }

            /// @param stopped True once the caller wants the query stopped; null for never.
            /// @return This builder.
            public Builder stopped(final BooleanSupplier stopped) {
                this.stopped = stopped;
                return this;
            }

            /// @param timeZone The time zone the query's own date work is in, or null for UTC.
            /// @return This builder.
            public Builder timeZone(final String timeZone) {
                this.timeZone = timeZone;
                return this;
            }

            /// @return The query.
            public Request build() {
                return new Request(index, pipeline, filter, timeRange, limit, timeLimit, countTotal, stopped,
                        timeZone);
            }
        }
    }


    // --------------------------------------------------------------------------------


    /// A column of the result.
    ///
    /// @param name Its name.
    /// @param type Its ES|QL type, e.g. `long`, `keyword`, `date`.
    record Column(String name, String type) {

    }


    // --------------------------------------------------------------------------------


    /// What a query gave.
    ///
    /// @param query       The ES|QL query run, `FROM` and the limit included, as the caller wrote it: without the
    ///                    `KEEP` of the document's fields run straight after `FROM` (it can name hundreds).
    /// @param indexName   The index (or pattern) the query read, from the document.
    /// @param columns     The columns.
    /// @param rows        The rows, each a value per column: a `String`, `Long`, `Double`, `Boolean`,
    ///                    `java.math.BigInteger` or `java.math.BigDecimal`, a list of those for a multi-valued
    ///                    column, or null.
    /// @param tookMs      How long Elasticsearch took, in milliseconds.
    /// @param limit       The most rows the query could return: the lowest `LIMIT` it holds, the one added included.
    /// @param limitNote   What was done to the limit (added, or lowered to the most allowed), or null if nothing.
    /// @param truncated   True if the rows reached the limit, so there may be more.
    /// @param grouped     True if the query's last `STATS` groups its rows (`BY`), so each row is a group.
    /// @param totalRows   How many rows the query gives without its limits (for `STATS ... BY`, the number of
    ///                    groups), counted only when asked and truncated; else null.
    /// @param totalNote   Why the total isn't known when it was asked for, or null.
    /// @param version     The cluster's version.
    /// @param warnings    What Elasticsearch warned of while running the query, in its own words (e.g. that a
    ///                    function met a multi-valued field, so gave null), without the limit it added; empty for
    ///                    none.
    /// @param timeZone    The time zone the query's own date work and the rows' dates were in, as the request
    ///                    gave it; null for UTC (none was asked for, or the cluster refused it).
    /// @param missingFields The fields the document lists that ES|QL can't find in its index, left out of the
    ///                    query, in name order; empty for none.
    record Result(String query,
                  String indexName,
                  List<Column> columns,
                  List<List<Object>> rows,
                  long tookMs,
                  int limit,
                  String limitNote,
                  boolean truncated,
                  boolean grouped,
                  Long totalRows,
                  String totalNote,
                  String version,
                  List<String> warnings,
                  String timeZone,
                  List<String> missingFields) {

        /// Copies the lists, so the result can't be changed.
        public Result {
            warnings = warnings == null
                    ? List.of()
                    : List.copyOf(warnings);
            missingFields = missingFields == null
                    ? List.of()
                    : List.copyOf(missingFields);
            columns = columns == null
                    ? List.of()
                    : List.copyOf(columns);
            rows = rows == null
                    ? List.of()
                    : rows.stream()
                            .map(row -> Collections.unmodifiableList(new ArrayList<>(row)))
                            .toList();
        }

        /// @return A builder for what a query in UTC gave, with no columns, rows, warnings or missing fields.
        public static Builder builder() {
            return new Builder();
        }


        // --------------------------------------------------------------------------------


        /// Builds a [Result]; each value starts empty (null, 0, false, or an empty list).
        public static final class Builder {

            private String query;
            private String indexName;
            private List<Column> columns = List.of();
            private List<List<Object>> rows = List.of();
            private long tookMs;
            private int limit;
            private String limitNote;
            private boolean truncated;
            private boolean grouped;
            private Long totalRows;
            private String totalNote;
            private String version;
            private List<String> warnings = List.of();
            private String timeZone;
            private List<String> missingFields = List.of();

            private Builder() {
            }

            /// @param query The ES|QL query run.
            /// @return This builder.
            public Builder query(final String query) {
                this.query = query;
                return this;
            }

            /// @param indexName The index (or pattern) the query read.
            /// @return This builder.
            public Builder indexName(final String indexName) {
                this.indexName = indexName;
                return this;
            }

            /// @param columns The columns.
            /// @return This builder.
            public Builder columns(final List<Column> columns) {
                this.columns = columns;
                return this;
            }

            /// @param rows The rows.
            /// @return This builder.
            public Builder rows(final List<List<Object>> rows) {
                this.rows = rows;
                return this;
            }

            /// @param tookMs How long Elasticsearch took, in milliseconds.
            /// @return This builder.
            public Builder tookMs(final long tookMs) {
                this.tookMs = tookMs;
                return this;
            }

            /// @param limit The most rows the query could return.
            /// @return This builder.
            public Builder limit(final int limit) {
                this.limit = limit;
                return this;
            }

            /// @param limitNote What was done to the limit, or null.
            /// @return This builder.
            public Builder limitNote(final String limitNote) {
                this.limitNote = limitNote;
                return this;
            }

            /// @param truncated True if the rows reached the limit.
            /// @return This builder.
            public Builder truncated(final boolean truncated) {
                this.truncated = truncated;
                return this;
            }

            /// @param grouped True if the query's last `STATS` groups its rows.
            /// @return This builder.
            public Builder grouped(final boolean grouped) {
                this.grouped = grouped;
                return this;
            }

            /// @param totalRows How many rows the query gives without its limits, or null.
            /// @return This builder.
            public Builder totalRows(final Long totalRows) {
                this.totalRows = totalRows;
                return this;
            }

            /// @param totalNote Why the total isn't known when it was asked for, or null.
            /// @return This builder.
            public Builder totalNote(final String totalNote) {
                this.totalNote = totalNote;
                return this;
            }

            /// @param version The cluster's version.
            /// @return This builder.
            public Builder version(final String version) {
                this.version = version;
                return this;
            }

            /// @param warnings What Elasticsearch warned of.
            /// @return This builder.
            public Builder warnings(final List<String> warnings) {
                this.warnings = warnings;
                return this;
            }

            /// @param timeZone The time zone the query's date work was in, or null for UTC.
            /// @return This builder.
            public Builder timeZone(final String timeZone) {
                this.timeZone = timeZone;
                return this;
            }

            /// @param missingFields The fields the document lists that ES|QL can't find, left out of the
            ///                      query; null or empty for none.
            /// @return This builder.
            public Builder missingFields(final List<String> missingFields) {
                this.missingFields = missingFields;
                return this;
            }

            /// @return What the query gave.
            public Result build() {
                return new Result(query, indexName, columns, rows, tookMs, limit, limitNote, truncated, grouped,
                        totalRows, totalNote, version, warnings, timeZone, missingFields);
            }
        }
    }


    // --------------------------------------------------------------------------------


    /// A query that wasn't run, or that Elasticsearch refused, with why.
    class Refusal extends RuntimeException {

        private final Reason reason;
        private final List<String> names;
        private final String query;

        /// @param reason  Why.
        /// @param message What to tell the caller.
        /// @param names   What the refusal is about, e.g. the unknown columns; null for none.
        public Refusal(final Reason reason, final String message, final List<String> names) {
            this(reason, message, names, null);
        }

        /// @param reason  Why.
        /// @param message What to tell the caller.
        /// @param names   What the refusal is about, e.g. the unknown columns; null for none.
        /// @param query   The query as Elasticsearch was sent it, which the `line L:C` of its refusal counts in;
        ///                null where none was sent.
        public Refusal(final Reason reason, final String message, final List<String> names, final String query) {
            super(message);
            this.reason = reason;
            this.names = names == null
                    ? List.of()
                    : List.copyOf(names);
            this.query = query;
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

        /// @return What the refusal is about, e.g. the unknown columns; empty for none.
        public List<String> names() {
            return names;
        }

        /// @return The query as Elasticsearch was sent it, which the `line L:C` of its refusal counts in; null
        /// where none was sent (or isn't known).
        public String query() {
            return query;
        }

        /// @param sent The query as Elasticsearch was sent it.
        /// @return This refusal, with the query it refused.
        public Refusal withQuery(final String sent) {
            return new Refusal(reason, getMessage(), names, sent);
        }
    }
}
