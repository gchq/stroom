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

import stroom.ai.api.AiService;
import stroom.ai.api.ElasticAggregatePages;
import stroom.ai.api.ElasticEql;
import stroom.dictionary.api.WordListProvider;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.common.v2.IndexFieldCache;
import stroom.search.elastic.ElasticClientCache;
import stroom.search.elastic.ElasticClusterStore;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.search.ElasticQueryParams;
import stroom.search.elastic.search.SearchExpressionQueryBuilder;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.security.api.SecurityContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.ErrorCause;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.json.JsonData;
import co.elastic.clients.json.JsonpMapper;
import co.elastic.clients.json.JsonpUtils;
import co.elastic.clients.json.SimpleJsonpMapper;
import co.elastic.clients.transport.endpoints.BinaryEndpoint;
import co.elastic.clients.transport.endpoints.BinaryResponse;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/// Reads grouped aggregates of an Elastic Index document a page at a time ([ElasticAggregatePages]), as the user:
/// Use on the document is checked on every call, as for a search, and each call runs with the cluster's connection.
/// Additive: nothing else in Stroom uses it.
///
/// A page is a composite aggregation whose sources are the groups, in order (a `terms` source on a field, a
/// `date_histogram` on the document's time field by hour or day), with a sub-aggregation per metric, paged by its
/// `after_key`. A distinct count is a `cardinality` aggregation with the events counted exactly. The scope's filter
/// is a Stroom expression made into Query DSL as a search makes it ([SearchExpressionQueryBuilder]); its time range,
/// terms and the group fields' presence are added as filters.
///
/// Each request is waited for in short slices ([#STOP_CHECK]) up to its time limit, asking between them whether the
/// caller has stopped it: one stopped, or still running at the limit, is cancelled, which closes its connection, so
/// Elasticsearch cancels it. Elasticsearch's circuit breakers and rejections are told apart ([ElasticErrors]).
public class ElasticAggregatePagesService implements ElasticAggregatePages {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ElasticAggregatePagesService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    // Writes a filter's Query DSL as JSON, before a client is at hand.
    private static final JsonpMapper JSONP_MAPPER = new SimpleJsonpMapper();

    /// How long a request is waited for before asking again whether the caller has stopped it.
    static final Duration STOP_CHECK = Duration.ofMillis(250);
    /// The composite aggregation's name in a page's body.
    static final String PAGES = "pages";
    /// The cardinality aggregation's name in a count's body.
    static final String DISTINCT = "distinct";
    /// The precision threshold of a group's distinct metric.
    static final int METRIC_PRECISION = 3_000;
    /// The precision threshold of a distinct count (Elasticsearch's most).
    static final int COUNT_PRECISION = 40_000;
    /// The format a date's minimum or maximum is given in.
    static final String DATE_FORMAT = "strict_date_optional_time";
    /// The format of a day group's key.
    static final String DAY_FORMAT = "yyyy-MM-dd";
    private static final String UTC = "UTC";
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]+");
    private static final Set<String> TEXT_TYPES = Set.of("text", "match_only_text");
    private static final Set<String> DATE_TYPES = Set.of("date", "date_nanos");
    private static final String NESTED_TYPE = "nested";
    private static final Pattern PROBLEMS_PREFIX = Pattern.compile("^Found \\d+ problems?\\s*", Pattern.MULTILINE);
    // One document: one cluster; a time field only where a read needs it, checked here.
    private static final ElasticDocs.Rules RULES = new ElasticDocs.Rules(null,
            "an aggregate is read from one cluster", null);

    private final SecurityContext securityContext;
    private final ElasticIndexStore elasticIndexStore;
    private final ElasticClusterStore elasticClusterStore;
    private final ElasticClientCache elasticClientCache;
    private final Provider<AiService> aiServiceProvider;
    private final IndexFieldCache indexFieldCache;
    private final WordListProvider wordListProvider;

    /// @param securityContext     Checks Use on the index doc, and reads the docs it needs.
    /// @param elasticIndexStore   Reads the index doc.
    /// @param elasticClusterStore Reads its cluster doc.
    /// @param elasticClientCache  Gives a client for the cluster's connection.
    /// @param aiServiceProvider   Used by the filter's query builder, as for a search.
    /// @param indexFieldCache     The index's fields, for the filter's query builder.
    /// @param wordListProvider    Dictionaries the filter names.
    @Inject
    public ElasticAggregatePagesService(final SecurityContext securityContext,
                                        final ElasticIndexStore elasticIndexStore,
                                        final ElasticClusterStore elasticClusterStore,
                                        final ElasticClientCache elasticClientCache,
                                        final Provider<AiService> aiServiceProvider,
                                        final IndexFieldCache indexFieldCache,
                                        final WordListProvider wordListProvider) {
        this.securityContext = securityContext;
        this.elasticIndexStore = elasticIndexStore;
        this.elasticClusterStore = elasticClusterStore;
        this.elasticClientCache = elasticClientCache;
        this.aiServiceProvider = aiServiceProvider;
        this.indexFieldCache = indexFieldCache;
        this.wordListProvider = wordListProvider;
    }

    @Override
    public Page page(final PageRequest request) {
        Objects.requireNonNull(request, "request");
        final Read read = read(request.scope());
        final ObjectNode body = pageBody(read, request);
        final Instant deadline = deadline(request.timeLimit());
        return securityContext.useAsReadResult(() -> elasticClientCache.contextResult(
                read.docs().cluster().getConnection(), client -> {
                    final JsonNode response = send(client, ElasticKeyStreamsService.indexPath(read.indexName())
                                                           + "/_search", body, deadline, request.timeLimit(),
                            request.stopped());
                    return page(response, request.groups(), request.metrics(), body.toString());
                }));
    }

    @Override
    public Count distinct(final CountRequest request) {
        Objects.requireNonNull(request, "request");
        final Read read = read(request.scope());
        final ObjectNode body = countBody(read, request.field());
        final Instant deadline = deadline(request.timeLimit());
        return securityContext.useAsReadResult(() -> elasticClientCache.contextResult(
                read.docs().cluster().getConnection(), client -> {
                    final JsonNode response = send(client, ElasticKeyStreamsService.indexPath(read.indexName())
                                                           + "/_search", body, deadline, request.timeLimit(),
                            request.stopped());
                    return count(response, body.toString());
                }));
    }

    // ------------------------------------------------------------------------------------------------
    // The scope

    // The scope's document, checked, with its scope as Query DSL (without the group fields' presence).
    private Read read(final Scope scope) {
        if (scope == null) {
            throw new Refusal(Reason.INVALID, "No scope was given");
        }
        final ElasticDocs.Checked docs = docs(scope);
        final ElasticIndexDoc indexDoc = docs.first();
        final Map<String, ElasticEql.Field> mapping = ElasticEqlService.fields(indexDoc);
        final String timeField = ElasticKeyStreamsService.timeField(indexDoc);
        if ((scope.from() != null || scope.to() != null || !scope.within().isEmpty()) && timeField == null) {
            throw noTimeField(indexDoc, "which the time range is on");
        }
        if (scope.from() != null && scope.to() != null && !scope.from().isBefore(scope.to())) {
            throw new Refusal(Reason.INVALID, "The time range's start (" + scope.from() + ") is not before its end ("
                                              + scope.to() + ")");
        }
        final ArrayNode filters = MAPPER.createArrayNode();
        final Query filter = filter(indexDoc, scope.filter());
        if (filter != null) {
            filters.add(json(filter));
        }
        if (scope.from() != null || scope.to() != null) {
            final ObjectNode bounds = MAPPER.createObjectNode();
            if (scope.from() != null) {
                bounds.put("gte", scope.from().toEpochMilli());
            }
            if (scope.to() != null) {
                bounds.put("lt", scope.to().toEpochMilli());
            }
            bounds.put("format", "epoch_millis");
            final ObjectNode on = MAPPER.createObjectNode();
            on.set(timeField, bounds);
            final ObjectNode range = MAPPER.createObjectNode();
            range.set("range", on);
            filters.add(range);
        }
        if (!scope.within().isEmpty()) {
            filters.add(within(timeField, scope.within()));
        }
        for (final Map.Entry<String, List<Object>> entry : scope.terms().entrySet()) {
            final String field = entry.getKey();
            if (NullSafe.isBlankString(field)) {
                throw new Refusal(Reason.INVALID, "A terms condition has no field");
            }
            checkKnown(indexDoc, field, mapping);
            final List<Object> values = entry.getValue();
            if (values.size() > MAX_TERMS) {
                throw new Refusal(Reason.INVALID, "The terms of '" + field + "' are " + values.size()
                                                  + " values: at most " + MAX_TERMS + " may be given at once",
                        List.of(field));
            }
            if (!values.isEmpty()) {
                final ObjectNode on = MAPPER.createObjectNode();
                on.set(field, MAPPER.valueToTree(values));
                final ObjectNode terms = MAPPER.createObjectNode();
                terms.set("terms", on);
                filters.add(terms);
            }
        }
        return new Read(docs, indexDoc, docs.indexNames().getFirst(), timeField, mapping, filters);
    }

    // An event in any of the time ranges: a range of the time field each, one of which must match.
    private static ObjectNode within(final String timeField, final List<TimeRange> ranges) {
        final ArrayNode should = MAPPER.createArrayNode();
        for (final TimeRange range : ranges) {
            if (range.from() == null || range.to() == null || !range.from().isBefore(range.to())) {
                throw new Refusal(Reason.INVALID, "A time range's start (" + range.from() + ") is not before its "
                                                  + "end (" + range.to() + ")");
            }
            final ObjectNode bounds = MAPPER.createObjectNode();
            bounds.put("gte", range.from().toEpochMilli());
            bounds.put("lt", range.to().toEpochMilli());
            bounds.put("format", "epoch_millis");
            final ObjectNode on = MAPPER.createObjectNode();
            on.set(timeField, bounds);
            should.add(MAPPER.createObjectNode().set("range", on));
        }
        final ObjectNode bool = MAPPER.createObjectNode();
        bool.set("should", should);
        bool.put("minimum_should_match", 1);
        return MAPPER.createObjectNode().set("bool", bool);
    }

    // The Query DSL for the expression, or null for none.
    private Query filter(final ElasticIndexDoc indexDoc, final ExpressionOperator expression) {
        if (expression == null || !NullSafe.hasItems(expression.getChildren())) {
            return null;
        }
        final ElasticQueryParams params;
        try {
            params = new SearchExpressionQueryBuilder(aiServiceProvider, indexDoc, indexFieldCache,
                    wordListProvider, DateTimeSettings.builder().referenceTime(System.currentTimeMillis()).build())
                    .buildQuery(expression);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to build the filter: {}", e.getMessage()), e);
            throw new Refusal(Reason.FILTER_NOT_SUPPORTED, "The filter can't be used: "
                                                           + NullSafe.nonBlankStringElse(e.getMessage(),
                    e.getClass().getSimpleName()));
        }
        if (!params.getKnnFieldQueries().isEmpty()) {
            throw new Refusal(Reason.FILTER_NOT_SUPPORTED, "The filter has a vector search, which an aggregate "
                                                           + "can't take");
        }
        return params.getQuery();
    }

    private static JsonNode json(final Query query) {
        return MAPPER.readTree(JsonpUtils.toJsonString(query, JSONP_MAPPER));
    }

    // The document, checked: Use on it, found, with an index name and a cluster.
    private ElasticDocs.Checked docs(final Scope scope) {
        if (scope.index() == null) {
            throw new Refusal(Reason.NOT_FOUND, "No Elastic Index was given");
        }
        return ElasticDocs.check(securityContext, elasticIndexStore, elasticClusterStore, List.of(scope.index()),
                RULES, (problem, message, names) -> new Refusal(reason(problem), message, names));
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

    // Refuses a field the mapping doesn't hold, where the mapping is known.
    private static ElasticEql.Field checkKnown(final ElasticIndexDoc indexDoc,
                                               final String field,
                                               final Map<String, ElasticEql.Field> mapping) {
        final ElasticEql.Field known = mapping.get(field);
        if (known == null && !mapping.isEmpty()) {
            throw new Refusal(Reason.UNKNOWN_FIELD, "'" + field + "' is not a field of Elastic Index '"
                                                    + indexDoc.getName() + "'", List.of(field));
        }
        return known;
    }

    // Refuses a field that can't be aggregated on: unknown, nested or text.
    private static void checkUsable(final ElasticIndexDoc indexDoc,
                                    final String field,
                                    final Map<String, ElasticEql.Field> mapping,
                                    final String use) {
        final ElasticEql.Field known = checkKnown(indexDoc, field, mapping);
        if (known == null) {
            return;
        }
        if (known.nested() || NESTED_TYPE.equals(known.nativeType())) {
            throw new Refusal(Reason.FIELD_NOT_USABLE, "'" + field + "' in Elastic Index '" + indexDoc.getName()
                                                       + "' is in a nested field, so it can't be " + use,
                    List.of(field));
        }
        if (TEXT_TYPES.contains(known.nativeType())) {
            throw new Refusal(Reason.FIELD_NOT_USABLE, "'" + field + "' in Elastic Index '" + indexDoc.getName()
                                                       + "' is a " + known.nativeType() + " field, so it can't be "
                                                       + use + ": use its keyword subfield",
                    List.of(field));
        }
    }

    private static Refusal noTimeField(final ElasticIndexDoc indexDoc, final String why) {
        return new Refusal(Reason.NO_TIME_FIELD, "Elastic Index '" + indexDoc.getName() + "' has no time field, "
                                                 + why);
    }

    // ------------------------------------------------------------------------------------------------
    // Bodies

    /// The body of a page: the scope's query with each group field present, no hits, and a composite aggregation
    /// whose sources are the groups and whose sub-aggregations are the metrics.
    ///
    /// @param read    The scope, as read.
    /// @param request The page asked for.
    /// @return The body.
    /// @throws Refusal if the groups or metrics can't be read.
    static ObjectNode pageBody(final Read read, final PageRequest request) {
        final List<Group> groups = request.groups();
        if (groups.isEmpty()) {
            throw new Refusal(Reason.INVALID, "No group was given: a page needs at least one");
        }
        final Set<String> names = new HashSet<>();
        final String timeZone = timeZone(request.timeZone());
        final ArrayNode filters = read.filters().deepCopy();
        final ArrayNode sources = MAPPER.createArrayNode();
        boolean timePresent = false;
        for (final Group group : groups) {
            if (group == null) {
                throw new Refusal(Reason.INVALID, "A group is missing");
            }
            checkName(group.name(), "group", names);
            final ObjectNode source = MAPPER.createObjectNode();
            if (group.interval() != null) {
                if (group.field() != null) {
                    throw new Refusal(Reason.INVALID, "Group '" + group.name() + "' has both a field and an "
                                                      + "interval: a time group is always on the time field",
                            List.of(group.name()));
                }
                if (read.timeField() == null) {
                    throw noTimeField(read.indexDoc(), "which group '" + group.name() + "' is on");
                }
                source.set("date_histogram", dateHistogram(read.timeField(), group.interval(), timeZone));
                if (!timePresent) {
                    filters.add(exists(read.timeField()));
                    timePresent = true;
                }
            } else {
                if (NullSafe.isBlankString(group.field())) {
                    throw new Refusal(Reason.INVALID, "Group '" + group.name() + "' has neither a field nor an "
                                                      + "interval", List.of(group.name()));
                }
                checkUsable(read.indexDoc(), group.field(), read.mapping(), "grouped by");
                final ObjectNode terms = MAPPER.createObjectNode();
                terms.put("field", group.field());
                source.set("terms", terms);
                filters.add(exists(group.field()));
            }
            final ObjectNode named = MAPPER.createObjectNode();
            named.set(group.name(), source);
            sources.add(named);
        }
        final ObjectNode metrics = MAPPER.createObjectNode();
        for (final Metric metric : request.metrics()) {
            if (metric == null) {
                throw new Refusal(Reason.INVALID, "A metric is missing");
            }
            checkName(metric.name(), "metric", names);
            metrics.set(metric.name(), metric(read, metric));
        }
        final ObjectNode composite = MAPPER.createObjectNode();
        composite.put("size", Math.clamp(request.size(), 1, MAX_PAGE));
        composite.set("sources", sources);
        if (request.after() != null && !request.after().isEmpty()) {
            final ObjectNode after = MAPPER.createObjectNode();
            for (final Group group : groups) {
                after.set(group.name(), MAPPER.valueToTree(request.after().get(group.name())));
            }
            composite.set("after", after);
        }
        final ObjectNode agg = MAPPER.createObjectNode();
        agg.set("composite", composite);
        if (!metrics.isEmpty()) {
            agg.set("aggs", metrics);
        }
        final ObjectNode aggs = MAPPER.createObjectNode();
        aggs.set(PAGES, agg);
        final ObjectNode body = MAPPER.createObjectNode();
        body.put("size", 0);
        body.put("track_total_hits", false);
        body.set("query", bool(filters));
        body.set("aggs", aggs);
        return body;
    }

    /// The body of a distinct count: the scope's query, the events counted exactly, and a cardinality aggregation
    /// of the field.
    ///
    /// @param read  The scope, as read.
    /// @param field The field.
    /// @return The body.
    /// @throws Refusal if the field can't be counted.
    static ObjectNode countBody(final Read read, final String field) {
        if (NullSafe.isBlankString(field)) {
            throw new Refusal(Reason.INVALID, "No field was given to count the distinct values of");
        }
        checkUsable(read.indexDoc(), field, read.mapping(), "counted");
        final ObjectNode cardinality = MAPPER.createObjectNode();
        cardinality.put("field", field);
        cardinality.put("precision_threshold", COUNT_PRECISION);
        final ObjectNode agg = MAPPER.createObjectNode();
        agg.set("cardinality", cardinality);
        final ObjectNode aggs = MAPPER.createObjectNode();
        aggs.set(DISTINCT, agg);
        final ObjectNode body = MAPPER.createObjectNode();
        body.put("size", 0);
        body.put("track_total_hits", true);
        body.set("query", bool(read.filters()));
        body.set("aggs", aggs);
        return body;
    }

    private static String timeZone(final String timeZone) {
        if (NullSafe.isBlankString(timeZone)) {
            return UTC;
        }
        final String zone = timeZone.strip();
        try {
            ZoneId.of(zone);
        } catch (final DateTimeException e) {
            throw new Refusal(Reason.INVALID, "'" + zone + "' is not a time zone: give a zone id (e.g. "
                                              + "Europe/London) or an offset (e.g. +10:00)");
        }
        return zone;
    }

    private static void checkName(final String name, final String what, final Set<String> names) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new Refusal(Reason.INVALID, "The " + what + " name '" + name + "' may only hold letters, digits "
                                              + "and underscores", NullSafe.isBlankString(name)
                    ? null
                    : List.of(name));
        }
        if (!names.add(name)) {
            throw new Refusal(Reason.INVALID, "The name '" + name + "' is given twice: each group and metric needs "
                                              + "its own", List.of(name));
        }
    }

    private static ObjectNode dateHistogram(final String timeField, final Interval interval, final String timeZone) {
        final ObjectNode histogram = MAPPER.createObjectNode();
        histogram.put("field", timeField);
        switch (interval) {
            case DAY -> histogram.put("calendar_interval", "1d");
            case HOUR -> histogram.put("fixed_interval", "1h");
        }
        histogram.put("time_zone", timeZone);
        if (interval == Interval.DAY) {
            histogram.put("format", DAY_FORMAT);
        }
        return histogram;
    }

    // A metric's sub-aggregation, its fields checked.
    private static ObjectNode metric(final Read read, final Metric metric) {
        if (metric.kind() == null) {
            throw new Refusal(Reason.INVALID, "Metric '" + metric.name() + "' has no kind", List.of(metric.name()));
        }
        for (final String field : metric.fields()) {
            if (NullSafe.isBlankString(field)) {
                throw new Refusal(Reason.INVALID, "Metric '" + metric.name() + "' has a field without a name",
                        List.of(metric.name()));
            }
        }
        final ObjectNode on = MAPPER.createObjectNode();
        final ObjectNode agg = MAPPER.createObjectNode();
        switch (metric.kind()) {
            case SUM -> {
                on.put("field", oneField(read, metric));
                agg.set("sum", on);
            }
            case DISTINCT -> {
                on.put("field", oneField(read, metric));
                on.put("precision_threshold", METRIC_PRECISION);
                agg.set("cardinality", on);
            }
            case MIN, MAX -> {
                final String field = extremeField(read, metric);
                on.put("field", field);
                if (field.equals(read.timeField()) || isDate(read.mapping().get(field))) {
                    on.put("format", DATE_FORMAT);
                }
                agg.set(metric.kind() == MetricKind.MIN
                        ? "min"
                        : "max", on);
            }
            case CENTROID -> {
                on.put("field", oneField(read, metric));
                agg.set("geo_centroid", on);
            }
            case FIRST_EVENT -> agg.set("top_hits", firstEvent(read, metric));
        }
        return agg;
    }

    private static String oneField(final Read read, final Metric metric) {
        if (metric.fields().size() != 1) {
            throw new Refusal(Reason.INVALID, "Metric '" + metric.name() + "' (" + metric.kind() + ") needs one "
                                              + "field, not " + metric.fields().size(), List.of(metric.name()));
        }
        final String field = metric.fields().getFirst();
        checkUsable(read.indexDoc(), field, read.mapping(), "aggregated");
        return field;
    }

    // A minimum's or maximum's field: its own, or the time field where it names none.
    private static String extremeField(final Read read, final Metric metric) {
        if (metric.fields().isEmpty()) {
            if (read.timeField() == null) {
                throw noTimeField(read.indexDoc(), "which metric '" + metric.name() + "' is of");
            }
            return read.timeField();
        }
        return oneField(read, metric);
    }

    private static ObjectNode firstEvent(final Read read, final Metric metric) {
        if (metric.fields().isEmpty()) {
            throw new Refusal(Reason.INVALID, "Metric '" + metric.name() + "' (" + metric.kind() + ") names no "
                                              + "field to give", List.of(metric.name()));
        }
        if (read.timeField() == null) {
            throw noTimeField(read.indexDoc(), "which metric '" + metric.name() + "' finds the earliest event by");
        }
        final ArrayNode fields = MAPPER.createArrayNode();
        metric.fields().stream().distinct().forEach(field -> {
            checkKnown(read.indexDoc(), field, read.mapping());
            fields.add(field);
        });
        final ObjectNode order = MAPPER.createObjectNode();
        order.put("order", "asc");
        order.put("numeric_type", "date");
        final ObjectNode onTime = MAPPER.createObjectNode();
        onTime.set(read.timeField(), order);
        final ArrayNode sort = MAPPER.createArrayNode();
        sort.add(onTime);
        final ObjectNode topHits = MAPPER.createObjectNode();
        topHits.put("size", 1);
        topHits.put("_source", false);
        topHits.set("fields", fields);
        topHits.set("sort", sort);
        return topHits;
    }

    private static boolean isDate(final ElasticEql.Field field) {
        return field != null && DATE_TYPES.contains(field.nativeType());
    }

    private static ObjectNode bool(final ArrayNode filters) {
        final ObjectNode bool = MAPPER.createObjectNode();
        bool.set("filter", filters);
        final ObjectNode query = MAPPER.createObjectNode();
        query.set("bool", bool);
        return query;
    }

    private static ObjectNode exists(final String field) {
        final ObjectNode on = MAPPER.createObjectNode();
        on.put("field", field);
        final ObjectNode exists = MAPPER.createObjectNode();
        exists.set("exists", on);
        return exists;
    }

    // ------------------------------------------------------------------------------------------------
    // Answers

    /// Reads a page from a composite aggregation's answer.
    ///
    /// @param response Elasticsearch's answer.
    /// @param groups   The groups asked for.
    /// @param metrics  The metrics asked for.
    /// @param query    The body sent.
    /// @return The page; its `after` is null where Elasticsearch gave no `after_key`, or the page has no groups.
    static Page page(final JsonNode response,
                     final List<Group> groups,
                     final List<Metric> metrics,
                     final String query) {
        final JsonNode composite = response.path("aggregations").path(PAGES);
        final List<Bucket> buckets = new ArrayList<>();
        for (final JsonNode bucket : composite.path("buckets")) {
            final Map<String, Object> values = new LinkedHashMap<>();
            for (final Metric metric : metrics) {
                values.put(metric.name(), metricValue(bucket.path(metric.name()), metric));
            }
            buckets.add(new Bucket(key(bucket.path("key"), groups), bucket.path("doc_count").asLong(0), values));
        }
        final JsonNode afterKey = composite.path("after_key");
        final Map<String, Object> after = buckets.isEmpty() || afterKey.isMissingNode() || afterKey.isNull()
                ? null
                : key(afterKey, groups);
        return new Page(buckets, after, query, response.path("took").asLong(0));
    }

    /// Reads a distinct count from a cardinality aggregation's answer.
    ///
    /// @param response Elasticsearch's answer.
    /// @param query    The body sent.
    /// @return The count.
    static Count count(final JsonNode response, final String query) {
        return new Count(response.path("aggregations").path(DISTINCT).path("value").asLong(0),
                response.path("hits").path("total").path("value").asLong(0), query,
                response.path("took").asLong(0));
    }

    private static Map<String, Object> key(final JsonNode key, final List<Group> groups) {
        final Map<String, Object> values = new LinkedHashMap<>();
        for (final Group group : groups) {
            values.put(group.name(), value(key.path(group.name())));
        }
        return values;
    }

    private static Object metricValue(final JsonNode agg, final Metric metric) {
        if (agg.isMissingNode() || agg.isNull()) {
            return null;
        }
        return switch (metric.kind()) {
            case SUM -> number(agg.path("value"));
            case DISTINCT -> {
                final JsonNode value = agg.path("value");
                yield value.isNumber()
                        ? (Object) value.asLong()
                        : null;
            }
            case MIN, MAX -> {
                final JsonNode value = agg.path("value");
                if (!value.isNumber()) {
                    yield null;
                }
                final JsonNode asString = agg.path("value_as_string");
                yield asString.isString()
                        ? asString.stringValue()
                        : (Object) value.doubleValue();
            }
            case CENTROID -> {
                final JsonNode location = agg.path("location");
                if (agg.path("count").asLong(0) == 0 || !location.path("lon").isNumber()
                    || !location.path("lat").isNumber()) {
                    yield null;
                }
                yield List.of(location.path("lon").doubleValue(), location.path("lat").doubleValue());
            }
            case FIRST_EVENT -> firstEventValue(agg, metric);
        };
    }

    private static Double number(final JsonNode value) {
        return value.isNumber()
                ? value.doubleValue()
                : null;
    }

    private static Map<String, Object> firstEventValue(final JsonNode agg, final Metric metric) {
        final JsonNode hits = agg.path("hits").path("hits");
        if (!hits.isArray() || hits.isEmpty()) {
            return null;
        }
        final JsonNode fields = hits.get(0).path("fields");
        final Map<String, Object> values = new LinkedHashMap<>();
        for (final String field : metric.fields()) {
            final JsonNode held = fields.path(field);
            if (held.isArray() && !held.isEmpty()) {
                values.put(field, value(held.get(0)));
            }
        }
        return values;
    }

    private static Object value(final JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        } else if (node.isIntegralNumber()) {
            return node.canConvertToLong()
                    ? (Object) node.longValue()
                    : node.asString();
        } else if (node.isFloatingPointNumber()) {
            return node.doubleValue();
        } else if (node.isBoolean()) {
            return node.booleanValue();
        } else if (node.isString()) {
            return node.stringValue();
        }
        return node.toString();
    }

    // ------------------------------------------------------------------------------------------------
    // Sending

    private static Instant deadline(final Duration timeLimit) {
        return timeLimit == null
                ? null
                : Instant.now().plus(timeLimit);
    }

    /// Sends a search, waiting until the deadline at most, in slices between which it asks whether the caller has
    /// stopped it; a search stopped, or still running at the deadline, is cancelled.
    ///
    /// @param client    The cluster's client.
    /// @param path      The search's path, e.g. `/users/_search`.
    /// @param body      Its body.
    /// @param deadline  When it must end, or null for never.
    /// @param timeLimit Its time limit, as a timeout says it; or null.
    /// @param stopped   True once the caller wants it stopped.
    /// @return Elasticsearch's answer.
    /// @throws Refusal saying why it failed, was stopped or timed out.
    static JsonNode send(final ElasticsearchClient client,
                                 final String path,
                                 final ObjectNode body,
                                 final Instant deadline,
                                 final Duration timeLimit,
                                 final BooleanSupplier stopped) {
        if (stopped.getAsBoolean()) {
            throw stoppedRefusal();
        }
        if (deadline != null && !Instant.now().isBefore(deadline)) {
            throw timedOut(timeLimit);
        }
        LOGGER.debug(() -> LogUtil.message("Aggregate page request POST {}: {}", path, body));
        final BinaryEndpoint<JsonData> endpoint = new BinaryEndpoint<>(
                "es/stroom.aggregate_pages",
                r -> "POST",
                r -> path,
                r -> Map.of(),
                r -> Map.of("allow_partial_search_results", "false"),
                r -> Map.of(),
                true,
                null);
        final JsonData request = JsonData.fromJson(body.toString());
        final CompletableFuture<BinaryResponse> future = client._transport().performRequestAsync(request, endpoint,
                client._transportOptions());
        try (final BinaryResponse response = await(future, deadline, timeLimit, stopped);
                final InputStream content = response.content()) {
            return MAPPER.readTree(content);
        } catch (final InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw stoppedRefusal();
        } catch (final ExecutionException | CompletionException e) {
            throw failed(e.getCause() == null
                    ? e
                    : e.getCause());
        } catch (final IOException | JacksonException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read Elasticsearch's answer: {}", e.getMessage()), e);
            throw new Refusal(Reason.CLUSTER_ERROR, "Elasticsearch's answer couldn't be read: " + e.getMessage());
        }
    }

    private static BinaryResponse await(final CompletableFuture<BinaryResponse> future,
                                        final Instant deadline,
                                        final Duration timeLimit,
                                        final BooleanSupplier stopped)
            throws InterruptedException, ExecutionException {
        while (true) {
            final long waitMs = deadline == null
                    ? STOP_CHECK.toMillis()
                    : Math.min(Duration.between(Instant.now(), deadline).toMillis(), STOP_CHECK.toMillis());
            if (waitMs <= 0) {
                future.cancel(true);
                throw timedOut(timeLimit);
            }
            try {
                return future.get(waitMs, TimeUnit.MILLISECONDS);
            } catch (final TimeoutException e) {
                if (stopped.getAsBoolean()) {
                    future.cancel(true);
                    LOGGER.debug("Aggregate page request stopped by its caller, so cancelled");
                    throw stoppedRefusal();
                }
            }
        }
    }

    private static Refusal stoppedRefusal() {
        return new Refusal(Reason.STOPPED, "The read was stopped, so it was cancelled in Elasticsearch");
    }

    private static Refusal timedOut(final Duration timeLimit) {
        return new Refusal(Reason.TIMEOUT, "The read took longer than " + (timeLimit == null
                ? "it may"
                : timeLimit.toMillis() < 1_000
                        ? timeLimit.toMillis() + " ms"
                        : timeLimit.toSeconds() + " seconds") + ", so it was cancelled");
    }

    // What a failed request is refused as.
    private static Refusal failed(final Throwable cause) {
        if (cause instanceof final Refusal refusal) {
            return refusal;
        }
        final ElasticErrors.Classified classified = ElasticErrors.classify(cause);
        final String said = " Elasticsearch said: " + NullSafe.nonBlankStringElse(classified.reason(),
                cause instanceof final ElasticsearchException e
                        ? reason(e)
                        : NullSafe.string(cause.getMessage()));
        switch (classified.kind()) {
            case SHORT_OF_MEMORY -> {
                return new Refusal(Reason.CLUSTER_BUSY, "Elasticsearch is short of memory right now, so it refused "
                                                        + "the read: try again shortly." + said);
            }
            case OVERLOADED -> {
                return new Refusal(Reason.CLUSTER_BUSY, "Elasticsearch is overloaded right now, so it refused the "
                                                        + "read: try again shortly." + said);
            }
            case TOO_MUCH_MEMORY -> {
                return new Refusal(Reason.TOO_MUCH_MEMORY, "The read needs more memory than Elasticsearch allows "
                                                           + "it: narrow the time range, or ask for a smaller page "
                                                           + "or fewer metrics." + said);
            }
            case OTHER -> {
                // Below.
            }
        }
        if (cause instanceof final ElasticsearchException e) {
            return new Refusal(Reason.REFUSED, "Elasticsearch refused the read: " + reason(e));
        }
        LOGGER.debug(() -> LogUtil.message("Aggregate page request failed: {}", cause.getMessage()), cause);
        return new Refusal(Reason.CLUSTER_ERROR, "The read failed: "
                                                 + NullSafe.nonBlankStringElse(cause.getMessage(),
                cause.getClass().getSimpleName()));
    }

    // Elasticsearch's reason (its root cause's, which says where).
    private static String reason(final ElasticsearchException e) {
        final ErrorCause error = e.error();
        String reason = null;
        if (error != null) {
            reason = NullSafe.list(error.rootCause()).stream()
                    .map(ErrorCause::reason)
                    .filter(NullSafe::isNonBlankString)
                    .findFirst()
                    .orElse(NullSafe.nonBlankStringElse(error.reason(), error.type()));
        }
        return PROBLEMS_PREFIX.matcher(NullSafe.nonBlankStringElse(reason, NullSafe.string(e.getMessage())))
                .replaceFirst("").strip();
    }


    // --------------------------------------------------------------------------------


    /// A scope, as it is read.
    ///
    /// @param docs      Its document, checked.
    /// @param indexDoc  The document.
    /// @param indexName Its index name.
    /// @param timeField Its time field, or null.
    /// @param mapping   Its fields by name; empty where its mapping isn't known.
    /// @param filters   Its query's filters: the expression, the time range and the terms.
    record Read(ElasticDocs.Checked docs,
                ElasticIndexDoc indexDoc,
                String indexName,
                String timeField,
                Map<String, ElasticEql.Field> mapping,
                ArrayNode filters) {

    }
}
