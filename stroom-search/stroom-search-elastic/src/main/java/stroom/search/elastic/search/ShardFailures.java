/*
 * Copyright 2027 Crown Copyright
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

package stroom.search.elastic.search;

import stroom.util.shared.NullSafe;

import co.elastic.clients.elasticsearch._types.ErrorCause;
import co.elastic.clients.elasticsearch._types.ShardFailure;
import co.elastic.clients.elasticsearch._types.ShardStatistics;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/// Reads the shards that failed from an Elasticsearch response's `_shards`, each failing index and reason once, as
/// [#message]. Elasticsearch answers a search, count or aggregation with the other shards' hits when some shards fail
/// (unless `allow_partial_search_results` is false), so a reader that doesn't look gives a short answer with no
/// warning.
public final class ShardFailures {

    /// How every message saying some shards failed starts.
    public static final String PREFIX = "Elasticsearch couldn't search ";

    private ShardFailures() {
        // Static only.
    }

    /// @param failed How many shards failed.
    /// @param total  How many shards the search went to.
    /// @param index  The index the failure was on, or null when Elasticsearch didn't say.
    /// @param reason Elasticsearch's reason, or null when it gave none.
    /// @return The message, e.g. `Elasticsearch couldn't search 1 of 3 shards, so the results leave out their
    /// documents: index 'logs-b': [nested] failed to find nested object under path [user.roles]`.
    public static String message(final long failed, final long total, final String index, final String reason) {
        final StringBuilder sb = new StringBuilder(PREFIX)
                .append(failed)
                .append(" of ")
                .append(total)
                .append(" shards, so the results leave out their documents");
        final boolean hasIndex = NullSafe.isNonBlankString(index);
        final boolean hasReason = NullSafe.isNonBlankString(reason);
        if (hasIndex || hasReason) {
            sb.append(":");
        }
        if (hasIndex) {
            sb.append(" index '").append(index.strip()).append("'");
        }
        if (hasReason) {
            sb.append(hasIndex
                    ? ": "
                    : " ").append(reason.strip());
        }
        return sb.toString();
    }

    /// @param shards A response's shard statistics, or null.
    /// @return A message for each failing index and reason, in the order Elasticsearch gave them; empty when no
    /// shard failed.
    public static List<String> messages(final ShardStatistics shards) {
        if (shards == null) {
            return List.of();
        }
        final long failed = NullSafe.getOrElse(shards.failed(), Number::longValue, 0L);
        if (failed <= 0) {
            return List.of();
        }
        final long total = NullSafe.getOrElse(shards.total(), Number::longValue, 0L);
        final List<Failure> failures = new ArrayList<>();
        for (final ShardFailure failure : NullSafe.list(shards.failures())) {
            failures.add(new Failure(failure.index(), reason(failure.reason())));
        }
        return messages(failed, total, failures);
    }

    /// @param shards A response's `_shards` object, or null or missing.
    /// @return A message for each failing index and reason, in the order Elasticsearch gave them; empty when no
    /// shard failed.
    public static List<String> messages(final JsonNode shards) {
        if (shards == null || !shards.isObject()) {
            return List.of();
        }
        final long failed = shards.path("failed").asLong(0);
        if (failed <= 0) {
            return List.of();
        }
        final List<Failure> failures = new ArrayList<>();
        for (final JsonNode failure : shards.path("failures")) {
            final JsonNode reason = failure.path("reason");
            failures.add(new Failure(text(failure.path("index")), reason.isObject()
                    ? NullSafe.nonBlankStringElse(text(reason.path("reason")), text(reason.path("type")))
                    : text(reason)));
        }
        return messages(failed, shards.path("total").asLong(0), failures);
    }

    private static List<String> messages(final long failed, final long total, final List<Failure> failures) {
        final Set<String> messages = new LinkedHashSet<>();
        for (final Failure failure : failures) {
            messages.add(message(failed, total, failure.index(), failure.reason()));
        }
        if (messages.isEmpty()) {
            messages.add(message(failed, total, null, null));
        }
        return List.copyOf(messages);
    }

    private static String reason(final ErrorCause cause) {
        return cause == null
                ? null
                : NullSafe.nonBlankStringElse(cause.reason(), cause.type());
    }

    private static String text(final JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull()
                ? null
                : node.asString();
    }

    // One shard failure: its index and Elasticsearch's reason, either null where not given.
    private record Failure(String index, String reason) {

    }
}
