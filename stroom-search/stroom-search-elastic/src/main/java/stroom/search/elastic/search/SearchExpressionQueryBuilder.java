/*
 * Copyright 2021 Crown Copyright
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
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.StroomQLLiterals;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.VectorSimilarityFunctionType;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.api.datasource.QueryOptionDefinition;
import stroom.query.api.datasource.QueryOptionUtil;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.TypedTerms;
import stroom.query.language.functions.HasPattern;
import stroom.query.language.functions.HasPattern.Part;
import stroom.search.elastic.shared.ElasticDenseVectorSettings;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
import stroom.search.elastic.shared.ElasticIndexFieldSettings;
import stroom.search.elastic.shared.ElasticVirtualFieldGroup;
import stroom.task.api.TaskTerminatedException;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.functions.TriFunction;
import stroom.util.shared.NullSafe;

import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.mapping.Property.Kind;
import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.MatchAllQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.QueryBuilders;
import co.elastic.clients.elasticsearch._types.query_dsl.UntypedRangeQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.ZeroTermsQuery;
import co.elastic.clients.json.JsonData;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import jakarta.inject.Provider;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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
    // The largest value of an Elasticsearch `unsigned_long` field, 2^64 - 1
    private static final BigInteger UNSIGNED_LONG_MAX = BigInteger.ONE.shiftLeft(Long.SIZE).subtract(BigInteger.ONE);
    private static final Pattern WILDCARD_PATTERN = Pattern.compile(".*[*?].*");
    private static final Pattern QUOTED_PATTERN = Pattern.compile("^\"(.+)\"$");
    // The mapping parameters of a keyword field that make a term of it find other rows than its exact value.
    private static final String IGNORE_ABOVE = "ignore_above";
    private static final String NORMALIZER = "normalizer";
    // The most values Elasticsearch accepts in one `terms` query by default (`index.max_terms_count`)
    static final int MAX_TERMS_COUNT = 65_536;
    private static final Pattern IPV4_ADDRESS_PATTERN =
            Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})(?:/(\\d{1,2}))?$");
    private static final int IPV4_OCTET_COUNT = 4;
    private static final int IPV4_MAX_OCTET = 255;
    private static final int IPV4_MAX_PREFIX_LENGTH = 32;
    private static final Pattern IPV4_CIDR_PATTERN =
            Pattern.compile("^\\d+\\.\\d+\\.\\d+\\.\\d+/\\d{1,2}$");
    private final Provider<AiService> aiServiceProvider;
    private final ElasticIndexDoc indexDoc;
    private final IndexFieldCache indexFieldCache;
    private final WordListProvider wordListProvider;
    private final DateTimeSettings dateTimeSettings;
    // Made new for each query, so nothing carries over when the builder is reused.
    private ElasticQueryParams elasticQueryParams;
    // The doc's mapped fields by name, built when first needed
    private Map<String, ElasticIndexField> mappedFields;
    // How many virtual field groups are being built, whose fields need not be enabled
    private int virtualGroupDepth;
    private IndexSearchPlan plan;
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
            // The parts that the index can't search are left to Stroom's check, and found for every row here.
            final Optional<ExpressionOperator> searched = plan().searched(expression);
            if (searched.isPresent()) {
                query = getQuery(searched.get(), List.of(), null, false);
            }
        }
        if (query == null) {
            query = MatchAllQuery.of(q -> q)._toQuery();
        }

        elasticQueryParams.setQuery(query);
        elasticQueryParams.setPlan(plan(), expression);
        return elasticQueryParams;
    }

    /// Gives the plan of what this index searches exactly, narrows, or leaves to Stroom's check.
    ///
    /// @return The plan.
    public IndexSearchPlan plan() {
        if (plan == null) {
            plan = IndexSearchPlan.create(
                    this::resolveField,
                    (field, text) -> true,
                    this::ownKind);
        }
        return plan;
    }

    // What Elasticsearch does with a term that it searches its own way, or null for one it searches as Lucene does,
    // as a number. A virtual field and a dense vector are searched as Elasticsearch means them, and is null by
    // whether the field exists. A typed term on a keyword field is searched for its exact value, unless an option
    // ignores case or is fuzzy, which finds more, and one on a text field finds the rows with its words, if the
    // field's analyser makes any of the text.
    private IndexSearchPlan.Kind ownKind(final ExpressionTerm term) {
        final String fieldName = NullSafe.get(term.getField(), String::trim);
        final IndexField indexField = NullSafe.isBlankString(fieldName)
                ? null
                : resolveField(fieldName);
        if (!(indexField instanceof final ElasticIndexField field)) {
            return null;
        }
        if (FieldType.JSON.equals(field.getFldType())) {
            throw new SearchException(jsonInWhereMessage(field.getFldName()));
        }
        if (TypedTerms.isHas(term.getCondition())) {
            return hasKind(term, field);
        }
        final Integer ignoreAbove = ignoreAbove(field);
        if (IndexSearchPlan.isNullTerm(term) && ignoreAbove != null) {
            // A value longer than the limit isn't indexed, so a row that has only such values seems to have none.
            return Condition.IS_NULL.equals(term.getCondition())
                    ? IndexSearchPlan.Kind.NARROWED
                    : IndexSearchPlan.Kind.CHECKED;
        }
        if (field.isVirtual()
            || Kind.DenseVector.jsonValue().equals(field.getNativeType())
            || IndexSearchPlan.isNullTerm(term)) {
            return IndexSearchPlan.Kind.EXACT;
        }
        final FieldType type = field.getFldType();
        if (!TypedTerms.isTyped(term) || (type != FieldType.TEXT && type != FieldType.KEYWORD)) {
            return null;
        }
        if (!StroomQLLiterals.values(term.getLiteral()).stream().allMatch(StroomQLLiterals::isText)) {
            // Text compared with another type is an error for each row, which Stroom reports.
            return IndexSearchPlan.Kind.CHECKED;
        }
        final Condition condition = term.getCondition();
        final boolean equality = Condition.EQUALS.equals(condition) || Condition.IN.equals(condition);
        if (isTypedKeywordType(field.getNativeType())) {
            final Map<String, String> options = QueryOptionUtil.resolve(
                    ElasticQueryOptionSets.get(field.getNativeType()),
                    term.getOptions());
            if (ignoreAbove != null
                && term.getValues().stream()
                        .anyMatch(value -> value.codePointCount(0, value.length()) > ignoreAbove)) {
                // A value longer than the limit isn't indexed, so isn't found.
                return IndexSearchPlan.Kind.CHECKED;
            }
            // A version is compared by its precedence, and a normalizer changes the indexed values, so either finds
            // more rows than the exact value.
            final boolean exactValues = !Kind.Version.jsonValue().equals(field.getNativeType())
                                        && !hasMappingParameter(field, NORMALIZER);
            if (exactValues && getCaseInsensitive(options) == null && getFuzziness(options) == null) {
                if (equality) {
                    return IndexSearchPlan.Kind.EXACT;
                }
                // != finds the rows with no value too; the order of text isn't the index's.
                return Condition.NOT_EQUALS.equals(condition)
                        ? IndexSearchPlan.Kind.NARROWED
                        : IndexSearchPlan.Kind.CHECKED;
            }
            return equality
                    ? IndexSearchPlan.Kind.NARROWED
                    : IndexSearchPlan.Kind.CHECKED;
        }
        // A text field finds the rows with the words of the text, and every row if its analyser makes none.
        return equality
                ? IndexSearchPlan.Kind.NARROWED
                : IndexSearchPlan.Kind.CHECKED;
    }

    // Has of a text field is Elasticsearch's own search, by the words of the field's analyser, which usually lowers
    // case, so has_cs is narrowed. Of any other field, as a keyword one, Stroom checks it.
    private static IndexSearchPlan.Kind hasKind(final ExpressionTerm term, final ElasticIndexField field) {
        final boolean text = term.getLiteral() == null
                             || StroomQLLiterals.values(term.getLiteral()).stream().allMatch(StroomQLLiterals::isText);
        if (!text
            || field.isVirtual()
            || ElasticQueryOptionSets.get(field.getNativeType()) != ElasticQueryOptionSets.TEXT) {
            return IndexSearchPlan.Kind.CHECKED;
        }
        return Condition.HAS_CASE_SENSITIVE.equals(term.getCondition())
                ? IndexSearchPlan.Kind.NARROWED
                : IndexSearchPlan.Kind.EXACT;
    }

    // Whether a typed term on a field of a native type is searched for its values as they are, by term queries.
    private static boolean isTypedKeywordType(final String nativeType) {
        return ElasticQueryOptionSets.isTermLevelStringType(nativeType)
               || Kind.ConstantKeyword.jsonValue().equals(nativeType)
               || Kind.Version.jsonValue().equals(nativeType);
    }

    // The length past which a keyword field doesn't index a value, or null if it has none.
    private static Integer ignoreAbove(final ElasticIndexField field) {
        final String ignoreAbove = NullSafe.get(field.getMappingParameters(),
                parameters -> parameters.get(IGNORE_ABOVE));
        try {
            return ignoreAbove == null
                    ? null
                    : Integer.valueOf(ignoreAbove.trim());
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    private static boolean hasMappingParameter(final ElasticIndexField field, final String parameter) {
        return Boolean.TRUE.equals(NullSafe.get(field.getMappingParameters(),
                parameters -> parameters.containsKey(parameter)));
    }

    /**
     * Creates the query for an expression item.
     *
     * @param item           the expression term or operator
     * @param enclosingPaths the `nested` object paths (outermost first) that the query will be placed inside,
     *                       which the item's terms must not wrap themselves in again
     * @param filter         the filter that vector terms in the item must apply when finding their nearest
     *                       neighbours, made from the conditions ANDed around the item. `null` if there is none.
     * @param underNot       `true` if the item is negated by the NOTs around it: inside one NOT, or an odd
     *                       number of them, as two negations cancel
     * @return the query, or `null` if the item adds nothing to the search
     */
    private Query getQuery(final ExpressionItem item,
                           final List<String> enclosingPaths,
                           final List<Query> filter,
                           final boolean underNot) {
        if (item.enabled()) {
            if (item instanceof final ExpressionTerm term) {
                // Create queries for single terms.
                return getTermQuery(term, enclosingPaths, filter, underNot);
            } else if (item instanceof final ExpressionCondition condition) {
                throw new SearchException(condition.notSearchableMessage());
            } else if (item instanceof final ExpressionOperator operator) {
                // Create queries for expression tree nodes.
                if (operatorHasChildren(operator)) {
                    final List<ExpressionItem> children = operator.getChildren().stream()
                            .filter(ExpressionItem::enabled)
                            .toList();

                    final BoolQuery.Builder boolQueryBuilder = QueryBuilders.bool();
                    final Op op = operator.getOp();
                    final boolean childrenUnderNot = underNot != Op.NOT.equals(op);
                    if (op == null || op.equals(Op.AND)) {
                        // Two nearest-neighbour searches in one AND are refused, as each finds its own nearest
                        // neighbours and they rarely share any. Nested ANDs are counted as part of this AND.
                        if (countKnnChildren(operator, childrenUnderNot) > 1) {
                            throw new SearchException(VECTOR_AND_MESSAGE);
                        }
                        final boolean narrows = isNarrowing(operator);
                        if (narrows) {
                            narrowingDepth++;
                        }
                        try {
                            getConjunctionQueries(children, enclosingPaths, filter, childrenUnderNot)
                                    .forEach(boolQueryBuilder::must);
                        } finally {
                            if (narrows) {
                                narrowingDepth--;
                            }
                        }
                    } else if (op.equals(Op.OR)) {
                        // Grouping the terms of a nested object makes no difference to an OR, so don't
                        children.stream()
                                .map(child -> getQuery(child, enclosingPaths, filter, childrenUnderNot))
                                .filter(Objects::nonNull)
                                .forEach(boolQueryBuilder::should);
                    } else if (op.equals(Op.NOT)) {
                        // NOT matches what matches none of its children, as for other index types. A child
                        // that is itself a negation is added as what it negates, as the two cancel.
                        children.stream()
                                .map(child -> getQuery(child, enclosingPaths, filter, childrenUnderNot))
                                .filter(Objects::nonNull)
                                .forEach(child -> addNegated(boolQueryBuilder, child));
                    }
                    return boolQueryBuilder.build()._toQuery();
                }
            }
        }

        return null;
    }

    /**
     * Creates the queries for items that must all match. Items whose terms are all fields of the same `nested`
     * object are grouped into a single `nested` query, so that they must all match the same object, e.g.
     * `Users.Name = alice AND Users.Role = admin` matches a user who is both alice and an admin, not just a
     * document with a user called alice and an admin user. Within a group, a `!=` term applies to the same
     * object too, e.g. `Users.Name = alice AND Users.Role != admin` matches a user who is alice and not an admin.
     * A single item is not grouped, so `Users.Role != admin` on its own still matches documents with no admin
     * user. Grouping is repeated within each group for objects nested within the grouped object.
     * <p>
     * The items and groups that hold no nearest-neighbour search are built first and, with the filter from any
     * enclosing AND, become the `filter` of the knn queries in those that do. So a vector term finds its nearest
     * neighbours among the documents that meet the other conditions, rather than Elasticsearch applying them
     * afterwards as a post-filter. A negated vector term is an exact check, not a nearest-neighbour search, so
     * it is one of the other conditions.
     *
     * @param items          the items that must all match
     * @param enclosingPaths the `nested` object paths (outermost first) that the queries will be placed inside
     * @param filter         the filter from the conditions ANDed around the items, or `null` if there is none
     * @param underNot       `true` if the items are negated by the NOTs around them
     * @return the queries, all of which must match
     */
    private List<Query> getConjunctionQueries(final List<ExpressionItem> items,
                                              final List<String> enclosingPaths,
                                              final List<Query> filter,
                                              final boolean underNot) {
        final List<ExpressionItem> ungroupedItems = new ArrayList<>();
        // The items of each nested object directly within the enclosing one, keyed by the object's path
        final Map<String, List<ExpressionItem>> nestedGroups = new LinkedHashMap<>();
        for (final ExpressionItem item : items) {
            final String nestedPath = getNextNestedPath(item, enclosingPaths);
            if (nestedPath != null) {
                nestedGroups.computeIfAbsent(nestedPath, k -> new ArrayList<>()).add(item);
            } else {
                ungroupedItems.add(item);
            }
        }

        final List<Query> queries = new ArrayList<>();
        addConjunctionQueries(queries, ungroupedItems, nestedGroups, enclosingPaths, false, filter, underNot);
        if (items.stream().anyMatch(item -> holdsKnnTerm(item, underNot))) {
            // The AND keeps its other clauses as well, as a vector term may sit in an OR beside a
            // term that is not filtered.
            final List<Query> vectorFilter = new ArrayList<>();
            if (filter != null) {
                vectorFilter.addAll(filter);
            }
            vectorFilter.addAll(queries);
            addConjunctionQueries(queries,
                    ungroupedItems,
                    nestedGroups,
                    enclosingPaths,
                    true,
                    vectorFilter.isEmpty()
                            ? null
                            : vectorFilter,
                    underNot);
        }
        return queries;
    }

    /// Adds the queries for the ungrouped items and nested groups of an AND that hold a nearest-neighbour
    /// search, or for those that don't.
    ///
    /// @param queries        receives the queries
    /// @param ungroupedItems the items that are not grouped by nested object
    /// @param nestedGroups   the items of each nested object, keyed by the object's path
    /// @param enclosingPaths the `nested` object paths (outermost first) that the queries will be placed inside
    /// @param vectors        `true` to add the queries for the items and groups that hold a nearest-neighbour
    ///                       search, `false` for the others
    /// @param filter         the filter for the vector terms, or `null` if there is none
    /// @param underNot       `true` if the items are negated by the NOTs around them
    private void addConjunctionQueries(final List<Query> queries,
                                       final List<ExpressionItem> ungroupedItems,
                                       final Map<String, List<ExpressionItem>> nestedGroups,
                                       final List<String> enclosingPaths,
                                       final boolean vectors,
                                       final List<Query> filter,
                                       final boolean underNot) {
        for (final ExpressionItem item : ungroupedItems) {
            if (holdsKnnTerm(item, underNot) == vectors) {
                final Query query = getQuery(item, enclosingPaths, filter, underNot);
                if (query != null) {
                    queries.add(query);
                }
            }
        }

        nestedGroups.forEach((nestedPath, groupItems) -> {
            if (groupItems.stream().anyMatch(item -> holdsKnnTerm(item, underNot)) != vectors) {
                return;
            }
            if (groupItems.size() == 1) {
                // Nothing to match within the same object, so leave a single item to wrap itself, keeping the
                // negation of a single `!=` term outside the nested query, i.e. no object has the value
                final Query query = getQuery(groupItems.getFirst(), enclosingPaths, filter, underNot);
                if (query != null) {
                    queries.add(query);
                }
                return;
            }
            final List<String> groupEnclosingPaths = new ArrayList<>(enclosingPaths);
            groupEnclosingPaths.add(nestedPath);
            final List<Query> groupQueries = getConjunctionQueries(groupItems, groupEnclosingPaths, filter, underNot);
            if (!groupQueries.isEmpty()) {
                final Query groupQuery = groupQueries.size() == 1
                        ? groupQueries.getFirst()
                        : BoolQuery.of(b -> b.must(groupQueries))._toQuery();
                queries.add(QueryBuilders.nested(n -> n
                        .path(nestedPath)
                        .query(groupQuery)));
            }
        });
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
                    return resolveField(field) instanceof final ElasticIndexField elasticIndexField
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
        return !indexField.isVirtual()
               && (FieldType.DENSE_VECTOR.equals(indexField.getFldType())
                   || Kind.DenseVector.jsonValue().equals(indexField.getNativeType()));
    }

    /**
     * Returns the path of the `nested` object, directly within the enclosing paths, that every term of an
     * expression item is a field of (at any depth), or null if there isn't one. Disabled items are ignored.
     */
    private String getNextNestedPath(final ExpressionItem item, final List<String> enclosingPaths) {
        if (!item.enabled()) {
            return null;
        }
        if (item instanceof final ExpressionTerm term) {
            final String field = term.getField();
            if (field == null) {
                return null;
            }
            final IndexField indexField = resolveField(field.trim());
            if (!(indexField instanceof final ElasticIndexField elasticIndexField)) {
                return null;
            }
            final List<String> nestedPaths = getRemainingNestedPaths(
                    getNestedPaths(elasticIndexField.getFldName()), enclosingPaths);
            return nestedPaths.isEmpty()
                    ? null
                    : nestedPaths.getFirst();
        } else if (item instanceof final ExpressionOperator operator && operator.getChildren() != null) {
            String commonPath = null;
            for (final ExpressionItem child : operator.getChildren()) {
                if (child.enabled()) {
                    final String childPath = getNextNestedPath(child, enclosingPaths);
                    if (childPath == null || (commonPath != null && !commonPath.equals(childPath))) {
                        return null;
                    }
                    commonPath = childPath;
                }
            }
            return commonPath;
        }
        return null;
    }

    /**
     * Returns the nested paths of a field that are not already applied by the enclosing paths.
     */
    private static List<String> getRemainingNestedPaths(final List<String> nestedPaths,
                                                        final List<String> enclosingPaths) {
        if (enclosingPaths.isEmpty()
            || nestedPaths.size() < enclosingPaths.size()
            || !nestedPaths.subList(0, enclosingPaths.size()).equals(enclosingPaths)) {
            return nestedPaths;
        }
        return nestedPaths.subList(enclosingPaths.size(), nestedPaths.size());
    }

    private Query getTermQuery(final ExpressionTerm expressionTerm,
                               final List<String> enclosingPaths,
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
        final IndexField indexField = resolveField(field);
        if (!(indexField instanceof final ElasticIndexField elasticIndexField)) {
            throw new SearchException("Field not found in index: " + field);
        }
        checkFieldUsable(elasticIndexField);
        if (elasticIndexField.isVirtual() && IndexSearchPlan.isNullTerm(expressionTerm)) {
            throw new SearchException("Virtual field '" + field + "' has no values, only groups of conditions, so " +
                                      "can't be compared with null");
        }
        if (elasticIndexField.isVirtual()) {
            return buildVirtualFieldQuery(field, condition, value, docRef, enclosingPaths);
        }
        final String fieldName = elasticIndexField.getFldName();

        // Work out the effective field-level query options, e.g. case-insensitive matching, from those set on
        // the term and the defaults for the field's mapping type
        final Map<String, String> options = QueryOptionUtil.resolve(
                ElasticQueryOptionSets.get(elasticIndexField.getNativeType()),
                expressionTerm.getOptions());

        // Resolve the ordered list of `nested` object paths (outermost first) that this field lives
        // under, other than those the query is already inside. This is computed once per term and threaded
        // through query construction so that the leaf query can be wrapped in one Elasticsearch `nested`
        // query per remaining level of nesting.
        final List<String> nestedPaths = getRemainingNestedPaths(getNestedPaths(fieldName), enclosingPaths);

        // Is null finds the rows where the field doesn't exist, as Elasticsearch holds no value of a null.
        if (IndexSearchPlan.isNullTerm(expressionTerm)) {
            final Query exists = wrapInNested(nestedPaths, QueryBuilders.exists(q -> q.field(fieldName)));
            return Condition.IS_NULL.equals(condition)
                    ? negate(exists)
                    : exists;
        }

        // The plan gives has to Elasticsearch only for a text field.
        if (TypedTerms.isHas(condition)) {
            return wrapInNested(nestedPaths, buildHasQuery(fieldName, expressionTerm));
        }
        if (isVectorField(elasticIndexField) && TypedTerms.isTyped(expressionTerm)) {
            throw new SearchException(IndexSearchPlan.similarMessage(field));
        }
        if (isVectorField(elasticIndexField)) {
            return getVectorQuery(expressionTerm,
                    elasticIndexField,
                    field,
                    value,
                    nestedPaths,
                    !getNestedPaths(fieldName).isEmpty(),
                    filter,
                    underNot);
        }

        // A boolean field is only compared with one of its two values
        if (Kind.Boolean.jsonValue().equals(elasticIndexField.getNativeType())
            && !Condition.EQUALS.equals(condition)
            && !Condition.NOT_EQUALS.equals(condition)) {
            throw new UnsupportedOperationException(
                    "Unsupported condition '" + condition.getDisplayValue() + "' for " +
                    elasticIndexField.getFldType().getDisplayValue() + " field type");
        }

        // Validate the expression. For IN_DICTIONARY the dictionary reference, not the value, defines
        // the terms to match, so build the dictionary query even if no value has been provided.
        if (Condition.IN_DICTIONARY.equals(condition)) {
            if (docRef == null || docRef.getUuid() == null) {
                throw new IllegalArgumentException("Dictionary not set for field: " + field);
            }
            return buildDictionaryQuery(condition, fieldName, docRef, elasticIndexField, nestedPaths, options);
        }
        // A typed term on a keyword field compares its exact values, with no wildcards or quotes, even an empty
        // one.
        final boolean typed = TypedTerms.isTyped(expressionTerm);
        if (typed
            && isTypedKeywordType(elasticIndexField.getNativeType())
            && (Condition.EQUALS.equals(condition)
                || Condition.NOT_EQUALS.equals(condition)
                || Condition.IN.equals(condition))) {
            return buildTypedKeywordQuery(condition, expressionTerm.getValues(), fieldName, nestedPaths, options);
        }
        // One on a text field finds the rows with the words of its values, read as text and not query syntax, which
        // Stroom checks; the plan leaves its other conditions to the check alone.
        if (typed
            && FieldType.TEXT.equals(elasticIndexField.getFldType())
            && !isTypedKeywordType(elasticIndexField.getNativeType())
            && (Condition.EQUALS.equals(condition) || Condition.IN.equals(condition))) {
            final List<Query> queries = expressionTerm.getValues().stream()
                    .map(text -> buildTypedTextQuery(fieldName, text, options))
                    .toList();
            return wrapInNested(nestedPaths, queries.size() == 1
                    ? queries.getFirst()
                    : BoolQuery.of(q -> q.should(queries))._toQuery());
        }

        if (value == null || value.isEmpty()) {
            return null;
        }

        // Special case: if the expression is a wildcard, use the `exists` query
        if (!typed && value.equals("*")) {
            if (Condition.EQUALS.equals(condition)) {
                return wrapInNested(nestedPaths, QueryBuilders.exists(q -> q.field(fieldName)));
            } else if (Condition.NOT_EQUALS.equals(condition)) {
                return negate(wrapInNested(nestedPaths, QueryBuilders.exists(q -> q.field(fieldName))));
            }
        }

        // Create a query based on the field type and condition. Some native types need values parsed differently
        // to the other native types of the same field type, so check those first.
        final String nativeType = elasticIndexField.getNativeType();
        final FieldType elasticFieldType = elasticIndexField.getFldType();
        if (Kind.UnsignedLong.jsonValue().equals(nativeType)) {
            return buildScalarQuery(
                    condition, elasticIndexField, fieldName, nestedPaths, value, this::getUnsignedLong);
        } else if (Kind.Version.jsonValue().equals(nativeType)) {
            return buildVersionQuery(condition, elasticIndexField, fieldName, nestedPaths, value);
        } else if (elasticFieldType.equals(FieldType.ID) ||
            elasticFieldType.equals(FieldType.LONG) ||
            elasticFieldType.equals(FieldType.INTEGER)) {
            return buildScalarQuery(
                    condition, elasticIndexField, fieldName, nestedPaths, value, this::getNumber);
        } else if (elasticFieldType.equals(FieldType.FLOAT)) {
            return buildScalarQuery(
                    condition, elasticIndexField, fieldName, nestedPaths, value, this::getFloat);
        } else if (elasticFieldType.equals(FieldType.DOUBLE)) {
            return buildScalarQuery(
                    condition, elasticIndexField, fieldName, nestedPaths, value, this::getDouble);
        } else if (elasticFieldType.equals(FieldType.DATE)) {
            return buildScalarQuery(
                    condition, elasticIndexField, fieldName, nestedPaths, value, this::getDate);
        } else if (elasticFieldType.equals(FieldType.IPV4_ADDRESS)) {
            return buildScalarQuery(
                    condition, elasticIndexField, fieldName, nestedPaths, value, this::getIpV4Address);
        } else {
            return buildStringQuery(condition, value, elasticIndexField, fieldName, nestedPaths, options);
        }
    }

    private Query buildStringQuery(final Condition condition,
                                   final String expression,
                                   final ElasticIndexField indexField,
                                   final String fieldName,
                                   final List<String> nestedPaths,
                                   final Map<String, String> options) {
        final List<String> terms = tokenizeExpression(expression).filter(term -> !term.isEmpty()).toList();
        if (terms.isEmpty()) {
            return null;
        }

        final BiFunction<String, String, Query> buildQueryFn;
        if (ElasticQueryOptionSets.isTermLevelStringType(indexField.getNativeType())) {
            // Elasticsearch field mapping type is `keyword` or `wildcard`, so generate a term-level query
            buildQueryFn = (field, value) -> buildKeywordQuery(field, value, options);
        } else {
            // This is a type such as `text`, so perform a full-text match
            buildQueryFn = (field, value) -> buildTextQuery(field, value, options);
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
                        .caseInsensitive(getCaseInsensitive(options))
                ));
            }
            case IN -> {
                final Query inQuery;
                if (terms.size() > 1 && canMergeIntoTerms(indexField.getNativeType(), options)) {
                    inQuery = buildKeywordValuesQuery(fieldName, terms, options);
                } else if (terms.size() > 1) {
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
            default -> throw new UnsupportedOperationException(
                    "Unsupported condition '" + condition.getDisplayValue() + "' for " + indexField.getDisplayValue() +
                    " field type");
        }
    }

    /**
     * Creates an Elasticsearch query for a `keyword` or `wildcard` field appropriate for the expression content.
     * Values are matched case-sensitively unless the term's case-insensitive option is set. A value without
     * wildcard characters is matched fuzzily if the term's fuzziness option is set.
     */
    private Query buildKeywordQuery(final String fieldName,
                                    final String expression,
                                    final Map<String, String> options) {
        final Boolean caseInsensitive = getCaseInsensitive(options);
        final Matcher quotedMatcher = QUOTED_PATTERN.matcher(expression);
        if (quotedMatcher.matches()) {
            // Expression is in quotes, so match the value literally, including any wildcard characters
            return buildKeywordValueQuery(fieldName, quotedMatcher.group(1), options, caseInsensitive);
        } else if (WILDCARD_PATTERN.matcher(expression).matches()) {
            // Expression is a wildcard pattern, so return a wildcard query
            return QueryBuilders.wildcard(q -> q
                    .field(fieldName)
                    .value(expression)
                    .caseInsensitive(caseInsensitive));
        } else {
            return buildKeywordValueQuery(fieldName, expression, options, caseInsensitive);
        }
    }

    /// Creates a query matching a whole `keyword` or `wildcard` field value, fuzzily if the fuzziness option is set.
    private Query buildKeywordValueQuery(final String fieldName,
                                         final String value,
                                         final Map<String, String> options,
                                         final Boolean caseInsensitive) {
        final String fuzziness = getFuzziness(options);
        if (fuzziness != null) {
            return QueryBuilders.fuzzy(q -> q
                    .field(fieldName)
                    .value(value)
                    .fuzziness(fuzziness)
                    .prefixLength(QueryOptionUtil.getInteger(options, ElasticQueryOptionSets.FUZZY_PREFIX_LENGTH))
                    .transpositions(QueryOptionUtil.getBoolean(options, ElasticQueryOptionSets.FUZZY_TRANSPOSITIONS)));
        }
        return QueryBuilders.term(q -> q
                .field(fieldName)
                .value(value)
                .caseInsensitive(caseInsensitive));
    }

    /// Creates the query of a typed term on a `keyword` or `wildcard` field: its values, each matched whole as it is
    /// written, so `*` and quotes are themselves.
    private Query buildTypedKeywordQuery(final Condition condition,
                                         final List<String> values,
                                         final String fieldName,
                                         final List<String> nestedPaths,
                                         final Map<String, String> options) {
        final Boolean caseInsensitive = getCaseInsensitive(options);
        final List<Query> queries = new ArrayList<>();
        if (values.size() > 1 && caseInsensitive == null && getFuzziness(options) == null) {
            // Exact values are matched by terms queries, as few as Elasticsearch allows.
            for (int from = 0; from < values.size(); from += MAX_TERMS_COUNT) {
                final List<FieldValue> chunk = values.subList(from, Math.min(from + MAX_TERMS_COUNT, values.size()))
                        .stream()
                        .map(FieldValue::of)
                        .toList();
                queries.add(QueryBuilders.terms(q -> q
                        .field(fieldName)
                        .terms(t -> t.value(chunk))));
            }
        } else {
            values.forEach(value -> queries.add(buildKeywordValueQuery(fieldName, value, options, caseInsensitive)));
        }
        final Query query = queries.size() == 1
                ? queries.getFirst()
                : BoolQuery.of(q -> q.should(queries))._toQuery();
        final Query wrapped = wrapInNested(nestedPaths, query);
        return Condition.NOT_EQUALS.equals(condition)
                ? negate(wrapped)
                : wrapped;
    }

    /// Creates the query of a value of a typed term on a text field: the rows with its words, as a phrase if the
    /// term's options say so, and fuzzily if they set a fuzziness, each of which finds the rows whose value is the
    /// text, and every row if the field's analyser makes no word of it, as of a stop word.
    private Query buildTypedTextQuery(final String fieldName,
                                      final String text,
                                      final Map<String, String> options) {
        if (ElasticQueryOptionSets.MATCH_MODE_PHRASE.equals(options.get(ElasticQueryOptionSets.MATCH_MODE))) {
            return QueryBuilders.matchPhrase(q -> q
                    .field(fieldName)
                    .query(text)
                    .slop(QueryOptionUtil.getInteger(options, ElasticQueryOptionSets.PHRASE_SLOP))
                    .zeroTermsQuery(ZeroTermsQuery.All));
        }
        final Operator operator = ElasticQueryOptionSets.OPERATOR_AND.equals(
                options.get(ElasticQueryOptionSets.DEFAULT_OPERATOR))
                ? Operator.And
                : null;
        final String fuzziness = getFuzziness(options);
        return QueryBuilders.match(q -> q
                .field(fieldName)
                .query(text)
                .operator(operator)
                .zeroTermsQuery(ZeroTermsQuery.All)
                .fuzziness(fuzziness)
                .prefixLength(fuzziness == null
                        ? null
                        : QueryOptionUtil.getInteger(options, ElasticQueryOptionSets.FUZZY_PREFIX_LENGTH))
                .maxExpansions(fuzziness == null
                        ? null
                        : QueryOptionUtil.getInteger(options, ElasticQueryOptionSets.FUZZY_MAX_EXPANSIONS)));
    }

    /// Finds a field by name. The index doc's own fields and settings come first, as they are read afresh with the
    /// doc, whereas the field cache may hold a field for some time after the mapping or settings change. A mapped
    /// field takes precedence over a virtual field of the same name.
    ///
    /// @param fieldName the name of the field
    /// @return the field, or `null` if there is no such field
    private IndexField resolveField(final String fieldName) {
        final Map<String, ElasticIndexField> fields = getMappedFields();
        final ElasticIndexField mappedField = fields.get(fieldName);
        if (mappedField != null) {
            return mappedField;
        }
        final IndexField cachedField = indexFieldCache.get(indexDoc.asDocRef(), fieldName);
        final boolean cachedIsVirtual = cachedField instanceof final ElasticIndexField elasticField
                                        && elasticField.isVirtual();
        if (cachedField != null && !cachedIsVirtual && fields.isEmpty()) {
            // The doc holds no fields, so rely on the cache for mapped fields
            return cachedField;
        }
        final ElasticIndexFieldSettings settings = indexDoc.findFieldSettings(fieldName);
        if (settings != null && settings.isVirtual()) {
            return ElasticSearchProvider.createVirtualField(fieldName);
        }
        return cachedIsVirtual
                ? null
                : cachedField;
    }

    private Map<String, ElasticIndexField> getMappedFields() {
        if (mappedFields == null) {
            mappedFields = new HashMap<>();
            NullSafe.list(indexDoc.getFields()).forEach(field -> mappedFields.put(field.getFldName(), field));
        }
        return mappedFields;
    }

    /// Throws if a field can't be used in a query, because it is disabled, its source indices disagree on its type,
    /// or it holds JSON, which the index can't search.
    private void checkFieldUsable(final ElasticIndexField field) {
        if (FieldType.JSON.equals(field.getFldType())) {
            throw new SearchException(jsonInWhereMessage(field.getFldName()));
        }
        if (field.hasTypeConflict()) {
            throw new SearchException("Field '" + field.getFldName() + "' has conflicting types across the source " +
                                      "indices of " + indexDoc.getName() + ", so can't be queried");
        }
        // A virtual field's groups may use fields that are disabled, so that users see only the virtual field
        if (virtualGroupDepth == 0 && !ElasticSearchProvider.isFieldEnabled(indexDoc, field)) {
            throw new SearchException("Field '" + field.getFldName() + "' is disabled in " + indexDoc.getName());
        }
    }

    /// Says that a JSON field can't be searched by the index, and how to use it instead. The example is given only
    /// for a name that StroomQL can write as it is.
    ///
    /// @param fieldName The name of the field.
    /// @return The message.
    static String jsonInWhereMessage(final String fieldName) {
        final String message = "Field '" + fieldName + "' holds JSON, which the index can't search, so it can't be "
                               + "used in a where or a query's expression. Pick a value out of it in a filter or a "
                               + "column instead";
        return fieldName.matches("[A-Za-z_][A-Za-z0-9_]*")
                ? message + ", as in: filter " + fieldName + "['name'] = 'value'"
                : message;
    }

    /// Creates a query matching any of several values of a `keyword` field. Exact values are matched by a single
    /// `terms` query (split into several when there are more values than one `terms` query may hold), and
    /// wildcard patterns by their own `wildcard` queries. Values are interpreted as by [#buildKeywordQuery].
    private Query buildKeywordValuesQuery(final String fieldName,
                                          final List<String> values,
                                          final Map<String, String> options) {
        final List<FieldValue> exactValues = new ArrayList<>();
        final List<Query> wildcardQueries = new ArrayList<>();
        for (final String value : values) {
            final Matcher quotedMatcher = QUOTED_PATTERN.matcher(value);
            if (quotedMatcher.matches()) {
                exactValues.add(FieldValue.of(quotedMatcher.group(1)));
            } else if (WILDCARD_PATTERN.matcher(value).matches()) {
                wildcardQueries.add(buildKeywordQuery(fieldName, value, options));
            } else {
                exactValues.add(FieldValue.of(value));
            }
        }
        final List<Query> queries = new ArrayList<>();
        for (int from = 0; from < exactValues.size(); from += MAX_TERMS_COUNT) {
            final List<FieldValue> chunk = exactValues.subList(
                    from, Math.min(from + MAX_TERMS_COUNT, exactValues.size()));
            queries.add(QueryBuilders.terms(q -> q
                    .field(fieldName)
                    .terms(t -> t.value(chunk))));
        }
        queries.addAll(wildcardQueries);
        if (queries.size() == 1) {
            return queries.getFirst();
        }
        return BoolQuery.of(q -> q.should(queries))._toQuery();
    }

    /// Creates the query for a term on a virtual field: the expressions of the named groups, ORed together.
    ///
    /// @param fieldName      the name of the virtual field
    /// @param condition      the term's condition
    /// @param value          the term's value, naming one or more groups
    /// @param dictionaryRef  for `in dictionary`, the dictionary whose lines name groups
    /// @param enclosingPaths the `nested` object paths the query will be placed inside
    private Query buildVirtualFieldQuery(final String fieldName,
                                         final Condition condition,
                                         final String value,
                                         final DocRef dictionaryRef,
                                         final List<String> enclosingPaths) {
        final List<String> groupNames = switch (condition) {
            case EQUALS, NOT_EQUALS -> NullSafe.isBlankString(value)
                    ? List.of()
                    : List.of(unquote(value));
            case IN -> tokenizeExpression(value).map(this::unquote).toList();
            case IN_DICTIONARY -> {
                if (dictionaryRef == null || dictionaryRef.getUuid() == null) {
                    throw new IllegalArgumentException("Dictionary not set for field: " + fieldName);
                }
                yield Arrays.stream(wordListProvider.getWords(dictionaryRef))
                        .map(String::trim)
                        .filter(line -> !line.isEmpty())
                        .toList();
            }
            default -> throw new UnsupportedOperationException(
                    "Unsupported condition '" + condition.getDisplayValue() + "' for virtual field '" + fieldName +
                    "'");
        };
        if (groupNames.isEmpty()) {
            return null;
        }

        final List<ElasticVirtualFieldGroup> groups = NullSafe.list(NullSafe.get(
                indexDoc.findFieldSettings(fieldName),
                ElasticIndexFieldSettings::getVirtualGroups));
        final List<Query> groupQueries = new ArrayList<>();
        for (final String groupName : groupNames) {
            final ElasticVirtualFieldGroup group = groups.stream()
                    .filter(candidate -> groupName.equals(candidate.getName()))
                    .findFirst()
                    .orElseThrow(() -> new SearchException(
                            "Unknown group '" + groupName + "' for virtual field '" + fieldName + "'"));
            groupQueries.add(buildVirtualGroupQuery(fieldName, group, enclosingPaths));
        }

        final Query query = groupQueries.size() == 1
                ? groupQueries.getFirst()
                : BoolQuery.of(q -> q.should(groupQueries))._toQuery();
        return Condition.NOT_EQUALS.equals(condition)
                ? negate(query)
                : query;
    }

    /// Creates the query for one group of a virtual field from its expression, after checking that the expression
    /// only uses `keyword` fields of the index mapping.
    ///
    /// @param fieldName      the name of the virtual field
    /// @param group          the group
    /// @param enclosingPaths the `nested` object paths the query will be placed inside
    /// @return the group's query
    public Query buildVirtualGroupQuery(final String fieldName,
                                 final ElasticVirtualFieldGroup group,
                                 final List<String> enclosingPaths) {
        final ExpressionOperator expression = group.getExpression();
        if (expression != null) {
            checkVirtualGroupFields(fieldName, group, expression);
        }
        Query query = null;
        if (expression != null) {
            virtualGroupDepth++;
            try {
                query = getQuery(expression, enclosingPaths, null, false);
            } finally {
                virtualGroupDepth--;
            }
        }
        if (query == null) {
            throw new SearchException("Group '" + group.getName() + "' of virtual field '" + fieldName +
                                      "' has no conditions");
        }
        return query;
    }

    private void checkVirtualGroupFields(final String fieldName,
                                         final ElasticVirtualFieldGroup group,
                                         final ExpressionItem item) {
        if (!item.enabled()) {
            return;
        }
        if (item instanceof final ExpressionOperator operator) {
            NullSafe.list(operator.getChildren())
                    .forEach(child -> checkVirtualGroupFields(fieldName, group, child));
        } else if (item instanceof final ExpressionTerm term) {
            final String termField = NullSafe.get(term.getField(), String::trim);
            final IndexField indexField = termField == null
                    ? null
                    : resolveField(termField);
            if (!(indexField instanceof final ElasticIndexField elasticIndexField)
                || elasticIndexField.isVirtual()
                || !Kind.Keyword.jsonValue().equals(elasticIndexField.getNativeType())) {
                throw new SearchException("Group '" + group.getName() + "' of virtual field '" + fieldName +
                                          "' uses field '" + termField + "', which is not a keyword field of " +
                                          indexDoc.getName());
            }
        }
    }

    private String unquote(final String value) {
        final String trimmed = value.trim();
        final Matcher quotedMatcher = QUOTED_PATTERN.matcher(trimmed);
        return quotedMatcher.matches()
                ? quotedMatcher.group(1)
                : trimmed;
    }

    /// Builds the query for a term on a vector field. `=` finds the nearest neighbours of the term's
    /// text, and `in dictionary` is an OR of that for each line of the dictionary. With a similarity
    /// threshold in the field's settings, the nearest neighbours scoring below it are dropped. On a field
    /// the threshold cannot be used with, such as one of byte vectors, they are kept, with a warning.
    ///
    /// A term inside a NOT, or `!=`, is a different search: it checks the similarity of each document
    /// the rest of the query leaves, and removes those at or above the threshold. Without a threshold
    /// that can be used on the field it is refused, as a nearest-neighbour search cannot be negated:
    /// it finds the nearest matches, not a set of documents that everything else is the rest of. It is
    /// also refused when nothing else in the query narrows the documents, as every one would be checked.
    ///
    /// `= *` and `!= *` test whether the field has a value, as on other fields.
    ///
    /// @param term        the term
    /// @param indexField  the vector field
    /// @param field       the field name as given in the term
    /// @param value       the term's trimmed value
    /// @param nestedPaths the `nested` object paths to wrap the query in
    /// @param nested      `true` if the field is inside a `nested` object, whether or not the query is
    ///                    already inside a `nested` query for it
    /// @param filter      the conditions ANDed around the term, or `null` if there are none
    /// @param underNot    `true` if the term is negated by the NOTs around it
    private Query getVectorQuery(final ExpressionTerm term,
                                 final ElasticIndexField indexField,
                                 final String field,
                                 final String value,
                                 final List<String> nestedPaths,
                                 final boolean nested,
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

        // The model is only required once the term is known to need embedding, so that a condition that
        // cannot be used, or an empty dictionary, is reported as on a field with a model.
        final DenseVectorFieldConfig settingsConfig = findDenseVectorConfig(fieldName);
        // The similarity function is read from the index mapping, not the field's settings.
        final VectorSimilarityFunctionType similarityFunction = NullSafe.get(
                indexField.getDenseVectorFieldConfig(),
                DenseVectorFieldConfig::getVectorSimilarityFunction);
        final boolean notEquals = Condition.NOT_EQUALS.equals(condition);
        // `!=` inside a NOT is not negated, as the two negations cancel.
        final boolean negated = underNot != notEquals;
        final Float threshold = getFieldThreshold(field, settingsConfig, similarityFunction, negated);
        if (negated) {
            if (threshold == null) {
                throw new SearchException("Vector field '" + field + "' cannot be negated without a similarity "
                                          + "threshold. Set one in the field's settings to exclude rows similar "
                                          + "to the text.");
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

        final DenseVectorFieldConfig config = requireEmbeddingModel(fieldName, settingsConfig);
        if (!negated && NullSafe.hasItems(filter) && nested) {
            elasticQueryParams.addWarning("Vector field '" + field + "' is inside a nested object, so the "
                                          + "conditions ANDed with it are applied after its nearest matches "
                                          + "are found, not before. It may return few or no rows.");
        }
        final List<List<Float>> vectors = embed(fieldName, config, texts);
        // Elasticsearch reports a query's name on a hit only from outside every nested query. A vector
        // grouped with other terms on its nested object is inside the group's nested query, so it is not
        // named, and the rerank score minimum keeps its hits.
        final boolean outsideNestedQueries = nestedPaths.size() == getNestedPaths(fieldName).size();
        // A nearest neighbour count of 0 leaves `k` to Elasticsearch's default
        final int nearestNeighbourCount = config.getNearestNeighbourCount();
        final List<Query> queries = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            final List<Float> queryVector = vectors.get(i);
            if (negated) {
                // An exact check, so it is neither named nor reranked as a nearest-neighbour search.
                queries.add(similarAtOrAbove(fieldName, queryVector, similarityFunction, threshold));
            } else {
                elasticQueryParams.addKnnFieldQuery(fieldName, texts.get(i));
                queries.add(nearestNeighbours(fieldName, queryVector, nearestNeighbourCount, nested, filter,
                        similarityFunction, threshold));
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
        final Query nearest = wrapInNested(nestedPaths, query, outsideNestedQueries
                ? getKnnQueryName(fieldName)
                : null);
        // `!=` inside a NOT: the NOT around it negates this again.
        return notEquals
                ? negate(nearest)
                : nearest;
    }

    /// @return The settings of a `dense_vector` field, or `null` if it has none.
    private DenseVectorFieldConfig findDenseVectorConfig(final String fieldName) {
        return NullSafe.get(
                indexDoc.findFieldSettings(fieldName),
                ElasticIndexFieldSettings::getDenseVector,
                ElasticDenseVectorSettings::getConfig);
    }

    /// @param fieldName The name of the `dense_vector` field.
    /// @param config    The field's settings, or `null` if it has none.
    /// @return The settings, which name the model that embeds the field's texts.
    /// @throws IllegalArgumentException if the field has no embedding model.
    private DenseVectorFieldConfig requireEmbeddingModel(final String fieldName,
                                                         final DenseVectorFieldConfig config) {
        if (NullSafe.get(config, DenseVectorFieldConfig::getEmbeddingModelRef) == null) {
            throw new IllegalArgumentException("Vector embedding model is not set for field '" + fieldName +
                                               "' in data source " + indexDoc.getName());
        }
        return config;
    }

    /// Gives the similarity threshold in a vector field's settings for a vector term on the field. The
    /// field's mapping may not let the threshold be used, e.g. when the indices the index name matches
    /// map it differently, which does not stop the field's nearest matches being found: they are kept,
    /// with a warning. Only a negated term, which needs the threshold, is refused there.
    ///
    /// @param field              The field, as the user wrote it.
    /// @param config             The field's settings, or `null` if it has none.
    /// @param similarityFunction The field's similarity function, or `null` if it does not hold float
    ///                           vectors, its mapping could not be read, or the indices the index name
    ///                           matches map it differently.
    /// @param negated            `true` if the term is inside a NOT or is `!=`.
    /// @return The threshold, or `null` if there is none or it is not used on the field.
    /// @throws SearchException if the saved threshold is not from 0 to 1, such as one that did not come
    /// through the field's settings, e.g. from an import, or if a negated term cannot use it.
    private Float getFieldThreshold(final String field,
                                    final DenseVectorFieldConfig config,
                                    final VectorSimilarityFunctionType similarityFunction,
                                    final boolean negated) {
        final Float threshold = NullSafe.get(config, DenseVectorFieldConfig::getSimilarityThreshold);
        if (threshold == null) {
            return null;
        }
        final String rangeProblem = DenseVectorFieldConfig.checkSimilarityThreshold(threshold, null);
        if (rangeProblem != null) {
            throw new SearchException("The similarity threshold of vector field '" + field
                                      + "' cannot be used. " + rangeProblem);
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
                                      + ", so its similarity threshold cannot be used.");
        }
        elasticQueryParams.addWarning("The similarity threshold is not used on vector field '" + field
                                      + "', as " + reason + ". Its nearest matches are not cut.");
        return null;
    }

    /// @param nearestNeighbourCount The number of nearest neighbours to find, or 0 for Elasticsearch's
    ///                              default.
    /// @param nested                `true` if the field is inside a `nested` object.
    /// @return A knn query for the nearest neighbours of the vector among the documents the filter
    /// keeps, without those scoring below the threshold if there is one.
    private static Query nearestNeighbours(final String fieldName,
                                           final List<Float> queryVector,
                                           final int nearestNeighbourCount,
                                           final boolean nested,
                                           final List<Query> filter,
                                           final VectorSimilarityFunctionType similarityFunction,
                                           final Float threshold) {
        final Query knnQuery = QueryBuilders.knn(q -> {
            q.field(fieldName).queryVector(queryVector);
            if (nearestNeighbourCount > 0) {
                q.k(nearestNeighbourCount);
            }
            if (!nested) {
                q.queryName(getKnnQueryName(fieldName));
            }
            // The filter is applied while finding the nearest neighbours, not after. It is left
            // off a vector in a nested object, where the knn query searches the nested documents
            // and the filter's fields may not be on them.
            if (filter != null && !nested) {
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
                                    final DenseVectorFieldConfig config,
                                    final List<String> texts) {
        // Query the embeddings API for a vector representation of each text.
        final OpenAIModelDoc modelDoc = aiServiceProvider.get().getOpenAIModelDoc(config.getEmbeddingModelRef());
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

    /// Creates a full-text query for a field such as `text`. By default this is a `query_string` query, which
    /// supports wildcards and query syntax. The term's options can instead match the value as a phrase, require
    /// all of its words, or match its words fuzzily.
    private Query buildTextQuery(final String fieldName,
                                 final String expression,
                                 final Map<String, String> options) {
        if (ElasticQueryOptionSets.MATCH_MODE_PHRASE.equals(options.get(ElasticQueryOptionSets.MATCH_MODE))) {
            return QueryBuilders.matchPhrase(q -> q
                    .field(fieldName)
                    .query(expression)
                    .slop(QueryOptionUtil.getInteger(options, ElasticQueryOptionSets.PHRASE_SLOP)));
        }

        final Operator operator = ElasticQueryOptionSets.OPERATOR_AND.equals(
                options.get(ElasticQueryOptionSets.DEFAULT_OPERATOR))
                ? Operator.And
                : null;
        final String fuzziness = getFuzziness(options);
        if (fuzziness != null && !WILDCARD_PATTERN.matcher(expression).matches()) {
            // Fuzzy matching applies to plain words only, so wildcard patterns use a query string below
            return QueryBuilders.match(q -> q
                    .field(fieldName)
                    .query(expression)
                    .operator(operator)
                    .fuzziness(fuzziness)
                    .prefixLength(QueryOptionUtil.getInteger(options, ElasticQueryOptionSets.FUZZY_PREFIX_LENGTH))
                    .maxExpansions(QueryOptionUtil.getInteger(options, ElasticQueryOptionSets.FUZZY_MAX_EXPANSIONS)));
        }

        // Use a query string query, which supports wildcards and query syntax
        return QueryBuilders.queryString(q -> q
                .fields(fieldName)
                .query(expression)
                .analyzeWildcard(true)
                .defaultOperator(operator)
        );
    }

    /// Creates the query of `has` on a text field: the text between phrases as a match of all of its words, and each
    /// phrase as a match of the phrase, which a row must all have, as the field's analyser reads them, so a word that
    /// it drops is left out. Its options are those of `has()`: fuzziness, with its settings, for the words, and the
    /// slop of the phrases.
    private Query buildHasQuery(final String fieldName, final ExpressionTerm term) {
        final Map<String, String> options = hasOptions(fieldName, term.getOptions(), false);
        final Map<String, String> phraseOptions = hasOptions(fieldName, term.getOptions(), true);
        final HasPattern pattern;
        try {
            pattern = HasPattern.of(term.getValue());
        } catch (final IllegalArgumentException e) {
            throw new SearchException("Field \"" + fieldName + "\": " + e.getMessage());
        }
        final String fuzziness = getFuzziness(options);
        // A part with no word is left out, as is one of whose words the analyser keeps none, as has leaves out a
        // word that the analyser drops.
        final List<Query> queries = new ArrayList<>();
        for (final Part part : pattern.getParts()) {
            if (HasPattern.words(part.text(), false).isEmpty()) {
                continue;
            }
            if (part.phrase()) {
                queries.add(QueryBuilders.matchPhrase(q -> q
                        .field(fieldName)
                        .query(part.text().trim())
                        .slop(QueryOptionUtil.getInteger(phraseOptions, ElasticQueryOptionSets.PHRASE_SLOP))
                        .zeroTermsQuery(ZeroTermsQuery.All)));
            } else {
                queries.add(QueryBuilders.match(q -> {
                    q.field(fieldName)
                            .query(part.text().trim())
                            .operator(Operator.And)
                            .zeroTermsQuery(ZeroTermsQuery.All);
                    if (fuzziness != null) {
                        q.fuzziness(fuzziness)
                                .prefixLength(QueryOptionUtil.getInteger(
                                        options, ElasticQueryOptionSets.FUZZY_PREFIX_LENGTH))
                                .maxExpansions(QueryOptionUtil.getInteger(
                                        options, ElasticQueryOptionSets.FUZZY_MAX_EXPANSIONS));
                    }
                    return q;
                }));
            }
        }
        return queries.size() == 1
                ? queries.getFirst()
                : BoolQuery.of(b -> b.must(queries))._toQuery();
    }

    // The options of has() on a text field, each checked, with the others at their defaults, for its words or, in
    // the match mode of a phrase, for its phrases, as its quotes say which is which.
    private static Map<String, String> hasOptions(final String fieldName,
                                                  final Map<String, String> options,
                                                  final boolean phrase) {
        if (options != null) {
            for (final Map.Entry<String, String> option : options.entrySet()) {
                final QueryOptionDefinition definition = ElasticQueryOptionSets.TEXT.getDefinition(option.getKey());
                if (definition == null || !ElasticQueryOptionSets.HAS_OPTIONS.contains(option.getKey())) {
                    throw new SearchException("'" + option.getKey() + "' isn't an option of has() on field \""
                                              + fieldName + "\", which takes "
                                              + String.join(", ", ElasticQueryOptionSets.HAS_OPTIONS));
                } else if (!definition.isValid(option.getValue())) {
                    throw new SearchException("The option '" + option.getKey() + "' of has() on field \""
                                              + fieldName + "\" can't be '" + option.getValue() + "'");
                }
            }
        }
        final Map<String, String> withMode = new HashMap<>(NullSafe.map(options));
        withMode.put(ElasticQueryOptionSets.MATCH_MODE, phrase
                ? ElasticQueryOptionSets.MATCH_MODE_PHRASE
                : ElasticQueryOptionSets.MATCH_MODE_STANDARD);
        return QueryOptionUtil.resolve(ElasticQueryOptionSets.TEXT, withMode);
    }

    /// @return True if the case-insensitive option is set, otherwise null so that Elasticsearch's default
    /// (case-sensitive) applies and the query is unchanged.
    /// Exact values of a `keyword` or `wildcard` field can be merged into one `terms` query, unless the term's
    /// options match them case-insensitively or fuzzily, which a `terms` query can't do.
    ///
    /// @param nativeType the field's mapping type
    /// @param options    the term's effective options
    /// @return `true` if the values can be merged into a `terms` query
    private static boolean canMergeIntoTerms(final String nativeType, final Map<String, String> options) {
        return ElasticQueryOptionSets.isTermLevelStringType(nativeType)
               && getCaseInsensitive(options) == null
               && getFuzziness(options) == null;
    }

    private static Boolean getCaseInsensitive(final Map<String, String> options) {
        return QueryOptionUtil.getBoolean(options, ElasticQueryOptionSets.CASE_INSENSITIVE)
                ? Boolean.TRUE
                : null;
    }

    /// @return The Elasticsearch fuzziness, e.g. `AUTO` or `1`, or null if fuzzy matching is off.
    private static String getFuzziness(final Map<String, String> options) {
        final String fuzziness = options.get(ElasticQueryOptionSets.FUZZINESS);
        return fuzziness == null || ElasticQueryOptionSets.FUZZINESS_OFF.equals(fuzziness)
                ? null
                : fuzziness;
    }

    /// Creates a query for a `version` field. Versions are compared by their precedence like numbers, but as they
    /// are text, the values of the equality conditions (`=`, `!=` and `in`) may also be wildcard patterns, e.g.
    /// `1.*`.
    private Query buildVersionQuery(final Condition condition,
                                    final ElasticIndexField indexField,
                                    final String fieldName,
                                    final List<String> nestedPaths,
                                    final String value) {
        if (Condition.EQUALS.equals(condition)) {
            return wrapInNested(nestedPaths, buildVersionValueQuery(condition, fieldName, value));
        } else if (Condition.NOT_EQUALS.equals(condition)) {
            return negate(wrapInNested(nestedPaths, buildVersionValueQuery(condition, fieldName, value)));
        } else if (Condition.IN.equals(condition) && WILDCARD_PATTERN.matcher(value).matches()) {
            // Match any of the versions, some of which are wildcard patterns
            final List<Query> versionQueries = tokenizeExpression(value)
                    .map(version -> buildVersionValueQuery(condition, fieldName, version))
                    .toList();
            return wrapInNested(nestedPaths, BoolQuery.of(q -> q.should(versionQueries))._toQuery());
        } else {
            // Without wildcards, `in` matches the versions with a `terms` query, and the other conditions compare
            // versions by their precedence
            return buildScalarQuery(condition, indexField, fieldName, nestedPaths, value, this::getVersion);
        }
    }

    /// Creates a query matching one value of a `version` field. A value containing wildcard characters, e.g. `1.*`,
    /// is matched as a wildcard pattern, otherwise the field must hold that exact version.
    private Query buildVersionValueQuery(final Condition condition, final String fieldName, final String value) {
        if (WILDCARD_PATTERN.matcher(value).matches()) {
            return QueryBuilders.wildcard(q -> q
                    .field(fieldName)
                    .value(value));
        }
        final FieldValue version = getVersion(condition, fieldName, value);
        return QueryBuilders.term(q -> q
                .field(fieldName)
                .value(version));
    }

    private Query buildScalarQuery(
            final ExpressionTerm.Condition condition,
            final ElasticIndexField indexField,
            final String fieldName,
            final List<String> nestedPaths,
            final String rawValue,
            final TriFunction<Condition, String, String, FieldValue> valueParser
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
                fieldValues = scalarValues(indexField, rawValue)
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
                fieldValues = scalarValues(indexField, rawValue)
                        .map(val -> valueParser.apply(condition, fieldName, val))
                        .toList();
                if (fieldValues.size() != 2) {
                    throw new IllegalArgumentException(
                            "Two values needed for between query. Only " + fieldValues.size() + " provided");
                }
                //noinspection SequencedCollectionMethodCanBeUsed
                return wrapInNested(nestedPaths, QueryBuilders
                        .range(q -> q.untyped(UntypedRangeQuery.of(r -> r
                                .field(fieldName)
                                .gte(JsonData.of(fieldValues.get(0)))
                                .lte(JsonData.of(fieldValues.get(1))))
                        )));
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
        final IndexField indexField = resolveField(path);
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

    // The values of a list, where a date term is not split at the commas of a function, as in
    // `floorTime(now(), 1d), now()`.
    private Stream<String> scalarValues(final ElasticIndexField indexField, final String rawValue) {
        if (FieldType.DATE.equals(indexField.getFldType()) && rawValue != null) {
            return Arrays.stream(DateExpressionParser.splitValues(rawValue))
                    .filter(token -> !token.isEmpty());
        }
        return tokenizeExpression(rawValue);
    }

    private FieldValue getDate(final Condition condition, final String fieldName, final String value) {
        return FieldValue.of(DateExpressionParser.getMs(fieldName, value, dateTimeSettings));
    }

    /**
     * Validates the format of an IPv4 address. CIDR notation is allowed (e.g. 192.168.1.1/24) for equality
     * conditions (EQUALS, IN and IN_DICTIONARY).
     */
    private FieldValue getIpV4Address(final Condition condition, final String fieldName, final String value) {
        if (!isValidIpV4Address(value)) {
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

    /**
     * @return True if the value is a dotted-decimal IPv4 address with each octet in the range 0-255 and,
     * if CIDR notation is used, a prefix length in the range 0-32. Octets and prefix lengths with
     * leading zeros (e.g. `01`) are rejected as they are ambiguous (decimal vs octal) and are not
     * accepted by Elasticsearch.
     */
    private static boolean isValidIpV4Address(final String value) {
        final Matcher ipAddressMatcher = IPV4_ADDRESS_PATTERN.matcher(value);
        if (!ipAddressMatcher.matches()) {
            return false;
        }
        for (int i = 1; i <= IPV4_OCTET_COUNT; i++) {
            if (!isValidIpV4Number(ipAddressMatcher.group(i), IPV4_MAX_OCTET)) {
                return false;
            }
        }
        final String prefixLength = ipAddressMatcher.group(IPV4_OCTET_COUNT + 1);
        return prefixLength == null || isValidIpV4Number(prefixLength, IPV4_MAX_PREFIX_LENGTH);
    }

    /**
     * @return True if the string of ASCII digits has no leading zero and is no greater than the maximum.
     */
    private static boolean isValidIpV4Number(final String digits, final int max) {
        if (digits.length() > 1 && digits.charAt(0) == '0') {
            return false;
        }
        return Integer.parseInt(digits) <= max;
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

    /**
     * Parses a value of an `unsigned_long` field, which may be up to 2<sup>64</sup>-1, beyond the range of a long.
     * A value that fits in a long is passed to Elasticsearch as a number, and a larger one as its decimal string,
     * which Elasticsearch parses as an unsigned long.
     */
    private FieldValue getUnsignedLong(final Condition condition, final String fieldName, final String value) {
        final BigInteger number;
        try {
            number = new BigInteger(value);
        } catch (final NumberFormatException e) {
            throw new NumberFormatException(
                    "Expected a numeric value for field \"" + fieldName + "\" but was given string \"" + value + "\""
            );
        }
        if (number.signum() < 0 || number.compareTo(UNSIGNED_LONG_MAX) > 0) {
            throw new IllegalArgumentException(
                    "Value \"" + value + "\" for field \"" + fieldName + "\" is outside the range of an " +
                    "unsigned long (0 to " + UNSIGNED_LONG_MAX + ")");
        }
        return number.bitLength() < Long.SIZE
                ? FieldValue.of(number.longValue())
                : FieldValue.of(number.toString());
    }

    /**
     * Returns the value of a `version` field, e.g. `1.2.0`, as a string. Elasticsearch parses it and compares
     * versions by their precedence, so it is not parsed here.
     */
    private FieldValue getVersion(final Condition condition, final String fieldName, final String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Expected a version for field \"" + fieldName + "\"");
        }
        return FieldValue.of(value.trim());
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
     * Loads the specified Dictionary from the doc store and builds a query matching any of its lines,
     * i.e. one sub-query per line, combined with OR logic (`should` clauses).
     * <p>
     * Each line is treated as a single value rather than being split into terms: numeric, date and
     * IPv4 fields require the whole line to parse as one value, keyword fields match the whole line
     * exactly (or as a wildcard pattern if it contains `*` or `?`), and text fields use a
     * `query_string` query on the line, so multiple words on a line are evaluated using Elasticsearch
     * query string syntax (whose default operator is OR) rather than being ANDed.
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
            final List<String> nestedPaths,
            final Map<String, String> options
    ) {
        final String[] lines = wordListProvider.getWords(docRef);
        if (canMergeIntoTerms(indexField.getNativeType(), options)) {
            // Every line is matched by a keyword query, so merge the exact values into `terms` queries
            final List<String> values = Arrays.stream(lines)
                    .filter(line -> !line.isEmpty())
                    .toList();
            if (values.isEmpty()) {
                return wrapInNested(nestedPaths, new BoolQuery.Builder().build()._toQuery());
            }
            return wrapInNested(nestedPaths, buildKeywordValuesQuery(fieldName, values, options));
        }
        final BoolQuery.Builder builder = new BoolQuery.Builder();

        for (final String line : lines) {
            final BoolQuery.Builder mustQueries = new BoolQuery.Builder();
            final String nativeType = indexField.getNativeType();
            final FieldType elasticFieldType = indexField.getFldType();

            if (Kind.UnsignedLong.jsonValue().equals(nativeType)) {
                mustQueries.must(QueryBuilders.term(q -> q
                        .field(fieldName)
                        .value(getUnsignedLong(condition, fieldName, line))));
            } else if (Kind.Version.jsonValue().equals(nativeType)) {
                mustQueries.must(buildVersionValueQuery(condition, fieldName, line));
            } else if (elasticFieldType.equals(FieldType.ID) ||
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
                mustQueries.must(buildKeywordQuery(fieldName, line, options));
            } else {
                mustQueries.must(buildTextQuery(fieldName, line, options));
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
