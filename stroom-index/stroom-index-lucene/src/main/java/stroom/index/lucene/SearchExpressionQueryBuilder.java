/*
 * Copyright 2016 Crown Copyright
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

package stroom.index.lucene;

import stroom.ai.api.AiService;
import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.index.lucene.analyser.AnalyzerFactory;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.IndexSearchPlan.Kind;
import stroom.query.common.v2.TypedFieldKeys;
import stroom.query.common.v2.TypedFieldKeys.KeyRange;
import stroom.query.common.v2.TypedFieldKeys.TermKeys;
import stroom.query.common.v2.TypedTerms;
import stroom.query.language.functions.HasPattern;
import stroom.query.language.functions.HasPattern.Part;
import stroom.query.language.token.InTermsUtil;
import stroom.search.impl.SearchException;
import stroom.task.api.TaskTerminatedException;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.shared.NullSafe;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.document.DoubleField;
import org.apache.lucene.document.FloatField;
import org.apache.lucene.document.InetAddressPoint;
import org.apache.lucene.document.IntField;
import org.apache.lucene.document.LongField;
import org.apache.lucene.index.Term;
import org.apache.lucene.queries.function.FunctionMatchQuery;
import org.apache.lucene.queryparser.flexible.core.QueryNodeException;
import org.apache.lucene.queryparser.flexible.standard.StandardQueryParser;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BooleanQuery.Builder;
import org.apache.lucene.search.FieldExistsQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.KnnFloatVectorQuery;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.MatchNoDocsQuery;
import org.apache.lucene.search.PhraseQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.WildcardQuery;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Convert our query objects to a LUCENE query.
 */
class SearchExpressionQueryBuilder {

    // The analysers of the tests of has, one of each type and case.
    private static final Map<String, Analyzer> HAS_ANALYSERS = new ConcurrentHashMap<>();

    private static final String DELIMITER = ",";
    private static final byte[] FIRST_IP_KEY = new byte[16];
    private static final byte[] LAST_IP_KEY = lastIpKey();
    private static final String VECTOR_AND_MESSAGE = "Two vector terms cannot be ANDed together. Each finds "
                                                     + "its own nearest matches, so they rarely share any. "
                                                     + "Join them with OR, or put both texts in one term.";
    private static final Pattern NON_WORD_OR_WILDCARD = Pattern.compile("[^a-zA-Z0-9+*?]");
    private static final Pattern NON_WORD = Pattern.compile("[^a-zA-Z0-9]");
    private static final Pattern MULTIPLE_WILDCARD = Pattern.compile("[+]+");
    private static final Pattern MULTIPLE_SPACE = Pattern.compile("[ ]+");
    /// The most vector texts one query may search for. Each text is embedded on every node that
    /// searches the index and becomes its own nearest neighbour search, with its own pass over any
    /// filter, so the cost grows with every text. Some embedding servers also refuse larger batches.
    static final int MAX_VECTOR_TEXTS = 32;
    // The cost, for ordering checks, of each dimension of a vector whose similarity is worked out.
    private static final float SIMILARITY_MATCH_COST_PER_DIMENSION = 2F;
    // Wildcards and regular expressions that match every value, so they narrow nothing.
    private static final Pattern MATCH_ANY_WILDCARD_PATTERN = Pattern.compile("\\*+");
    private static final Pattern MATCH_ANY_REGEX_PATTERN = Pattern.compile("\\^?(\\.\\*)*\\$?");
    private final DocRef indexDocRef;
    private final IndexFieldCache indexFieldCache;
    private final WordListProvider wordListProvider;
    private final DateTimeSettings dateTimeSettings;
    // Null when only the highlight terms are needed, so vector terms make no embedding call.
    private final AiService aiService;
    // The vector texts in the query so far, as their number is limited for the whole query.
    private int vectorTextCount;
    // How many of the ANDs around the item being built have a condition that narrows the rows, other
    // than a vector term. A negated vector term checks every row the rest of the query leaves, so it
    // is refused when this is 0.
    private int narrowingDepth;
    // The most vector similarity checks the query may make, and the count of those made, shared by
    // the shards the query searches. Made new for each query. No most unless a shard search sets one,
    // as a query matched against one event at a time, as by an analytic rule, is used for many events.
    private long maxVectorSimilarityChecks = Long.MAX_VALUE;
    private AtomicLong vectorSimilarityChecks = new AtomicLong();
    // True for an index of one event in memory, which holds a duration that is longer than an index holds at the
    // limit of its keys, so that a term with a value at or beyond the limit is left to Stroom's check.
    private boolean durationKeysHeldAtLimit;

    SearchExpressionQueryBuilder(final DocRef indexDocRef,
                                 final IndexFieldCache indexFieldCache,
                                 final WordListProvider wordListProvider,
                                 final DateTimeSettings dateTimeSettings,
                                 final AiService aiService) {
        this.indexDocRef = indexDocRef;
        this.indexFieldCache = indexFieldCache;
        this.wordListProvider = wordListProvider;
        this.dateTimeSettings = dateTimeSettings;
        this.aiService = aiService;
    }

    /// Sets the most vector similarity checks a query built from now on may make, counting each row
    /// checked once for each text. A search that makes more stops with an error.
    ///
    /// @param maxVectorSimilarityChecks The most checks, from the shard search config. Without this
    ///                                  there is no most.
    /// @return This builder.
    SearchExpressionQueryBuilder maxVectorSimilarityChecks(final long maxVectorSimilarityChecks) {
        this.maxVectorSimilarityChecks = maxVectorSimilarityChecks;
        return this;
    }

    /// Says that the index is of one event in memory, whose durations are keyed by
    /// [TypedFieldKeys#durationOrderKey], so that a key at the limit may be of a longer duration. A term of a
    /// duration with a value at or beyond the limit is then left to Stroom's check, as the keys can't decide it.
    ///
    /// @return This builder.
    SearchExpressionQueryBuilder durationKeysHeldAtLimit() {
        this.durationKeysHeldAtLimit = true;
        return this;
    }

    public SearchExpressionQuery buildQuery(final ExpressionOperator expression) {
        vectorTextCount = 0;
        narrowingDepth = 0;
        vectorSimilarityChecks = new AtomicLong();
        Set<String> terms = Collections.emptySet();
        Query query = null;
        if (expression != null) {
            // Build a query.
            terms = new HashSet<>();
            // The parts that the index can't search are left to Stroom's check, and found for every row here.
            final Optional<ExpressionOperator> searched = plan().searched(expression);
            if (searched.isPresent()) {
                query = getQuery(searched.get(), terms, null, false);
            }
        }

        if (query == null) {
            query = new MatchAllDocsQuery();
        } else if (query instanceof final BooleanQuery booleanQuery) {
            final boolean hasInclusiveClauses = hasInclusiveClauses(query);
            if (!hasInclusiveClauses) {
                final Builder builder = new Builder();
                builder.add(new MatchAllDocsQuery(), Occur.MUST);
                for (final BooleanClause booleanClause : booleanQuery.clauses()) {
                    builder.add(booleanClause);
                }
                query = builder.build();
            }
        }
        return new SearchExpressionQuery(query, terms);
    }

    /// Gives the plan of what this index searches exactly, narrows, or leaves to Stroom's check.
    ///
    /// @return The plan.
    IndexSearchPlan plan() {
        return IndexSearchPlan.create(field -> indexFieldCache.get(indexDocRef, field),
                SearchExpressionQueryBuilder::analysesToWords,
                this::ownKind,
                SearchExpressionQueryBuilder::hasTest);
    }

    // A term that the keys of this index can't decide, which is left to Stroom's check, or null for any other.
    private Kind ownKind(final ExpressionTerm term) {
        if (!durationKeysHeldAtLimit
            || term.getField() == null
            || term.getValue() == null
            || term.getCondition() == null
            || Condition.IN_DICTIONARY.equals(term.getCondition())
            || !TypedFieldKeys.findsByKeys(term.getCondition())) {
            return null;
        }
        final IndexField field = indexFieldCache.get(indexDocRef, term.getField().trim());
        if (field == null || field.getFldType() != FieldType.DURATION) {
            return null;
        }
        final List<String> values = TypedFieldKeys.termValues(FieldType.DURATION, term.getCondition(),
                term.getValue());
        return TypedFieldKeys.isAtOrBeyondDurationKeys(term.getCondition(), values)
                ? Kind.CHECKED
                : null;
    }

    /// Says whether the analyser of a field makes at least one word of some text, so that a term of the text finds
    /// the rows whose value is that text.
    ///
    /// @param field The field.
    /// @param text  The text.
    /// @return True if it makes a word, and false if it makes none or can't be made.
    static boolean analysesToWords(final IndexField field, final String text) {
        try (final Analyzer analyzer = AnalyzerFactory.create(field.getAnalyzerType(), field.isCaseSensitive());
                final TokenStream tokenStream = analyzer.tokenStream(field.getFldName(), text)) {
            tokenStream.reset();
            final boolean any = tokenStream.incrementToken();
            tokenStream.end();
            return any;
        } catch (final IOException | RuntimeException e) {
            return false;
        }
    }

    private boolean hasInclusiveClauses(final Query query) {
        if (query instanceof final BooleanQuery booleanQuery) {
            for (final BooleanClause booleanClause : booleanQuery.clauses()) {
                if (!Occur.MUST_NOT.equals(booleanClause.occur())) {
                    return true;
                }
                final Query subQuery = booleanClause.query();
                if (hasInclusiveClauses(subQuery)) {
                    return true;
                }
            }
        }
        return false;
    }

    /// Builds the query for an item.
    ///
    /// @param item   The expression item.
    /// @param terms  Collects the words searched for, for highlighting.
    /// @param filter The filter that vector terms in the item must apply when finding their nearest
    ///               neighbours, made from the conditions ANDed around the item. `null` if there is none.
    /// @param underNot `true` if the item is negated by the NOTs around it: inside one NOT, or an odd
    ///                 number of them, as two negations cancel.
    /// @return The query, or `null` if the item adds nothing to the search.
    private Query getQuery(final ExpressionItem item,
                           final Set<String> terms,
                           final Query filter,
                           final boolean underNot) {
        if (item.enabled()) {
            if (item instanceof final ExpressionTerm term) {
                // Create queries for single terms.
                return getTermQuery(term, terms, filter, underNot);

            } else if (item instanceof final ExpressionCondition condition) {
                throw new SearchException(condition.notSearchableMessage());

            } else if (item instanceof final ExpressionOperator operator) {
                // Create queries for expression tree nodes.
                if (hasChildren(operator)) {
                    final Occur occur = getOccur(operator);
                    final boolean childrenUnderNot = underNot != Occur.MUST_NOT.equals(occur);
                    final List<Query> innerChildQueries = Occur.MUST.equals(occur)
                            ? getAndChildQueries(operator, terms, filter, childrenUnderNot)
                            : getChildQueries(operator.getChildren(), terms, filter, childrenUnderNot);

                    if (!innerChildQueries.isEmpty()) {
                        if (Occur.MUST_NOT.equals(occur)) {
                            return not(innerChildQueries);
                        } else if (innerChildQueries.size() == 1) {
                            return innerChildQueries.getFirst();
                        } else {
                            return combine(innerChildQueries, occur);
                        }
                    }
                }
            }
        }

        return null;
    }

    private List<Query> getChildQueries(final List<ExpressionItem> children,
                                        final Set<String> terms,
                                        final Query filter,
                                        final boolean underNot) {
        final List<Query> childQueries = new ArrayList<>();
        for (final ExpressionItem child : children) {
            final Query childQuery = getQuery(child, terms, filter, underNot);
            if (childQuery != null) {
                childQueries.add(childQuery);
            }
        }
        return childQueries;
    }

    /// Builds the children of an AND. The children that hold no nearest-neighbour search are built
    /// first and, with the filter from any enclosing AND, become the filter for the children that do.
    /// So a vector term finds its nearest neighbours among the documents that meet the other
    /// conditions, rather than finding them first and then losing those that do not. A negated vector
    /// term is an exact check, not a nearest-neighbour search, so it is one of the other conditions.
    ///
    /// Two nearest-neighbour searches in one AND are refused, as each finds its own nearest neighbours
    /// and they rarely share any. Nested ANDs are counted as part of this AND.
    private List<Query> getAndChildQueries(final ExpressionOperator operator,
                                           final Set<String> terms,
                                           final Query filter,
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
            final List<Query> childQueries = getChildQueries(otherChildren, terms, null, underNot);
            if (!knnChildren.isEmpty()) {
                // The AND keeps its other clauses as well, as a vector term may sit in an OR beside a
                // term that is not filtered.
                final Query vectorFilter = createFilter(filter, childQueries);
                childQueries.addAll(getChildQueries(knnChildren, terms, vectorFilter, underNot));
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
                && Op.AND.equals(operator.op())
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
            return switch (operator.op()) {
                case AND -> isNarrowing(operator);
                // An OR narrows only if every branch it can match does.
                case OR -> operator.getChildren().stream()
                        .filter(ExpressionItem::enabled)
                        .allMatch(this::narrowsRows)
                           && operator.getChildren().stream().anyMatch(ExpressionItem::enabled);
                case NOT -> false;
            };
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

    private Query createFilter(final Query enclosingFilter,
                               final List<Query> otherQueries) {
        final List<Query> parts = new ArrayList<>();
        if (enclosingFilter != null) {
            parts.add(enclosingFilter);
        }
        parts.addAll(otherQueries);

        if (parts.isEmpty()) {
            return null;
        }
        // A NOT brings its own match all clause, so a filter of only NOTs still matches the rest.
        return parts.size() == 1
                ? parts.getFirst()
                : combine(parts, Occur.MUST);
    }

    /// Builds a NOT: everything except the documents that match any of the children. The match all
    /// clause keeps the query whole on its own, so it gives the same rows inside another NOT or an
    /// OR. A Lucene query of only NOT clauses matches nothing.
    ///
    /// A child that is itself a negation, such as `!=` or a NOT of one item, is added as the query it
    /// negates, as the two negations cancel. A vector search then stays a scoring clause, so its rows
    /// keep their scores.
    private Query not(final List<Query> childQueries) {
        final Builder builder = new Builder();
        builder.add(new MatchAllDocsQuery(), Occur.MUST);
        for (final Query child : childQueries) {
            final Query negated = getNegatedQuery(child);
            if (negated != null) {
                builder.add(negated, Occur.MUST);
            } else {
                builder.add(child, Occur.MUST_NOT);
            }
        }
        return builder.build();
    }

    /// @return The one query that the query negates, if it is a [BooleanQuery] that only matches every
    /// row except those of one query, as [#negate(Query)] and a NOT of one item make. `null` if not.
    private static Query getNegatedQuery(final Query query) {
        if (!(query instanceof final BooleanQuery booleanQuery)
            || booleanQuery.getMinimumNumberShouldMatch() != 0) {
            return null;
        }
        Query negated = null;
        boolean matchesAll = false;
        for (final BooleanClause clause : booleanQuery.clauses()) {
            if (Occur.MUST_NOT.equals(clause.occur())) {
                if (negated != null) {
                    return null;
                }
                negated = clause.query();
            } else if (!(clause.query() instanceof MatchAllDocsQuery)
                       || Occur.FILTER.equals(clause.occur())) {
                return null;
            } else {
                matchesAll = true;
            }
        }
        // Without a match all clause, a query of only a NOT clause matches nothing, so is no negation.
        return matchesAll
                ? negated
                : null;
    }

    /// @return `true` if the item is, or holds, an enabled term on a vector field that is not
    /// ignored for having no value.
    private boolean holdsVectorTerm(final ExpressionItem item) {
        if (item.enabled()) {
            if (item instanceof final ExpressionTerm term) {
                final String field = NullSafe.trim(term.getField());
                final String value = NullSafe.trim(term.getValue());
                // `= *` and `!= *` only ask whether a document has a vector, so they are not vector searches.
                final boolean hasValue = Condition.IN_DICTIONARY.equals(term.getCondition())
                                         || (!value.isEmpty() && !"*".equals(value));
                if (!field.isEmpty() && hasValue) {
                    final IndexField indexField = indexFieldCache.get(indexDocRef, field);
                    return indexField != null && FieldType.DENSE_VECTOR.equals(indexField.getFldType());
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

    /// Joins two or more child queries of an AND or an OR. An AND merges the clauses of a child that
    /// is itself an AND or NOT.
    private Query combine(final List<Query> childQueries,
                          final Occur occur) {
        final Builder builder = new Builder();
        for (final Query child : childQueries) {
            if (Occur.MUST.equals(occur)) {
                // If this is an AND then we can collapse
                // down non OR child queries.
                if (child instanceof final BooleanQuery innerBoolean) {
                    final Builder orTermsBuilder = new Builder();
                    for (final BooleanClause clause : innerBoolean.clauses()) {
                        if (Occur.MUST_NOT.equals(clause.occur())) {
                            builder.add(clause.query(), Occur.MUST_NOT);
                        } else if (Occur.MUST.equals(clause.occur())) {
                            builder.add(clause.query(), Occur.MUST);
                        } else {
                            orTermsBuilder.add(clause);
                        }
                    }

                    final BooleanQuery orTerms = orTermsBuilder.build();
                    if (!orTerms.clauses().isEmpty()) {
                        if (orTerms.clauses().size() == 1) {
                            // Collapse single term.
                            builder.add(orTerms.clauses().getFirst().query(), occur);
                        } else {
                            builder.add(orTerms, occur);
                        }
                    }

                } else {
                    builder.add(child, occur);
                }
            } else {
                builder.add(child, occur);
            }
        }
        return builder.build();
    }

    private Query getTermQuery(final ExpressionTerm term,
                               final Set<String> terms,
                               final Query filter,
                               final boolean underNot) {
        String field = term.getField();
        final Condition condition = term.getCondition();
        String value = term.getValue();
        final DocRef docRef = term.getDocRef();

        // Clean strings to remove unwanted whitespace that the user may have
        // added accidentally.
        if (field != null) {
            field = field.trim();
        }
        if (value != null) {
            value = value.trim();
        }

        // Try and find the referenced field.
        if (field == null || field.isEmpty()) {
            throw new SearchException("Field not set");
        }
        final IndexField indexField = indexFieldCache.get(indexDocRef, field);
        if (indexField == null) {
            return new MatchNoDocsQuery();
        }
        final String fieldName = indexField.getFldName();

        // The plan gives has to the index only for an analysed field.
        if (TypedTerms.isHas(condition)) {
            return getHasQuery(indexField, term, terms);
        }

        // Ensure an appropriate value has been provided for the condition type.
        if (Condition.IN_DICTIONARY.equals(condition)) {
            if (docRef == null || docRef.getUuid() == null) {
                throw new SearchException("Dictionary not set for field: " + field);
            }
        } else if (Condition.IS_DOC_REF.equals(condition)) {
            if (docRef == null || docRef.getUuid() == null) {
                throw new SearchException("Doc Ref not set for field: " + field);
            }
        } else {
            if (value == null || value.isEmpty()) {
                return null;
            }
        }


        // The types that fields were given in stage 4 are found by their keys.
        if (TypedFieldKeys.handles(indexField.getFldType())) {
            return getTypedQuery(fieldName, indexField.getFldType(), condition, value, docRef);
        }

        // Create a query based on the field type and condition.
        if (FieldType.INTEGER.equals(indexField.getFldType())) {
            switch (condition) {
                case EQUALS -> {
                    final int num1 = getInt(fieldName, value);
                    return IntField.newExactQuery(fieldName, num1);
                }
                case NOT_EQUALS -> {
                    final int num1 = getInt(fieldName, value);
                    return negate(IntField.newExactQuery(fieldName, num1));
                }
                case CONTAINS -> {
                    return getContains(fieldName, value, indexField, terms);
                }
                case GREATER_THAN -> {
                    return IntField.newRangeQuery(fieldName, getInt(fieldName, value) + 1, Integer.MAX_VALUE);
                }
                case GREATER_THAN_OR_EQUAL_TO -> {
                    return IntField.newRangeQuery(fieldName, getInt(fieldName, value), Integer.MAX_VALUE);
                }
                case LESS_THAN -> {
                    return IntField.newRangeQuery(fieldName, Integer.MIN_VALUE, getInt(fieldName, value) - 1);
                }
                case LESS_THAN_OR_EQUAL_TO -> {
                    return IntField.newRangeQuery(fieldName, Integer.MIN_VALUE, getInt(fieldName, value));
                }
                case BETWEEN -> {
                    final int[] between = getInts(fieldName, value);
                    if (between.length != 2) {
                        throw new SearchException("2 numbers needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new SearchException("From number must lower than to number");
                    }
                    return IntField.newRangeQuery(fieldName, between[0], between[1]);
                }
                case IN -> {
                    return getIntIn(fieldName, value);
                }
                case IN_DICTIONARY -> {
                    return getDictionary(fieldName, docRef, indexField, terms);
                }
                default -> throw new SearchException("Unexpected condition '" + condition.getDisplayValue() + "' for "
                                                     + indexField.getFldType().getDisplayValue() + " field type");
            }
        } else if (FieldType.LONG.equals(indexField.getFldType())) {
            switch (condition) {
                case EQUALS -> {
                    final long num1 = getLong(fieldName, value);
                    return LongField.newExactQuery(fieldName, num1);
                }
                case NOT_EQUALS -> {
                    final long num1 = getLong(fieldName, value);
                    return negate(LongField.newExactQuery(fieldName, num1));
                }
                case CONTAINS -> {
                    return getContains(fieldName, value, indexField, terms);
                }
                case GREATER_THAN -> {
                    return LongField.newRangeQuery(fieldName, getLong(fieldName, value) + 1, Long.MAX_VALUE);
                }
                case GREATER_THAN_OR_EQUAL_TO -> {
                    return LongField.newRangeQuery(fieldName, getLong(fieldName, value), Long.MAX_VALUE);
                }
                case LESS_THAN -> {
                    return LongField.newRangeQuery(fieldName, Long.MIN_VALUE, getLong(fieldName, value) - 1);
                }
                case LESS_THAN_OR_EQUAL_TO -> {
                    return LongField.newRangeQuery(fieldName, Long.MIN_VALUE, getLong(fieldName, value));
                }
                case BETWEEN -> {
                    final long[] between = getLongs(fieldName, value);
                    if (between.length != 2) {
                        throw new SearchException("2 numbers needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new SearchException("From number must lower than to number");
                    }
                    return LongField.newRangeQuery(fieldName, between[0], between[1]);
                }
                case IN -> {
                    return getLongIn(fieldName, value);
                }
                case IN_DICTIONARY -> {
                    return getDictionary(fieldName, docRef, indexField, terms);
                }
                default -> throw new SearchException("Unexpected condition '" + condition.getDisplayValue() + "' for "
                                                     + indexField.getFldType().getDisplayValue() + " field type");
            }
        } else if (FieldType.FLOAT.equals(indexField.getFldType())) {
            switch (condition) {
                case EQUALS -> {
                    final float num1 = getFloat(fieldName, value);
                    return FloatField.newExactQuery(fieldName, num1);
                }
                case NOT_EQUALS -> {
                    final float num1 = getFloat(fieldName, value);
                    return negate(FloatField.newExactQuery(fieldName, num1));
                }
                case CONTAINS -> {
                    return getContains(fieldName, value, indexField, terms);
                }
                case GREATER_THAN -> {
                    return FloatField.newRangeQuery(fieldName,
                            Math.nextUp(getFloat(fieldName, value)),
                            Float.POSITIVE_INFINITY);
                }
                case GREATER_THAN_OR_EQUAL_TO -> {
                    return FloatField.newRangeQuery(fieldName, getFloat(fieldName, value), Float.POSITIVE_INFINITY);
                }
                case LESS_THAN -> {
                    return FloatField.newRangeQuery(fieldName,
                            Float.NEGATIVE_INFINITY,
                            Math.nextDown(getFloat(fieldName, value)));
                }
                case LESS_THAN_OR_EQUAL_TO -> {
                    return FloatField.newRangeQuery(fieldName, Float.NEGATIVE_INFINITY, getFloat(fieldName, value));
                }
                case BETWEEN -> {
                    final float[] between = getFloats(fieldName, value);
                    if (between.length != 2) {
                        throw new SearchException("2 numbers needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new SearchException("From number must lower than to number");
                    }
                    return FloatField.newRangeQuery(fieldName, between[0], between[1]);
                }
                case IN -> {
                    return getFloatIn(fieldName, value);
                }
                case IN_DICTIONARY -> {
                    return getDictionary(fieldName, docRef, indexField, terms);
                }
                default -> throw new SearchException("Unexpected condition '" + condition.getDisplayValue() + "' for "
                                                     + indexField.getFldType().getDisplayValue() + " field type");
            }
        } else if (FieldType.DOUBLE.equals(indexField.getFldType())) {
            switch (condition) {
                case EQUALS -> {
                    final double num1 = getDouble(fieldName, value);
                    return DoubleField.newExactQuery(fieldName, num1);
                }
                case NOT_EQUALS -> {
                    final double num1 = getDouble(fieldName, value);
                    return negate(DoubleField.newExactQuery(fieldName, num1));
                }
                case CONTAINS -> {
                    return getContains(fieldName, value, indexField, terms);
                }
                case GREATER_THAN -> {
                    return DoubleField.newRangeQuery(fieldName,
                            Math.nextUp(getDouble(fieldName, value)),
                            Double.POSITIVE_INFINITY);
                }
                case GREATER_THAN_OR_EQUAL_TO -> {
                    return DoubleField.newRangeQuery(fieldName,
                            getDouble(fieldName, value),
                            Double.POSITIVE_INFINITY);
                }
                case LESS_THAN -> {
                    return DoubleField.newRangeQuery(fieldName,
                            Double.NEGATIVE_INFINITY,
                            Math.nextDown(getDouble(fieldName, value)));
                }
                case LESS_THAN_OR_EQUAL_TO -> {
                    return DoubleField.newRangeQuery(fieldName,
                            Double.NEGATIVE_INFINITY,
                            getDouble(fieldName, value));
                }
                case BETWEEN -> {
                    final double[] between = getDoubles(fieldName, value);
                    if (between.length != 2) {
                        throw new SearchException("2 numbers needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new SearchException("From number must lower than to number");
                    }
                    return DoubleField.newRangeQuery(fieldName, between[0], between[1]);
                }
                case IN -> {
                    return getDoubleIn(fieldName, value);
                }
                case IN_DICTIONARY -> {
                    return getDictionary(fieldName, docRef, indexField, terms);
                }
                default -> throw new SearchException("Unexpected condition '" + condition.getDisplayValue() + "' for "
                                                     + indexField.getFldType().getDisplayValue() + " field type");
            }
        } else if (FieldType.DATE.equals(indexField.getFldType())) {
            switch (condition) {
                case EQUALS -> {
                    final long date1 = getDate(fieldName, value);
                    return LongField.newExactQuery(fieldName, date1);
                }
                case NOT_EQUALS -> {
                    final long date1 = getDate(fieldName, value);
                    return negate(LongField.newExactQuery(fieldName, date1));
                }
                case CONTAINS -> {
                    return getContains(fieldName, value, indexField, terms);
                }
                case GREATER_THAN -> {
                    return LongField.newRangeQuery(fieldName,
                            getDate(fieldName, value) + 1,
                            Long.MAX_VALUE);
                }
                case GREATER_THAN_OR_EQUAL_TO -> {
                    return LongField.newRangeQuery(fieldName, getDate(fieldName, value), Long.MAX_VALUE);
                }
                case LESS_THAN -> {
                    return LongField.newRangeQuery(fieldName, Long.MIN_VALUE, getDate(fieldName, value) - 1);
                }
                case LESS_THAN_OR_EQUAL_TO -> {
                    return LongField.newRangeQuery(fieldName, Long.MIN_VALUE, getDate(fieldName, value));
                }
                case BETWEEN -> {
                    final long[] between = getDates(fieldName, value);
                    if (between.length != 2) {
                        throw new SearchException("2 dates needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new SearchException("From date must occur before to date");
                    }
                    return LongField.newRangeQuery(fieldName, between[0], between[1]);
                }
                case IN -> {
                    return getDateIn(fieldName, value);
                }
                case IN_DICTIONARY -> {
                    return getDictionary(fieldName, docRef, indexField, terms);
                }
                default -> throw new SearchException("Unexpected condition '" + condition.getDisplayValue() + "' for "
                                                     + indexField.getFldType().getDisplayValue() + " field type");
            }
        } else if (indexField.getFldType().isNumeric()) {
            switch (condition) {
                case EQUALS -> {
                    final long num1 = getLong(fieldName, value);
                    return LongField.newExactQuery(fieldName, num1);
                }
                case NOT_EQUALS -> {
                    final long num1 = getLong(fieldName, value);
                    return negate(LongField.newExactQuery(fieldName, num1));
                }
                case CONTAINS -> {
                    return getContains(fieldName, value, indexField, terms);
                }
                case GREATER_THAN -> {
                    return LongField.newRangeQuery(fieldName, getLong(fieldName, value) + 1, Long.MAX_VALUE);
                }
                case GREATER_THAN_OR_EQUAL_TO -> {
                    return LongField.newRangeQuery(fieldName, getLong(fieldName, value), Long.MAX_VALUE);
                }
                case LESS_THAN -> {
                    return LongField.newRangeQuery(fieldName, Long.MIN_VALUE, getLong(fieldName, value) - 1);
                }
                case LESS_THAN_OR_EQUAL_TO -> {
                    return LongField.newRangeQuery(fieldName, Long.MIN_VALUE, getLong(fieldName, value));
                }
                case BETWEEN -> {
                    final long[] between = getLongs(fieldName, value);
                    if (between.length != 2) {
                        throw new SearchException("2 numbers needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new SearchException("From number must lower than to number");
                    }
                    return LongField.newRangeQuery(fieldName, between[0], between[1]);
                }
                case IN -> {
                    return getLongIn(fieldName, value);
                }
                case IN_DICTIONARY -> {
                    return getDictionary(fieldName, docRef, indexField, terms);
                }
                default -> throw new SearchException("Unexpected condition '" + condition.getDisplayValue() + "' for "
                                                     + indexField.getFldType().getDisplayValue() + " field type");
            }
        } else if (FieldType.DENSE_VECTOR.equals(indexField.getFldType())) {
            if (TypedTerms.isTyped(term)) {
                throw new SearchException(IndexSearchPlan.similarMessage(fieldName));
            }
            return getVectorQuery(term, indexField, filter, underNot);

        } else {
            return switch (condition) {
                case EQUALS -> getContains(fieldName, value, indexField, terms);
                case NOT_EQUALS -> negate(getContains(fieldName, value, indexField, terms));
//                    return getSubQuery(matchVersion, indexField, value, terms, false);
                case CONTAINS -> getContains(fieldName, value, indexField, terms);
                case IN -> getIn(fieldName, value, indexField, terms);
                case IN_DICTIONARY -> getDictionary(fieldName, docRef, indexField, terms);
                case IS_DOC_REF -> getSubQuery(indexField, docRef.getUuid(), terms);
                default -> throw new SearchException("Unexpected condition '" + condition.getDisplayValue() + "' for "
                                                     + indexField.getFldType().getDisplayValue() + " field type");
            };
        }
    }

    private Query getTypedQuery(final String fieldName,
                                final FieldType fieldType,
                                final Condition condition,
                                final String value,
                                final DocRef docRef) {
        // Split as Stroom splits it in memory, so the same term finds the same rows.
        final List<String> values = Condition.IN_DICTIONARY.equals(condition)
                ? List.of(loadWords(docRef))
                : TypedFieldKeys.termValues(fieldType, condition, value);
        try {
            return switch (fieldType) {
                case DURATION -> toQuery(TypedFieldKeys.durationTermKeys(condition, values),
                        range -> LongField.newRangeQuery(fieldName,
                                Objects.requireNonNullElse(range.lower(), Long.MIN_VALUE),
                                Objects.requireNonNullElse(range.upper(), Long.MAX_VALUE)));
                case DAY -> toQuery(TypedFieldKeys.dayRanges(TypedFieldKeys.termKeys(
                                TypedFieldKeys.days(text -> getDate(fieldName, text)), condition, values)),
                        range -> IntField.newRangeQuery(fieldName,
                                Objects.requireNonNullElse(range.lower(), Integer.MIN_VALUE),
                                Objects.requireNonNullElse(range.upper(), Integer.MAX_VALUE)));
                case DECIMAL -> toQuery(TypedFieldKeys.termKeys(TypedFieldKeys.DECIMAL, condition, values),
                        range -> DoubleField.newRangeQuery(fieldName,
                                Objects.requireNonNullElse(range.lower(), Double.NEGATIVE_INFINITY),
                                Objects.requireNonNullElse(range.upper(), Double.POSITIVE_INFINITY)));
                case IPV4_ADDRESS -> toQuery(TypedFieldKeys.termKeys(TypedFieldKeys.IP_ADDRESS, condition, values),
                        range -> InetAddressPoint.newRangeQuery(fieldName,
                                toAddress(Objects.requireNonNullElse(range.lower(), FIRST_IP_KEY)),
                                toAddress(Objects.requireNonNullElse(range.upper(), LAST_IP_KEY))));
                default -> throw new SearchException("Unexpected field type " + fieldType);
            };
        } catch (final IllegalArgumentException e) {
            throw new SearchException("Field \"" + fieldName + "\": " + e.getMessage(), e);
        }
    }

    private <K> Query toQuery(final TermKeys<K> termKeys, final Function<KeyRange<K>, Query> rangeQuery) {
        final Query query;
        if (termKeys.ranges().isEmpty()) {
            query = new MatchNoDocsQuery();
        } else if (termKeys.ranges().size() == 1) {
            query = rangeQuery.apply(termKeys.ranges().getFirst());
        } else {
            final Builder builder = new Builder();
            termKeys.ranges().forEach(range -> builder.add(rangeQuery.apply(range), Occur.SHOULD));
            query = builder.build();
        }
        return termKeys.negated()
                ? negate(query)
                : query;
    }

    /// Builds the query for a term on a vector field. `=` finds the nearest neighbours of the term's
    /// text, and `in dictionary` is an OR of that for each line of the dictionary. With a similarity
    /// threshold on the field, the nearest neighbours scoring below it are dropped.
    ///
    /// A term inside a NOT, or `!=`, is a different search: it checks the similarity of each row the
    /// rest of the query leaves, and removes those at or above the threshold. Without a threshold it
    /// is refused, as a nearest-neighbour search cannot be negated: it finds the nearest matches, not
    /// a set of rows that everything else is the rest of. It is also refused when nothing else in the
    /// query narrows the rows, as every row would be checked.
    ///
    /// `= *` finds the documents that have a vector, and `!= *` those that do not, as on Elasticsearch.
    private Query getVectorQuery(final ExpressionTerm term,
                                 final IndexField indexField,
                                 final Query filter,
                                 final boolean underNot) {
        final String field = term.getField().trim();
        final Condition condition = term.getCondition();
        if ("*".equals(NullSafe.trim(term.getValue()))) {
            if (Condition.EQUALS.equals(condition)) {
                return new FieldExistsQuery(indexField.getFldName());
            } else if (Condition.NOT_EQUALS.equals(condition)) {
                return negate(new FieldExistsQuery(indexField.getFldName()));
            }
        }

        final DenseVectorFieldConfig denseVectorFieldConfig = indexField.getDenseVectorFieldConfig();
        final Float threshold = NullSafe.get(denseVectorFieldConfig, DenseVectorFieldConfig::getSimilarityThreshold);
        final String thresholdProblem = DenseVectorFieldConfig.checkSimilarityThreshold(
                threshold,
                NullSafe.get(denseVectorFieldConfig, DenseVectorFieldConfig::getVectorSimilarityFunction));
        if (thresholdProblem != null) {
            // A saved threshold that did not come through the field editor, such as from an import.
            throw new SearchException("Vector field '" + field + "' has a similarity threshold that cannot be "
                                      + "used. " + thresholdProblem);
        }
        final boolean notEquals = Condition.NOT_EQUALS.equals(condition);
        // `!=` inside a NOT is not negated, as the two negations cancel.
        final boolean negated = underNot != notEquals;
        if (negated) {
            if (threshold == null) {
                throw new SearchException("Vector field '" + field + "' cannot be negated without a similarity "
                                          + "threshold. Set one on the field to exclude rows similar to the "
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
            case EQUALS, NOT_EQUALS -> List.of(term.getValue().trim());
            case IN_DICTIONARY -> getDictionaryTexts(field, term.getDocRef());
            default -> throw new SearchException("Condition '" + condition.getDisplayValue()
                                                 + "' cannot be used on vector field '" + field
                                                 + "'. Use '=', or 'in dictionary' to search for several texts.");
        };
        if (texts.isEmpty()) {
            // An empty dictionary has nothing to find. An empty OR would be dropped from an AND, or
            // match everything on its own.
            return new MatchNoDocsQuery();
        }
        // Refuse before embedding these texts, rather than make every call and then fail at search time.
        // This is an early check on the vector texts only: the other clauses still count towards
        // Lucene's limit on the clauses in a query, which is checked when the search runs.
        vectorTextCount += texts.size();
        final int maxTexts = maxVectorTexts();
        if (vectorTextCount > maxTexts) {
            throw new SearchException("The query searches for " + vectorTextCount + " vector texts. "
                                      + "A vector search can use at most " + maxTexts + ".");
        }
        if (aiService == null) {
            // Only the highlight terms are wanted, and a vector term adds none.
            return new MatchNoDocsQuery();
        }

        if (denseVectorFieldConfig == null ||
            denseVectorFieldConfig.getEmbeddingModelRef() == null) {
            throw new IllegalArgumentException("Vector embedding model is not defined for field " +
                                               indexField);
        }

        final String fieldName = indexField.getFldName();
        final List<Query> queries = new ArrayList<>();
        try {
            // Query the embeddings API for a vector representation of each text.
            final OpenAIModelDoc modelDoc = aiService
                    .getOpenAIModelDoc(denseVectorFieldConfig.getEmbeddingModelRef());
            final EmbeddingModel embeddingModel = aiService.getEmbeddingModel(modelDoc);
            final List<float[]> vectors = texts.size() == 1
                    ? List.of(embeddingModel.embed(texts.getFirst()).content().vector())
                    : embeddingModel.embedAll(texts.stream().map(TextSegment::from).toList())
                            .content()
                            .stream()
                            .map(Embedding::vector)
                            .toList();
            if (vectors.size() != texts.size()) {
                throw new SearchException("The embedding model returned " + vectors.size()
                                          + " vectors for " + texts.size() + " texts");
            }
            for (final float[] queryVector : vectors) {
                queries.add(negated
                        ? similarAtOrAbove(fieldName, queryVector, threshold)
                        : nearestNeighbours(fieldName, queryVector, denseVectorFieldConfig, filter, threshold));
            }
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

        final Query query;
        if (queries.size() == 1) {
            query = queries.getFirst();
        } else {
            final Builder builder = new Builder();
            for (final Query textQuery : queries) {
                builder.add(textQuery, Occur.SHOULD);
            }
            query = builder.build();
        }
        // Inside a NOT, the NOT removes the similar rows. `!=` removes them itself, as on other fields.
        // `!=` inside a NOT finds the nearest neighbours, negated here and again by the NOT.
        return notEquals
                ? negate(query)
                : query;
    }

    private static byte[] lastIpKey() {
        final byte[] key = new byte[16];
        Arrays.fill(key, (byte) 0xff);
        return key;
    }

    private static InetAddress toAddress(final byte[] key) {
        try {
            return InetAddress.getByAddress(key);
        } catch (final UnknownHostException e) {
            throw new SearchException(e.getMessage(), e);
        }
    }

    /// @return A query for the nearest neighbours of the vector among the rows the filter keeps,
    /// without those scoring below the threshold if there is one.
    private Query nearestNeighbours(final String fieldName,
                                    final float[] queryVector,
                                    final DenseVectorFieldConfig denseVectorFieldConfig,
                                    final Query filter,
                                    final Float threshold) {
        // The filter is applied while finding the nearest neighbours, not after.
        final Query knnQuery = new KnnFloatVectorQuery(fieldName,
                queryVector,
                denseVectorFieldConfig.getNearestNeighbourCount(),
                filter);
        if (threshold == null) {
            return knnQuery;
        }
        // The exact check runs on the nearest neighbours only, and keeps their scores.
        return new Builder()
                .add(knnQuery, Occur.MUST)
                .add(similarAtOrAbove(fieldName, queryVector, threshold), Occur.FILTER)
                .build();
    }

    /// @return A query for the rows whose vector scores at or above the threshold against the query
    /// vector. The score is the 0 to 1 score of the field's similarity function, from the vectors at
    /// full precision even if the index holds them quantised. Rows without a vector do not match.
    /// The score is worked out for each row the rest of the query asks about, so it is meant for a
    /// NOT, or as a filter on other matches. Each check counts towards the query's most checks.
    private Query similarAtOrAbove(final String fieldName,
                                   final float[] queryVector,
                                   final float threshold) {
        // Both sides are floats widened to doubles, so a score equal to the threshold matches.
        final double minimum = threshold;
        // Working out the score reads the whole vector, so other checks on the row should run first.
        final float matchCost = Math.max(SIMILARITY_MATCH_COST_PER_DIMENSION * queryVector.length, 100F);
        final AtomicLong checks = vectorSimilarityChecks;
        final long maxChecks = maxVectorSimilarityChecks;
        return new FunctionMatchQuery(
                new BoundedVectorSimilarityValuesSource(queryVector, fieldName),
                score -> {
                    if (checks.incrementAndGet() > maxChecks) {
                        throw new SearchException("The search checked the similarity of more than " + maxChecks
                                                  + " rows to vector texts, the most one search may check "
                                                  + "(stroom.search.shard.maxVectorSimilarityChecks). Narrow "
                                                  + "it with another condition, such as a shorter time range "
                                                  + "or fewer texts.");
                    }
                    return score >= minimum;
                },
                matchCost);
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
        final List<String> texts = Arrays.stream(loadWords(docRef))
                .map(String::trim)
                .filter(line -> !line.isEmpty())
                .distinct()
                .toList();
        // Refuse before any embedding call, rather than make them all and then fail at search time.
        final int maxTexts = maxVectorTexts();
        if (texts.size() > maxTexts) {
            throw new SearchException("Dictionary '" + docRef.getDisplayValue() + "' on vector field '" + field
                                      + "' has " + texts.size() + " lines. A vector search can use at most "
                                      + maxTexts + ".");
        }
        return texts;
    }

    /// @return The most vector texts a query may use, kept within Lucene's limit on the clauses in
    /// a query in case that is set lower.
    private static int maxVectorTexts() {
        return Math.min(MAX_VECTOR_TEXTS, IndexSearcher.getMaxClauseCount());
    }

    private Query negate(final Query query) {
        // To enable SQL style functionality we have to tell Lucene to match all except the specified term.
        return new BooleanQuery.Builder()
                .add(new MatchAllDocsQuery(), Occur.SHOULD)
                .add(query, Occur.MUST_NOT)
                .build();
    }

    private Query getIntIn(final String fieldName, final String value) {
        final int[] in = getInts(fieldName, value);
        if (in.length > 0) {
            if (in.length == 1) {
                final int num = in[0];
                return IntField.newExactQuery(fieldName, num);
            } else {
                return IntField.newSetQuery(fieldName, in);
            }
        }

        return null;
    }

    private Query getLongIn(final String fieldName, final String value) {
        final long[] in = getLongs(fieldName, value);
        if (in.length > 0) {
            if (in.length == 1) {
                final long num = in[0];
                return LongField.newExactQuery(fieldName, num);
            } else {
                return LongField.newSetQuery(fieldName, in);
            }
        }

        return null;
    }

    private Query getFloatIn(final String fieldName, final String value) {
        final float[] in = getFloats(fieldName, value);
        if (in.length > 0) {
            if (in.length == 1) {
                final float num = in[0];
                return FloatField.newExactQuery(fieldName, num);
            } else {
                return FloatField.newSetQuery(fieldName, in);
            }
        }

        return null;
    }

    private Query getDoubleIn(final String fieldName, final String value) {
        final double[] in = getDoubles(fieldName, value);
        if (in.length > 0) {
            if (in.length == 1) {
                final double num = in[0];
                return DoubleField.newExactQuery(fieldName, num);
            } else {
                return DoubleField.newSetQuery(fieldName, in);
            }
        }

        return null;
    }

    private Query getDateIn(final String fieldName, final String value) {
        final long[] in = getDates(fieldName, value);
        if (in.length > 0) {
            if (in.length == 1) {
                final long date = in[0];
                return LongField.newExactQuery(fieldName, date);
            } else {
                return LongField.newSetQuery(fieldName, in);
            }
        }

        return null;
    }

    private Query getContains(final String fieldName,
                              final String value,
                              final IndexField indexField,
                              final Set<String> terms) {
        final Query query = getSubQuery(indexField, value, terms);
        return modifyOccurrence(query, Occur.MUST);
    }

    private Query getIn(final String fieldName,
                        final String value,
                        final IndexField indexField,
                        final Set<String> terms) {
        final Builder orTermsBuilder = new Builder();
        InTermsUtil.getInTerms(value).forEach(val ->
                orTermsBuilder.add(getSubQuery(indexField, val, terms), Occur.SHOULD));
        return orTermsBuilder.build();
    }

    private Query modifyOccurrence(final Query query, final Occur occur) {
        // Change all occurs to must as we want to insist that all terms exist
        // in the matched documents.
        if (query instanceof final BooleanQuery bq) {
            final Builder builder = new Builder();
            for (final BooleanClause bc : bq.clauses()) {
                builder.add(bc.query(), occur);
            }
            return builder.build();
        }
        return query;
    }

    private Query getDictionary(final String fieldName,
                                final DocRef docRef,
                                final IndexField indexField,
                                final Set<String> terms) {
        final String[] wordArr = loadWords(docRef);
        final Builder builder = new Builder();
        for (final String val : wordArr) {
            Query query;

            if (FieldType.INTEGER.equals(indexField.getFldType())) {
                query = getIntIn(fieldName, val);
            } else if (FieldType.LONG.equals(indexField.getFldType())) {
                query = getLongIn(fieldName, val);
            } else if (FieldType.FLOAT.equals(indexField.getFldType())) {
                query = getFloatIn(fieldName, val);
            } else if (FieldType.DOUBLE.equals(indexField.getFldType())) {
                query = getDoubleIn(fieldName, val);
            } else if (FieldType.DATE.equals(indexField.getFldType())) {
                query = getDateIn(fieldName, val);
            } else if (indexField.getFldType().isNumeric()) {
                query = getLongIn(fieldName, val);
            } else {
                query = getSubQuery(indexField, val, terms);
            }

            if (query != null) {
                // DictionaryDocument terms on one line must all exist in the
                // matching documents so change to must.
                query = modifyOccurrence(query, Occur.MUST);
                builder.add(query, Occur.SHOULD);
            }
        }
        return builder.build();
    }

    private String[] loadWords(final DocRef docRef) {
        final String[] words = wordListProvider.getWords(docRef);
        if (words == null) {
            throw new SearchException("Dictionary \"" + docRef + "\" not found");
        }

        return words;
    }

    private Occur getOccur(final ExpressionOperator operator) {
        return switch (operator.op()) {
            case OR -> Occur.SHOULD;
            case NOT -> Occur.MUST_NOT;
            default -> Occur.MUST;
        };
    }

    private Query getSubQuery(final IndexField field,
                              final String value,
                              final Set<String> terms) {

        // Store terms for hit highlighting.
        String highlight = value;
        highlight = NON_WORD.matcher(highlight).replaceAll(" ");
        highlight = highlight.trim();
        highlight = MULTIPLE_SPACE.matcher(highlight).replaceAll(" ");
        final String[] highlights = highlight.split(" ");
        Collections.addAll(terms, highlights);

        // If we have omitted term frequencies and positions for this field then
        // we can't expect to do a sentence match. In this case we need to
        // modify the query so that each word becomes a new term in a boolean
        // query.
        String val = value.trim();
        Query query = null;
        if (!AnalyzerType.KEYWORD.equals(field.getAnalyzerType())) {
            // If the field has been analysed then we need to analyse the search
            // query to create matching terms.
            final Analyzer analyzer = AnalyzerFactory.create(field.getAnalyzerType(),
                    field.isCaseSensitive());

            if (!field.isTermPositions()) {
                val = NON_WORD_OR_WILDCARD.matcher(val).replaceAll(" ");
                val = val.trim();
                val = MULTIPLE_SPACE.matcher(val).replaceAll(" +");
                val = MULTIPLE_WILDCARD.matcher(val).replaceAll("+");
            }

            if (!val.isEmpty()) {
                final StandardQueryParser queryParser = new StandardQueryParser(analyzer);
                queryParser.setAllowLeadingWildcard(true);

                try {
                    query = queryParser.parse(val, field.getFldName());
                } catch (final QueryNodeException e) {
                    throw new SearchException("Unable to parse query term '" + val + "'", e);
                }
            }

        } else {
            if (!val.isEmpty()) {
                // As this is just indexed as a keyword we only want to search
                // for the term.
                if (!field.isCaseSensitive()) {
                    val = val.toLowerCase();
                }

                final Term term = new Term(field.getFldName(), val);
                final boolean termContainsWildcard = (val.indexOf('*') != -1) || (val.indexOf('?') != -1);
                if (termContainsWildcard) {
                    query = new WildcardQuery(new Term(field.getFldName(), val));
                } else {
                    query = new TermQuery(term);
                }
            }
        }

        return query;
    }

    // Has of an analysed field: each word that the field's analyser makes of the text between phrases, and each
    // phrase, which a row must all have. A phrase is its words at their positions, or each of them if the field has
    // no positions of words, when Stroom checks it. A word that the analyser drops is left out, but a pattern of which
    // it keeps none is refused, as it would find every row or none.
    private Query getHasQuery(final IndexField field, final ExpressionTerm term, final Set<String> terms) {
        final String fieldName = field.getFldName();
        if (term.getOptions() != null && !term.getOptions().isEmpty()) {
            throw new SearchException("Field \"" + fieldName + "\" has no options of has, which only fields of "
                                      + "Elasticsearch have");
        }
        final HasPattern pattern;
        try {
            pattern = HasPattern.of(term.getValue());
        } catch (final IllegalArgumentException e) {
            throw new SearchException("Field \"" + fieldName + "\": " + e.getMessage(), e);
        }
        final Builder builder = new Builder();
        int clauses = 0;
        try (final Analyzer analyzer = AnalyzerFactory.create(field.getAnalyzerType(), field.isCaseSensitive())) {
            for (final Part part : pattern.getParts()) {
                final List<AnalysedWord> words = analyse(analyzer, fieldName, part.text());
                words.forEach(word -> terms.add(word.text()));
                if (part.phrase() && words.size() > 1 && field.isTermPositions()) {
                    final PhraseQuery.Builder phrase = new PhraseQuery.Builder();
                    words.forEach(word -> phrase.add(new Term(fieldName, word.text()), word.position()));
                    builder.add(phrase.build(), Occur.MUST);
                    clauses++;
                } else {
                    for (final AnalysedWord word : words) {
                        builder.add(new TermQuery(new Term(fieldName, word.text())), Occur.MUST);
                        clauses++;
                    }
                }
            }
        }
        if (clauses == 0) {
            throw new SearchException("The analyser of field \"" + fieldName + "\" keeps no word of the pattern '"
                                      + pattern + "' of has, so it can't be searched");
        }
        return builder.build();
    }

    /// Gives the test of a value's text that a term of `has` of an analysed field is, by the words that the field's
    /// analyser makes of the value, as the index finds them: each word of the pattern, and each phrase at the
    /// positions of its words, with `has_cs` matching case as has's own words do too, so that Stroom's check of it
    /// finds what the index does.
    ///
    /// @param term  The term of `has` or `has_cs`.
    /// @param field The analysed field.
    /// @return The test.
    /// @throws SearchException If the pattern isn't one, or the analyser keeps none of its words.
    static Predicate<String> hasTest(final ExpressionTerm term, final IndexField field) {
        final String fieldName = field.getFldName();
        final HasPattern pattern;
        try {
            pattern = HasPattern.of(term.getValue());
        } catch (final IllegalArgumentException e) {
            throw new SearchException("Field \"" + fieldName + "\": " + e.getMessage(), e);
        }
        // An analyser is shared by every test of its kind, for the life of the node, as each holds what it makes for
        // each thread that uses it until it is closed.
        final Analyzer analyzer = HAS_ANALYSERS.computeIfAbsent(
                field.getAnalyzerType() + ":" + field.isCaseSensitive(),
                key -> AnalyzerFactory.create(field.getAnalyzerType(), field.isCaseSensitive()));
        // Each phrase is its words, and each word between phrases a phrase of one.
        final List<List<AnalysedWord>> phrases = new ArrayList<>();
        for (final Part part : pattern.getParts()) {
            final List<AnalysedWord> words = analyse(analyzer, fieldName, part.text());
            if (part.phrase() && !words.isEmpty()) {
                phrases.add(words);
            } else {
                words.forEach(word -> phrases.add(List.of(word)));
            }
        }
        if (phrases.isEmpty()) {
            throw new SearchException("The analyser of field \"" + fieldName + "\" keeps no word of the pattern '"
                                      + pattern + "' of has, so it can't be searched");
        }
        final Predicate<String> caseSensitive = Condition.HAS_CASE_SENSITIVE.equals(term.getCondition())
                ? pattern.test(false)
                : value -> true;
        return value -> {
            final Map<String, Set<Integer>> positions = new HashMap<>();
            for (final AnalysedWord word : analyse(analyzer, fieldName, value)) {
                positions.computeIfAbsent(word.text(), k -> new HashSet<>()).add(word.position());
            }
            return phrases.stream().allMatch(phrase -> hasPhrase(positions, phrase)) && caseSensitive.test(value);
        };
    }

    // Whether the words of a value have a phrase, each word at its place after the first.
    private static boolean hasPhrase(final Map<String, Set<Integer>> positions, final List<AnalysedWord> phrase) {
        final AnalysedWord first = phrase.getFirst();
        for (final int start : positions.getOrDefault(first.text(), Set.of())) {
            final boolean all = phrase.stream().allMatch(word -> positions.getOrDefault(word.text(), Set.of())
                    .contains(start + word.position() - first.position()));
            if (all) {
                return true;
            }
        }
        return false;
    }

    // The words that an analyser makes of text, with their positions, which a word that it drops leaves a gap in.
    private static List<AnalysedWord> analyse(final Analyzer analyzer, final String fieldName, final String text) {
        final List<AnalysedWord> words = new ArrayList<>();
        try (final TokenStream tokenStream = analyzer.tokenStream(fieldName, text)) {
            final CharTermAttribute termAttribute = tokenStream.addAttribute(CharTermAttribute.class);
            final PositionIncrementAttribute incrementAttribute =
                    tokenStream.addAttribute(PositionIncrementAttribute.class);
            tokenStream.reset();
            int position = -1;
            while (tokenStream.incrementToken()) {
                position += incrementAttribute.getPositionIncrement();
                words.add(new AnalysedWord(termAttribute.toString(), position));
            }
            tokenStream.end();
        } catch (final IOException e) {
            throw new SearchException("Unable to analyse '" + text + "' for field \"" + fieldName + "\"", e);
        }
        return words;
    }

    private boolean hasChildren(final ExpressionOperator operator) {
        if (operator != null && operator.enabled() && operator.getChildren() != null) {
            for (final ExpressionItem child : operator.getChildren()) {
                if (child.enabled()) {
                    if (child instanceof final ExpressionOperator childOperator) {
                        if (hasChildren(childOperator)) {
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

    private long getDate(final String fieldName, final String value) {
        try {
            return DateExpressionParser.getMs(fieldName, value, dateTimeSettings);
        } catch (final RuntimeException e) {
            throw new SearchException(e.getMessage(), e);
        }
    }

    private long[] getDates(final String fieldName, final String value) {
        final String[] values = DateExpressionParser.splitValues(value);
        final long[] dates = new long[values.length];
        for (int i = 0; i < values.length; i++) {
            dates[i] = getDate(fieldName, values[i].trim());
        }

        return dates;
    }

    private int getInt(final String fieldName, final String value) {
        try {
            return Integer.parseInt(value);
        } catch (final NumberFormatException e) {
            throw new SearchException(
                    "Expected a numeric value for field \"" + fieldName + "\" but was given string \"" + value + "\"");
        }
    }

    private int[] getInts(final String fieldName, final String value) {
        final String[] values = value.split(DELIMITER);
        final int[] numbers = new int[values.length];
        for (int i = 0; i < values.length; i++) {
            numbers[i] = getInt(fieldName, values[i].trim());
        }

        return numbers;
    }

    private long getLong(final String fieldName, final String value) {
        try {
            return Long.parseLong(value);
        } catch (final NumberFormatException e) {
            throw new SearchException(
                    "Expected a numeric value for field \"" + fieldName + "\" but was given string \"" + value + "\"");
        }
    }

    private long[] getLongs(final String fieldName, final String value) {
        final String[] values = value.split(DELIMITER);
        final long[] numbers = new long[values.length];
        for (int i = 0; i < values.length; i++) {
            numbers[i] = getLong(fieldName, values[i].trim());
        }

        return numbers;
    }

    private float getFloat(final String fieldName, final String value) {
        try {
            return Float.parseFloat(value);
        } catch (final NumberFormatException e) {
            throw new SearchException(
                    "Expected a numeric value for field \"" + fieldName + "\" but was given string \"" + value + "\"");
        }
    }

    private float[] getFloats(final String fieldName, final String value) {
        final String[] values = value.split(DELIMITER);
        final float[] numbers = new float[values.length];
        for (int i = 0; i < values.length; i++) {
            numbers[i] = getFloat(fieldName, values[i].trim());
        }

        return numbers;
    }

    private double getDouble(final String fieldName, final String value) {
        try {
            return Double.parseDouble(value);
        } catch (final NumberFormatException e) {
            throw new SearchException(
                    "Expected a numeric value for field \"" + fieldName + "\" but was given string \"" + value + "\"");
        }
    }

    private double[] getDoubles(final String fieldName, final String value) {
        final String[] values = value.split(DELIMITER);
        final double[] numbers = new double[values.length];
        for (int i = 0; i < values.length; i++) {
            numbers[i] = getDouble(fieldName, values[i].trim());
        }

        return numbers;
    }

    public static class SearchExpressionQuery {

        private final Query query;
        private final Set<String> terms;

        SearchExpressionQuery(final Query query, final Set<String> terms) {
            this.query = query;
            this.terms = terms;
        }

        public Query getQuery() {
            return query;
        }

        Set<String> getTerms() {
            return terms;
        }

        @Override
        public String toString() {
            return query.toString();
        }
    }


    // --------------------------------------------------------------------------------


    // A word that an analyser made, and its position.
    private record AnalysedWord(String text, int position) {

    }
}
