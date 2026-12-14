/*
 * Copyright 2016-2025 Crown Copyright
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

import stroom.ai.api.AiService;
import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.common.v2.IndexFieldCache;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
import stroom.task.api.TaskTerminatedException;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.functions.TriFunction;
import stroom.util.shared.NullSafe;

import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.mapping.Property.Kind;
import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.MatchAllQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.QueryBuilders;
import co.elastic.clients.elasticsearch._types.query_dsl.UntypedRangeQuery;
import co.elastic.clients.json.JsonData;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import jakarta.inject.Provider;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Convert our query objects to an Elasticsearch Query DSL query.
 */
public class SearchExpressionQueryBuilder {

    private static final String DELIMITER = ",";
    private static final String KNN_QUERY_NAME_PREFIX = "stroom-knn:";
    /// The most vector texts one query may search for. Each text is embedded and becomes its own
    /// nearest neighbour search, so the cost grows with every text. Some embedding servers also refuse
    /// larger batches.
    public static final int MAX_VECTOR_TEXTS = 32;
    private static final String VECTOR_AND_MESSAGE = "Two vector terms cannot be ANDed together. Each finds "
                                                     + "its own nearest matches, so they rarely share any. "
                                                     + "Join them with OR, or put both texts in one term.";
    private static final String FIELD_PATH_SEPARATOR = ".";
    private static final Pattern FIELD_PATH_SPLIT_PATTERN = Pattern.compile("\\.");
    private static final Pattern WILDCARD_PATTERN = Pattern.compile(".*[*?].*");
    private static final Pattern QUOTED_PATTERN = Pattern.compile("^\"(.+)\"$");
    private static final Pattern IPV4_ADDRESS_PATTERN =
            Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})(?:/\\d{1,2})?$");
    private static final Pattern IPV4_CIDR_PATTERN =
            Pattern.compile("^\\d+\\.\\d+\\.\\d+\\.\\d+/\\d{1,2}$");
    private final Provider<AiService> aiServiceProvider;
    private final ElasticIndexDoc indexDoc;
    private final IndexFieldCache indexFieldCache;
    private final WordListProvider wordListProvider;
    private final DateTimeSettings dateTimeSettings;
    // Made new for each query, so nothing carries over when the builder is reused.
    private ElasticQueryParams elasticQueryParams;
    // The vector texts in the query so far, as Elasticsearch limits the clauses in the whole query.
    private int vectorTextCount;

    public SearchExpressionQueryBuilder(
            final Provider<AiService> aiServiceProvider,
            final ElasticIndexDoc indexDoc,
            final IndexFieldCache indexFieldCache,
            final WordListProvider wordListProvider,
            final DateTimeSettings dateTimeSettings) {
        this.aiServiceProvider = aiServiceProvider;
        this.indexDoc = indexDoc;
        this.indexFieldCache = indexFieldCache;
        this.wordListProvider = wordListProvider;
        this.dateTimeSettings = dateTimeSettings;
    }

    /// The name given to the vector queries on a field, so that each hit's `matched_queries` says
    /// which vector fields found it. For a field in a nested object, the name is on the outer
    /// `nested` query, as names inside a nested query may only be reported on inner hits.
    ///
    /// @param fieldName The Elasticsearch name of the vector field.
    /// @return The query name.
    public static String getKnnQueryName(final String fieldName) {
        return KNN_QUERY_NAME_PREFIX + fieldName;
    }

    public ElasticQueryParams buildQuery(final ExpressionOperator expression) {
        elasticQueryParams = new ElasticQueryParams();
        vectorTextCount = 0;
        Query query = null;
        if (expression != null) {
            query = getQuery(expression, null, false);
        }
        if (query == null) {
            query = MatchAllQuery.of(q -> q)._toQuery();
        }

        elasticQueryParams.setQuery(query);
        return elasticQueryParams;
    }

    /// Builds the query for an item.
    ///
    /// @param item     The expression item.
    /// @param filter   The filter that vector terms in the item must apply when finding their nearest
    ///                 neighbours, made from the conditions ANDed around the item. `null` if there is none.
    /// @param underNot `true` if the item is inside a NOT.
    /// @return The query, or `null` if the item adds nothing to the search.
    private Query getQuery(final ExpressionItem item,
                           final List<Query> filter,
                           final boolean underNot) {
        if (item.enabled()) {
            if (item instanceof final ExpressionTerm term) {
                // Create queries for single terms.
                return getTermQuery(term, filter, underNot);
            } else if (item instanceof final ExpressionOperator operator) {
                // Create queries for expression tree nodes.
                if (operatorHasChildren(operator)) {
                    final Op op = operator.getOp();
                    final boolean childrenUnderNot = underNot || Op.NOT.equals(op);
                    final List<Query> innerChildQueries = op == null || op.equals(Op.AND)
                            ? getAndChildQueries(operator, filter, childrenUnderNot)
                            : getChildQueries(operator.getChildren(), filter, childrenUnderNot);

                    final BoolQuery.Builder boolQueryBuilder = QueryBuilders.bool();
                    if (op == null || op.equals(Op.AND)) {
                        innerChildQueries.forEach(boolQueryBuilder::must);
                    } else if (op.equals(Op.OR)) {
                        innerChildQueries.forEach(boolQueryBuilder::should);
                    } else if (op.equals(Op.NOT)) {
                        innerChildQueries.forEach(boolQueryBuilder::mustNot);
                    }
                    return boolQueryBuilder.build()._toQuery();
                }
            }
        }

        return null;
    }

    private List<Query> getChildQueries(final List<ExpressionItem> children,
                                        final List<Query> filter,
                                        final boolean underNot) {
        final List<Query> childQueries = new ArrayList<>();
        for (final ExpressionItem child : children) {
            final Query childQuery = getQuery(child, filter, underNot);
            if (childQuery != null) {
                childQueries.add(childQuery);
            }
        }
        return childQueries;
    }

    /// Builds the children of an AND. The children that hold no vector term are built first and,
    /// with the filter from any enclosing AND, become the `filter` of the knn queries in the children
    /// that do. So a vector term finds its nearest neighbours among the documents that meet the other
    /// conditions, rather than Elasticsearch applying them afterwards as a post-filter.
    ///
    /// Two vector terms in one AND are refused, as each finds its own nearest neighbours and they
    /// rarely share any. Nested ANDs are counted as part of this AND.
    private List<Query> getAndChildQueries(final ExpressionOperator operator,
                                           final List<Query> filter,
                                           final boolean underNot) {
        if (countVectorChildren(operator) > 1) {
            throw new SearchException(VECTOR_AND_MESSAGE);
        }

        final List<ExpressionItem> vectorChildren = new ArrayList<>();
        final List<ExpressionItem> otherChildren = new ArrayList<>();
        for (final ExpressionItem child : operator.getChildren()) {
            if (holdsVectorTerm(child)) {
                vectorChildren.add(child);
            } else {
                otherChildren.add(child);
            }
        }

        final List<Query> childQueries = getChildQueries(otherChildren, null, underNot);
        if (!vectorChildren.isEmpty()) {
            // The AND keeps its other clauses as well, as a vector term may sit in an OR beside a
            // term that is not filtered.
            final List<Query> vectorFilter = new ArrayList<>();
            if (filter != null) {
                vectorFilter.addAll(filter);
            }
            vectorFilter.addAll(childQueries);
            childQueries.addAll(getChildQueries(vectorChildren,
                    vectorFilter.isEmpty()
                            ? null
                            : vectorFilter,
                    underNot));
        }
        return childQueries;
    }

    /// @return The number of children of the AND that hold a vector term, where the children of a
    /// nested AND count as children of this one.
    private int countVectorChildren(final ExpressionOperator and) {
        int count = 0;
        for (final ExpressionItem child : and.getChildren()) {
            if (child.enabled()
                && child instanceof final ExpressionOperator operator
                && (operator.op() == null || Op.AND.equals(operator.op()))
                && operator.getChildren() != null) {
                count += countVectorChildren(operator);
            } else if (holdsVectorTerm(child)) {
                count++;
            }
        }
        return count;
    }

    /// @return `true` if the item is, or holds, an enabled term on a vector field that makes a knn
    /// query: one that has a value, and is not the `*` that tests whether the field exists.
    private boolean holdsVectorTerm(final ExpressionItem item) {
        if (item.enabled()) {
            if (item instanceof final ExpressionTerm term) {
                final String field = NullSafe.trim(term.getField());
                final String value = NullSafe.trim(term.getValue());
                final boolean makesKnnQuery = Condition.IN_DICTIONARY.equals(term.getCondition())
                                              || (!value.isEmpty() && !"*".equals(value));
                if (!field.isEmpty() && makesKnnQuery) {
                    return indexFieldCache.get(indexDoc.asDocRef(), field)
                                   instanceof final ElasticIndexField elasticIndexField
                           && isVectorField(elasticIndexField);
                }
            } else if (item instanceof final ExpressionOperator operator && operator.getChildren() != null) {
                for (final ExpressionItem child : operator.getChildren()) {
                    if (holdsVectorTerm(child)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isVectorField(final ElasticIndexField indexField) {
        return FieldType.DENSE_VECTOR.equals(indexField.getFldType())
               || Kind.DenseVector.jsonValue().equals(indexField.getNativeType());
    }

    private Query getTermQuery(final ExpressionTerm expressionTerm,
                               final List<Query> filter,
                               final boolean underNot) {
        String field = expressionTerm.getField();
        final Condition condition = expressionTerm.getCondition();
        String value = expressionTerm.getValue();
        final DocRef docRef = expressionTerm.getDocRef();

        // Clean strings to remove unwanted whitespace that the user may have added accidentally
        if (field != null) {
            field = field.trim();
        }
        if (value != null) {
            value = value.trim();
        }

        // Validate the field
        if (field == null || field.isEmpty()) {
            throw new IllegalArgumentException("Field not set");
        }
        final IndexField indexField = indexFieldCache.get(indexDoc.asDocRef(), field);
        if (!(indexField instanceof final ElasticIndexField elasticIndexField)) {
            throw new SearchException("Field not found in index: " + field);
        }
        final String fieldName = elasticIndexField.getFldName();

        // Resolve the ordered list of `nested` object paths (outermost first) that this field lives
        // under. This is computed once per term and threaded through query construction so that the
        // leaf query can be wrapped in one Elasticsearch `nested` query per level of nesting.
        final List<String> nestedPaths = getNestedPaths(fieldName);

        if (isVectorField(elasticIndexField)) {
            return getVectorQuery(expressionTerm, field, value, fieldName, nestedPaths, filter, underNot);
        }

        // Validate the expression
        if (value == null || value.isEmpty()) {
            return null;
        }
        if (Condition.IN_DICTIONARY.equals(condition)) {
            if (docRef == null || docRef.getUuid() == null) {
                throw new IllegalArgumentException("Dictionary not set for field: " + field);
            }
        }

        // Special case: if the expression is a wildcard, use the `exists` query
        if (value.equals("*")) {
            if (Condition.EQUALS.equals(condition)) {
                return wrapInNested(nestedPaths, QueryBuilders.exists(q -> q.field(fieldName)));
            } else if (Condition.NOT_EQUALS.equals(condition)) {
                return negate(wrapInNested(nestedPaths, QueryBuilders.exists(q -> q.field(fieldName))));
            }
        }

        // Create a query based on the field type and condition.
        final FieldType elasticFieldType = elasticIndexField.getFldType();
        if (elasticFieldType.equals(FieldType.ID) ||
            elasticFieldType.equals(FieldType.LONG) ||
            elasticFieldType.equals(FieldType.INTEGER)) {
            return buildScalarQuery(
                    condition, elasticIndexField, fieldName, nestedPaths, value, this::getNumber, docRef);
        } else if (elasticFieldType.equals(FieldType.FLOAT)) {
            return buildScalarQuery(
                    condition, elasticIndexField, fieldName, nestedPaths, value, this::getFloat, docRef);
        } else if (elasticFieldType.equals(FieldType.DOUBLE)) {
            return buildScalarQuery(
                    condition, elasticIndexField, fieldName, nestedPaths, value, this::getDouble, docRef);
        } else if (elasticFieldType.equals(FieldType.DATE)) {
            return buildScalarQuery(
                    condition, elasticIndexField, fieldName, nestedPaths, value, this::getDate, docRef);
        } else if (elasticFieldType.equals(FieldType.IPV4_ADDRESS)) {
            return buildScalarQuery(
                    condition, elasticIndexField, fieldName, nestedPaths, value, this::getIpV4Address, docRef);
        } else {
            return buildStringQuery(condition, value, docRef, elasticIndexField, fieldName, nestedPaths);
        }
    }

    private Query buildStringQuery(final Condition condition,
                                   final String expression,
                                   final DocRef docRef,
                                   final ElasticIndexField indexField,
                                   final String fieldName,
                                   final List<String> nestedPaths) {
        final List<String> terms = tokenizeExpression(expression).filter(term -> !term.isEmpty()).toList();
        if (terms.isEmpty()) {
            return null;
        }

        final BiFunction<String, String, Query> buildQueryFn;
        if (Kind.Keyword.jsonValue().equals(indexField.getNativeType())) {
            // Elasticsearch field mapping type is `keyword`, so generate a term-level query
            buildQueryFn = this::buildKeywordQuery;
        } else {
            // This is a type other than `keyword`, such as `text` or `wildcard`. Perform a full-text match.
            buildQueryFn = this::buildTextQuery;
        }

        switch (condition) {
            case EQUALS -> {
                return wrapInNested(nestedPaths, buildQueryFn.apply(fieldName, expression));
            }
            case NOT_EQUALS -> {
                return negate(wrapInNested(nestedPaths, buildQueryFn.apply(fieldName, expression)));
            }
            case MATCHES_REGEX -> {
                return wrapInNested(nestedPaths, QueryBuilders.regexp(q -> q
                        .field(fieldName)
                        .value(expression)
                ));
            }
            case IN -> {
                final Query inQuery;
                if (terms.size() > 1) {
                    inQuery = BoolQuery.of(q -> q
                            .should(terms.stream()
                                    .map(term -> buildQueryFn.apply(fieldName, term))
                                    .toList())
                    )._toQuery();
                } else {
                    inQuery = buildQueryFn.apply(fieldName, expression);
                }
                return wrapInNested(nestedPaths, inQuery);
            }
            case IN_DICTIONARY -> {
                return buildDictionaryQuery(condition, fieldName, docRef, indexField, nestedPaths);
            }
            default -> throw new UnsupportedOperationException(
                    "Unsupported condition '" + condition.getDisplayValue() + "' for " + indexField.getDisplayValue() +
                    " field type");
        }
    }

    /**
     * Creates an Elasticsearch query for a `keyword` field appropriate for the expression content
     */
    private Query buildKeywordQuery(final String fieldName, final String expression) {
        final Matcher quotedMatcher = QUOTED_PATTERN.matcher(expression);
        if (quotedMatcher.matches()) {
            // Expression is in quotes, so perform an exact match
            return QueryBuilders.term(q -> q
                    .field(fieldName)
                    .value(quotedMatcher.group(1)));
        } else if (WILDCARD_PATTERN.matcher(expression).matches()) {
            // Expression is a wildcard pattern, so return a wildcard query
            return QueryBuilders.wildcard(q -> q
                    .field(fieldName)
                    .value(expression)
                    .caseInsensitive(true));
        } else {
            // Perform an exact match on the provided term
            return QueryBuilders.term(q -> q
                    .field(fieldName)
                    .value(expression));
        }
    }

    /// Builds the query for a term on a vector field. `=` finds the nearest neighbours of the term's
    /// text, and `in dictionary` is an OR of that for each line of the dictionary. `= *` and `!= *`
    /// test whether the field has a value, as on other fields. A term inside a NOT, or with `!=`, is
    /// otherwise refused, as a vector search finds the nearest matches and cannot find everything
    /// except them.
    private Query getVectorQuery(final ExpressionTerm term,
                                 final String field,
                                 final String value,
                                 final String fieldName,
                                 final List<String> nestedPaths,
                                 final List<Query> filter,
                                 final boolean underNot) {
        final Condition condition = term.getCondition();
        if ("*".equals(value)) {
            if (Condition.EQUALS.equals(condition)) {
                return wrapInNested(nestedPaths, QueryBuilders.exists(q -> q.field(fieldName)));
            } else if (Condition.NOT_EQUALS.equals(condition)) {
                return negate(wrapInNested(nestedPaths, QueryBuilders.exists(q -> q.field(fieldName))));
            }
        }
        if (!Condition.IN_DICTIONARY.equals(condition) && NullSafe.isEmptyString(value)) {
            // A term with no value adds nothing to the search, as on other fields.
            return null;
        }
        if (underNot || Condition.NOT_EQUALS.equals(condition)) {
            throw new SearchException("Vector field '" + field + "' cannot be negated. A vector search finds "
                                      + "the nearest matches; it cannot find everything except them.");
        }

        final List<String> texts = switch (condition) {
            case EQUALS -> List.of(value);
            case IN_DICTIONARY -> getDictionaryTexts(field, term.getDocRef());
            default -> throw new SearchException("Condition '" + condition.getDisplayValue()
                                                 + "' cannot be used on vector field '" + field
                                                 + "'. Use '=', or 'in dictionary' to search for several texts.");
        };
        if (texts.isEmpty()) {
            // An empty dictionary has nothing to find.
            return QueryBuilders.matchNone(q -> q);
        }
        // Refuse before embedding these texts, rather than make every call and then fail at search time.
        vectorTextCount += texts.size();
        if (vectorTextCount > MAX_VECTOR_TEXTS) {
            throw new SearchException("The query searches for " + vectorTextCount + " vector texts. "
                                      + "A vector search can use at most " + MAX_VECTOR_TEXTS + ".");
        }

        if (NullSafe.hasItems(filter) && !nestedPaths.isEmpty()) {
            elasticQueryParams.addWarning("Vector field '" + field + "' is inside a nested object, so the "
                                          + "conditions ANDed with it are applied after its nearest matches "
                                          + "are found, not before. It may return few or no rows.");
        }
        final List<List<Float>> vectors = embed(fieldName, texts);
        final List<Query> queries = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            final List<Float> queryVector = vectors.get(i);
            elasticQueryParams.addKnnFieldQuery(fieldName, texts.get(i));
            queries.add(QueryBuilders.knn(q -> {
                q.field(fieldName).queryVector(queryVector);
                if (nestedPaths.isEmpty()) {
                    q.queryName(getKnnQueryName(fieldName));
                }
                // The filter is applied while finding the nearest neighbours, not after. It is left
                // off a vector in a nested object, where the knn query searches the nested documents
                // and the filter's fields may not be on them.
                if (filter != null && nestedPaths.isEmpty()) {
                    q.filter(filter);
                }
                return q;
            }));
        }

        final Query query = queries.size() == 1
                ? queries.getFirst()
                : QueryBuilders.bool().should(queries).build()._toQuery();
        return wrapInNested(nestedPaths, query, getKnnQueryName(fieldName));
    }

    /// @return One vector for each text, in the same order.
    private List<List<Float>> embed(final String fieldName,
                                    final List<String> texts) {
        if (indexDoc.getVectorGenerationModelRef() == null) {
            throw new IllegalArgumentException("Vector embedding model is not defined in data source " +
                                               indexDoc.getName());
        }

        // Query the embeddings API for a vector representation of each text.
        final OpenAIModelDoc modelDoc = aiServiceProvider.get().getOpenAIModelDoc(
                indexDoc.getVectorGenerationModelRef());
        try {
            final EmbeddingModel embeddingModel = aiServiceProvider.get().getEmbeddingModel(modelDoc);
            final List<List<Float>> vectors = texts.size() == 1
                    ? List.of(embeddingModel.embed(texts.getFirst()).content().vectorAsList())
                    : embeddingModel.embedAll(texts.stream().map(TextSegment::from).toList())
                            .content()
                            .stream()
                            .map(Embedding::vectorAsList)
                            .toList();
            if (vectors.size() != texts.size()) {
                throw new SearchException("The embedding model returned " + vectors.size()
                                          + " vectors for " + texts.size() + " texts");
            }
            return vectors;
        } catch (final TaskTerminatedException | UncheckedInterruptedException | SearchException e) {
            // A stopped search is not an error, and a refusal already says what is wrong.
            throw e;
        } catch (final Exception e) {
            if (isInterruption(e)) {
                // The HTTP client may wrap the interruption of a stopped search. Whoever caught the
                // interruption may have cleared the thread's flag, so set it again for the callers that
                // check it.
                Thread.currentThread().interrupt();
                throw new TaskTerminatedException();
            }
            throw new RuntimeException("Failed to create vector embeddings for field " + fieldName + ". " +
                                       e.getMessage(), e);
        }
    }

    /// @return `true` if the thread was interrupted, or the exception was caused by an interruption.
    /// An [java.io.InterruptedIOException] alone is not a stop: the HTTP client also throws one for
    /// its read, connect and connection pool timeouts, which are faults to report.
    private static boolean isInterruption(final Throwable throwable) {
        if (Thread.currentThread().isInterrupted()) {
            return true;
        }
        Throwable cause = throwable;
        while (cause != null) {
            if (cause instanceof InterruptedException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    /// @return The non-blank lines of the dictionary without repeats, each a text to search for.
    /// @throws SearchException if there are more lines than a vector search can use.
    private List<String> getDictionaryTexts(final String field,
                                            final DocRef docRef) {
        if (docRef == null || docRef.getUuid() == null) {
            throw new IllegalArgumentException("Dictionary not set for field: " + field);
        }
        final String[] lines = wordListProvider.getWords(docRef);
        if (lines == null) {
            throw new SearchException("Dictionary \"" + docRef + "\" not found");
        }
        final List<String> texts = Arrays.stream(lines)
                .map(String::trim)
                .filter(line -> !line.isEmpty())
                .distinct()
                .toList();
        // Refuse before any embedding call, rather than make them all and then fail at search time.
        if (texts.size() > MAX_VECTOR_TEXTS) {
            throw new SearchException("Dictionary '" + docRef.getDisplayValue() + "' on vector field '" + field
                                      + "' has " + texts.size() + " lines. A vector search can use at most "
                                      + MAX_VECTOR_TEXTS + ".");
        }
        return texts;
    }

    private Query buildTextQuery(final String fieldName, final String expression) {
        // Contains wildcard chars, so use a query string query, which supports these
        return QueryBuilders.queryString(q -> q
                .fields(fieldName)
                .query(expression)
                .analyzeWildcard(true)
        );
    }

    private Query buildScalarQuery(
            final ExpressionTerm.Condition condition,
            final ElasticIndexField indexField,
            final String fieldName,
            final List<String> nestedPaths,
            final String rawValue,
            final TriFunction<Condition, String, String, FieldValue> valueParser,
            final DocRef docRef
    ) {
        final FieldValue fieldValue;
        final List<FieldValue> fieldValues;

        switch (condition) {
            case EQUALS -> {
                fieldValue = valueParser.apply(condition, fieldName, rawValue);
                return wrapInNested(nestedPaths, QueryBuilders
                        .term(q -> q
                                .field(fieldName)
                                .value(fieldValue)));
            }
            case NOT_EQUALS -> {
                fieldValue = valueParser.apply(condition, fieldName, rawValue);
                return negate(wrapInNested(nestedPaths, QueryBuilders
                        .term(q -> q
                                .field(fieldName)
                                .value(fieldValue))));
            }
            case IN -> {
                fieldValues = tokenizeExpression(rawValue)
                        .map(val -> valueParser.apply(condition, fieldName, val))
                        .toList();
                return wrapInNested(nestedPaths, QueryBuilders
                        .terms(q -> q
                                .field(fieldName)
                                .terms(t -> t.value(fieldValues))));
            }
            case GREATER_THAN -> {
                fieldValue = valueParser.apply(condition, fieldName, rawValue);
                return wrapInNested(nestedPaths, QueryBuilders
                        .range(q -> q.untyped(UntypedRangeQuery.of(r -> r
                                .field(fieldName)
                                .gt(JsonData.of(fieldValue)))
                        )));
            }
            case GREATER_THAN_OR_EQUAL_TO -> {
                fieldValue = valueParser.apply(condition, fieldName, rawValue);
                return wrapInNested(nestedPaths, QueryBuilders
                        .range(q -> q.untyped(UntypedRangeQuery.of(r -> r
                                .field(fieldName)
                                .gte(JsonData.of(fieldValue)))
                        )));
            }
            case LESS_THAN -> {
                fieldValue = valueParser.apply(condition, fieldName, rawValue);
                return wrapInNested(nestedPaths, QueryBuilders
                        .range(q -> q.untyped(UntypedRangeQuery.of(r -> r
                                .field(fieldName)
                                .lt(JsonData.of(fieldValue)))
                        )));
            }
            case LESS_THAN_OR_EQUAL_TO -> {
                fieldValue = valueParser.apply(condition, fieldName, rawValue);
                return wrapInNested(nestedPaths, QueryBuilders
                        .range(q -> q.untyped(UntypedRangeQuery.of(r -> r
                                .field(fieldName)
                                .lte(JsonData.of(fieldValue)))
                        )));
            }
            case BETWEEN -> {
                fieldValues = tokenizeExpression(rawValue)
                        .map(val -> valueParser.apply(condition, fieldName, val))
                        .toList();
                if (fieldValues.size() != 2) {
                    throw new IllegalArgumentException(
                            "Two values needed for between query. Only " + fieldValues.size() + " provided");
                }
                return wrapInNested(nestedPaths, QueryBuilders
                        .range(q -> q.untyped(UntypedRangeQuery.of(r -> r
                                .field(fieldName)
                                .gte(JsonData.of(fieldValues.get(0)))
                                .lte(JsonData.of(fieldValues.get(1))))
                        )));
            }
            case IN_DICTIONARY -> {
                return buildDictionaryQuery(condition, fieldName, docRef, indexField, nestedPaths);
            }
            default -> throw new SearchException("Unexpected condition '" + condition.getDisplayValue() + "' for " +
                                                 indexField.getFldType().getDisplayValue() + " field type");
        }
    }

    private Query negate(final Query query) {
        // To enable SQL style functionality we have to tell Elastic to match all except the specified term.
        return QueryBuilders.bool()
                .should(MatchAllQuery.of(q -> q)._toQuery())
                .mustNot(query)
                .build()._toQuery();
    }

    /**
     * Determines the ordered list of Elasticsearch `nested` object paths that a field lives under,
     * from outermost to innermost.
     * <p>
     * For a field {@code a.b.c.d} where {@code a}, {@code a.b} and {@code a.b.c} are all mapped as
     * `nested` types, this returns {@code [a, a.b, a.b.c]}. Only the ancestor path segments are
     * inspected (the leaf segment {@code d} is the scalar/text field being queried and is never a
     * nesting level itself). Ancestors that are not mapped as `nested` (for example plain `object`
     * fields, which do not require a nested query) are skipped.
     *
     * @param fieldName the fully qualified (dot-delimited) field name
     * @return the nesting paths in outermost-first order, or an empty list if the field is not nested
     */
    private List<String> getNestedPaths(final String fieldName) {
        if (fieldName == null || !fieldName.contains(FIELD_PATH_SEPARATOR)) {
            return Collections.emptyList();
        }

        final String[] segments = FIELD_PATH_SPLIT_PATTERN.split(fieldName);
        final List<String> nestedPaths = new ArrayList<>();
        final StringBuilder pathBuilder = new StringBuilder();

        // Inspect each ancestor path (i.e. every prefix except the leaf field itself) and collect
        // those that are mapped as `nested`. This naturally supports arbitrarily deep nesting.
        for (int i = 0; i < segments.length - 1; i++) {
            if (i > 0) {
                pathBuilder.append(FIELD_PATH_SEPARATOR);
            }
            pathBuilder.append(segments[i]);

            final String path = pathBuilder.toString();
            if (isNestedField(path)) {
                nestedPaths.add(path);
            }
        }

        return nestedPaths;
    }

    /**
     * @return true if the field at the given path is mapped in Elasticsearch as a `nested` type.
     */
    private boolean isNestedField(final String path) {
        final IndexField indexField = indexFieldCache.get(indexDoc.asDocRef(), path);
        return indexField instanceof final ElasticIndexField elasticIndexField &&
               Kind.Nested.jsonValue().equals(elasticIndexField.getNativeType());
    }

    /**
     * Convenience overload that resolves the nesting paths for the given field and wraps the query.
     *
     * @see #wrapInNested(List, Query)
     */
    private Query wrapInNested(final String fieldName, final Query query) {
        return wrapInNested(getNestedPaths(fieldName), query);
    }

    /**
     * Wraps a leaf query in one Elasticsearch `nested` query per level of nesting the field is
     * subject to, supporting arbitrarily deep nesting by chaining `nested` queries.
     * <p>
     * Given nesting paths {@code [a, a.b]} and a leaf query {@code Q}, this produces:
     * <pre>
     *   nested(path=a, query=
     *       nested(path=a.b, query=Q))
     * </pre>
     * The paths are supplied outermost-first, so wrapping is applied from the innermost path
     * outwards to preserve that structure. If the field is not nested, the leaf query is returned
     * unchanged, keeping behaviour identical for non-nested fields.
     *
     * @param nestedPaths the nesting paths in outermost-first order (see {@link #getNestedPaths})
     * @param query       the leaf query to wrap
     * @return the (possibly wrapped) query
     */
    private Query wrapInNested(final List<String> nestedPaths, final Query query) {
        return wrapInNested(nestedPaths, query, null);
    }

    /// Wraps a leaf query in one `nested` query per level of nesting, as
    /// [#wrapInNested(List, Query)] does, and names the outermost `nested` query.
    ///
    /// @param nestedPaths The nesting paths, outermost first.
    /// @param query       The leaf query to wrap.
    /// @param queryName   The name for the outermost `nested` query, or `null` for none. It is not
    ///                    used if the field is not nested.
    /// @return The query, wrapped if the field is nested.
    private Query wrapInNested(final List<String> nestedPaths,
                               final Query query,
                               final String queryName) {
        if (nestedPaths == null || nestedPaths.isEmpty()) {
            return query;
        }

        Query wrapped = query;
        // Wrap from the innermost path outwards so that the outermost `nested` query is applied last.
        for (int i = nestedPaths.size() - 1; i >= 0; i--) {
            final String path = nestedPaths.get(i);
            final Query inner = wrapped;
            final boolean outermost = i == 0;
            wrapped = QueryBuilders.nested(n -> {
                n.path(path).query(inner);
                if (outermost && queryName != null) {
                    n.queryName(queryName);
                }
                return n;
            });
        }

        return wrapped;
    }

    /**
     * Split an expression into is component terms. Useful for extracting terms for use with "in" or "contains"
     * conditions
     *
     * @param expression - Example: "1,2, 3"
     * @return - Stream of terms. Example: [ "1", "2", "3" ]
     */
    private Stream<String> tokenizeExpression(final String expression) {
        if (expression != null) {
            return Arrays.stream(expression.split(DELIMITER))
                    .map(String::trim)
                    .filter(token -> !token.isEmpty());
        } else {
            return Stream.empty();
        }
    }

    private FieldValue getDate(final Condition condition, final String fieldName, final String value) {
        return FieldValue.of(DateExpressionParser.getMs(fieldName, value, dateTimeSettings));
    }

    /**
     * Validates the format of an IPv4 address. CIDR notation is allowed (e.g. 192.168.1.1/24) for equality
     * conditions (EQUALS, IN and IN_DICTIONARY).
     */
    private FieldValue getIpV4Address(final Condition condition, final String fieldName, final String value) {
        final Matcher ipAddressMatcher = IPV4_ADDRESS_PATTERN.matcher(value);
        try {
            if (ipAddressMatcher.matches()) {
                InetAddress.getByAddress(new byte[]{
                        Integer.valueOf(ipAddressMatcher.group(1)).byteValue(),
                        Integer.valueOf(ipAddressMatcher.group(2)).byteValue(),
                        Integer.valueOf(ipAddressMatcher.group(3)).byteValue(),
                        Integer.valueOf(ipAddressMatcher.group(4)).byteValue()
                });
            } else {
                throw new IllegalArgumentException();
            }
        } catch (final Exception e) {
            throw new IllegalArgumentException("Invalid IPv4 address format: " + value + " for field \"" +
                                               fieldName + "\"");
        }

        if (!condition.equals(Condition.EQUALS) && !condition.equals(Condition.IN) &&
            !condition.equals(Condition.IN_DICTIONARY) && IPV4_CIDR_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("CIDR notation is only supported for EQUALS and IN operators. " +
                                               "Value provided: \"" + value + "\". Operator: \"" +
                                               condition.getDisplayValue() + "\"");
        }
        return FieldValue.of(value);
    }

    private FieldValue getNumber(final Condition condition, final String fieldName, final String value) {
        try {
            return FieldValue.of(Long.parseLong(value));
        } catch (final NumberFormatException e) {
            throw new NumberFormatException(
                    "Expected a numeric value for field \"" + fieldName + "\" but was given string \"" + value + "\""
            );
        }
    }

    private FieldValue getFloat(final Condition condition, final String fieldName, final String value) {
        try {
            return FieldValue.of(Float.parseFloat(value));
        } catch (final NumberFormatException e) {
            throw new NumberFormatException(
                    "Expected a decimal (float) value for field \"" + fieldName + "\" but was given string \"" +
                    value + "\""
            );
        }
    }

    private FieldValue getDouble(final Condition condition, final String fieldName, final String value) {
        try {
            return FieldValue.of(Double.parseDouble(value));
        } catch (final NumberFormatException e) {
            throw new NumberFormatException(
                    "Expected a decimal (double) value for field \"" + fieldName + "\" but was given string \"" +
                    value + "\""
            );
        }
    }

    /**
     * Loads the specified Dictionary from the doc store. Each line is combined with AND logic.
     * <p>
     * When the field is nested, the resulting combined query is wrapped in the appropriate chain of
     * `nested` queries. All lines target the same field (and therefore the same nesting paths), so a
     * single outer wrap is applied to the combined query.
     */
    private Query buildDictionaryQuery(
            final Condition condition,
            final String fieldName,
            final DocRef docRef,
            final ElasticIndexField indexField,
            final List<String> nestedPaths
    ) {
        final String[] lines = wordListProvider.getWords(docRef);
        final BoolQuery.Builder builder = new BoolQuery.Builder();

        for (final String line : lines) {
            final BoolQuery.Builder mustQueries = new BoolQuery.Builder();
            final FieldType elasticFieldType = indexField.getFldType();

            if (elasticFieldType.equals(FieldType.ID) ||
                elasticFieldType.equals(FieldType.LONG) ||
                elasticFieldType.equals(FieldType.INTEGER)) {
                mustQueries.must(QueryBuilders.term(q -> q
                        .field(fieldName)
                        .value(getNumber(condition, fieldName, line))));
            } else if (elasticFieldType.equals(FieldType.FLOAT)) {
                mustQueries.must(QueryBuilders.term(q -> q
                        .field(fieldName)
                        .value(getFloat(condition, fieldName, line))));
            } else if (elasticFieldType.equals(FieldType.DOUBLE)) {
                mustQueries.must(QueryBuilders.term(q -> q
                        .field(fieldName)
                        .value(getDouble(condition, fieldName, line))));
            } else if (elasticFieldType.equals(FieldType.DATE)) {
                mustQueries.must(QueryBuilders.term(q -> q
                        .field(fieldName)
                        .value(getDate(condition, fieldName, line))));
            } else if (elasticFieldType.equals(FieldType.IPV4_ADDRESS)) {
                mustQueries.must(QueryBuilders.term(q -> q
                        .field(fieldName)
                        .value(getIpV4Address(condition, fieldName, line))));
            } else if (indexField.getFldType().equals(FieldType.KEYWORD)) {
                mustQueries.must(buildKeywordQuery(fieldName, line));
            } else {
                mustQueries.must(buildTextQuery(fieldName, line));
            }

            builder.should(mustQueries.build()._toQuery());
        }

        return wrapInNested(nestedPaths, builder.build()._toQuery());
    }

    private boolean operatorHasChildren(final ExpressionOperator operator) {
        if (operator != null && operator.enabled() && operator.getChildren() != null) {
            for (final ExpressionItem child : operator.getChildren()) {
                if (child.enabled()) {
                    if (child instanceof final ExpressionOperator childOperator) {
                        if (operatorHasChildren(childOperator)) {
                            return true;
                        }
                    } else {
                        return true;
                    }
                }
            }
        }

        return false;
    }
}
