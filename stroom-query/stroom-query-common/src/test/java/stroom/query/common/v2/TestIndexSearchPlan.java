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

package stroom.query.common.v2;

import stroom.index.shared.IndexFieldImpl;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.IndexSearchPlan.Kind;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ValuesConsumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TestIndexSearchPlan {

    private static final Map<String, IndexField> FIELDS = Map.of(
            "Keyword", field("Keyword", FieldType.TEXT, AnalyzerType.KEYWORD, true, true),
            "NoCase", field("NoCase", FieldType.TEXT, AnalyzerType.KEYWORD, false, false),
            "Words", field("Words", FieldType.TEXT, AnalyzerType.ALPHA_NUMERIC, false, false),
            "Count", field("Count", FieldType.LONG, AnalyzerType.NUMERIC, false, true),
            "Ratio", field("Ratio", FieldType.FLOAT, AnalyzerType.NUMERIC, false, true),
            "Time", field("Time", FieldType.DATE, AnalyzerType.KEYWORD, false, true),
            "Cased", field("Cased", FieldType.TEXT, AnalyzerType.ALPHA_NUMERIC, true, false),
            "Standard", field("Standard", FieldType.TEXT, AnalyzerType.STANDARD, true, false),
            "Vectors", field("Vectors", FieldType.DENSE_VECTOR, null, false, false),
            "Phrases", IndexFieldImpl.builder()
                    .fldName("Phrases")
                    .fldType(FieldType.TEXT)
                    .analyzerType(AnalyzerType.ALPHA_NUMERIC)
                    .termPositions(true)
                    .build());
    // An analyser that makes no word of text with "the" in it, as one of stop words does.
    private static final DateTimeSettings DTS = DateTimeSettings.builder().build();
    private static final IndexSearchPlan PLAN = IndexSearchPlan.create(FIELDS::get,
            (field, text) -> !text.contains("the"));

    // What the index does with each typed term.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            // Text with case in a Keyword field is exact, but a wildcard or a space isn't searched as it is.
            "Keyword | EQUALS                | 'apple'           | EXACT",
            "Keyword | IN                    | ('apple', 'pie')  | EXACT",
            "Keyword | EQUALS                | 'apple*'          | NARROWED",
            "Keyword | IN                    | ('apple pie')     | NARROWED",
            "Keyword | NOT_EQUALS            | 'apple'           | NARROWED",
            "Keyword | LESS_THAN             | 'B'               | CHECKED",
            // Text that ignores case is lowered, so finds more.
            "NoCase  | EQUALS                | 'Apple'           | NARROWED",
            "NoCase  | NOT_EQUALS            | 'Apple'           | CHECKED",
            // An analysed field narrows by plain words that its analyser keeps.
            "Words   | EQUALS                | 'apple pie'       | NARROWED",
            "Words   | EQUALS                | 'crème'           | CHECKED",
            "Words   | EQUALS                | 'the'             | CHECKED",
            "Words   | NOT_EQUALS            | 'apple'           | CHECKED",
            // Text compared with a number is an error that Stroom reports.
            "Words   | EQUALS                | 5                 | CHECKED",
            "Count   | EQUALS                | '5'               | CHECKED",
            // Numbers are exact, but != finds the rows with no value too.
            "Count   | GREATER_THAN          | 5                 | EXACT",
            "Count   | IN                    | (1, 2)            | EXACT",
            "Count   | NOT_EQUALS            | 5                 | NARROWED",
            // A float is searched by the nearest float.
            "Ratio   | EQUALS                | 0.1               | NARROWED",
            "Ratio   | GREATER_THAN          | 0.1               | CHECKED",
            // An index of milliseconds can't search a part of one.
            "Time    | GREATER_THAN          | 2024-01-01T00:00:00.000Z    | EXACT",
            "Time    | GREATER_THAN          | 2024-01-01T00:00:00.0001Z   | CHECKED",
            // A field that the index hasn't got finds nothing, as Stroom does, but its != finds every row.
            "Missing | EQUALS                | 'a'               | EXACT",
            "Missing | NOT_EQUALS            | 'a'               | NARROWED"})
    void eachTypedTermIsSearchedNarrowedOrChecked(final String field,
                                                  final Condition condition,
                                                  final String literal,
                                                  final Kind kind) {
        assertThat(PLAN.kind(typed(field, condition, literal))).isEqualTo(kind);
    }

    // Has of an analysed field is the index's own search, with its analyser's case, so has_cs of a field whose
    // analyser lowers case, as the standard one does whatever the field says, is narrowed, as is a phrase of a field
    // without positions, whose analyser may make several words of one of has's. Stroom checks any other.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "Words   | HAS                | 'apple pie'       | EXACT",
            "Words   | HAS                | 'crème the'       | EXACT",
            "Words   | HAS_CASE_SENSITIVE | 'Apple'           | NARROWED",
            "Cased   | HAS_CASE_SENSITIVE | 'Apple'           | EXACT",
            "Standard | HAS_CASE_SENSITIVE | 'Apple'          | NARROWED",
            "Standard | HAS               | 'Apple'           | EXACT",
            "Words   | HAS                | '\"apple pie\"'   | NARROWED",
            "Words   | HAS                | '\"apple\" pie'   | NARROWED",
            "Phrases | HAS                | '\"apple pie\"'   | EXACT",
            "Keyword | HAS                | 'apple'           | CHECKED",
            "Count   | HAS                | 'apple'           | CHECKED",
            "Words   | HAS                | 5                 | CHECKED",
            "Missing | HAS                | 'a'               | EXACT"})
    void hasIsTheIndexsOwnSearchOfAnAnalysedField(final String field,
                                                  final Condition condition,
                                                  final String literal,
                                                  final Kind kind) {
        assertThat(PLAN.kind(typed(field, condition, literal))).isEqualTo(kind);
    }

    // A has without a literal, as a parameter gives, is searched or checked in the same way.
    @Test
    void untypedHasIsSearchedOrCheckedAsTypedIs() {
        assertThat(PLAN.kind(ExpressionTerm.builder().field("Words").condition(Condition.HAS).value("apple").build()))
                .isEqualTo(Kind.EXACT);
        assertThat(PLAN.kind(ExpressionTerm.builder().field("Keyword").condition(Condition.HAS).value("a").build()))
                .isEqualTo(Kind.CHECKED);
    }

    // A source that searches each term exactly, as a database, leaves has to the check.
    @Test
    void aStoreOfExactTermsChecksHas() {
        final IndexSearchPlan plan = IndexSearchPlan.exactTerms(List.of(QueryField.createText("Name")));
        assertThat(plan.kind(typed("Name", Condition.HAS, "'apple'"))).isEqualTo(Kind.CHECKED);
    }

    // A term without a literal keeps its meaning in the index, and isn't checked, but for is null, which an index
    // can't find; a condition item is checked.
    @Test
    void untypedTermsKeepTheirMeaningAndConditionsAreChecked() {
        assertThat(PLAN.kind(ExpressionTerm.equals("Words", "apple"))).isEqualTo(Kind.EXACT);
        assertThat(PLAN.kind(ExpressionTerm.builder().field("Words").condition(Condition.IS_NULL).build()))
                .isEqualTo(Kind.CHECKED);
        assertThat(PLAN.kind(ExpressionCondition.builder().expression("lowerCase(Words) = 'a'").build()))
                .isEqualTo(Kind.CHECKED);
    }

    // Not of a typed part finds the rows with no value too, and not of a narrowed part finds fewer rows than the
    // right ones, so is left to the check; not of an untyped part keeps its meaning.
    @Test
    void notIsNarrowedOrCheckedByWhatItHolds() {
        assertThat(PLAN.kind(not(typed("Count", Condition.EQUALS, "5")))).isEqualTo(Kind.NARROWED);
        assertThat(PLAN.kind(not(typed("Words", Condition.EQUALS, "'apple'")))).isEqualTo(Kind.CHECKED);
        assertThat(PLAN.kind(not(ExpressionTerm.equals("Words", "apple")))).isEqualTo(Kind.EXACT);
    }

    // A part left to the check is found for every row: taken out of an and, and an or that has one is taken out
    // whole.
    @Test
    void aPartLeftToTheCheckIsNotSearched() {
        final ExpressionTerm count = typed("Count", Condition.EQUALS, "5");
        final ExpressionTerm notApple = typed("Words", Condition.NOT_EQUALS, "'apple'");

        assertThat(PLAN.searched(and(count, notApple))).contains(and(count));
        assertThat(PLAN.searched(and(or(count, notApple)))).isEmpty();
        assertThat(PLAN.searched(and(notApple))).isEmpty();
        assertThat(PLAN.searched(and(or(count, typed("Words", Condition.EQUALS, "'apple'")))))
                .contains(and(or(count, typed("Words", Condition.EQUALS, "'apple'"))));
    }

    // A field of vectors is searched by similar(), which is refused of any other field rather than compared.
    @Test
    void similarIsOnlyOfAFieldOfVectors() {
        final ExpressionTerm.Builder similar = ExpressionTerm.builder()
                .condition(Condition.EQUALS)
                .value("failed login")
                .options(Map.of(TypedTerms.SIMILAR_OPTION, "true"));

        assertThat(PLAN.kind(similar.field("Vectors").build())).isEqualTo(Kind.EXACT);
        assertThat(PLAN.kind(similar.field("Missing").build())).isEqualTo(Kind.EXACT);
        assertThatThrownBy(() -> PLAN.kind(similar.field("Words").build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("similar() finds the rows of a field of vectors nearest in meaning to text, and field "
                            + "\"Words\" isn't of vectors");
        assertThatThrownBy(() -> namesAndNodes().kind(similar.field("Name").build()))
                .hasMessageContaining("field \"Name\" isn't of vectors");
    }

    // An index whose analyser Stroom can't run finds has's words as Stroom doesn't, so has of it is refused in a part
    // of the where that Stroom checks, other than a not of it alone, which Stroom only checks has a value, as
    // the index finds the rest; has() with options, which only the index can use, is refused in any part checked.
    @Test
    void hasThatStroomCantCheckIsRefusedWhereItWouldChange() {
        final ExpressionTerm has = typed("Words", Condition.HAS, "'apple'");
        final ExpressionTerm checked = typed("Count", Condition.NOT_EQUALS, "5");

        // The value of a not is needed only as is null's is, so its search isn't refused if it can't be had.
        assertThat(PLAN.unfetchable(and(not(has), checked), false, DTS)).isEmpty();
        assertThat(PLAN.unfetchable(and(has, checked), false, DTS)).isEmpty();
        assertThatThrownBy(() -> PLAN.unfetchable(or(has, checked), false, DTS))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("has of field \"Words\" is the source's own search, by the words of its analyser, "
                            + "which Stroom can't find, so it can't be in an or or a not with a part that Stroom "
                            + "checks, nor in a not of more than it");
        assertThatThrownBy(() -> PLAN.unfetchable(not(or(has, typed("Keyword", Condition.EQUALS, "'a'"))),
                false,
                DTS))
                .hasMessageContaining("has of field \"Words\" is the source's own search");
        // Has of a field that Stroom checks has has's own words wherever it is.
        assertThat(PLAN.unfetchable(or(typed("Keyword", Condition.HAS, "'a'"), checked), false, DTS)).isEmpty();

        final ExpressionTerm.Builder options = ExpressionTerm.builder()
                .literal("'apple'")
                .options(Map.of("fuzziness", "AUTO"));
        assertThat(PLAN.unfetchable(not(options.field("Words").condition(Condition.HAS).build()), false, DTS))
                .isEmpty();
        assertThatThrownBy(() -> PLAN.unfetchable(
                and(options.field("Words").condition(Condition.HAS_CASE_SENSITIVE).build()), false, DTS))
                .hasMessageStartingWith("The options of has() of field \"Words\" are of the source's own search");
        assertThatThrownBy(() -> PLAN.unfetchable(
                and(options.field("Keyword").condition(Condition.HAS).build()), false, DTS))
                .hasMessage("The source doesn't search field \"Keyword\" by has itself, so has() of it has no "
                            + "options");
    }

    // An index whose analysers Stroom runs, as Lucene's, has Stroom's check of has find what the analyser does,
    // wherever has is.
    @Test
    void hasIsCheckedByTheTestOfAnIndexThatGivesOne() {
        final IndexSearchPlan plan = IndexSearchPlan.create(FIELDS::get,
                (field, text) -> true,
                (term, field) -> value -> value.startsWith("["));
        final FieldIndex fieldIndex = new FieldIndex();
        final List<Val[]> rows = new ArrayList<>();

        final ValuesConsumer consumer = plan.checking(or(typed("Words", Condition.HAS, "'apple'"),
                        ExpressionCondition.builder().expression("Words = 'pear'").build()),
                coprocessors(fieldIndex, rows),
                DTS);
        final int words = fieldIndex.getPos("Words");
        consumer.accept(row(fieldIndex.size(), words, "[apple]"));
        consumer.accept(row(fieldIndex.size(), words, "apple"));
        consumer.accept(row(fieldIndex.size(), words, "pear"));

        assertThat(rows).extracting(row -> row[words].toString()).containsExactly("[apple]", "pear");
    }

    // A field that Stroom checks must be stored, unless the rows are extracted.
    @Test
    void aCheckedFieldThatIsntStoredCantBeFetchedWithoutExtraction() {
        final ExpressionOperator where = and(
                typed("Words", Condition.EQUALS, "'apple'"),
                typed("Count", Condition.NOT_EQUALS, "5"),
                typed("Keyword", Condition.EQUALS, "'a'"));

        assertThat(PLAN.unfetchable(where, false, DTS)).containsExactly("Words");
        assertThat(PLAN.unfetchable(where, true, DTS)).isEmpty();
        assertThat(PLAN.isStored("Count")).isTrue();
        assertThat(PLAN.isStored("Words")).isFalse();
        assertThat(PLAN.fieldType("Count")).isEqualTo(FieldType.LONG);
        assertThat(PLAN.fieldType("Missing")).isNull();
    }

    // A condition's fields are those its text uses, and an untyped is null doesn't refuse a search.
    @Test
    void theFieldsOfAConditionAreThoseItsTextUsesAndIsNullDoesntRefuse() {
        final ExpressionOperator where = and(
                ExpressionCondition.builder().expression("lowerCase(Words) = 'a'").build(),
                ExpressionTerm.builder().field("NoCase").condition(Condition.IS_NULL).build());

        assertThat(PLAN.unfetchable(where, false, DTS)).containsExactly("Words");
    }

    // A store that searches each term exactly leaves to Stroom's check a condition item, a condition its field
    // doesn't offer, and a typed term whose values aren't of its field's type.
    @Test
    void aStoreOfExactTermsLeavesTheRestToTheCheck() {
        final IndexSearchPlan plan = IndexSearchPlan.exactTerms(List.of(
                QueryField.createText("Name"),
                QueryField.createLong("Count")));
        final ExpressionTerm name = typed("Name", Condition.EQUALS, "'apple'");
        final ExpressionTerm nameIsNull = ExpressionTerm.builder().field("Name").condition(Condition.IS_NULL).build();
        final ExpressionTerm countIsText = typed("Count", Condition.EQUALS, "'5'");
        final ExpressionCondition item = ExpressionCondition.builder().expression("Name =~ 'APPLE'").build();

        assertThat(plan.kind(name)).isEqualTo(Kind.EXACT);
        assertThat(plan.kind(typed("Count", Condition.GREATER_THAN, "5"))).isEqualTo(Kind.EXACT);
        assertThat(plan.kind(nameIsNull)).isEqualTo(Kind.CHECKED);
        assertThat(plan.kind(countIsText)).isEqualTo(Kind.CHECKED);
        assertThat(plan.kind(item)).isEqualTo(Kind.CHECKED);
        assertThat(plan.kind(typed("Other", Condition.EQUALS, "'x'"))).isEqualTo(Kind.EXACT);
        assertThat(plan.searched(and(name, item))).contains(and(name));
        assertThat(plan.fieldType("Count")).isEqualTo(FieldType.LONG);
        assertThat(plan.isStored("Name")).isTrue();
    }

    // The name of a thing, as a feed's, is searched exactly, as text is; text that contains a value is narrowed,
    // as a collation may ignore case, and a regular expression is checked.
    @Test
    void namesAreTextAndOnlyWholeValuesAreExact() {
        final IndexSearchPlan plan = IndexSearchPlan.exactTerms(List.of(
                QueryField.createSqlText("Name"),
                QueryField.createDocRefByUniqueName("Feed", "Feed")));

        assertThat(plan.kind(typed("Feed", Condition.EQUALS, "'MY_FEED'"))).isEqualTo(Kind.EXACT);
        assertThat(plan.kind(typed("Feed", Condition.IN, "('A', 'B')"))).isEqualTo(Kind.EXACT);
        assertThat(plan.kind(typed("Feed", Condition.EQUALS, "5"))).isEqualTo(Kind.CHECKED);
        assertThat(plan.kind(typed("Name", Condition.CONTAINS, "'e'"))).isEqualTo(Kind.NARROWED);
        assertThat(plan.kind(typed("Name", Condition.STARTS_WITH, "'e'"))).isEqualTo(Kind.NARROWED);
        assertThat(plan.kind(typed("Name", Condition.MATCHES_REGEX, "'ABC'"))).isEqualTo(Kind.CHECKED);
    }

    // A store reads a datetime to the millisecond, so a typed datetime with part of a millisecond is checked.
    @Test
    void aStoreChecksPartOfAMillisecond() {
        final IndexSearchPlan plan = IndexSearchPlan.exactTerms(List.of(QueryField.createDate("Time")));

        assertThat(plan.kind(typed("Time", Condition.GREATER_THAN_OR_EQUAL_TO, "2024-01-01T00:00:00.001Z")))
                .isEqualTo(Kind.EXACT);
        assertThat(plan.kind(typed("Time", Condition.GREATER_THAN_OR_EQUAL_TO, "2024-01-01T00:00:00.0005Z")))
                .isEqualTo(Kind.CHECKED);
        assertThat(plan.kind(typed("Time", Condition.BETWEEN, "(2024-01-01T00:00:00Z, 2024-01-01T00:00:00.0005Z)")))
                .isEqualTo(Kind.CHECKED);
    }

    // A source is given only the parts it searches, every row if none.
    @Test
    void aSourceIsGivenOnlyWhatItSearches() {
        final IndexSearchPlan plan = namesAndNodes();
        final ExpressionTerm node = typed("Node", Condition.EQUALS, "'a'");
        final ExpressionCondition item = ExpressionCondition.builder().expression("Name =~ 'APPLE'").build();

        assertThat(plan.searchedOrEvery(and(node, item))).isEqualTo(and(node));
        assertThat(plan.searchedOrEvery(and(item))).isEqualTo(ExpressionOperator.builder().build());
        assertThat(plan.searchedOrEvery(null)).isNull();
    }

    // Each row the source finds is checked for the rest, whose fields are added to the field index.
    @Test
    void eachRowIsCheckedForTheRest() {
        final IndexSearchPlan plan = namesAndNodes();
        final FieldIndex fieldIndex = new FieldIndex();
        final List<Val[]> rows = new ArrayList<>();
        final Coprocessors coprocessors = coprocessors(fieldIndex, rows);
        final LongAdder passed = new LongAdder();

        final ValuesConsumer consumer = plan.checking(and(typed("Node", Condition.EQUALS, "'a'"),
                        ExpressionCondition.builder().expression("Name =~ 'APPLE'").build()),
                coprocessors,
                DTS,
                passed);
        final int name = fieldIndex.getPos("Name");
        consumer.accept(row(fieldIndex.size(), name, "Apple"));
        consumer.accept(row(fieldIndex.size(), name, "Pear"));

        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()[name]).isEqualTo(ValString.create("Apple"));
        assertThat(passed.sum()).isEqualTo(1);
    }

    // A `where` that the source searches whole gives the rows straight on.
    @Test
    void noCheckForWhatTheSourceSearchesWhole() {
        final Coprocessors coprocessors = coprocessors(new FieldIndex(), new ArrayList<>());

        assertThat(namesAndNodes().checking(and(typed("Node", Condition.EQUALS, "'a'")), coprocessors, DTS))
                .isSameAs(coprocessors);
    }

    // A source's own kinds come first, and the rest are exact if they can be.
    @Test
    void aSourceSearchesSomeTermsItsOwnWay() {
        final IndexSearchPlan plan = IndexSearchPlan.exactTerms(List.of(QueryField.createText("Name")),
                term -> "Name".equals(term.getField()) && Condition.EQUALS.equals(term.getCondition())
                        ? Kind.NARROWED
                        : null);

        assertThat(plan.kind(typed("Name", Condition.EQUALS, "'a'"))).isEqualTo(Kind.NARROWED);
        assertThat(plan.kind(typed("Name", Condition.IN, "('a')"))).isEqualTo(Kind.EXACT);
    }

    /// A search for the nearest matches of a field of vectors beside a part that Stroom checks is warned of, once a
    /// field, as the check may leave out some of the matches.
    @Test
    void nearestMatchesBesideACheckAreWarnedOf() {
        final ExpressionCondition checked = ExpressionCondition.builder().expression("Count > 1").build();

        assertThat(PLAN.nearestMatchesWarnings(and(similar("failed login"), checked, similar("timeout"))))
                .singleElement()
                .asString()
                .contains("The nearest matches of Vectors are found before Stroom checks")
                .contains("fewer than the field's number of nearest matches may be shown");
        assertThat(PLAN.nearestMatchesWarnings(and(and(typed("Count", Condition.GREATER_THAN, "1"),
                similar("failed login")), checked)))
                .hasSize(1);
    }

    /// No warning where nothing is checked, where the vector term only asks whether a row has a vector, or where
    /// the vector term is negated, as that removes rows rather than finding the nearest matches.
    @Test
    void nearestMatchesAreNotWarnedOfOtherwise() {
        final ExpressionCondition checked = ExpressionCondition.builder().expression("Count > 1").build();

        assertThat(PLAN.nearestMatchesWarnings(null)).isEmpty();
        assertThat(PLAN.nearestMatchesWarnings(and(similar("failed login"),
                typed("Count", Condition.GREATER_THAN, "1")))).isEmpty();
        assertThat(PLAN.nearestMatchesWarnings(and(similar("*"), checked))).isEmpty();
        assertThat(PLAN.nearestMatchesWarnings(and(not(similar("failed login")), checked))).isEmpty();
        assertThat(PLAN.nearestMatchesWarnings(and(checked))).isEmpty();
    }

    /// The refusal of a typed term of a field of vectors says how to find and to remove similar rows.
    @Test
    void theRefusalOfATypedVectorTermSaysHowToNegate() {
        assertThat(IndexSearchPlan.similarMessage("Vectors"))
                .contains("where similar(Vectors, 'text')")
                .contains("not similar(Vectors, 'text'), which needs a similarity threshold");
    }

    private static ExpressionTerm similar(final String text) {
        return ExpressionTerm.builder().field("Vectors").condition(Condition.EQUALS).value(text).build();
    }

    private static IndexSearchPlan namesAndNodes() {
        return IndexSearchPlan.exactTerms(List.of(QueryField.createText("Name"), QueryField.createText("Node")));
    }

    private static Coprocessors coprocessors(final FieldIndex fieldIndex, final List<Val[]> rows) {
        final Coprocessors coprocessors = mock(Coprocessors.class);
        when(coprocessors.getFieldIndex()).thenReturn(fieldIndex);
        when(coprocessors.getExpressionContext()).thenReturn(ExpressionContext.builder()
                .dateTimeSettings(DTS)
                .build());
        doAnswer(invocation -> rows.add(invocation.getArgument(0))).when(coprocessors).accept(any());
        return coprocessors;
    }

    private static Val[] row(final int size, final int pos, final String value) {
        final Val[] values = new Val[size];
        values[pos] = ValString.create(value);
        return values;
    }

    private static ExpressionTerm typed(final String field, final Condition condition, final String literal) {
        return ExpressionTerm.builder().field(field).condition(condition).literal(literal).build();
    }

    private static ExpressionOperator and(final ExpressionItem... items) {
        return ExpressionOperator.builder().op(Op.AND).add(List.of(items)).build();
    }

    private static ExpressionOperator or(final ExpressionItem... items) {
        return ExpressionOperator.builder().op(Op.OR).add(List.of(items)).build();
    }

    private static ExpressionOperator not(final ExpressionItem item) {
        return ExpressionOperator.builder().op(Op.NOT).addItem(item).build();
    }

    private static IndexField field(final String name,
                                    final FieldType type,
                                    final AnalyzerType analyzerType,
                                    final boolean caseSensitive,
                                    final boolean stored) {
        return IndexFieldImpl.builder()
                .fldName(name)
                .fldType(type)
                .analyzerType(analyzerType)
                .caseSensitive(caseSensitive)
                .stored(stored)
                .build();
    }
}
