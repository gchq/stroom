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

package stroom.search.elastic.esql;

import stroom.ai.api.ElasticAggregatePages;
import stroom.ai.api.ElasticIgnoredFields;
import stroom.search.elastic.ElasticClientCache;
import stroom.search.elastic.ElasticClusterStore;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.shared.ElasticIndexConstants;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.security.api.SecurityContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.mapping.Property;
import co.elastic.clients.elasticsearch.indices.GetFieldMappingResponse;
import co.elastic.clients.elasticsearch.indices.get_field_mapping.TypeFieldMappings;
import jakarta.inject.Inject;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// Reads the counts of documents by the fields Elasticsearch left unindexed in them ([ElasticIgnoredFields]), as the
/// user: Use on the Elastic Index document is checked on every call, as for a search, and each call runs with the
/// cluster's connection. Additive: nothing else in Stroom uses it.
///
/// A read is one search: no hits, the documents counted exactly, a `terms` aggregation on `_ignored` and a `filter`
/// aggregation of the documents holding it, the scope's stream ids a `terms` filter on `StreamId` and its time range
/// a `range` filter on the document's time field. Then each field's mapping (`_mapping/field`) says why it was left
/// out: mapped, a value its type can't take, or a keyword too long for its `ignore_above`; not mapped, a name past
/// the field limit.
public class ElasticIgnoredFieldsService implements ElasticIgnoredFields {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ElasticIgnoredFieldsService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /// Elasticsearch's metadata field listing the fields left unindexed in a document.
    static final String IGNORED = "_ignored";
    /// The terms aggregation's name in the body.
    static final String FIELDS = "fields";
    /// The filter aggregation's name in the body.
    static final String ANY = "any";
    // One document: one cluster; a time field only where a time range is given, checked here.
    private static final ElasticDocs.Rules RULES = new ElasticDocs.Rules(null,
            "the fields left unindexed are read from one cluster", null);

    private final SecurityContext securityContext;
    private final ElasticIndexStore elasticIndexStore;
    private final ElasticClusterStore elasticClusterStore;
    private final ElasticClientCache elasticClientCache;

    /// @param securityContext     Checks Use on the index doc, and reads the docs it needs.
    /// @param elasticIndexStore   Reads the index doc.
    /// @param elasticClusterStore Reads its cluster doc.
    /// @param elasticClientCache  Gives a client for the cluster's connection.
    @Inject
    public ElasticIgnoredFieldsService(final SecurityContext securityContext,
                                       final ElasticIndexStore elasticIndexStore,
                                       final ElasticClusterStore elasticClusterStore,
                                       final ElasticClientCache elasticClientCache) {
        this.securityContext = securityContext;
        this.elasticIndexStore = elasticIndexStore;
        this.elasticClusterStore = elasticClusterStore;
        this.elasticClientCache = elasticClientCache;
    }

    @Override
    public Result read(final Request request) {
        Objects.requireNonNull(request, "request");
        if (request.index() == null) {
            throw new Refusal(Reason.NOT_FOUND, "No Elastic Index was given");
        }
        if (request.from() != null && request.to() != null && !request.from().isBefore(request.to())) {
            throw new Refusal(Reason.INVALID, "The time range's start (" + request.from() + ") is not before its "
                                              + "end (" + request.to() + ")");
        }
        final ElasticDocs.Checked docs = ElasticDocs.check(securityContext, elasticIndexStore, elasticClusterStore,
                List.of(request.index()), RULES, (problem, message, names) -> new Refusal(reason(problem),
                        message));
        final ElasticIndexDoc indexDoc = docs.first();
        final String timeField = NullSafe.isBlankString(indexDoc.getTimeField())
                ? null
                : indexDoc.getTimeField().strip();
        if ((request.from() != null || request.to() != null) && timeField == null) {
            throw new Refusal(Reason.NO_TIME_FIELD, "Elastic Index '" + indexDoc.getName() + "' has no time field, "
                                                    + "which the time range is on");
        }
        final String indexName = docs.indexNames().getFirst();
        final ObjectNode body = body(request, timeField);
        final Instant deadline = request.timeLimit() == null
                ? null
                : Instant.now().plus(request.timeLimit());
        return securityContext.useAsReadResult(() -> elasticClientCache.contextResult(
                docs.cluster().getConnection(), client -> {
                    final JsonNode response = search(client, indexName, body, deadline, request.timeLimit());
                    final List<String> names = names(response);
                    final Map<String, Mapped> mappings = names.isEmpty()
                            ? Map.of()
                            : mappings(client, indexName, names);
                    return result(response, mappings, body.toString());
                }));
    }

    /// The search's body: no hits, the documents counted exactly, the scope's filters, the fields in `_ignored`
    /// and the documents holding any.
    ///
    /// @param request   The read asked for.
    /// @param timeField The document's time field, or null.
    /// @return The body.
    static ObjectNode body(final Request request, final String timeField) {
        final ArrayNode filters = MAPPER.createArrayNode();
        if (!request.streamIds().isEmpty()) {
            final ObjectNode on = MAPPER.createObjectNode();
            on.set(ElasticIndexConstants.STREAM_ID, MAPPER.valueToTree(request.streamIds().stream()
                    .distinct()
                    .toList()));
            filters.add(MAPPER.createObjectNode().set("terms", on));
        }
        if (request.from() != null || request.to() != null) {
            final ObjectNode bounds = MAPPER.createObjectNode();
            if (request.from() != null) {
                bounds.put("gte", request.from().toEpochMilli());
            }
            if (request.to() != null) {
                bounds.put("lt", request.to().toEpochMilli());
            }
            bounds.put("format", "epoch_millis");
            final ObjectNode on = MAPPER.createObjectNode();
            on.set(timeField, bounds);
            filters.add(MAPPER.createObjectNode().set("range", on));
        }
        final ObjectNode terms = MAPPER.createObjectNode();
        terms.put("field", IGNORED);
        terms.put("size", MAX_FIELDS);
        final ObjectNode exists = MAPPER.createObjectNode();
        exists.set("exists", MAPPER.createObjectNode().put("field", IGNORED));
        final ObjectNode aggs = MAPPER.createObjectNode();
        aggs.set(FIELDS, MAPPER.createObjectNode().set("terms", terms));
        aggs.set(ANY, MAPPER.createObjectNode().set("filter", exists));
        final ObjectNode bool = MAPPER.createObjectNode();
        bool.set("filter", filters);
        final ObjectNode body = MAPPER.createObjectNode();
        body.put("size", 0);
        body.put("track_total_hits", true);
        body.set("query", MAPPER.createObjectNode().set("bool", bool));
        body.set("aggs", aggs);
        return body;
    }

    /// Reads the counts from the search's answer.
    ///
    /// @param response Elasticsearch's answer.
    /// @param mappings Each field's mapping as read, by name; a field missing from it is [Cause#UNKNOWN].
    /// @param query    The body sent.
    /// @return The counts, the commonest field first.
    static Result result(final JsonNode response, final Map<String, Mapped> mappings, final String query) {
        final JsonNode terms = response.path("aggregations").path(FIELDS);
        final List<Field> fields = new ArrayList<>();
        for (final JsonNode bucket : terms.path("buckets")) {
            final String name = bucket.path("key").asString("");
            if (name.isEmpty()) {
                continue;
            }
            final Mapped mapped = mappings.get(name);
            fields.add(new Field(name, bucket.path("doc_count").asLong(0), cause(mapped), NullSafe.get(mapped,
                    Mapped::type)));
        }
        return new Result(response.path("hits").path("total").path("value").asLong(0),
                response.path("aggregations").path(ANY).path("doc_count").asLong(0), fields,
                terms.path("sum_other_doc_count").asLong(0) > 0, query);
    }

    // The field names the search's answer gives.
    private static List<String> names(final JsonNode response) {
        final List<String> names = new ArrayList<>();
        for (final JsonNode bucket : response.path("aggregations").path(FIELDS).path("buckets")) {
            final String name = bucket.path("key").asString("");
            if (!name.isEmpty()) {
                names.add(name);
            }
        }
        return names;
    }

    /// Why a field was left unindexed, from its mapping.
    ///
    /// @param mapped Its mapping, as read: null where it couldn't be read; [Mapped#NONE] where the index doesn't map
    ///               it.
    /// @return Why.
    static Cause cause(final Mapped mapped) {
        if (mapped == null) {
            return Cause.UNKNOWN;
        }
        if (mapped.type() == null) {
            return Cause.PAST_FIELD_LIMIT;
        }
        return mapped.ignoreAbove() != null
                ? Cause.TOO_LONG
                : Cause.MALFORMED;
    }

    private static JsonNode search(final ElasticsearchClient client,
                                   final String indexName,
                                   final ObjectNode body,
                                   final Instant deadline,
                                   final Duration timeLimit) {
        try {
            return ElasticAggregatePagesService.send(client, ElasticKeyStreamsService.indexPath(indexName)
                                                             + "/_search", body, deadline, timeLimit, () -> false);
        } catch (final ElasticAggregatePages.Refusal e) {
            throw new Refusal(Reason.FAILED, NullSafe.nonBlankStringElse(e.getMessage(), e.reason().name()));
        }
    }

    // Each field's mapping, by name: the index's mapping of the names, every index the name covers (a data stream's
    // backing indices), the first that maps a name giving its type. A name none maps is NONE. Nothing where the
    // mappings can't be read: the fields' causes are then unknown, the counts still given.
    private static Map<String, Mapped> mappings(final ElasticsearchClient client,
                                                final String indexName,
                                                final List<String> names) {
        final List<String> indices = Arrays.stream(indexName.split(","))
                .map(String::strip)
                .filter(name -> !name.isEmpty())
                .toList();
        final GetFieldMappingResponse response;
        try {
            response = client.indices().getFieldMapping(builder -> builder
                    .index(indices)
                    .fields(names));
        } catch (final Exception e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read the mapping of {} in {}: {}", names, indexName,
                    e.getMessage()), e);
            return Map.of();
        }
        final Map<String, Mapped> out = new LinkedHashMap<>();
        for (final TypeFieldMappings index : response.fieldMappings().values()) {
            index.mappings().forEach((name, mapping) -> mapping.mapping().values().stream()
                    .findFirst()
                    .ifPresent(property -> out.putIfAbsent(name, mapped(property))));
        }
        names.forEach(name -> out.putIfAbsent(name, Mapped.NONE));
        return out;
    }

    private static Mapped mapped(final Property property) {
        final String type = property._kind().jsonValue();
        final Integer ignoreAbove;
        if (property.isKeyword()) {
            ignoreAbove = property.keyword().ignoreAbove();
        } else if (property.isWildcard()) {
            ignoreAbove = property.wildcard().ignoreAbove();
        } else if (property.isFlattened()) {
            ignoreAbove = property.flattened().ignoreAbove();
        } else {
            ignoreAbove = null;
        }
        return new Mapped(type, ignoreAbove);
    }

    private static Reason reason(final ElasticDocs.Problem problem) {
        return switch (problem) {
            case NOT_FOUND -> Reason.NOT_FOUND;
            case NOT_QUERYABLE -> Reason.NOT_QUERYABLE;
            case NO_TIME_FIELD -> Reason.NO_TIME_FIELD;
            // Never with one document.
            case DIFFERENT_CLUSTERS, DIFFERENT_TIME_FIELDS -> Reason.INVALID;
        };
    }


    // --------------------------------------------------------------------------------


    /// A field's mapping, as far as why it was left unindexed needs it.
    ///
    /// @param type        Its type, e.g. `long`; null where the index doesn't map it.
    /// @param ignoreAbove Its `ignore_above`, or null for none.
    record Mapped(String type, Integer ignoreAbove) {

        /// Not mapped.
        static final Mapped NONE = new Mapped(null, null);
    }
}
