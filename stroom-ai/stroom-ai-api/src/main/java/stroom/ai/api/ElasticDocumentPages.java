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

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/// Reads the documents of an Elastic Index document's index a page at a time, as the user: each document's own
/// source (only the fields asked for, nested objects and arrays as they are held), in the order of the sort fields,
/// paged by `search_after`. A match on a field inside a nested field is a nested query on its nested path (found from
/// the mapping), which ES|QL can't read; a match on any other field an ordinary term. It only reads: nothing in
/// Elasticsearch is changed. Implemented by Stroom's Elasticsearch module, which needs Use on the Elastic Index
/// document (as a search does) and queries with its cluster's connection.
///
/// Paged and stateless: each call takes and gives its own position, so the caller drives the paging and stops at any
/// page. Every call checks Use on its document again, takes its own time limit and a stop flag (a request in flight
/// when the flag is set is cancelled in Elasticsearch). The caller audits what it reads, as Stroom audits a search
/// where it is asked for. The documents' streams aren't looked up, as with [ElasticEsql].
public interface ElasticDocumentPages {

    /// The most documents one page may hold.
    int MAX_PAGE = 1_000;

    /// The most values one match may hold.
    int MAX_VALUES = 1_000;

    /// The sort field for the order the documents are held in (Elasticsearch's `_doc`): for an index with no time
    /// field, or where the order doesn't matter.
    String DOC_ORDER = "_doc";

    /// Reads a page of documents.
    ///
    /// @param request The index, the matches, the time range, the fields, the order, the position, the page's size
    ///                and time limit.
    /// @return The documents, each with its source, and the position to read the next page after (null at the end).
    /// @throws Refusal saying why it wasn't read, or why Elasticsearch refused it.
    /// @throws stroom.util.shared.PermissionException if the user may not use the document.
    Page page(PageRequest request);

    /// The nested fields of the document's mapping, for a caller to tell whether a field is inside one (which ES|QL
    /// can't read).
    ///
    /// @param index The Elastic Index document.
    /// @return Its nested fields' names, e.g. `Persona.Accounts`; empty for none.
    /// @throws Refusal if the document can't be read.
    /// @throws stroom.util.shared.PermissionException if the user may not use the document.
    Set<String> nestedFields(DocRef index);

    /// The fields of the document's index mapping whose Elasticsearch type Stroom doesn't map to a field type (e.g.
    /// `geo_point`, `flattened`, `binary`), so Stroom lists none of them and no StroomQL search can name them. Read
    /// from the cluster's mapping as it is now (the get-mapping API, which changes nothing). An alias is given with
    /// the type of the field it refers to; containers (`object`, `nested`, `passthrough`) aren't given, their
    /// fields are. Across the concrete indexes a name covers, the first definition of a field is kept, as Stroom
    /// keeps it.
    ///
    /// @param index The Elastic Index document.
    /// @return Each such field's full name (e.g. `source.geo.location`), with its Elasticsearch type, in name
    /// order; empty for none.
    /// @throws Refusal if the document or its mapping can't be read.
    /// @throws stroom.util.shared.PermissionException if the user may not use the document.
    Map<String, String> unmappedFields(DocRef index);


    // --------------------------------------------------------------------------------


    /// Why a read wasn't made, or failed.
    enum Reason {
        /// The document doesn't exist.
        NOT_FOUND,
        /// The document has no index name or cluster.
        NOT_QUERYABLE,
        /// Elasticsearch doesn't know a field the request names.
        UNKNOWN_FIELD,
        /// The request can't be read: e.g. no field to give, a match without values, too many values.
        INVALID,
        /// The read took longer than it may.
        TIMEOUT,
        /// The caller stopped the read while it ran: it was cancelled in Elasticsearch.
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


    /// Documents holding any of a field's values, whatever the case of the value: inside a nested field, a nested
    /// query on its innermost nested path.
    ///
    /// @param field  The field, as the mapping names it (e.g. `Persona.Accounts.Name`).
    /// @param values The values (at least one, at most [#MAX_VALUES]).
    record Match(String field, List<String> values) {

        /// Copies the list.
        public Match {
            values = values == null
                    ? List.of()
                    : List.copyOf(values);
        }
    }


    // --------------------------------------------------------------------------------


    /// A range of a date field.
    ///
    /// @param field The field, or null for the document's time field.
    /// @param from  Its start (inclusive), or null for none.
    /// @param to    Its end (exclusive), or null for none.
    record Range(String field, Instant from, Instant to) {

    }


    // --------------------------------------------------------------------------------


    /// A field the documents are sorted by.
    ///
    /// @param field      The field (a keyword, number or date), [#DOC_ORDER], or null for the document's time
    ///                   field.
    /// @param descending True for the latest or greatest first.
    record Sort(String field, boolean descending) {

    }


    // --------------------------------------------------------------------------------


    /// A page of documents to read.
    ///
    /// @param index     The Elastic Index document.
    /// @param matches   What the documents must hold, every match together; empty for every document.
    /// @param range     A range the documents must be in, or null for none.
    /// @param fields    The fields of each document's source to give (at least one); a nested or object field gives
    ///                  all it holds.
    /// @param sort      The order (at least one field): the last should tell the documents apart, or a page may
    ///                  skip documents sorted alike at its edge.
    /// @param after     The sort values the page starts after, as the last page gave them; null for the first.
    /// @param size      The most documents; at most [#MAX_PAGE].
    /// @param timeLimit How long the page may take, or null for none.
    /// @param stopped   True once the caller wants the read stopped; null for never.
    /// @param ids       The documents' ids the page is limited to (at most [#MAX_PAGE]), e.g. the events a caller
    ///                  already holds; empty for any.
    record PageRequest(DocRef index,
                       List<Match> matches,
                       Range range,
                       List<String> fields,
                       List<Sort> sort,
                       List<Object> after,
                       int size,
                       Duration timeLimit,
                       BooleanSupplier stopped,
                       List<String> ids) {

        /// Copies the lists; a null `stopped` is never stopped.
        public PageRequest {
            matches = matches == null
                    ? List.of()
                    : List.copyOf(matches);
            ids = ids == null
                    ? List.of()
                    : List.copyOf(ids);
            fields = fields == null
                    ? List.of()
                    : List.copyOf(fields);
            sort = sort == null
                    ? List.of()
                    : List.copyOf(sort);
            after = after == null
                    ? null
                    : Collections.unmodifiableList(new ArrayList<>(after));
            stopped = stopped == null
                    ? () -> false
                    : stopped;
        }

        /// @return A builder for a page of any documents, the first, of no documents, with no range, time limit
        ///         or stop.
        public static Builder builder() {
            return new Builder();
        }


        // --------------------------------------------------------------------------------


        /// Builds a [PageRequest]; each value starts empty (null, 0 or an empty list).
        public static final class Builder {

            private DocRef index;
            private List<Match> matches = List.of();
            private Range range;
            private List<String> fields = List.of();
            private List<Sort> sort = List.of();
            private List<Object> after;
            private int size;
            private Duration timeLimit;
            private BooleanSupplier stopped;
            private List<String> ids = List.of();

            private Builder() {
            }

            /// @param index The Elastic Index document.
            /// @return This builder.
            public Builder index(final DocRef index) {
                this.index = index;
                return this;
            }

            /// @param matches What the documents must hold; empty for every document.
            /// @return This builder.
            public Builder matches(final List<Match> matches) {
                this.matches = matches;
                return this;
            }

            /// @param range A range the documents must be in, or null for none.
            /// @return This builder.
            public Builder range(final Range range) {
                this.range = range;
                return this;
            }

            /// @param fields The fields of each document's source to give.
            /// @return This builder.
            public Builder fields(final List<String> fields) {
                this.fields = fields;
                return this;
            }

            /// @param sort The order.
            /// @return This builder.
            public Builder sort(final List<Sort> sort) {
                this.sort = sort;
                return this;
            }

            /// @param after The sort values the page starts after, or null for the first.
            /// @return This builder.
            public Builder after(final List<Object> after) {
                this.after = after;
                return this;
            }

            /// @param size The most documents.
            /// @return This builder.
            public Builder size(final int size) {
                this.size = size;
                return this;
            }

            /// @param timeLimit How long the page may take, or null for none.
            /// @return This builder.
            public Builder timeLimit(final Duration timeLimit) {
                this.timeLimit = timeLimit;
                return this;
            }

            /// @param stopped True once the caller wants the read stopped; null for never.
            /// @return This builder.
            public Builder stopped(final BooleanSupplier stopped) {
                this.stopped = stopped;
                return this;
            }

            /// @param ids The documents' ids the page is limited to; empty for any.
            /// @return This builder.
            public Builder ids(final List<String> ids) {
                this.ids = ids;
                return this;
            }

            /// @return The page to read.
            public PageRequest build() {
                return new PageRequest(index, matches, range, fields, sort, after, size, timeLimit, stopped, ids);
            }
        }
    }


    // --------------------------------------------------------------------------------


    /// One document.
    ///
    /// @param id     Its id.
    /// @param source The fields of its source asked for, as held: a map of names to a `String`, `Long`, `Double`,
    ///               `Boolean`, a map (an object) or a list (an array).
    /// @param index  The concrete index it is in (an index name may be a pattern or alias of several), or null if
    ///               not known.
    record Hit(String id, Map<String, Object> source, String index) {

        /// Copies the map.
        public Hit {
            source = source == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(source));
        }

        /// A document whose concrete index isn't known.
        ///
        /// @param id     Its id.
        /// @param source The fields of its source asked for.
        public Hit(final String id, final Map<String, Object> source) {
            this(id, source, null);
        }
    }


    // --------------------------------------------------------------------------------


    /// A page of documents.
    ///
    /// @param hits   The documents, in order.
    /// @param after  The sort values to read the next page after, or null if there are no more.
    /// @param query  The request's body as sent, for the caller's audit.
    /// @param tookMs How long Elasticsearch took, in milliseconds.
    record Page(List<Hit> hits, List<Object> after, String query, long tookMs) {

        /// Copies the lists.
        public Page {
            hits = hits == null
                    ? List.of()
                    : List.copyOf(hits);
            after = after == null
                    ? null
                    : Collections.unmodifiableList(new ArrayList<>(after));
        }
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
