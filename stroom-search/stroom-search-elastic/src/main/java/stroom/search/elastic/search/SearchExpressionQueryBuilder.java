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
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.VectorSimilarityFunctionType;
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
    private static final String SCRIPT_QUERY_VECTOR = "query_vector";
    private static final String SCRIPT_FIELD = "field";
    // Wildcards and regular expressions that match every value, so they narrow nothing.
    private static final Pattern MATCH_ANY_WILDCARD_PATTERN = Pattern.compile("\\*+");
    private static final Pattern MATCH_ANY_REGEX_PATTERN = Pattern.compile("\\^?(\\.\\*)*\\$?");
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
    // The number of ANDs being built that narrow the rows with a condition other than a vector term.
    // A negated vector term may only be built inside one, so its similarity is not worked out for
    // every row in the index.
    private int narrowingDepth;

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
        narrowingDepth = 0;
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
    /// @param underNot `true` if the item is negated by the NOTs around it: inside one NOT, or an odd
    ///                 number of them, as two negations cancel.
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
                    final boolean childrenUnderNot = underNot != Op.NOT.equals(op);
                    final List<Query> innerChildQueries = op == null || op.equals(Op.AND)
                            ? getAndChildQueries(operator, filter, childrenUnderNot)
                            : getChildQueries(operator.getChildren(), filter, childrenUnderNot);

                    final BoolQuery.Builder boolQueryBuilder = QueryBuilders.bool();
                    if (op == null || op.equals(Op.AND)) {
                        innerChildQueries.forEach(boolQueryBuilder::must);
                    } else if (op.equals(Op.OR)) {
                        innerChildQueries.forEach(boolQueryBuilder::should);
                    } else if (op.equals(Op.NOT)) {
                        innerChildQueries.forEach(child -> addNegated(boolQueryBuilder, child));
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

    /// Builds the children of an AND. The children that hold no nearest-neighbour search are built
    /// first and, with the filter from any enclosing AND, become the `filter` of the knn queries in the
    /// children that do. So a vector term finds its nearest neighbours among the documents that meet
    /// the other conditions, rather than Elasticsearch applying them afterwards as a post-filter. A
    /// negated vector term is an exact check, not a nearest-neighbour search, so it is one of the other
    /// conditions.
    ///
    /// Two nearest-neighbour searches in one AND are refused, as each finds its own nearest neighbours
    /// and they rarely share any. Nested ANDs are counted as part of this AND.
    private List<Query> getAndChildQueries(final ExpressionOperator operator,
                                           final List<Query> filter,
                                           final boolean underNot) {
        if (countKnnChildren(operator, underNot) > 1) {
            throw new SearchException(VECTOR_AND_MESSAGE);
        }

        final List<ExpressionItem> knnChildren = new ArrayList<>();
        final List<ExpressionItem> otherChildren = new ArrayList<>();
        for (final ExpressionItem child : operator.getChildren()) {
            if (holdsKnnTerm(child, underNot)) {
                knnChildren.add(child);
            } else {
                otherChildren.add(child);
            }
        }

        final boolean narrows = isNarrowing(operator);
        if (narrows) {
            narrowingDepth++;
        }
        try {
            final List<Query> childQueries = getChildQueries(otherChildren, null, underNot);
            if (!knnChildren.isEmpty()) {
                // The AND keeps its other clauses as well, as a vector term may sit in an OR beside a
                // term that is not filtered.
                final List<Query> vectorFilter = new ArrayList<>();
                if (filter != null) {
                    vectorFilter.addAll(filter);
                }
                vectorFilter.addAll(childQueries);
                childQueries.addAll(getChildQueries(knnChildren,
                        vectorFilter.isEmpty()
                                ? null
                                : vectorFilter,
                        underNot));
            }
            return childQueries;
        } finally {
            if (narrows) {
                narrowingDepth--;
            }
        }
    }

    /// @return The number of children of the AND that hold a nearest-neighbour search, where the
    /// children of a nested AND count as children of this one.
    private int countKnnChildren(final ExpressionOperator and,
                                 final boolean underNot) {
        int count = 0;
        for (final ExpressionItem child : and.getChildren()) {
            if (child.enabled()
                && child instanceof final ExpressionOperator operator
                && isAnd(operator)
                && operator.getChildren() != null) {
                count += countKnnChildren(operator, underNot);
            } else if (holdsKnnTerm(child, underNot)) {
                count++;
            }
        }
        return count;
    }

    /// @return `true` if the item is, or holds, a vector term that is a nearest-neighbour search: one
    /// that is not negated, counting `!=` and each NOT around it, so that two negations cancel. A
    /// negated vector term is an exact check instead.
    private boolean holdsKnnTerm(final ExpressionItem item,
                                 final boolean underNot) {
        if (!item.enabled()) {
            return false;
        }
        if (item instanceof final ExpressionTerm term) {
            return underNot == Condition.NOT_EQUALS.equals(term.getCondition())
                   && holdsVectorTerm(term);
        }
        if (item instanceof final ExpressionOperator operator && operator.getChildren() != null) {
            final boolean childrenUnderNot = underNot != Op.NOT.equals(operator.op());
            for (final ExpressionItem child : operator.getChildren()) {
                if (holdsKnnTerm(child, childrenUnderNot)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isAnd(final ExpressionOperator operator) {
        return operator.op() == null || Op.AND.equals(operator.op());
    }

    /// @return `true` if the AND has a child that limits the rows to those meeting a condition, other
    /// than a vector term, such as a feed or the dashboard's time range. A NOT or `!=` does not, as it
    /// leaves every other row.
    private boolean isNarrowing(final ExpressionOperator and) {
        for (final ExpressionItem child : and.getChildren()) {
            if (narrowsRows(child)) {
                return true;
            }
        }
        return false;
    }

    /// @return `true` if the item only matches rows meeting a condition that is not a vector term.
    /// An AND does if any of its children does, even beside a vector term.
    private boolean narrowsRows(final ExpressionItem item) {
        if (!item.enabled()) {
            return false;
        }
        if (item instanceof final ExpressionTerm term) {
            return !holdsVectorTerm(term) && narrowsRows(term);
        }
        if (item instanceof final ExpressionOperator operator && NullSafe.hasItems(operator.getChildren())) {
            if (isAnd(operator)) {
                return isNarrowing(operator);
            } else if (Op.OR.equals(operator.op())) {
                // An OR narrows only if every branch it can match does.
                return operator.getChildren().stream()
                               .filter(ExpressionItem::enabled)
                               .allMatch(this::narrowsRows)
                       && operator.getChildren().stream().anyMatch(ExpressionItem::enabled);
            }
        }
        return false;
    }

    /// @return `true` if the term on a field that is not a vector field limits the rows. `!=` does
    /// not, nor does `= *`, which every row with a value matches, nor a term with nothing to match,
    /// which is left out of the query, nor a wildcard or regular expression written to match every
    /// value, such as `**` or `.*`. This goes by how the term is written, so it is a guard against the
    /// plain cases, not a proof: a pattern that only happens to match every value still counts.
    private static boolean narrowsRows(final ExpressionTerm term) {
        final Condition condition = term.getCondition();
        if (Condition.NOT_EQUALS.equals(condition)) {
            return false;
        }
        if (Condition.IN_DICTIONARY.equals(condition) || Condition.IS_DOC_REF.equals(condition)) {
            return term.getDocRef() != null;
        }
        final String value = NullSafe.trim(term.getValue());
        if (Condition.IN.equals(condition)) {
            // `in` with only commas has no values, so it is left out of the query.
            return Arrays.stream(value.split(",")).anyMatch(part -> !part.isBlank());
        }
        if (Condition.MATCHES_REGEX.equals(condition) || Condition.MATCHES_REGEX_CASE_SENSITIVE.equals(condition)) {
            return !MATCH_ANY_REGEX_PATTERN.matcher(value).matches();
        }
        // `*`, `**` and so on match every value.
        return !value.isEmpty() && !MATCH_ANY_WILDCARD_PATTERN.matcher(value).matches();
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
            return getVectorQuery(expressionTerm, elasticIndexField, field, value, nestedPaths, filter, underNot);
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
    /// text, and `in dictionary` is an OR of that for each line of the dictionary. With a similarity
    /// threshold on the index, the nearest neighbours scoring below it are dropped. On a field the
    /// threshold cannot be used with, such as one of byte vectors, they are kept, with a warning.
    ///
    /// A term inside a NOT, or `!=`, is a different search: it checks the similarity of each document
    /// the rest of the query leaves, and removes those at or above the threshold. Without a threshold
    /// that can be used on the field it is refused, as a nearest-neighbour search cannot be negated:
    /// it finds the nearest matches, not a set of documents that everything else is the rest of. It is
    /// also refused when nothing else in the query narrows the documents, as every one would be checked.
    ///
    /// `= *` and `!= *` test whether the field has a value, as on other fields.
    private Query getVectorQuery(final ExpressionTerm term,
                                 final ElasticIndexField indexField,
                                 final String field,
                                 final String value,
                                 final List<String> nestedPaths,
                                 final List<Query> filter,
                                 final boolean underNot) {
        final String fieldName = indexField.getFldName();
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

        final VectorSimilarityFunctionType similarityFunction = NullSafe.get(
                indexField.getDenseVectorFieldConfig(),
                DenseVectorFieldConfig::getVectorSimilarityFunction);
        final boolean notEquals = Condition.NOT_EQUALS.equals(condition);
        // `!=` inside a NOT is not negated, as the two negations cancel.
        final boolean negated = underNot != notEquals;
        final Float threshold = getFieldThreshold(field, similarityFunction, negated);
        if (negated) {
            if (threshold == null) {
                throw new SearchException("Vector field '" + field + "' cannot be negated without a similarity "
                                          + "threshold. Set one on the index to exclude rows similar to the "
                                          + "text.");
            }
            if (narrowingDepth == 0) {
                throw new SearchException("Vector field '" + field + "' cannot be negated in a search that "
                                          + "nothing else narrows, as the similarity of every row would be "
                                          + "checked. AND it with another condition, such as a feed, or "
                                          + "set a time range if the index has a time field.");
            }
        }

        final List<String> texts = switch (condition) {
            case EQUALS, NOT_EQUALS -> List.of(value);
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

        if (!negated && NullSafe.hasItems(filter) && !nestedPaths.isEmpty()) {
            elasticQueryParams.addWarning("Vector field '" + field + "' is inside a nested object, so the "
                                          + "conditions ANDed with it are applied after its nearest matches "
                                          + "are found, not before. It may return few or no rows.");
        }
        final List<List<Float>> vectors = embed(fieldName, texts);
        final List<Query> queries = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            final List<Float> queryVector = vectors.get(i);
            if (negated) {
                // An exact check, so it is neither named nor reranked as a nearest-neighbour search.
                queries.add(similarAtOrAbove(fieldName, queryVector, similarityFunction, threshold));
            } else {
                elasticQueryParams.addKnnFieldQuery(fieldName, texts.get(i));
                queries.add(nearestNeighbours(fieldName, queryVector, nestedPaths, filter, similarityFunction,
                        threshold));
            }
        }

        final Query query = queries.size() == 1
                ? queries.getFirst()
                : QueryBuilders.bool().should(queries).build()._toQuery();
        if (negated) {
            // A document is similar if any of its nested vectors is. Inside a NOT, the NOT removes the
            // similar documents. `!=` removes them itself, as on other fields.
            final Query similar = wrapInNested(nestedPaths, query);
            return notEquals
                    ? negate(similar)
                    : similar;
        }
        final Query nearest = wrapInNested(nestedPaths, query, getKnnQueryName(fieldName));
        // `!=` inside a NOT: the NOT around it negates this again.
        return notEquals
                ? negate(nearest)
                : nearest;
    }

    /// Gives the index's similarity threshold for a vector term on the field. The threshold is set once
    /// for the whole index, so a field it cannot be used with does not stop the field's nearest matches
    /// being found: they are kept, with a warning. Only a negated term, which needs the threshold, is
    /// refused there.
    ///
    /// @param field              The field, as the user wrote it.
    /// @param similarityFunction The field's similarity function, or `null` if it does not hold float
    ///                           vectors, its mapping could not be read, or the indices the index name
    ///                           matches map it differently.
    /// @param negated            `true` if the term is inside a NOT or is `!=`.
    /// @return The threshold, or `null` if there is none or it is not used on the field.
    /// @throws SearchException if the saved threshold is not from 0 to 1, such as one that did not come
    /// through the index editor, e.g. from an import, or if a negated term cannot use it.
    private Float getFieldThreshold(final String field,
                                    final VectorSimilarityFunctionType similarityFunction,
                                    final boolean negated) {
        final Float threshold = indexDoc.getVectorSimilarityThreshold();
        if (threshold == null) {
            return null;
        }
        final String rangeProblem = DenseVectorFieldConfig.checkSimilarityThreshold(threshold, null);
        if (rangeProblem != null) {
            throw new SearchException("The index's similarity threshold cannot be used with vector field '"
                                      + field + "'. " + rangeProblem);
        }
        final String reason;
        if (similarityFunction == null) {
            reason = "it does not hold float vectors, its similarity function could not be read, or the indices "
                     + "the index name matches score it differently";
        } else if (VectorSimilarityFunctionType.MAXIMUM_INNER_PRODUCT.equals(similarityFunction)) {
            reason = "it uses maximum inner product, whose scores are not limited to 0 to 1";
        } else {
            return threshold;
        }
        if (negated) {
            throw new SearchException("Vector field '" + field + "' cannot be negated, as " + reason
                                      + ", so the index's similarity threshold cannot be used with it.");
        }
        elasticQueryParams.addWarning("The index's similarity threshold is not used on vector field '" + field
                                      + "', as " + reason + ". Its nearest matches are not cut.");
        return null;
    }

    /// @return A knn query for the nearest neighbours of the vector among the documents the filter
    /// keeps, without those scoring below the threshold if there is one.
    private static Query nearestNeighbours(final String fieldName,
                                           final List<Float> queryVector,
                                           final List<String> nestedPaths,
                                           final List<Query> filter,
                                           final VectorSimilarityFunctionType similarityFunction,
                                           final Float threshold) {
        final Query knnQuery = QueryBuilders.knn(q -> {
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
        });
        if (threshold == null) {
            return knnQuery;
        }
        // The exact check runs on the nearest neighbours only, and keeps their scores. The knn query's
        // own similarity option is not used, as it compares quantised scores, which put a vector at the
        // threshold on either side of it.
        return QueryBuilders.bool(b -> b
                .must(knnQuery)
                .filter(similarAtOrAbove(fieldName, queryVector, similarityFunction, threshold)));
    }

    /// @return A query for the documents whose vector scores at or above the threshold against the
    /// query vector. The score is the 0 to 1 score of the field's similarity function, as for Lucene
    /// fields, worked out from the vectors at full precision even if the index holds them quantised.
    /// Documents without a vector do not match.
    private static Query similarAtOrAbove(final String fieldName,
                                  final List<Float> queryVector,
                                  final VectorSimilarityFunctionType similarityFunction,
                                  final float threshold) {
        final String script = getSimilarityScript(similarityFunction);
        return QueryBuilders.scriptScore(q -> q
                // The script fails on a document without a vector.
                .query(QueryBuilders.exists(e -> e.field(fieldName)))
                .script(s -> s
                        .source(source -> source.scriptString(script))
                        .params(SCRIPT_QUERY_VECTOR, JsonData.of(queryVector))
                        .params(SCRIPT_FIELD, JsonData.of(fieldName)))
                .minScore(threshold));
    }

    /// @return The Painless script that gives the 0 to 1 score of a vector against the query vector,
    /// as Lucene works it out for the similarity function. It works in floats, as Lucene does, so a
    /// score is not rounded differently before it is compared with the threshold. The sum over the
    /// dimensions may still be added up in another order, so a score may differ in its last digit.
    private static String getSimilarityScript(final VectorSimilarityFunctionType similarityFunction) {
        final String queryVector = "params." + SCRIPT_QUERY_VECTOR;
        final String field = "params." + SCRIPT_FIELD;
        return switch (similarityFunction) {
            case COSINE -> "Math.max((1.0f + (float) cosineSimilarity(" + queryVector + ", " + field
                           + ")) / 2.0f, 0.0f)";
            case DOT_PRODUCT -> "Math.max((1.0f + (float) dotProduct(" + queryVector + ", " + field
                                + ")) / 2.0f, 0.0f)";
            case EUCLIDEAN -> "float d = (float) l2norm(" + queryVector + ", " + field
                              + "); return 1.0f / (1.0f + d * d);";
            // Refused before this, as its scores are not limited to 0 to 1.
            case MAXIMUM_INNER_PRODUCT -> throw new IllegalArgumentException(
                    "No 0 to 1 similarity script for maximum inner product");
        };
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

    /// Adds a child of a NOT to the NOT's query. A child that is itself a negation, such as `!=` or a
    /// NOT of one item, is added as the query it negates, as the two negations cancel. A vector search
    /// then stays a positive clause, where Elasticsearch reports it in each hit's matched queries for
    /// reranking.
    private static void addNegated(final BoolQuery.Builder not,
                                   final Query child) {
        final Query negated = getNegatedQuery(child);
        if (negated != null) {
            not.must(negated);
        } else {
            not.mustNot(child);
        }
    }

    /// @return The one query that the query negates, if it is a `bool` query that only negates it, as
    /// [#negate(Query)] and a NOT of one item make. `null` if it is not.
    private static Query getNegatedQuery(final Query query) {
        if (!query.isBool()) {
            return null;
        }
        final BoolQuery bool = query.bool();
        final boolean onlyNegates = bool.mustNot().size() == 1
                                    && bool.must().isEmpty()
                                    && bool.filter().isEmpty()
                                    && bool.minimumShouldMatch() == null
                                    && bool.queryName() == null
                                    && bool.should().stream().allMatch(Query::isMatchAll);
        return onlyNegates
                ? bool.mustNot().getFirst()
                : null;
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
