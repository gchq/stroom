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

package stroom.search.solr.search;

import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.IndexSearchPlan.Kind;
import stroom.search.solr.shared.SolrIndexDoc;
import stroom.search.solr.shared.SolrIndexField;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

// The query text that Solr is sent for each kind of term, which is the only part of the query that is used.
class TestSearchExpressionQueryBuilder {

    private static final DocRef INDEX = DocRef.builder().type(SolrIndexDoc.TYPE).uuid("solr").name("solr").build();
    private static final String STRING = "user";
    private static final String TEXT = "message";
    private static final String DOUBLE = "price";
    private static final String LONG = "count";
    private static final String DATE = "time";
    private static final String MILLIS = "millis";
    private static final String NOTES = "notes";

    private final Map<String, SolrIndexField> fields = new HashMap<>();

    @BeforeEach
    void setUp() {
        addField(STRING, FieldType.KEYWORD, "string");
        addField(TEXT, FieldType.TEXT, "text_general");
        addField(DOUBLE, FieldType.DOUBLE, "pdouble");
        addField(LONG, FieldType.LONG, "plong");
        addField(DATE, FieldType.DATE, "pdate");
        addField(MILLIS, FieldType.DATE, "plong");
        fields.put(NOTES, SolrIndexField.builder()
                .fldName(NOTES)
                .fldType(FieldType.TEXT)
                .nativeType("text_general")
                .stored(true)
                .indexed(true)
                .omitTermFreqAndPositions(true)
                .build());
    }

    // A typed term on a field of Solr's string type is its exact value, as a phrase, in which only a quote and a
    // backslash are syntax, so no value is read as an operator, and an empty one is a value.
    @Test
    void typedStringIsItsExactValue() {
        final ExpressionTerm term = typed(STRING, Condition.EQUALS, "'a b* (c):d \"e\"'");

        assertThat(queryText(term)).isEqualTo("user:\"a b* (c):d \\\"e\\\"\"");
        assertThat(kind(term)).isEqualTo(Kind.EXACT);
        assertThat(queryText(typed(STRING, Condition.EQUALS, "''"))).isEqualTo("user:\"\"");
        assertThat(queryText(typed(STRING, Condition.EQUALS, "'OR'"))).isEqualTo("user:\"OR\"");
    }

    // A typed in on a string field is any of its exact values, and != is every row but those with the value.
    @Test
    void typedStringInAndNotEquals() {
        final ExpressionTerm in = typed(STRING, Condition.IN, "('a', 'NOT b')");
        final ExpressionTerm notEquals = typed(STRING, Condition.NOT_EQUALS, "'a'");

        assertThat(queryText(in)).isEqualTo("user:\"a\" user:\"NOT b\"");
        assertThat(kind(in)).isEqualTo(Kind.EXACT);
        assertThat(queryText(notEquals)).isEqualTo("*:* -user:\"a\"");
        // A row with several values, one of them a, is found, and left out by Stroom's check.
        assertThat(kind(notEquals)).isEqualTo(Kind.NARROWED);
    }

    // A typed term on an analysed field finds the rows with its words as a phrase, in which no operator is read.
    @Test
    void typedTextIsAPhraseOfItsWords() {
        final ExpressionTerm term = typed(TEXT, Condition.EQUALS, "'NOT a \"b\" \\\\ c'");

        assertThat(queryText(term)).isEqualTo("message:\"NOT a \\\"b\\\" \\\\ c\"");
        assertThat(kind(term)).isEqualTo(Kind.NARROWED);
    }

    // A field without the positions of its words can't be searched for a phrase, so finds the rows with each word.
    @Test
    void typedTextWithoutPositionsIsEachWord() {
        final ExpressionTerm term = typed(NOTES, Condition.EQUALS, "'NOT a:b  c*'");

        assertThat(queryText(term)).isEqualTo("notes:(+\\NOT +a\\:b +c\\*)");
        assertThat(kind(term)).isEqualTo(Kind.NARROWED);
    }

    // Text with no word to search for, and a condition an analysed field can't narrow, are left to Stroom's check, so
    // Solr finds every row for them.
    @Test
    void typedTextThatSolrCantNarrowIsLeftToTheCheck() {
        final ExpressionTerm noWords = typed(TEXT, Condition.EQUALS, "'::'");
        final ExpressionTerm notEquals = typed(TEXT, Condition.NOT_EQUALS, "'a'");
        final ExpressionTerm greater = typed(STRING, Condition.GREATER_THAN, "'a'");

        assertThat(kind(noWords)).isEqualTo(Kind.CHECKED);
        assertThat(kind(notEquals)).isEqualTo(Kind.CHECKED);
        assertThat(kind(greater)).isEqualTo(Kind.CHECKED);
        assertThat(queryText(noWords)).isEqualTo("*:*");
    }

    // Has of an analysed field is Solr's own search: every word, as has splits it, and each phrase, which Solr's
    // analyser reads; has_cs is narrowed, as Solr's analyser may lower case.
    @Test
    void hasOfAnAnalysedFieldIsEachWordAndPhrase() {
        final ExpressionTerm term = typed(TEXT, Condition.HAS, "'NOT failed: \"user login\"'");

        assertThat(queryText(term)).isEqualTo("message:(+\\NOT +failed +\"user login\")");
        assertThat(kind(term)).isEqualTo(Kind.EXACT);
        assertThat(kind(typed(TEXT, Condition.HAS_CASE_SENSITIVE, "'Failed'"))).isEqualTo(Kind.NARROWED);
    }

    // A field without positions finds each word of a phrase, which Stroom checks, and a string field has has checked
    // by Stroom alone.
    @Test
    void hasWithoutPositionsOrOfAStringIsChecked() {
        final ExpressionTerm phrase = typed(NOTES, Condition.HAS, "'\"user login\"'");
        final ExpressionTerm string = typed(STRING, Condition.HAS, "'a'");

        assertThat(queryText(phrase)).isEqualTo("notes:(+user +login)");
        assertThat(kind(phrase)).isEqualTo(Kind.NARROWED);
        assertThat(kind(string)).isEqualTo(Kind.CHECKED);
        assertThat(queryText(string)).isEqualTo("*:*");
    }

    // A condition item is left to Stroom's check, rather than refused.
    @Test
    void aConditionItemIsLeftToTheCheck() {
        final ExpressionCondition condition = ExpressionCondition.builder().expression("lowerCase(user) = 'a'").build();

        assertThat(kind(condition)).isEqualTo(Kind.CHECKED);
        assertThat(queryText(and(condition, typed(STRING, Condition.EQUALS, "'b'")))).isEqualTo("user:\"b\"");
    }

    // An untyped term is one value, whose whitespace is escaped, but its wildcards and the rest of Solr's syntax in it
    // are read as they were.
    @Test
    void untypedTextIsOneValue() {
        assertThat(queryText(untyped(STRING, Condition.EQUALS, "ab*"))).isEqualTo("user:ab*");
        assertThat(queryText(untyped(STRING, Condition.EQUALS, "a b:c*"))).isEqualTo("user:a\\ b:c*");
        assertThat(queryText(untyped(STRING, Condition.EQUALS, "a\tb"))).isEqualTo("user:a\\\tb");
        assertThat(queryText(untyped(STRING, Condition.EQUALS, "-a+b"))).isEqualTo("user:-a+b");
    }

    // A double is searched as a double, which was read as a long, so a fraction was refused.
    @Test
    void aDoubleIsSearchedAsADouble() {
        assertThat(queryText(untyped(DOUBLE, Condition.EQUALS, "1.5"))).isEqualTo("price:[1.5 TO 1.5]");
        assertThat(queryText(untyped(DOUBLE, Condition.GREATER_THAN, "2.25"))).isEqualTo("price:{2.25 TO *]");
        assertThat(queryText(untyped(LONG, Condition.LESS_THAN, "10"))).isEqualTo("count:[* TO 10}");
    }

    // The bounds of a long are compared exactly, as two above 2^53 can be the same double.
    @Test
    void largeLongsAreABetween() {
        assertThat(queryText(untyped(LONG, Condition.BETWEEN, "9007199254740992,9007199254740993")))
                .isEqualTo("count:[9007199254740992 TO 9007199254740993]");
    }

    // A Solr date is searched by its text, which was a number of milliseconds, and a date Solr holds as a number by
    // its milliseconds.
    @Test
    void aDateIsSearchedAsSolrHoldsIt() {
        assertThat(queryText(untyped(DATE, Condition.EQUALS, "2024-01-01T00:00:00.000Z")))
                .isEqualTo("time:[2024-01-01T00:00:00Z TO 2024-01-01T00:00:00Z]");
        assertThat(queryText(untyped(DATE, Condition.GREATER_THAN_OR_EQUAL_TO, "2024-01-01T00:00:00.500Z")))
                .isEqualTo("time:[2024-01-01T00:00:00.500Z TO *]");
        assertThat(queryText(untyped(MILLIS, Condition.EQUALS, "2024-01-01T00:00:00.000Z")))
                .isEqualTo("millis:[1704067200000 TO 1704067200000]");
    }

    // Is null finds the rows without a term of a field, and is not null those with one, which Solr searches exactly
    // for an indexed field of whole values.
    @Test
    void isNullIsWhetherAFieldHasAValue() {
        final ExpressionTerm isNull = nullTerm(STRING, Condition.IS_NULL);
        final ExpressionTerm isNotNull = nullTerm(DATE, Condition.IS_NOT_NULL);

        assertThat(queryText(isNull)).isEqualTo("*:* -user:[* TO *]");
        assertThat(queryText(isNotNull)).isEqualTo("time:[* TO *]");
        assertThat(kind(isNull)).isEqualTo(Kind.EXACT);
        assertThat(kind(isNotNull)).isEqualTo(Kind.EXACT);
    }

    // An analysed value may have no words, so no term: is null finds at least the rows without a value, and Stroom
    // checks them, and is not null finds every row, which Stroom checks. A field that isn't indexed has no terms.
    @Test
    void isNullOnAnAnalysedOrUnindexedFieldIsChecked() {
        fields.put("stored", SolrIndexField.builder()
                .fldName("stored")
                .fldType(FieldType.LONG)
                .nativeType("plong")
                .stored(true)
                .indexed(false)
                .build());

        assertThat(kind(nullTerm(TEXT, Condition.IS_NULL))).isEqualTo(Kind.NARROWED);
        assertThat(queryText(nullTerm(TEXT, Condition.IS_NULL))).isEqualTo("*:* -message:[* TO *]");
        assertThat(kind(nullTerm(TEXT, Condition.IS_NOT_NULL))).isEqualTo(Kind.CHECKED);
        assertThat(queryText(nullTerm(TEXT, Condition.IS_NOT_NULL))).isEqualTo("*:*");
        assertThat(kind(nullTerm("stored", Condition.IS_NULL))).isEqualTo(Kind.NARROWED);
    }

    // Not of one term inside an and is every row less it, which alone found nothing in Solr, and not of several is
    // none of them.
    @Test
    void notIsEveryRowLessWhatItNegates() {
        final ExpressionOperator notOne = ExpressionOperator.builder()
                .op(Op.NOT)
                .addItem(untyped(STRING, Condition.EQUALS, "a"))
                .build();
        final ExpressionOperator notTwo = ExpressionOperator.builder()
                .op(Op.NOT)
                .addItem(untyped(STRING, Condition.EQUALS, "a"))
                .addItem(untyped(STRING, Condition.NOT_EQUALS, "b"))
                .build();

        assertThat(queryText(or(notOne, untyped(LONG, Condition.EQUALS, "1"))))
                .isEqualTo("(+*:* -user:a) count:[1 TO 1]");
        assertThat(queryText(notTwo)).isEqualTo("-user:a +user:b");
    }

    // Retention deletes by the query, so only an expression that Solr searches exactly may be used.
    @Test
    void anExpressionWithACheckedPartIsNotExact() {
        assertThat(createBuilder().plan().kind(and(untyped(STRING, Condition.EQUALS, "a"))))
                .isEqualTo(Kind.EXACT);
        assertThat(createBuilder().plan().kind(and(ExpressionCondition.builder()
                .expression("user = 'a'")
                .build()))).isNotEqualTo(Kind.EXACT);
        assertThat(createBuilder().plan().kind(and(typed(STRING, Condition.NOT_EQUALS, "'a'"))))
                .isNotEqualTo(Kind.EXACT);
    }

    private String queryText(final ExpressionItem item) {
        final ExpressionOperator where = item instanceof final ExpressionOperator operator
                ? operator
                : and(item);
        return createBuilder().buildQuery(where).getQuery().toString();
    }

    private Kind kind(final ExpressionItem item) {
        return createBuilder().plan().kind(item);
    }

    private SearchExpressionQueryBuilder createBuilder() {
        return new SearchExpressionQueryBuilder(
                INDEX,
                (key, name) -> fields.get(name),
                mock(WordListProvider.class),
                1024,
                DateTimeSettings.builder().build());
    }

    private void addField(final String name, final FieldType type, final String nativeType) {
        fields.put(name, SolrIndexField.builder()
                .fldName(name)
                .fldType(type)
                .nativeType(nativeType)
                .stored(true)
                .indexed(true)
                .build());
    }

    private static ExpressionTerm typed(final String field, final Condition condition, final String literal) {
        return ExpressionTerm.builder().field(field).condition(condition).literal(literal).build();
    }

    private static ExpressionTerm nullTerm(final String field, final Condition condition) {
        return ExpressionTerm.builder().field(field).condition(condition).build();
    }

    private static ExpressionTerm untyped(final String field, final Condition condition, final String value) {
        return ExpressionTerm.builder().field(field).condition(condition).value(value).build();
    }

    private static ExpressionOperator and(final ExpressionItem... items) {
        return ExpressionOperator.builder().op(Op.AND).children(List.of(items)).build();
    }

    private static ExpressionOperator or(final ExpressionItem... items) {
        return ExpressionOperator.builder().op(Op.OR).children(List.of(items)).build();
    }
}
