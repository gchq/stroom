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
import stroom.ai.api.ElasticDocumentPages;
import stroom.ai.api.ElasticEql;
import stroom.docref.DocRef;
import stroom.search.elastic.ElasticClientCache;
import stroom.search.elastic.ElasticClusterStore;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticNativeTypes;
import stroom.search.elastic.shared.UnsupportedTypeException;
import stroom.security.api.SecurityContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.json.JsonData;
import co.elastic.clients.transport.endpoints.BinaryEndpoint;
import co.elastic.clients.transport.endpoints.BinaryResponse;
import jakarta.inject.Inject;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/// Reads the documents of an Elastic Index document a page at a time ([ElasticDocumentPages]), as the user: Use on
/// the document is checked on every call, as for a search, and each call runs with the cluster's connection.
/// Additive: nothing else in Stroom uses it. It also gives the fields of an index's mapping whose type Stroom
/// doesn't map, read with the get-mapping API.
///
/// A page is a search with no scoring: its matches as filters (a match inside a nested field a `nested` query on the
/// innermost nested path holding it, each value a case-insensitive `term`), its range a `range` filter, its ids an
/// `ids` filter, its source
/// limited to the fields asked for, sorted by the sort fields and paged by `search_after`. It is sent, waited for in
/// slices, stopped and cancelled as [ElasticAggregatePagesService] sends a page of aggregates.
public class ElasticDocumentPagesService implements ElasticDocumentPages {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ElasticDocumentPagesService.class);
    private static final String NESTED_TYPE = "nested";
    private static final String OBJECT_TYPE = "object";
    private static final String ALIAS_TYPE = "alias";
    // Fields holding other fields, which are given in their place.
    private static final Set<String> CONTAINER_TYPES = Set.of(OBJECT_TYPE, NESTED_TYPE, "passthrough");
    // One document: one cluster; a time field only where a read needs it, checked here.
    private static final ElasticDocs.Rules RULES = new ElasticDocs.Rules(null,
            "documents are read from one cluster", null);

    private final SecurityContext securityContext;
    private final ElasticIndexStore elasticIndexStore;
    private final ElasticClusterStore elasticClusterStore;
    private final ElasticClientCache elasticClientCache;

    /// @param securityContext     Checks Use on the index doc, and reads the docs it needs.
    /// @param elasticIndexStore   Reads the index doc.
    /// @param elasticClusterStore Reads its cluster doc.
    /// @param elasticClientCache  Gives a client for the cluster's connection.
    @Inject
    public ElasticDocumentPagesService(final SecurityContext securityContext,
                                       final ElasticIndexStore elasticIndexStore,
                                       final ElasticClusterStore elasticClusterStore,
                                       final ElasticClientCache elasticClientCache) {
        this.securityContext = securityContext;
        this.elasticIndexStore = elasticIndexStore;
        this.elasticClusterStore = elasticClusterStore;
        this.elasticClientCache = elasticClientCache;
    }

    @Override
    public Page page(final PageRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.index() == null) {
            throw new Refusal(Reason.INVALID, "No Elastic Index was given");
        }
        final ElasticDocs.Checked docs = ElasticDocs.check(securityContext, elasticIndexStore, elasticClusterStore,
                List.of(request.index()), RULES, (problem, message, names) -> new Refusal(reason(problem), message,
                        names));
        final ElasticIndexDoc indexDoc = docs.first();
        final ObjectNode body = body(indexDoc, ElasticEqlService.fields(indexDoc),
                ElasticKeyStreamsService.timeField(indexDoc), request);
        final Instant deadline = request.timeLimit() == null
                ? null
                : Instant.now().plus(request.timeLimit());
        return securityContext.useAsReadResult(() -> elasticClientCache.contextResult(
                docs.cluster().getConnection(), client -> {
                    final JsonNode response;
                    try {
                        response = ElasticAggregatePagesService.send(client, ElasticKeyStreamsService.indexPath(
                                docs.indexNames().getFirst()) + "/_search", body, deadline, request.timeLimit(),
                                request.stopped());
                    } catch (final ElasticAggregatePages.Refusal refusal) {
                        throw refused(refusal);
                    }
                    return page(response, request.size(), body.toString());
                }));
    }

    @Override
    public Set<String> nestedFields(final DocRef index) {
        if (index == null) {
            throw new Refusal(Reason.INVALID, "No Elastic Index was given");
        }
        final ElasticDocs.Checked docs = ElasticDocs.check(securityContext, elasticIndexStore, elasticClusterStore,
                List.of(index), RULES, (problem, message, names) -> new Refusal(reason(problem), message, names));
        final Set<String> out = new LinkedHashSet<>();
        ElasticEqlService.fields(docs.first()).values().stream()
                .filter(field -> NESTED_TYPE.equals(field.nativeType()))
                .forEach(field -> out.add(field.name()));
        return out;
    }

    @Override
    public Map<String, String> unmappedFields(final DocRef index) {
        if (index == null) {
            throw new Refusal(Reason.INVALID, "No Elastic Index was given");
        }
        final ElasticDocs.Checked docs = ElasticDocs.check(securityContext, elasticIndexStore, elasticClusterStore,
                List.of(index), RULES, (problem, message, names) -> new Refusal(reason(problem), message, names));
        final String path = ElasticKeyStreamsService.indexPath(docs.indexNames().getFirst()) + "/_mapping";
        return securityContext.useAsReadResult(() -> elasticClientCache.contextResult(
                docs.cluster().getConnection(), client -> unmappedOf(getMapping(client, path))));
    }

    // Reads an index's mapping with the get-mapping API, which only reads.
    private static JsonNode getMapping(final ElasticsearchClient client, final String path) {
        LOGGER.debug("Mapping request GET {}", path);
        final BinaryEndpoint<JsonData> endpoint = new BinaryEndpoint<>(
                "es/stroom.unmapped_fields",
                r -> "GET",
                r -> path,
                r -> Map.of(),
                r -> Map.of("expand_wildcards", "open"),
                r -> Map.of(),
                false,
                null);
        try (final BinaryResponse response = client._transport().performRequest(
                // A request without a body still passes an object, which the endpoint doesn't send.
                JsonData.fromJson("{}"), endpoint,
                client._transportOptions());
                final InputStream content = response.content()) {
            final JsonNode answer = MAPPER.readTree(content);
            if (answer.has("error") && answer.has("status")) {
                throw new Refusal(Reason.REFUSED, "Elasticsearch refused to give the mapping: " + answer.path(
                        "error").path("reason").asString(answer.path("error").toString()));
            }
            return answer;
        } catch (final Refusal e) {
            throw e;
        } catch (final ElasticsearchException e) {
            throw new Refusal(Reason.REFUSED, "Elasticsearch refused to give the mapping: " + e.getMessage());
        } catch (final IOException | RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read the mapping at {}: {}", path, e.getMessage()), e);
            throw new Refusal(Reason.CLUSTER_ERROR, "The mapping couldn't be read: " + e.getMessage());
        }
    }

    /// The fields of a get-mapping answer whose type Stroom doesn't map ([ElasticNativeTypes]), as
    /// [ElasticDocumentPages#unmappedFields(DocRef)] gives them.
    ///
    /// @param response The answer: each concrete index's `mappings`, keyed by its name.
    /// @return Each such field's full name with its Elasticsearch type, in name order; empty for none, or for an
    /// answer that isn't a mapping.
    static Map<String, String> unmappedOf(final JsonNode response) {
        final Map<String, MappedField> all = new LinkedHashMap<>();
        if (response != null && response.isObject()) {
            response.properties().forEach(entry ->
                    collect("", entry.getValue().path("mappings").path("properties"), all));
        }
        final Map<String, String> out = new TreeMap<>();
        all.forEach((name, field) -> {
            final String type = ALIAS_TYPE.equals(field.type())
                    ? NullSafe.get(all.get(field.aliasPath()), MappedField::type)
                    : field.type();
            if (type != null && !CONTAINER_TYPES.contains(type) && !ALIAS_TYPE.equals(type) && !mapped(type)) {
                out.put(name, type);
            }
        });
        return out;
    }

    // Each field under the properties (or multi-fields) given, by its full name, the first definition kept; a field
    // holding properties with no type is an object.
    private static void collect(final String prefix,
                                final JsonNode properties,
                                final Map<String, MappedField> out) {
        if (properties == null || !properties.isObject()) {
            return;
        }
        properties.properties().forEach(entry -> {
            final String name = prefix + entry.getKey();
            final JsonNode property = entry.getValue();
            final JsonNode type = property.path("type");
            final JsonNode aliasPath = property.path("path");
            out.putIfAbsent(name, new MappedField(type.isString()
                    ? type.stringValue()
                    : property.has("properties")
                            ? OBJECT_TYPE
                            : null, aliasPath.isString()
                    ? aliasPath.stringValue()
                    : null));
            collect(name + ".", property.path("properties"), out);
            collect(name + ".", property.path("fields"), out);
        });
    }

    // True if Stroom maps the Elasticsearch type to a field type.
    private static boolean mapped(final String type) {
        try {
            ElasticNativeTypes.fromNativeType(type, type);
            return true;
        } catch (final UnsupportedTypeException e) {
            return false;
        }
    }

    /// The body of a page: no scoring, the matches and range as filters, the source limited to the fields, sorted,
    /// after the position given.
    ///
    /// @param indexDoc  The document.
    /// @param mapping   Its fields by name; empty where its mapping isn't known.
    /// @param timeField Its time field, or null.
    /// @param request   The page asked for.
    /// @return The body.
    /// @throws Refusal if the request can't be read.
    static ObjectNode body(final ElasticIndexDoc indexDoc,
                           final Map<String, ElasticEql.Field> mapping,
                           final String timeField,
                           final PageRequest request) {
        if (request.fields().isEmpty()) {
            throw new Refusal(Reason.INVALID, "No field was given: a page gives at least one of each document");
        }
        if (request.sort().isEmpty()) {
            throw new Refusal(Reason.INVALID, "No sort field was given: a page is read in order");
        }
        final ArrayNode filters = MAPPER.createArrayNode();
        for (final Match match : request.matches()) {
            filters.add(match(indexDoc, mapping, match));
        }
        if (request.range() != null && (request.range().from() != null || request.range().to() != null)) {
            filters.add(range(indexDoc, mapping, timeField, request.range()));
        }
        if (!request.ids().isEmpty()) {
            filters.add(ids(request.ids()));
        }
        final ArrayNode includes = MAPPER.createArrayNode();
        for (final String field : request.fields()) {
            if (NullSafe.isBlankString(field)) {
                throw new Refusal(Reason.INVALID, "A field to give has no name");
            }
            checkKnown(indexDoc, mapping, field, true);
            includes.add(field);
        }
        final ArrayNode sort = MAPPER.createArrayNode();
        for (final Sort one : request.sort()) {
            final String field = one == null
                    ? null
                    : NullSafe.nonBlankStringElse(one.field(), timeField);
            if (field == null) {
                throw new Refusal(Reason.INVALID, "Elastic Index '" + indexDoc.getName() + "' has no time field to "
                                                  + "sort by");
            }
            if (!DOC_ORDER.equals(field)) {
                checkKnown(indexDoc, mapping, field, false);
            }
            final ObjectNode order = MAPPER.createObjectNode();
            order.put("order", one.descending()
                    ? "desc"
                    : "asc");
            final ObjectNode on = MAPPER.createObjectNode();
            on.set(field, order);
            sort.add(on);
        }
        final ObjectNode bool = MAPPER.createObjectNode();
        bool.set("filter", filters);
        final ObjectNode query = MAPPER.createObjectNode();
        query.set("bool", bool);
        final ObjectNode source = MAPPER.createObjectNode();
        source.set("includes", includes);
        final ObjectNode body = MAPPER.createObjectNode();
        body.put("size", Math.clamp(request.size(), 1, MAX_PAGE));
        body.put("track_total_hits", false);
        body.set("query", query);
        body.set("_source", source);
        body.set("sort", sort);
        if (request.after() != null && !request.after().isEmpty()) {
            if (request.after().size() != request.sort().size()) {
                throw new Refusal(Reason.INVALID, "The position has " + request.after().size() + " values, not one "
                                                  + "a sort field (" + request.sort().size() + ")");
            }
            body.set("search_after", MAPPER.valueToTree(request.after()));
        }
        return body;
    }

    /// Reads a page from a search's answer.
    ///
    /// @param response Elasticsearch's answer.
    /// @param size     The page's size asked for: a page with fewer documents is the last.
    /// @param query    The body sent.
    /// @return The page; its `after` the last document's sort values, null where the page isn't full.
    static Page page(final JsonNode response, final int size, final String query) {
        final List<Hit> hits = new ArrayList<>();
        List<Object> after = null;
        for (final JsonNode hit : response.path("hits").path("hits")) {
            final Map<String, Object> source = new LinkedHashMap<>();
            hit.path("_source").properties().forEach(entry -> source.put(entry.getKey(), value(entry.getValue())));
            hits.add(new Hit(hit.path("_id").asString(""), source, hit.path("_index").isMissingNode()
                    ? null
                    : hit.path("_index").asString()));
            final List<Object> sortValues = new ArrayList<>();
            hit.path("sort").forEach(value -> sortValues.add(value(value)));
            after = sortValues;
        }
        return new Page(hits, hits.size() < Math.clamp(size, 1, MAX_PAGE)
                ? null
                : after, query, response.path("took").asLong(0));
    }

    // A match's filter: any value, whatever its case, in a nested query where the field is nested.
    private static ObjectNode match(final ElasticIndexDoc indexDoc,
                                    final Map<String, ElasticEql.Field> mapping,
                                    final Match match) {
        if (match == null || NullSafe.isBlankString(match.field())) {
            throw new Refusal(Reason.INVALID, "A match has no field");
        }
        final String field = match.field();
        checkKnown(indexDoc, mapping, field, false);
        final List<String> values = match.values().stream().filter(NullSafe::isNonBlankString).distinct().toList();
        if (values.isEmpty()) {
            throw new Refusal(Reason.INVALID, "The match on '" + field + "' has no values", List.of(field));
        }
        if (values.size() > MAX_VALUES) {
            throw new Refusal(Reason.INVALID, "The match on '" + field + "' has " + values.size() + " values: at "
                                              + "most " + MAX_VALUES + " may be given at once", List.of(field));
        }
        final ArrayNode should = MAPPER.createArrayNode();
        for (final String value : values) {
            final ObjectNode term = MAPPER.createObjectNode();
            term.put("value", value);
            term.put("case_insensitive", true);
            final ObjectNode on = MAPPER.createObjectNode();
            on.set(field, term);
            final ObjectNode wrapped = MAPPER.createObjectNode();
            wrapped.set("term", on);
            should.add(wrapped);
        }
        final ObjectNode bool = MAPPER.createObjectNode();
        bool.set("should", should);
        bool.put("minimum_should_match", 1);
        final ObjectNode any = MAPPER.createObjectNode();
        any.set("bool", bool);
        final String path = nestedPath(mapping, field);
        if (path == null) {
            return any;
        }
        final ObjectNode nested = MAPPER.createObjectNode();
        nested.put("path", path);
        nested.set("query", any);
        final ObjectNode out = MAPPER.createObjectNode();
        out.set("nested", nested);
        return out;
    }

    // The documents of the ids given.
    private static ObjectNode ids(final List<String> ids) {
        final List<String> distinct = ids.stream().filter(NullSafe::isNonBlankString).distinct().toList();
        if (distinct.isEmpty()) {
            throw new Refusal(Reason.INVALID, "The ids to read are all blank");
        }
        if (distinct.size() > MAX_PAGE) {
            throw new Refusal(Reason.INVALID, distinct.size() + " ids were given: at most " + MAX_PAGE + " may be "
                                              + "read at once");
        }
        final ArrayNode values = MAPPER.createArrayNode();
        distinct.forEach(values::add);
        final ObjectNode on = MAPPER.createObjectNode();
        on.set("values", values);
        final ObjectNode out = MAPPER.createObjectNode();
        out.set("ids", on);
        return out;
    }

    private static ObjectNode range(final ElasticIndexDoc indexDoc,
                                    final Map<String, ElasticEql.Field> mapping,
                                    final String timeField,
                                    final Range range) {
        final String field = NullSafe.nonBlankStringElse(range.field(), timeField);
        if (field == null) {
            throw new Refusal(Reason.INVALID, "Elastic Index '" + indexDoc.getName() + "' has no time field for "
                                              + "the range");
        }
        checkKnown(indexDoc, mapping, field, false);
        if (range.from() != null && range.to() != null && !range.from().isBefore(range.to())) {
            throw new Refusal(Reason.INVALID, "The range's start (" + range.from() + ") is not before its end ("
                                              + range.to() + ")");
        }
        final ObjectNode bounds = MAPPER.createObjectNode();
        if (range.from() != null) {
            bounds.put("gte", range.from().toEpochMilli());
        }
        if (range.to() != null) {
            bounds.put("lt", range.to().toEpochMilli());
        }
        bounds.put("format", "epoch_millis");
        final ObjectNode on = MAPPER.createObjectNode();
        on.set(field, bounds);
        final ObjectNode out = MAPPER.createObjectNode();
        out.set("range", on);
        return out;
    }

    /// @param mapping The fields by name.
    /// @param field   A field.
    /// @return The innermost nested field holding it (e.g. `Persona.Accounts` of `Persona.Accounts.Name`), or null
    /// if none does.
    static String nestedPath(final Map<String, ElasticEql.Field> mapping, final String field) {
        String path = null;
        for (final ElasticEql.Field known : mapping.values()) {
            final String name = known.name();
            if (NESTED_TYPE.equals(known.nativeType()) && field.startsWith(name + ".")
                && (path == null || name.length() > path.length())) {
                path = name;
            }
        }
        return path;
    }

    // Refuses a field the mapping doesn't hold, where the mapping is known; an object or nested field holding others
    // counts where `container` is true.
    private static void checkKnown(final ElasticIndexDoc indexDoc,
                                   final Map<String, ElasticEql.Field> mapping,
                                   final String field,
                                   final boolean container) {
        if (mapping.isEmpty() || mapping.containsKey(field)) {
            return;
        }
        if (container && mapping.keySet().stream().anyMatch(name -> name.startsWith(field + "."))) {
            return;
        }
        throw new Refusal(Reason.UNKNOWN_FIELD, "'" + field + "' is not a field of Elastic Index '"
                                                + indexDoc.getName() + "'", List.of(field));
    }

    private static Object value(final JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        } else if (node.isObject()) {
            final Map<String, Object> out = new LinkedHashMap<>();
            node.properties().forEach(entry -> out.put(entry.getKey(), value(entry.getValue())));
            return out;
        } else if (node.isArray()) {
            final List<Object> out = new ArrayList<>();
            node.forEach(item -> out.add(value(item)));
            return out;
        } else if (node.isIntegralNumber()) {
            return node.canConvertToLong()
                    ? (Object) node.longValue()
                    : node.asString();
        } else if (node.isFloatingPointNumber()) {
            return node.doubleValue();
        } else if (node.isBoolean()) {
            return node.booleanValue();
        }
        return node.asString();
    }

    private static Reason reason(final ElasticDocs.Problem problem) {
        return switch (problem) {
            case NOT_FOUND -> Reason.NOT_FOUND;
            case NOT_QUERYABLE -> Reason.NOT_QUERYABLE;
            // Never with one document and no time field needed.
            case NO_TIME_FIELD, DIFFERENT_CLUSTERS, DIFFERENT_TIME_FIELDS -> Reason.INVALID;
        };
    }

    // The aggregate reader's refusal of a send, as this reader's.
    private static Refusal refused(final ElasticAggregatePages.Refusal refusal) {
        final Reason reason = switch (refusal.reason()) {
            case TIMEOUT -> Reason.TIMEOUT;
            case STOPPED -> Reason.STOPPED;
            case CLUSTER_BUSY -> Reason.CLUSTER_BUSY;
            case TOO_MUCH_MEMORY -> Reason.TOO_MUCH_MEMORY;
            case REFUSED -> Reason.REFUSED;
            case UNKNOWN_FIELD -> Reason.UNKNOWN_FIELD;
            case NOT_FOUND -> Reason.NOT_FOUND;
            case NOT_QUERYABLE -> Reason.NOT_QUERYABLE;
            case CLUSTER_ERROR -> Reason.CLUSTER_ERROR;
            default -> Reason.INVALID;
        };
        return new Refusal(reason, refusal.getMessage(), refusal.names());
    }


    // --------------------------------------------------------------------------------


    // A field of a mapping: its type (null where it has none), and for an alias the field it refers to.
    private record MappedField(String type, String aliasPath) {

    }
}
