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
import java.util.List;

/// Counts the documents of an Elastic Index document's index by the fields Elasticsearch left unindexed in them, as
/// its `_ignored` metadata field lists them, as the user: a value its field's type can't take (with
/// `index.mapping.ignore_malformed`), a keyword longer than its `ignore_above`, or a new name past the index's field
/// limit (with `index.mapping.total_fields.ignore_dynamic_beyond_limit`). Each such document is kept, with the
/// field's value in its `_source` but not searchable. Stroom's other readers reach only the fields the document
/// lists, and `_ignored` is none of them.
///
/// It only reads: nothing in Elasticsearch is changed. Implemented by Stroom's Elasticsearch module, which needs Use
/// on the Elastic Index document (as a search does) and reads with its cluster's connection.
public interface ElasticIgnoredFields {

    /// The most field names given, the commonest first.
    int MAX_FIELDS = 100;

    /// Reads the counts.
    ///
    /// @param request The index, and the streams and time range the documents are read from.
    /// @return The documents read, how many have a field left unindexed, and each such field with its count.
    /// @throws Refusal saying why it couldn't be read.
    /// @throws stroom.util.shared.PermissionException if the user may not use the Elastic Index document.
    Result read(Request request);


    // --------------------------------------------------------------------------------


    /// Why a field was left unindexed, from its mapping.
    enum Cause {
        /// Its value is one the field's mapped type can't take (e.g. text in a number field): a type clash, left
        /// out by `ignore_malformed`.
        MALFORMED,
        /// Its value is longer than the keyword field's `ignore_above`.
        TOO_LONG,
        /// The index doesn't map it: a new name past the index's field limit, left out by
        /// `ignore_dynamic_beyond_limit`.
        PAST_FIELD_LIMIT,
        /// Its mapping couldn't be read.
        UNKNOWN
    }


    // --------------------------------------------------------------------------------


    /// Why the counts couldn't be read.
    enum Reason {
        /// No Elastic Index document was given, or it doesn't exist.
        NOT_FOUND,
        /// The document has no index name or cluster.
        NOT_QUERYABLE,
        /// A time range was given, and the document has no time field.
        NO_TIME_FIELD,
        /// The request can't be read: e.g. a time range whose start isn't before its end.
        INVALID,
        /// Elasticsearch couldn't be reached, refused the read, or took longer than it may: in its own words.
        FAILED
    }


    // --------------------------------------------------------------------------------


    /// What to read.
    ///
    /// @param index     The Elastic Index document.
    /// @param streamIds The streams whose documents are read (by the `StreamId` field); empty for every document.
    /// @param from      The earliest time of the document's time field, inclusive; null for no start.
    /// @param to        The latest time, exclusive; null for no end.
    /// @param timeLimit How long the read may take; null for no limit of its own.
    record Request(DocRef index, List<Long> streamIds, Instant from, Instant to, Duration timeLimit) {

        /// Null stream ids are none.
        public Request {
            streamIds = streamIds == null
                    ? List.of()
                    : List.copyOf(streamIds);
        }

        /// @param index     The Elastic Index document.
        /// @param streamIds The streams; null or empty for every document.
        /// @return A request for those streams' documents, at any time, with no time limit.
        public static Request ofStreams(final DocRef index, final List<Long> streamIds) {
            return new Request(index, streamIds, null, null, null);
        }
    }


    // --------------------------------------------------------------------------------


    /// A field left unindexed in some documents.
    ///
    /// @param name      Its name, as the index maps it (e.g. `user.changes.BrowserVersion`).
    /// @param documents How many documents read hold it unindexed.
    /// @param cause     Why, from its mapping.
    /// @param type      Its mapped type (e.g. `long`), or null where it isn't mapped or that isn't known.
    record Field(String name, long documents, Cause cause, String type) {

    }


    // --------------------------------------------------------------------------------


    /// What a read gave.
    ///
    /// @param documents        The documents read.
    /// @param ignoredDocuments Those holding at least one field left unindexed.
    /// @param fields           The fields left unindexed, the commonest first, at most [#MAX_FIELDS].
    /// @param more             True where more fields were left unindexed than are given.
    /// @param query            The search's body as sent, for the caller's audit.
    record Result(long documents, long ignoredDocuments, List<Field> fields, boolean more, String query) {

        /// Null fields are none.
        public Result {
            fields = fields == null
                    ? List.of()
                    : List.copyOf(fields);
        }
    }


    // --------------------------------------------------------------------------------


    /// Why the counts couldn't be read, with what to tell the caller.
    class Refusal extends RuntimeException {

        private final Reason reason;

        /// @param reason  Why.
        /// @param message What to tell the caller.
        public Refusal(final Reason reason, final String message) {
            super(message);
            this.reason = reason;
        }

        /// @return Why.
        public Reason reason() {
            return reason;
        }
    }
}
