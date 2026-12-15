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

package stroom.search.solr.search;

import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.StroomQLLiterals;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.TypedTerms;
import stroom.query.language.functions.HasPattern;
import stroom.query.language.functions.HasPattern.Part;
import stroom.query.language.token.InTermsUtil;
import stroom.search.solr.SolrFieldStorage;
import stroom.search.solr.shared.SolrIndexField;

import org.apache.lucene553.index.Term;
import org.apache.lucene553.search.BooleanClause;
import org.apache.lucene553.search.BooleanClause.Occur;
import org.apache.lucene553.search.BooleanQuery;
import org.apache.lucene553.search.BooleanQuery.Builder;
import org.apache.lucene553.search.MatchAllDocsQuery;
import org.apache.lucene553.search.NumericRangeQuery;
import org.apache.lucene553.search.Query;
import org.apache.lucene553.search.TermQuery;
import org.apache.lucene553.search.TermRangeQuery;
import org.apache.lucene553.search.WildcardQuery;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/// Converts an expression to a Lucene query, whose text is the query sent to Solr. Only the text of the query is
/// used, so the text of each term is escaped as Solr's query parser reads it.
public class SearchExpressionQueryBuilder {

    private static final String DELIMITER = ",";
    private static final Pattern NON_WORD = Pattern.compile("[^a-zA-Z0-9]");
    private static final Pattern MULTIPLE_SPACE = Pattern.compile("[ ]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    // The characters that Solr's standard query parser reads as syntax, other than the wildcards and whitespace.
    private static final String SYNTAX = "\\+-!():^[]\"{}~|&;/";
    // The words that Solr's standard query parser reads as operators.
    private static final Set<String> OPERATORS = Set.of("AND", "OR", "NOT");

    private final DocRef indexDocRef;
    private final IndexFieldCache indexFieldCache;
    private final WordListProvider wordListProvider;
    private final int maxBooleanClauseCount;
    private final DateTimeSettings dateTimeSettings;
    private IndexSearchPlan plan;

    public SearchExpressionQueryBuilder(final DocRef indexDocRef,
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

            // Build a query of the parts that the index searches; those left to Stroom's check are found for every
            // row here.
            terms = new HashSet<>();
            final Optional<ExpressionOperator> searched = plan().searched(expression);
            if (searched.isPresent()) {
                query = getQuery(searched.get(), terms);
            }
        }

        // Ensure we at least match all.
        if (query == null) {
            query = new MatchAllDocsQuery();
        }
        return new SearchExpressionQuery(query, terms);
    }

    /// Gives the plan of what this index searches exactly, narrows, or leaves to Stroom's check.
    ///
    /// @return The plan.
    public IndexSearchPlan plan() {
        if (plan == null) {
            plan = IndexSearchPlan.create(
                    field -> indexFieldCache.get(indexDocRef, field),
                    (field, text) -> true,
                    this::ownKind);
        }
        return plan;
    }

    // What Solr does with a term that it searches its own way, or null for one it searches as Lucene does, as a
    // number. Is null is searched by whether the field has a value. A typed term on a field of Solr's `string` type
    // is searched for its exact values; one on any other text field finds the rows with its words, as Solr's analyser
    // reads them.
    private IndexSearchPlan.Kind ownKind(final ExpressionTerm term) {
        final String fieldName = term.getField() == null
                ? null
                : term.getField().trim();
        final IndexField indexField = fieldName == null || fieldName.isEmpty()
                ? null
                : indexFieldCache.get(indexDocRef, fieldName);
        if (!(indexField instanceof final SolrIndexField field)) {
            return null;
        }
        if (IndexSearchPlan.isNullTerm(term)) {
            // Solr finds the rows with a term of a field, which every value has only in an indexed field of whole
            // values. In another, is null finds at least the rows without a value, and is not null may miss a value
            // of which the analyser made no word, so is left to the check.
            if (field.isIndexed() && SolrFieldStorage.hasWholeValues(field)) {
                return IndexSearchPlan.Kind.EXACT;
            }
            return Condition.IS_NULL.equals(term.getCondition())
                    ? IndexSearchPlan.Kind.NARROWED
                    : IndexSearchPlan.Kind.CHECKED;
        }
        final FieldType type = field.getFldType();
        if (TypedTerms.isHas(term.getCondition())) {
            return hasKind(term, field);
        }
        if (!TypedTerms.isTyped(term) || (type != FieldType.TEXT && type != FieldType.KEYWORD)) {
            return null;
        }
        if (!StroomQLLiterals.values(term.getLiteral()).stream().allMatch(StroomQLLiterals::isText)) {
            // Text compared with another type is an error for each row, which Stroom reports.
            return IndexSearchPlan.Kind.CHECKED;
        }
        final Condition condition = term.getCondition();
        final boolean equality = Condition.EQUALS.equals(condition) || Condition.IN.equals(condition);
        if (SolrFieldStorage.isString(field)) {
            if (equality) {
                return IndexSearchPlan.Kind.EXACT;
            }
            // != finds the rows with no value too; the order of text isn't Solr's.
            return Condition.NOT_EQUALS.equals(condition)
                    ? IndexSearchPlan.Kind.NARROWED
                    : IndexSearchPlan.Kind.CHECKED;
        }
        // An analysed field finds the rows with the words of the text, if it has any.
        return equality && term.getValues().stream().allMatch(SearchExpressionQueryBuilder::hasLetterOrDigit)
                ? IndexSearchPlan.Kind.NARROWED
                : IndexSearchPlan.Kind.CHECKED;
    }

    // Has of an analysed text field is Solr's own search, by the words of its analyser, whose case is unknown, so
    // has_cs is narrowed, as is a phrase of a field without the positions of words. Of a string field, or of any
    // other, Stroom checks it.
    private static IndexSearchPlan.Kind hasKind(final ExpressionTerm term, final SolrIndexField field) {
        final FieldType type = field.getFldType();
        final boolean text = term.getLiteral() == null
                             || StroomQLLiterals.values(term.getLiteral()).stream().allMatch(StroomQLLiterals::isText);
        if (!text || (type != FieldType.TEXT && type != FieldType.KEYWORD) || SolrFieldStorage.isString(field)) {
            return IndexSearchPlan.Kind.CHECKED;
        }
        if (Condition.HAS_CASE_SENSITIVE.equals(term.getCondition())
            || (SolrFieldStorage.omitsPositions(field) && IndexSearchPlan.hasPhrase(term.getValue()))) {
            return IndexSearchPlan.Kind.NARROWED;
        }
        return IndexSearchPlan.Kind.EXACT;
    }

    private static boolean hasLetterOrDigit(final String text) {
        return text != null && text.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    // Each word of text, which Solr must find all of, as `(+a +b)`, with Solr's syntax escaped, an operator's word
    // as itself.
    private static String words(final String text) {
        final List<String> words = new ArrayList<>();
        for (final String word : WHITESPACE.split(text.trim())) {
            if (!word.isEmpty()) {
                words.add(required(word));
            }
        }
        return "(" + String.join(" ", words) + ")";
    }

    // A word that Solr must find, with its syntax escaped, an operator's word as itself.
    private static String required(final String word) {
        final String escaped = escape(word);
        return "+" + (OPERATORS.contains(escaped)
                ? "\\" + escaped
                : escaped);
    }

    // Has of an analysed field, as the plan only gives it one: each word of the text between phrases, as has splits
    // it, and each phrase, which Solr's analyser reads, and which a row must all have. A phrase is each of its words
    // if the field has no positions of words, when Stroom checks it.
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
        final boolean phrases = !SolrFieldStorage.omitsPositions(field);
        final List<String> clauses = new ArrayList<>();
        for (final Part part : pattern.getParts()) {
            final List<String> words = HasPattern.words(part.text(), false);
            terms.addAll(words);
            if (part.phrase() && phrases && !words.isEmpty()) {
                clauses.add("+" + phrase(part.text()));
            } else {
                words.forEach(word -> clauses.add(required(word)));
            }
        }
        return new TermQuery(new Term(fieldName, "(" + String.join(" ", clauses) + ")"));
    }

    // Escapes all of Solr's syntax in a word.
    private static String escape(final String word) {
        final StringBuilder sb = new StringBuilder(word.length() + 8);
        for (int i = 0; i < word.length(); i++) {
            final char c = word.charAt(i);
            if (SYNTAX.indexOf(c) >= 0 || c == '*' || c == '?') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    // Escapes the whitespace in the value of an untyped term, so that it is one value, as Solr would otherwise read
    // a later word as a search of the default field. Any other syntax of Solr in it is read as such, as it was.
    private static String escapeWhitespace(final String value) {
        final StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            if (Character.isWhitespace(c)) {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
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

    // A query of only negated clauses finds nothing inside another, so is given every row to take them from.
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
            // Ignore missing fields.
            return null;
        }
        final String fieldName = indexField.getFldName();

        // Is null finds the rows where the field has no value, as Solr holds no value of a null.
        if (IndexSearchPlan.isNullTerm(term)) {
            final Query hasValue = TermRangeQuery.newStringRange(fieldName, null, null, true, true);
            return Condition.IS_NULL.equals(condition)
                    ? negate(hasValue)
                    : hasValue;
        }

        // The plan gives has to Solr only for an analysed field.
        if (TypedTerms.isHas(condition)) {
            return getHasQuery(indexField, term, terms);
        }

        // A typed term on a text field: of Solr's string type, its exact values, and of another, the rows with its
        // words, which Stroom checks. The plan leaves its other conditions to the check.
        if (TypedTerms.isTyped(term)
            && (FieldType.TEXT.equals(indexField.getFldType()) || FieldType.KEYWORD.equals(indexField.getFldType()))
            && (Condition.EQUALS.equals(condition)
                || Condition.NOT_EQUALS.equals(condition)
                || Condition.IN.equals(condition))) {
            final boolean string = SolrFieldStorage.isString(indexField);
            final Builder builder = new Builder();
            final List<String> values = term.getValues();
            for (final String text : values) {
                addHighlights(text, terms);
                // A string field finds its exact value as a phrase, which is never read as an operator or empty. An
                // analysed field finds the rows with the words of the text, in order as a phrase, or each of them if
                // it has no positions of words for a phrase.
                builder.add(new TermQuery(new Term(fieldName, string || !SolrFieldStorage.omitsPositions(indexField)
                        ? phrase(text)
                        : words(text))), Occur.SHOULD);
            }
            final Query query = values.size() == 1
                    ? builder.build().clauses().getFirst().getQuery()
                    : builder.build();
            return Condition.NOT_EQUALS.equals(condition)
                    ? negate(query)
                    : query;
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

        // Create a query based on the field type and condition.
        if (indexField.getFldType().isNumeric()) {
            final boolean decimal = isDecimal(indexField);
            switch (condition) {
                case EQUALS -> {
                    return numberRange(fieldName, decimal, value, value, true, true);
                }
                case NOT_EQUALS -> {
                    return negate(numberRange(fieldName, decimal, value, value, true, true));
                }
                case CONTAINS -> {
                    return getContains(fieldName, value, indexField, terms);
                }
                case GREATER_THAN -> {
                    return numberRange(fieldName, decimal, value, null, false, true);
                }
                case GREATER_THAN_OR_EQUAL_TO -> {
                    return numberRange(fieldName, decimal, value, null, true, true);
                }
                case LESS_THAN -> {
                    return numberRange(fieldName, decimal, null, value, true, false);
                }
                case LESS_THAN_OR_EQUAL_TO -> {
                    return numberRange(fieldName, decimal, null, value, true, true);
                }
                case BETWEEN -> {
                    final String[] between = value.split(DELIMITER);
                    if (between.length != 2) {
                        throw new SearchException("2 numbers needed for between query");
                    }
                    final Number from = getNumber(fieldName, between[0].trim(), decimal);
                    final Number to = getNumber(fieldName, between[1].trim(), decimal);
                    // Longs are compared exactly, as two above 2^53 can be the same double.
                    if (decimal
                            ? from.doubleValue() >= to.doubleValue()
                            : from.longValue() >= to.longValue()) {
                        throw new SearchException("From number must lower than to number");
                    }
                    return numberRange(fieldName, decimal, between[0].trim(), between[1].trim(), true, true);
                }
                case IN -> {
                    return getNumericIn(fieldName, decimal, value);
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
                    final long date = DateExpressionParser.getMs(fieldName, value, dateTimeSettings);
                    return dateRange(indexField, date, date, true, true);
                }
                case NOT_EQUALS -> {
                    final long date = DateExpressionParser.getMs(fieldName, value, dateTimeSettings);
                    return negate(dateRange(indexField, date, date, true, true));
                }
                case CONTAINS -> {
                    return getContains(fieldName, value, indexField, terms);
                }
                case GREATER_THAN -> {
                    return dateRange(indexField,
                            DateExpressionParser.getMs(fieldName, value, dateTimeSettings), null, false, true);
                }
                case GREATER_THAN_OR_EQUAL_TO -> {
                    return dateRange(indexField,
                            DateExpressionParser.getMs(fieldName, value, dateTimeSettings), null, true, true);
                }
                case LESS_THAN -> {
                    return dateRange(indexField,
                            null, DateExpressionParser.getMs(fieldName, value, dateTimeSettings), true, false);
                }
                case LESS_THAN_OR_EQUAL_TO -> {
                    return dateRange(indexField,
                            null, DateExpressionParser.getMs(fieldName, value, dateTimeSettings), true, true);
                }
                case BETWEEN -> {
                    final long[] between = getDates(fieldName, value);
                    if (between.length != 2) {
                        throw new SearchException("2 dates needed for between query");
                    }
                    if (between[0] >= between[1]) {
                        throw new SearchException("From date must occur before to date");
                    }
                    return dateRange(indexField, between[0], between[1], true, true);
                }
                case IN -> {
                    return getDateIn(indexField, value);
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
                case CONTAINS -> getContains(fieldName, value, indexField, terms);
                case IN -> getIn(fieldName, value, indexField, terms);
                case IN_DICTIONARY -> getDictionary(fieldName, docRef, indexField, terms);
                case IS_DOC_REF -> getSubQuery(indexField, docRef.getUuid(), terms);
                default -> throw new SearchException("Unexpected condition '" + condition.getDisplayValue() + "' for "
                                                     + indexField.getFldType().getDisplayValue() + " field type");
            };
        }
    }

    // Whether a number field holds a fraction, as Solr's float and double types do.
    private static boolean isDecimal(final IndexField indexField) {
        return SolrFieldStorage.isDecimal(indexField);
    }

    // Text as a phrase of Solr's query syntax, in which only a quote and a backslash are syntax.
    private static String phrase(final String text) {
        final StringBuilder sb = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.append('"').toString();
    }

    // A range of numbers, either bound null for none, as Solr reads it: its text is `field:[from TO to]`.
    private Query numberRange(final String fieldName,
                              final boolean decimal,
                              final String from,
                              final String to,
                              final boolean includeFrom,
                              final boolean includeTo) {
        if (decimal) {
            return NumericRangeQuery.newDoubleRange(fieldName,
                    from == null
                            ? null
                            : getNumber(fieldName, from, true).doubleValue(),
                    to == null
                            ? null
                            : getNumber(fieldName, to, true).doubleValue(),
                    includeFrom,
                    includeTo);
        }
        return NumericRangeQuery.newLongRange(fieldName,
                from == null
                        ? null
                        : getNumber(fieldName, from, false).longValue(),
                to == null
                        ? null
                        : getNumber(fieldName, to, false).longValue(),
                includeFrom,
                includeTo);
    }

    // A range of datetimes, either bound null for none, written as Solr reads a date, `2024-01-01T00:00:00Z`, or as
    // milliseconds if Solr holds them as a number.
    private static Query dateRange(final IndexField indexField,
                                   final Long from,
                                   final Long to,
                                   final boolean includeFrom,
                                   final boolean includeTo) {
        if (!SolrFieldStorage.isSolrDate(indexField)) {
            return NumericRangeQuery.newLongRange(indexField.getFldName(), from, to, includeFrom, includeTo);
        }
        return TermRangeQuery.newStringRange(indexField.getFldName(),
                from == null
                        ? null
                        : Instant.ofEpochMilli(from).toString(),
                to == null
                        ? null
                        : Instant.ofEpochMilli(to).toString(),
                includeFrom,
                includeTo);
    }

    private Query negate(final Query query) {
        // To enable SQL style functionality we have to tell Lucene to match all except the specified term.
        return new BooleanQuery.Builder()
                .add(new MatchAllDocsQuery(), Occur.SHOULD)
                .add(query, Occur.MUST_NOT)
                .build();
    }

    private Query getNumericIn(final String fieldName, final boolean decimal, final String value) {
        final String[] in = value.split(DELIMITER);
        if (in.length == 1) {
            return numberRange(fieldName, decimal, in[0].trim(), in[0].trim(), true, true);
        }
        final Builder builder = new Builder();
        for (final String num : in) {
            builder.add(numberRange(fieldName, decimal, num.trim(), num.trim(), true, true), Occur.SHOULD);
        }
        return builder.build();
    }

    private Query getDateIn(final IndexField indexField, final String value) {
        final long[] in = getDates(indexField.getFldName(), value);
        if (in.length > 0) {
            if (in.length == 1) {
                return dateRange(indexField, in[0], in[0], true, true);
            } else {
                final Builder builder = new Builder();
                for (final long date : in) {
                    builder.add(dateRange(indexField, date, date, true, true), Occur.SHOULD);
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

    private Query getDictionary(final String fieldName, final DocRef docRef,
                                final IndexField indexField, final Set<String> terms) {
        final String[] wordArr = loadWords(docRef);
        final Builder builder = new Builder();
        for (final String val : wordArr) {
            Query query;

            if (indexField.getFldType().isNumeric()) {
                query = getNumericIn(fieldName, isDecimal(indexField), val);
            } else if (FieldType.DATE.equals(indexField.getFldType())) {
                query = getDateIn(indexField, val);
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
        addHighlights(value, terms);

        // If we have omitted term frequencies and positions for this field then
        // we can't expect to do a sentence match. In this case we need to
        // modify the query so that each word becomes a new term in a boolean
        // query.
        final String val = value.trim();
//        if (in || !AnalyzerType.KEYWORD.equals(field.getAnalyzerType())) {
//            // If the field has been analysed then we need to analyse the search
//            // query to create matching terms.
//            final Analyzer analyzer = AnalyzerFactory.create(field.getAnalyzerType(),
//                    field.isCaseSensitive());
//
//            if (!field.isTermPositions()) {
//                val = NON_WORD_OR_WILDCARD.matcher(val).replaceAll(" ");
//                val = val.trim();
//                val = MULTIPLE_SPACE.matcher(val).replaceAll(" +");
//                val = MULTIPLE_WILDCARD.matcher(val).replaceAll("+");
//            }
//
//            if (val.length() > 0) {
//                final StandardQueryParser queryParser = new StandardQueryParser(analyzer);
//                queryParser.setAllowLeadingWildcard(true);
//                queryParser.setLowercaseExpandedTerms(!field.isCaseSensitive());
//
//                try {
//                    query = queryParser.parse(val, field.getFieldName());
//                } catch (final QueryNodeException e) {
//                    throw new SearchException("Unable to parse query term '" + val + "'", e);
//                }
//            }
//
//        } else {
        Query query = null;
        if (!val.isEmpty()) {
            // As this is just indexed as a keyword we only want to search
            // for the term.
//                if (!field.isCaseSensitive()) {
//                    val = val.toLowerCase();
//                }

            // The text of the query is what Solr reads, so the value's whitespace is escaped, to keep it one value.
            final boolean termContainsWildcard = (val.indexOf('*') != -1) || (val.indexOf('?') != -1);
            if (termContainsWildcard) {
                query = new WildcardQuery(new Term(field.getFldName(), escapeWhitespace(val)));
            } else {
                query = new TermQuery(new Term(field.getFldName(), escapeWhitespace(val)));
            }
        }
//        }
        return query;
    }

    // Stores the words of a value for hit highlighting.
    private static void addHighlights(final String value, final Set<String> terms) {
        String highlight = value;
        highlight = NON_WORD.matcher(highlight).replaceAll(" ");
        highlight = highlight.trim();
        highlight = MULTIPLE_SPACE.matcher(highlight).replaceAll(" ");
        final String[] highlights = highlight.split(" ");
        Collections.addAll(terms, highlights);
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

    private Number getNumber(final String fieldName, final String value, final boolean decimal) {
        try {
            return decimal
                    ? (Number) Double.parseDouble(value)
                    : (Number) Long.parseLong(value);
        } catch (final NumberFormatException e) {
            throw new SearchException(
                    "Expected a numeric value for field \"" + fieldName + "\" but was given string \"" + value + "\"");
        }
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
    }
}
