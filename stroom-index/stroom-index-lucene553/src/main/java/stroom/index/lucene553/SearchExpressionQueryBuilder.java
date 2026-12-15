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

package stroom.index.lucene553;

import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.index.lucene553.analyser.AnalyzerFactory;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.TypedFieldKeys;
import stroom.query.common.v2.TypedFieldKeys.KeyRange;
import stroom.query.common.v2.TypedFieldKeys.TermKeys;
import stroom.query.common.v2.TypedTerms;
import stroom.query.language.functions.HasPattern;
import stroom.query.language.functions.HasPattern.Part;
import stroom.query.language.token.InTermsUtil;
import stroom.search.impl.SearchException;
import stroom.util.shared.NullSafe;

import org.apache.lucene553.analysis.Analyzer;
import org.apache.lucene553.analysis.TokenStream;
import org.apache.lucene553.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene553.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene553.index.Term;
import org.apache.lucene553.queryparser.flexible.core.QueryNodeException;
import org.apache.lucene553.queryparser.flexible.standard.StandardQueryParser;
import org.apache.lucene553.search.BooleanClause;
import org.apache.lucene553.search.BooleanClause.Occur;
import org.apache.lucene553.search.BooleanQuery;
import org.apache.lucene553.search.BooleanQuery.Builder;
import org.apache.lucene553.search.MatchAllDocsQuery;
import org.apache.lucene553.search.MatchNoDocsQuery;
import org.apache.lucene553.search.NumericRangeQuery;
import org.apache.lucene553.search.PhraseQuery;
import org.apache.lucene553.search.Query;
import org.apache.lucene553.search.TermQuery;
import org.apache.lucene553.search.TermRangeQuery;
import org.apache.lucene553.search.WildcardQuery;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
    private static final Pattern NON_WORD_OR_WILDCARD = Pattern.compile("[^a-zA-Z0-9+*?]");
    private static final Pattern NON_WORD = Pattern.compile("[^a-zA-Z0-9]");
    private static final Pattern MULTIPLE_WILDCARD = Pattern.compile("[+]+");
    private static final Pattern MULTIPLE_SPACE = Pattern.compile("[ ]+");
    private final DocRef indexDocRef;
    private final IndexFieldCache indexFieldCache;
    private final WordListProvider wordListProvider;
    private final int maxBooleanClauseCount;
    private final DateTimeSettings dateTimeSettings;

    SearchExpressionQueryBuilder(final DocRef indexDocRef,
                                 final IndexFieldCache indexFieldCache,
                                 final WordListProvider wordListProvider,
                                 final int maxBooleanClauseCount,
                                 final DateTimeSettings dateTimeSettings) {
        this.indexDocRef = indexDocRef;
        this.indexFieldCache = indexFieldCache;
        this.wordListProvider = wordListProvider;
        this.maxBooleanClauseCount = maxBooleanClauseCount;
        this.dateTimeSettings = dateTimeSettings;
    }

    public SearchExpressionQuery buildQuery(final ExpressionOperator expression) {
        Set<String> terms = Collections.emptySet();
        Query query = null;
        if (expression != null) {
            BooleanQuery.setMaxClauseCount(maxBooleanClauseCount);

            // Build a query.
            terms = new HashSet<>();
            // The parts that the index can't search are left to Stroom's check, and found for every row here.
            final Optional<ExpressionOperator> searched = plan().searched(expression);
            if (searched.isPresent()) {
                query = getQuery(searched.get(), terms);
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
                SearchExpressionQueryBuilder::hasTest);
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

    // What a query that is only a negation negates, every row less the rows of one or more queries, as the not of a
    // single child or the negation of a term are, or null if it is anything else. The negation of several queries is
    // the rows of none of them, so what it negates is the rows of any of them.
    private static Query negatedOf(final Query query) {
        if (!(query instanceof final BooleanQuery booleanQuery)) {
            return null;
        }
        final List<Query> negated = new ArrayList<>();
        for (final BooleanClause clause : booleanQuery.clauses()) {
            if (Occur.MUST_NOT.equals(clause.getOccur())) {
                negated.add(clause.getQuery());
            } else if (!(clause.getQuery() instanceof MatchAllDocsQuery)) {
                return null;
            }
        }
        if (negated.isEmpty()) {
            return null;
        } else if (negated.size() == 1) {
            return negated.getFirst();
        }
        final Builder builder = new Builder();
        negated.forEach(q -> builder.add(q, Occur.SHOULD));
        return builder.build();
    }

    // A query of only negated clauses finds nothing in Lucene, so is given every row to take them from.
    private static Query withPositiveClause(final BooleanQuery query) {
        for (final BooleanClause clause : query.clauses()) {
            if (!Occur.MUST_NOT.equals(clause.getOccur())) {
                return query;
            }
        }
        final Builder builder = new Builder();
        builder.add(new MatchAllDocsQuery(), Occur.MUST);
        for (final BooleanClause clause : query.clauses()) {
            builder.add(clause);
        }
        return builder.build();
    }

    private boolean hasInclusiveClauses(final Query query) {
        if (query instanceof final BooleanQuery booleanQuery) {
            for (final BooleanClause booleanClause : booleanQuery.clauses()) {
                if (!Occur.MUST_NOT.equals(booleanClause.getOccur())) {
                    return true;
                }
                final Query subQuery = booleanClause.getQuery();
                if (hasInclusiveClauses(subQuery)) {
                    return true;
                }
            }
        }
        return false;
    }

    private Query getQuery(final ExpressionItem item,
                           final Set<String> terms) {
        if (item.enabled()) {
            if (item instanceof final ExpressionTerm term) {
                // Create queries for single terms.
                return getTermQuery(term, terms);

            } else if (item instanceof final ExpressionCondition condition) {
                throw new SearchException(condition.notSearchableMessage());

            } else if (item instanceof final ExpressionOperator operator) {
                // Create queries for expression tree nodes.
                if (hasChildren(operator)) {
                    final List<Query> innerChildQueries = new ArrayList<>();
                    for (final ExpressionItem childItem : operator.getChildren()) {
                        final Query childQuery = getQuery(childItem, terms);
                        if (childQuery != null) {
                            innerChildQueries.add(childQuery);
                        }
                    }

                    if (!innerChildQueries.isEmpty()) {
                        final Occur occur = getOccur(operator);

                        if (innerChildQueries.size() == 1) {
                            final Query child = innerChildQueries.getFirst();

                            // Add negation to single items if required.
                            if (Occur.MUST_NOT.equals(occur)) {
                                final Builder builder = new Builder();
                                builder.add(child, occur);
                                return withPositiveClause(builder.build());
                            }

                            return child;

                        } else {
                            final Builder builder = new Builder();
                            for (final Query child : innerChildQueries) {
                                if (Occur.MUST.equals(occur)) {
                                    // If this is an AND then we can collapse
                                    // down non OR child queries.
                                    if (child instanceof final BooleanQuery innerBoolean) {
                                        final Builder orTermsBuilder = new Builder();
                                        for (final BooleanClause clause : innerBoolean.clauses()) {
                                            if (Occur.MUST_NOT.equals(clause.getOccur())) {
                                                builder.add(clause.getQuery(), Occur.MUST_NOT);
                                            } else if (Occur.MUST.equals(clause.getOccur())) {
                                                builder.add(clause.getQuery(), Occur.MUST);
                                            } else {
                                                orTermsBuilder.add(clause);
                                            }
                                        }

                                        final BooleanQuery orTerms = orTermsBuilder.build();
                                        if (!orTerms.clauses().isEmpty()) {
                                            if (orTerms.clauses().size() == 1) {
                                                // Collapse single term.
                                                builder.add(orTerms.clauses().getFirst().getQuery(), occur);
                                            } else {
                                                builder.add(orTerms, occur);
                                            }
                                        }

                                    } else {
                                        builder.add(child, occur);
                                    }
                                } else if (Occur.MUST_NOT.equals(occur)) {
                                    // Not of several children is none of them. A child that is only a
                                    // negation is unwrapped, as not of not X is X, and any other is negated whole.
                                    final Query negated = negatedOf(child);
                                    if (negated != null) {
                                        builder.add(negated, Occur.MUST);
                                    } else {
                                        builder.add(child, occur);
                                    }
                                } else {
                                    builder.add(child, occur);
                                }
                            }
                            return withPositiveClause(builder.build());
                        }
                    }
                }
            }
        }

        return null;
    }

    private Query getTermQuery(final ExpressionTerm term,
                               final Set<String> terms) {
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
                    return NumericRangeQuery.newIntRange(fieldName, num1, num1, true, true);
                }
                case NOT_EQUALS -> {
                    final int num1 = getInt(fieldName, value);
                    return negate(NumericRangeQuery.newIntRange(fieldName, num1, num1, true, true));
                }
                case CONTAINS -> {
                    return getContains(fieldName, value, indexField, terms);
                }
                case GREATER_THAN -> {
                    return NumericRangeQuery.newIntRange(fieldName, getInt(fieldName, value), Integer.MAX_VALUE, false,
                            true);
                }
                case GREATER_THAN_OR_EQUAL_TO -> {
                    return NumericRangeQuery.newIntRange(fieldName, getInt(fieldName, value), Integer.MAX_VALUE, true,
                            true);
                }
                case LESS_THAN -> {
                    return NumericRangeQuery.newIntRange(fieldName, Integer.MIN_VALUE, getInt(fieldName, value), true,
                            false);
                }
                case LESS_THAN_OR_EQUAL_TO -> {
                    return NumericRangeQuery.newIntRange(fieldName, Integer.MIN_VALUE, getInt(fieldName, value), true,
                            true);
                }
                case BETWEEN -> {
                    final int[] between = getInts(fieldName, value);
                    if (between.length != 2) {
                        throw new SearchException("2 numbers needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new SearchException("From number must lower than to number");
                    }
                    return NumericRangeQuery.newIntRange(fieldName, between[0], between[1], true, true);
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
                    final Long num1 = getLong(fieldName, value);
                    return NumericRangeQuery.newLongRange(fieldName, num1, num1, true, true);
                }
                case NOT_EQUALS -> {
                    final Long num1 = getLong(fieldName, value);
                    return negate(NumericRangeQuery.newLongRange(fieldName, num1, num1, true, true));
                }
                case CONTAINS -> {
                    return getContains(fieldName, value, indexField, terms);
                }
                case GREATER_THAN -> {
                    return NumericRangeQuery.newLongRange(fieldName, getLong(fieldName, value), Long.MAX_VALUE, false,
                            true);
                }
                case GREATER_THAN_OR_EQUAL_TO -> {
                    return NumericRangeQuery.newLongRange(fieldName, getLong(fieldName, value), Long.MAX_VALUE, true,
                            true);
                }
                case LESS_THAN -> {
                    return NumericRangeQuery.newLongRange(fieldName, Long.MIN_VALUE, getLong(fieldName, value), true,
                            false);
                }
                case LESS_THAN_OR_EQUAL_TO -> {
                    return NumericRangeQuery.newLongRange(fieldName, Long.MIN_VALUE, getLong(fieldName, value), true,
                            true);
                }
                case BETWEEN -> {
                    final long[] between = getLongs(fieldName, value);
                    if (between.length != 2) {
                        throw new SearchException("2 numbers needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new SearchException("From number must lower than to number");
                    }
                    return NumericRangeQuery.newLongRange(fieldName, between[0], between[1], true, true);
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
                    final Float num1 = getFloat(fieldName, value);
                    return NumericRangeQuery.newFloatRange(fieldName, num1, num1, true, true);
                }
                case NOT_EQUALS -> {
                    final Float num1 = getFloat(fieldName, value);
                    return negate(NumericRangeQuery.newFloatRange(fieldName, num1, num1, true, true));
                }
                case CONTAINS -> {
                    return getContains(fieldName, value, indexField, terms);
                }
                case GREATER_THAN -> {
                    return NumericRangeQuery.newFloatRange(fieldName,
                            getFloat(fieldName, value),
                            null,
                            false,
                            true);
                }
                case GREATER_THAN_OR_EQUAL_TO -> {
                    return NumericRangeQuery.newFloatRange(fieldName, getFloat(fieldName, value), null, true,
                            true);
                }
                case LESS_THAN -> {
                    return NumericRangeQuery.newFloatRange(fieldName, null, getFloat(fieldName, value), true,
                            false);
                }
                case LESS_THAN_OR_EQUAL_TO -> {
                    return NumericRangeQuery.newFloatRange(fieldName, null, getFloat(fieldName, value), true,
                            true);
                }
                case BETWEEN -> {
                    final float[] between = getFloats(fieldName, value);
                    if (between.length != 2) {
                        throw new SearchException("2 numbers needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new SearchException("From number must lower than to number");
                    }
                    return NumericRangeQuery.newFloatRange(fieldName, between[0], between[1], true, true);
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
                    final Double num1 = getDouble(fieldName, value);
                    return NumericRangeQuery.newDoubleRange(fieldName, num1, num1, true, true);
                }
                case NOT_EQUALS -> {
                    final Double num1 = getDouble(fieldName, value);
                    return negate(NumericRangeQuery.newDoubleRange(fieldName, num1, num1, true, true));
                }
                case CONTAINS -> {
                    return getContains(fieldName, value, indexField, terms);
                }
                case GREATER_THAN -> {
                    return NumericRangeQuery.newDoubleRange(fieldName,
                            getDouble(fieldName, value),
                            null,
                            false,
                            true);
                }
                case GREATER_THAN_OR_EQUAL_TO -> {
                    return NumericRangeQuery.newDoubleRange(fieldName,
                            getDouble(fieldName, value),
                            null,
                            true,
                            true);
                }
                case LESS_THAN -> {
                    return NumericRangeQuery.newDoubleRange(fieldName,
                            null,
                            getDouble(fieldName, value),
                            true,
                            false);
                }
                case LESS_THAN_OR_EQUAL_TO -> {
                    return NumericRangeQuery.newDoubleRange(fieldName,
                            null,
                            getDouble(fieldName, value),
                            true,
                            true);
                }
                case BETWEEN -> {
                    final double[] between = getDoubles(fieldName, value);
                    if (between.length != 2) {
                        throw new SearchException("2 numbers needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new SearchException("From number must lower than to number");
                    }
                    return NumericRangeQuery.newDoubleRange(fieldName, between[0], between[1], true, true);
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
                    final Long date1 = DateExpressionParser.getMs(fieldName, value, dateTimeSettings);
                    return NumericRangeQuery.newLongRange(fieldName, date1, date1, true, true);
                }
                case NOT_EQUALS -> {
                    final Long date1 = DateExpressionParser.getMs(fieldName, value, dateTimeSettings);
                    return negate(NumericRangeQuery.newLongRange(fieldName, date1, date1, true, true));
                }
                case CONTAINS -> {
                    return getContains(fieldName, value, indexField, terms);
                }
                case GREATER_THAN -> {
                    return NumericRangeQuery.newLongRange(fieldName,
                            8,
                            DateExpressionParser.getMs(fieldName, value, dateTimeSettings),
                            Long.MAX_VALUE,
                            false,
                            true);
                }
                case GREATER_THAN_OR_EQUAL_TO -> {
                    return NumericRangeQuery.newLongRange(fieldName,
                            8,
                            DateExpressionParser.getMs(fieldName, value, dateTimeSettings),
                            Long.MAX_VALUE,
                            true,
                            true);
                }
                case LESS_THAN -> {
                    return NumericRangeQuery.newLongRange(fieldName,
                            8,
                            Long.MIN_VALUE,
                            DateExpressionParser.getMs(fieldName, value, dateTimeSettings),
                            true,
                            false);
                }
                case LESS_THAN_OR_EQUAL_TO -> {
                    return NumericRangeQuery.newLongRange(fieldName,
                            8,
                            Long.MIN_VALUE,
                            DateExpressionParser.getMs(fieldName, value, dateTimeSettings),
                            true,
                            true);
                }
                case BETWEEN -> {
                    final long[] between = getDates(fieldName, value);
                    if (between.length != 2) {
                        throw new SearchException("2 dates needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new SearchException("From date must occur before to date");
                    }
                    return NumericRangeQuery.newLongRange(fieldName, 8, between[0], between[1], true, true);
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
                    final Long num1 = getLong(fieldName, value);
                    return NumericRangeQuery.newLongRange(fieldName, num1, num1, true, true);
                }
                case NOT_EQUALS -> {
                    final Long num1 = getLong(fieldName, value);
                    return negate(NumericRangeQuery.newLongRange(fieldName, num1, num1, true, true));
                }
                case CONTAINS -> {
                    return getContains(fieldName, value, indexField, terms);
                }
                case GREATER_THAN -> {
                    return NumericRangeQuery.newLongRange(fieldName, getLong(fieldName, value), Long.MAX_VALUE, false,
                            true);
                }
                case GREATER_THAN_OR_EQUAL_TO -> {
                    return NumericRangeQuery.newLongRange(fieldName, getLong(fieldName, value), Long.MAX_VALUE, true,
                            true);
                }
                case LESS_THAN -> {
                    return NumericRangeQuery.newLongRange(fieldName, Long.MIN_VALUE, getLong(fieldName, value), true,
                            false);
                }
                case LESS_THAN_OR_EQUAL_TO -> {
                    return NumericRangeQuery.newLongRange(fieldName, Long.MIN_VALUE, getLong(fieldName, value), true,
                            true);
                }
                case BETWEEN -> {
                    final long[] between = getLongs(fieldName, value);
                    if (between.length != 2) {
                        throw new SearchException("2 numbers needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new SearchException("From number must lower than to number");
                    }
                    return NumericRangeQuery.newLongRange(fieldName, between[0], between[1], true, true);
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
                case DURATION -> toQuery(TypedFieldKeys.termKeys(TypedFieldKeys.DURATION, condition, values),
                        range -> NumericRangeQuery.newLongRange(fieldName, range.lower(), range.upper(), true, true));
                case DAY -> toQuery(TypedFieldKeys.dayRanges(TypedFieldKeys.termKeys(
                                TypedFieldKeys.days(text -> DateExpressionParser.getMs(
                                        fieldName, text, dateTimeSettings)), condition, values)),
                        range -> NumericRangeQuery.newIntRange(fieldName, range.lower(), range.upper(), true, true));
                case DECIMAL -> toQuery(TypedFieldKeys.termKeys(TypedFieldKeys.DECIMAL, condition, values),
                        range -> NumericRangeQuery.newDoubleRange(fieldName, range.lower(), range.upper(), true,
                                true));
                // An address is one term of hexadecimal digits, which sort as the addresses do.
                case IPV4_ADDRESS -> toQuery(TypedFieldKeys.termKeys(TypedFieldKeys.IP_ADDRESS, condition, values),
                        range -> TermRangeQuery.newStringRange(fieldName,
                                NullSafe.get(range.lower(), TypedFieldKeys::toHex),
                                NullSafe.get(range.upper(), TypedFieldKeys::toHex),
                                true,
                                true));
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
                return NumericRangeQuery.newIntRange(fieldName, num, num, true, true);
            } else {
                final Builder builder = new Builder();
                for (final int num : in) {
                    final Query q = NumericRangeQuery.newIntRange(fieldName, num, num, true, true);
                    builder.add(q, Occur.SHOULD);
                }
                return builder.build();
            }
        }

        return null;
    }

    private Query getLongIn(final String fieldName, final String value) {
        final long[] in = getLongs(fieldName, value);
        if (in.length > 0) {
            if (in.length == 1) {
                final long num = in[0];
                return NumericRangeQuery.newLongRange(fieldName, num, num, true, true);
            } else {
                final Builder builder = new Builder();
                for (final long num : in) {
                    final Query q = NumericRangeQuery.newLongRange(fieldName, num, num, true, true);
                    builder.add(q, Occur.SHOULD);
                }
                return builder.build();
            }
        }

        return null;
    }

    private Query getFloatIn(final String fieldName, final String value) {
        final float[] in = getFloats(fieldName, value);
        if (in.length > 0) {
            if (in.length == 1) {
                final float num = in[0];
                return NumericRangeQuery.newFloatRange(fieldName, num, num, true, true);
            } else {
                final Builder builder = new Builder();
                for (final float num : in) {
                    final Query q = NumericRangeQuery.newFloatRange(fieldName, num, num, true, true);
                    builder.add(q, Occur.SHOULD);
                }
                return builder.build();
            }
        }

        return null;
    }

    private Query getDoubleIn(final String fieldName, final String value) {
        final double[] in = getDoubles(fieldName, value);
        if (in.length > 0) {
            if (in.length == 1) {
                final double num = in[0];
                return NumericRangeQuery.newDoubleRange(fieldName, num, num, true, true);
            } else {
                final Builder builder = new Builder();
                for (final double num : in) {
                    final Query q = NumericRangeQuery.newDoubleRange(fieldName, num, num, true, true);
                    builder.add(q, Occur.SHOULD);
                }
                return builder.build();
            }
        }

        return null;
    }

    private Query getDateIn(final String fieldName, final String value) {
        final long[] in = getDates(fieldName, value);
        if (in.length > 0) {
            if (in.length == 1) {
                final long date = in[0];
                return NumericRangeQuery.newLongRange(fieldName, date, date, true, true);
            } else {
                final Builder builder = new Builder();
                for (final long date : in) {
                    final Query q = NumericRangeQuery.newLongRange(fieldName, date, date, true, true);
                    builder.add(q, Occur.SHOULD);
                }
                return builder.build();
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
                builder.add(bc.getQuery(), occur);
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
                queryParser.setLowercaseExpandedTerms(!field.isCaseSensitive());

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

    private long[] getDates(final String fieldName, final String value) {
        final String[] values = DateExpressionParser.splitValues(value);
        final long[] dates = new long[values.length];
        for (int i = 0; i < values.length; i++) {
            dates[i] = DateExpressionParser.getMs(fieldName, values[i].trim(), dateTimeSettings);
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
