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

package stroom.index.lucene;

import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexField;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.SearchRequest;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.TypedTerms;
import stroom.query.language.cases.SourceCases;
import stroom.query.language.cases.SourceCases.SourceCase;
import stroom.query.language.cases.SourceCases.SourceRow;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;
import stroom.query.language.types.FieldValueReader;
import stroom.search.extraction.FieldValue;
import stroom.search.impl.SearchConfig;

import org.assertj.core.api.Assumptions;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TestLuceneMemoryIndex {

    private static final ExpressionCondition USER_IS_BOB = ExpressionCondition.builder()
            .expression("lowerCase(UserId) = 'bob'")
            .fields(List.of("UserId"))
            .build();

    @Test
    void conditionItemIsWorkedOutForEachEventBesideTheTermsThatLuceneSearches() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addTerm(ExpressionTerm.equals("Feed", "A"))
                .addItem(USER_IS_BOB)
                .build());
        final LuceneMemoryIndex index = index();

        assertThat(index.match(rule, event("A", "BOB"))).isTrue();
        assertThat(index.match(rule, event("A", "jo"))).isFalse();
        assertThat(index.match(rule, event("B", "BOB"))).isFalse();
    }

    @Test
    void ruleOfOnlyAConditionItemMatches() {
        final SearchRequest rule = rule(ExpressionOperator.builder().addItem(USER_IS_BOB).build());
        final LuceneMemoryIndex index = index();

        assertThat(index.match(rule, event("A", "Bob"))).isTrue();
        assertThat(index.match(rule, event("A", "jo"))).isFalse();
    }

    @Test
    void conditionItemIsInTheLogicAroundIt() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(ExpressionTerm.equals("Feed", "A"))
                .addOperator(ExpressionOperator.builder().op(Op.NOT).addItem(USER_IS_BOB).build())
                .build());
        final LuceneMemoryIndex index = index();

        assertThat(index.match(rule, event("A", "BOB"))).isTrue();
        assertThat(index.match(rule, event("B", "jo"))).isTrue();
        assertThat(index.match(rule, event("B", "BOB"))).isFalse();
    }

    // Each row's values of the fields of the types that stage 4 gave fields, and the rows each term finds. A decimal
    // is found by its nearest double, so a term of one finds every row that might meet it.
    @TestFactory
    Stream<DynamicTest> typedFields() {
        return Stream.of(
                        typed("Duration = 1h", "Duration", Condition.EQUALS, "1h", 1),
                        typed("Duration = 3600000", "Duration", Condition.EQUALS, "3600000", 1),
                        typed("Duration != 1h", "Duration", Condition.NOT_EQUALS, "1h", 2, 3, 4),
                        typed("Duration > 1h", "Duration", Condition.GREATER_THAN, "1h", 2),
                        typed("Duration >= 1h", "Duration", Condition.GREATER_THAN_OR_EQUAL_TO, "1h", 1, 2),
                        typed("Duration < 1500ms", "Duration", Condition.LESS_THAN, "1500ms", 4),
                        typed("Duration <= 1500ms", "Duration", Condition.LESS_THAN_OR_EQUAL_TO, "1500ms", 3, 4),
                        typed("Duration between", "Duration", Condition.BETWEEN, "1s,1h", 1, 3),
                        typed("Duration in", "Duration", Condition.IN, "1h, 90m", 1, 2),
                        typed("Duration in one with a space", "Duration", Condition.IN, "1h30m", 2),
                        typed("Day = 2026-01-01", "Day", Condition.EQUALS, "2026-01-01", 1),
                        typed("Day < 2026-01-01", "Day", Condition.LESS_THAN, "2026-01-01", 3),
                        typed("Day > 1970-01-01", "Day", Condition.GREATER_THAN, "1970-01-01", 1, 2),
                        typed("Day between", "Day", Condition.BETWEEN, "2026-01-01,2026-06-30", 1, 2),
                        typed("Day between with an expression", "Day", Condition.BETWEEN,
                                "2026-01-01, datetime('2026-06-29T00:00:00Z') + 1d", 1, 2),
                        typed("Ip = 10.0.0.1", "Ip", Condition.EQUALS, "10.0.0.1", 2),
                        typed("Ip = ::ffff:10.0.0.1", "Ip", Condition.EQUALS, "::ffff:10.0.0.1", 2),
                        typed("Ip = 2001:DB8::1", "Ip", Condition.EQUALS, "2001:DB8::1", 3),
                        typed("Ip != 10.0.0.1", "Ip", Condition.NOT_EQUALS, "10.0.0.1", 1, 3, 4),
                        typed("Ip > 10.0.0.1", "Ip", Condition.GREATER_THAN, "10.0.0.1", 1, 3, 4),
                        typed("Ip < 10.0.0.2", "Ip", Condition.LESS_THAN, "10.0.0.2", 2),
                        typed("Ip between", "Ip", Condition.BETWEEN, "10.0.0.0,10.255.255.255", 2, 4),
                        typed("Ip = 10.0.0.0/8", "Ip", Condition.EQUALS, "10.0.0.0/8", 2, 4),
                        typed("Ip != 10.0.0.0/8", "Ip", Condition.NOT_EQUALS, "10.0.0.0/8", 1, 3),
                        // A day began before a datetime later on it.
                        typed("Day < a datetime", "Day", Condition.LESS_THAN, "2026-01-01T00:00:01Z", 1, 3),
                        typed("Day >= a datetime", "Day", Condition.GREATER_THAN_OR_EQUAL_TO,
                                "2026-01-01T00:00:01Z", 2),
                        typed("Decimal = 0.1", "Decimal", Condition.EQUALS, "0.1", 1),
                        typed("Decimal = 0.3 finds the nearest", "Decimal", Condition.EQUALS, "0.3", 2),
                        typed("Decimal > 0", "Decimal", Condition.GREATER_THAN, "0", 1, 2),
                        typed("Decimal > 0.1 finds 0.1", "Decimal", Condition.GREATER_THAN, "0.1", 1, 2),
                        typed("Decimal < 0", "Decimal", Condition.LESS_THAN, "0", 3),
                        // Every row with a value, as an event with no value of the term's field indexes nothing.
                        typed("Decimal != 0.1 finds every row", "Decimal", Condition.NOT_EQUALS, "0.1", 1, 2, 3))
                .map(typedCase -> DynamicTest.dynamicTest(typedCase.name(), () -> {
                    final SearchRequest rule = rule(ExpressionOperator.builder()
                            .addTerm(ExpressionTerm.builder()
                                    .field(typedCase.field())
                                    .condition(typedCase.condition())
                                    .value(typedCase.value())
                                    .build())
                            .build());
                    final LuceneMemoryIndex index = index();
                    final List<Integer> found = Stream.of(1, 2, 3, 4)
                            .filter(row -> index.match(rule, typedRow(row)))
                            .toList();
                    assertThat(found).containsExactlyElementsOf(typedCase.rows());
                }));
    }

    // A duration of more than about 292 years is more than an index holds. The index of one event is not a store,
    // so it holds such a duration at the limit of its keys, and the event is still found by a term that it meets.
    // A term whose own value is that long is left to Stroom's check, which compares the durations as they are.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GREATER_THAN|1h|109500d|true",
            "GREATER_THAN|1h|-109500d|false",
            "LESS_THAN|1h|-109500d|true",
            "EQUALS|1h|109500d|false",
            "NOT_EQUALS|1h|109500d|true",
            "BETWEEN|1h,2h|109500d|false",
            "EQUALS|109500d|146000d|false",
            "EQUALS|146000d|146000d|true",
            "IN|1h,146000d|146000d|true",
            "NOT_EQUALS|109500d|146000d|true",
            "NOT_EQUALS|146000d|146000d|false",
            "GREATER_THAN|109500d|146000d|true",
            "GREATER_THAN|146000d|109500d|false",
            "GREATER_THAN_OR_EQUAL_TO|146000d|146000d|true",
            "LESS_THAN|146000d|109500d|true",
            "LESS_THAN|109500d|146000d|false",
            "LESS_THAN|109500d|1h|true",
            "GREATER_THAN|109500d|1h|false",
            "BETWEEN|109500d,146000d|120000d|true",
            "BETWEEN|109500d,120000d|146000d|false",
            // The longest that an index holds, to the nanosecond, is not a longer one.
            "EQUALS|9223372036854775807ns|109500d|false",
            "EQUALS|9223372036854775807ns|9223372036854775807ns|true",
            "LESS_THAN|109500d|9223372036854775807ns|true"})
    void durationLongerThanAnIndexHolds(final Condition condition,
                                        final String value,
                                        final String event,
                                        final boolean expected) {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field("Duration").condition(condition).value(value).build())
                .build());
        final List<FieldValue> row = List.of(new FieldValue(
                LuceneIndexField.builder()
                        .fldName("Duration")
                        .fldType(FieldType.DURATION)
                        .indexed(true)
                        .stored(true)
                        .build(),
                FieldValueReader.read(FieldType.DURATION, event)));

        assertThat(index().match(rule, row)).isEqualTo(expected);
    }

    // An event with a duration that is longer than an index holds has a value, so is not null, and an event with
    // two values of the field is found if either meets the term, whether by the keys or by Stroom's check.
    @Test
    void durationLongerThanAnIndexHoldsIsAValue() {
        final LuceneIndexField field = LuceneIndexField.builder()
                .fldName("Duration")
                .fldType(FieldType.DURATION)
                .indexed(true)
                .stored(true)
                .build();
        final List<FieldValue> longEvent = List.of(
                new FieldValue(field, FieldValueReader.read(FieldType.DURATION, "146000d")));
        final List<FieldValue> twoValues = List.of(
                new FieldValue(field, FieldValueReader.read(FieldType.DURATION, "1h")),
                new FieldValue(field, FieldValueReader.read(FieldType.DURATION, "146000d")));

        assertThat(index().match(durationRule(Condition.IS_NULL, null), longEvent)).isFalse();
        assertThat(index().match(durationRule(Condition.IS_NOT_NULL, null), longEvent)).isTrue();
        assertThat(index().match(durationRule(Condition.EQUALS, "1h"), twoValues)).isTrue();
        assertThat(index().match(durationRule(Condition.EQUALS, "146000d"), twoValues)).isTrue();
        assertThat(index().match(durationRule(Condition.GREATER_THAN, "109500d"), twoValues)).isTrue();
        assertThat(index().match(durationRule(Condition.LESS_THAN, "109500d"), twoValues)).isTrue();
        assertThat(index().match(durationRule(Condition.EQUALS, "109500d"), twoValues)).isFalse();
        assertThat(index().match(durationRule(Condition.BETWEEN, "2h,109500d"), twoValues)).isFalse();
    }

    private static SearchRequest durationRule(final Condition condition, final String value) {
        return rule(ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field("Duration").condition(condition).value(value).build())
                .build());
    }

    // A rule that can't be read is warned of and matches nothing, as a rule of another type of field is.
    @Test
    void typedValueThatCantBeReadMatchesNothing() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addTerm(ExpressionTerm.equals("Duration", "an hour"))
                .build());

        assertThat(index().match(rule, typedRow(1))).isFalse();
    }

    private static TypedCase typed(final String name,
                                   final String field,
                                   final Condition condition,
                                   final String value,
                                   final Integer... rows) {
        return new TypedCase(name, field, condition, value, List.of(rows));
    }

    private static List<FieldValue> typedRow(final int row) {
        final List<String> values = switch (row) {
            case 1 -> List.of("1h", "2026-01-01", "192.168.0.1", "0.1");
            case 2 -> List.of("90m", "2026-06-30", "10.0.0.1", "0.30000000000000000001");
            case 3 -> List.of("1500ms", "1969-12-31", "2001:db8::1", "-5");
            default -> List.of("-2s", "", "::ffff:10.0.0.2", "");
        };
        final List<FieldType> types = List.of(FieldType.DURATION, FieldType.DAY, FieldType.IPV4_ADDRESS,
                FieldType.DECIMAL);
        final List<String> names = List.of("Duration", "Day", "Ip", "Decimal");
        return Stream.of(0, 1, 2, 3)
                .map(i -> new FieldValue(
                        LuceneIndexField.builder()
                                .fldName(names.get(i))
                                .fldType(types.get(i))
                                .indexed(true)
                                .stored(true)
                                .build(),
                        FieldValueReader.read(types.get(i), values.get(i))))
                .toList();
    }

    private static LuceneMemoryIndex index() {
        return new LuceneMemoryIndex(
                new SearchExpressionQueryBuilderFactory(null, SearchConfig::new, () -> null),
                FieldFactory::new);
    }

    private static SearchRequest rule(final ExpressionOperator expression) {
        return new SearchRequest(
                null,
                new QueryKey("rule"),
                Query.builder().dataSource(new DocRef("Index", "index")).expression(expression).build(),
                List.of(),
                DateTimeSettings.builder().build(),
                false);
    }

    private static List<FieldValue> event(final String feed, final String userId) {
        return List.of(
                new FieldValue(LuceneIndexField.createField("Feed"), ValString.create(feed)),
                new FieldValue(LuceneIndexField.createField("UserId"), ValString.create(userId)));
    }

    @Test
    void conditionItemThatUsesNoFieldIsWorkedOut() {
        final SearchRequest never = rule(ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder().expression("1 = 2").build())
                .build());
        final SearchRequest always = rule(ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder().expression("1 = 1").build())
                .build());
        final LuceneMemoryIndex index = index();

        assertThat(index.match(never, event("A", "bob"))).isFalse();
        assertThat(index().match(always, event("A", "bob"))).isTrue();
    }

    @Test
    void valueThatCouldNotBeReadIsNull() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder()
                        .expression("UserId is null")
                        .fields(List.of("UserId"))
                        .build())
                .build());
        final List<FieldValue> event = List.of(
                new FieldValue(LuceneIndexField.createField("Feed"), ValString.create("A")),
                new FieldValue(LuceneIndexField.createField("UserId"), null));

        assertThat(index().match(rule, event)).isTrue();
    }

    // An event matches if the check passes for any of the values of a field it has more than once, as the index
    // finds it if any of them matches.
    @Test
    void conditionPassesForAnyValueOfAFieldThatTheEventHasMoreThanOnce() {
        final SearchRequest rule = rule(ExpressionOperator.builder().addItem(USER_IS_BOB).build());
        final List<FieldValue> bobFirst = List.of(
                new FieldValue(LuceneIndexField.createField("UserId"), ValString.create("bob")),
                new FieldValue(LuceneIndexField.createField("UserId"), ValString.create("jo")));
        final List<FieldValue> bobSecond = List.of(
                new FieldValue(LuceneIndexField.createField("UserId"), ValString.create("jo")),
                new FieldValue(LuceneIndexField.createField("UserId"), ValString.create("bob")));
        final List<FieldValue> noBob = List.of(
                new FieldValue(LuceneIndexField.createField("UserId"), ValString.create("jo")),
                new FieldValue(LuceneIndexField.createField("UserId"), ValString.create("al")));
        final LuceneMemoryIndex index = index();

        assertThat(index.match(rule, bobFirst)).isTrue();
        assertThat(index.match(rule, bobSecond)).isTrue();
        assertThat(index.match(rule, noBob)).isFalse();
    }

    // A typed != on a field that no event has yet is checked, so an event without it isn't found.
    @Test
    void typedNotEqualsOnAFieldNotYetSeenFindsNoEventWithoutIt() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field("Port").condition(Condition.NOT_EQUALS).literal("5").build())
                .build());

        assertThat(index().match(rule, event("A", "a"))).isFalse();
    }

    @Test
    void conditionThatCanNotBeReadMatchesNoEvent() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder()
                        .expression("UserId = = 'a'")
                        .fields(List.of("UserId"))
                        .build())
                .build());
        final LuceneMemoryIndex index = index();

        assertThat(index.match(rule, event("A", "a"))).isFalse();
        assertThat(index.match(rule, event("A", "a"))).isFalse();
    }

    @Test
    void partWithNoConditionCanMatchAnEventWithNothingIndexed() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder().expression("1 = 1").build())
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(ExpressionTerm.equals("Feed", "X"))
                        .build())
                .build());

        assertThat(index().match(rule, List.of())).isTrue();
    }

    @Test
    void conditionIsGivenTheFieldsThatItsTextUses() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder().expression("lowerCase(UserId) = 'bob'").build())
                .build());
        final LuceneMemoryIndex index = index();

        assertThat(index.match(rule, event("A", "BOB"))).isTrue();
        assertThat(index.match(rule, event("A", "jo"))).isFalse();
    }

    @Test
    void notOfSeveralChildrenMatchesWhereNoneOfThemDoes() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(ExpressionTerm.equals("Feed", "A"))
                        .addItem(USER_IS_BOB)
                        .build())
                .build());
        final LuceneMemoryIndex index = index();

        assertThat(index.match(rule, event("B", "jo"))).isTrue();
        assertThat(index.match(rule, event("A", "jo"))).isFalse();
        assertThat(index.match(rule, event("B", "bob"))).isFalse();
    }

    /// Runs the table of cases of data sources, `sources.md`, against Lucene in memory, as events of streaming rules
    /// are matched, with the text field indexed by each analyser, with case and without where the analyser has the
    /// choice. Lucene can only narrow a condition on text that an analyser splits or changes, and Stroom checks what
    /// it narrows, from the event's values, so each case finds just its rows.
    ///
    /// Each case finds just its rows, for each analyser of the text field.
    ///
    /// @return The tests of each analyser.
    @TestFactory
    Stream<DynamicContainer> sourceCases() {
        final List<SourceRow> rows = SourceCases.rows();
        final List<SourceCase> cases = SourceCases.cases();
        return analysers().map(text -> DynamicContainer.dynamicContainer(describe(text), cases.stream()
                .map(sourceCase -> DynamicTest.dynamicTest(describe(text) + ": " + sourceCase.name(),
                        () -> testCase(sourceCase, rows, text)))));
    }

    private static void testCase(final SourceCase sourceCase, final List<SourceRow> rows, final LuceneIndexField text) {
        Assumptions.assumeThat(sourceCase.isDue()).as(sourceCase.c().due()).isTrue();
        // Has of an analysed field finds the words that its analyser makes, which for these rows are has's own
        // words only if it lowers case and splits at what isn't a letter, as hasFindsTheAnalysersWords shows.
        Assumptions.assumeThat(!usesHas(sourceCase.expression()) || splitsAsHasDoes(text))
                .as("Has of a field analysed by %s finds the analyser's words", describe(text))
                .isTrue();
        final SearchRequest request = new SearchRequest(
                null,
                new QueryKey("cases"),
                Query.builder()
                        .dataSource(new DocRef("Index", SourceCases.DATA_SOURCE))
                        .expression(sourceCase.expression())
                        .build(),
                List.of(),
                SourceCases.dateTimeSettings(),
                false);
        final LuceneMemoryIndex index = new LuceneMemoryIndex(
                new SearchExpressionQueryBuilderFactory(null, SearchConfig::new, () -> null),
                FieldFactory::new);
        SourceCases.assertFindsExactly(sourceCase,
                SourceCases.matching(rows, row -> index.match(request, fieldValues(row, text))));
    }

    // Has of an analysed field finds the words of its analyser, with its case, so the rows that has finds of text
    // depend on the analyser, as they do in an index; a keyword field has it checked by Stroom.
    @Test
    void hasFindsTheAnalysersWords() {
        final List<SourceRow> rows = SourceCases.rows();
        final ExpressionOperator hasApple = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field(SourceCases.NAME)
                        .condition(Condition.HAS)
                        .literal("'apple'")
                        .build())
                .build();

        // A case-sensitive analyser doesn't find Apple, and one that splits at spaces doesn't find apple*.
        assertThat(rowsFound(hasApple, rows, text(AnalyzerType.ALPHA_NUMERIC, true))).containsExactly(1, 3, 4, 9);
        assertThat(rowsFound(hasApple, rows, text(AnalyzerType.WHITESPACE, false))).containsExactly(1, 3, 9);
        assertThat(rowsFound(hasApple, rows, text(AnalyzerType.ALPHA_NUMERIC, false)))
                .containsExactly(1, 2, 3, 4, 9);
        assertThat(rowsFound(hasApple, rows, text(AnalyzerType.KEYWORD, true))).containsExactly(1, 2, 3, 4, 9);
    }

    // The numbers of the rows of the table of sources that a rule matches.
    private static Set<Integer> rowsFound(final ExpressionOperator where,
                                           final List<SourceRow> rows,
                                           final LuceneIndexField text) {
        final SearchRequest request = new SearchRequest(
                null,
                new QueryKey("has"),
                Query.builder()
                        .dataSource(new DocRef("Index", SourceCases.DATA_SOURCE))
                        .expression(where)
                        .build(),
                List.of(),
                SourceCases.dateTimeSettings(),
                false);
        final LuceneMemoryIndex index = new LuceneMemoryIndex(
                new SearchExpressionQueryBuilderFactory(null, SearchConfig::new, () -> null),
                FieldFactory::new);
        return SourceCases.matching(rows, row -> index.match(request, fieldValues(row, text)));
    }

    // Whether a where has a term of has or has_cs.
    private static boolean usesHas(final ExpressionOperator where) {
        return where.containsTerm(term -> TypedTerms.isHas(term.getCondition()));
    }

    // Whether an analyser makes the words that has does of the rows of the table: a keyword field is checked by
    // Stroom, and an analyser that lowers case and splits at what isn't a letter or a digit makes them.
    private static boolean splitsAsHasDoes(final LuceneIndexField text) {
        return switch (text.getAnalyzerType()) {
            case KEYWORD -> true;
            case ALPHA, ALPHA_NUMERIC, STANDARD, STOP -> !text.isCaseSensitive();
            default -> false;
        };
    }

    // The value of each field of a row, with null for none, as an event's values are given.
    private static List<FieldValue> fieldValues(final SourceRow row, final LuceneIndexField text) {
        return SourceCases.FIELDS.stream()
                .map(field -> {
                    final Val value = row.get(field.getFldName());
                    return new FieldValue(indexField(field, text), value.type().isNull()
                            ? null
                            : value);
                })
                .toList();
    }

    private static LuceneIndexField indexField(final QueryField field, final LuceneIndexField text) {
        return switch (field.getFldType()) {
            case TEXT -> text;
            case DATE -> LuceneIndexField.builder()
                    .fldName(field.getFldName())
                    .fldType(FieldType.DATE)
                    .build();
            default -> LuceneIndexField.builder()
                    .fldName(field.getFldName())
                    .fldType(field.getFldType())
                    .analyzerType(AnalyzerType.NUMERIC)
                    .build();
        };
    }

    // The text field indexed by each analyser, with case and without where the analyser has the choice.
    private static Stream<LuceneIndexField> analysers() {
        return Stream.of(AnalyzerType.values())
                .flatMap(type -> switch (type) {
                    case KEYWORD, ALPHA, ALPHA_NUMERIC -> Stream.of(text(type, true), text(type, false));
                    default -> Stream.of(text(type, false));
                });
    }

    private static LuceneIndexField text(final AnalyzerType type, final boolean caseSensitive) {
        return LuceneIndexField.builder()
                .fldName(SourceCases.NAME)
                .fldType(FieldType.TEXT)
                .analyzerType(type)
                .caseSensitive(caseSensitive)
                .build();
    }

    private static String describe(final LuceneIndexField text) {
        return text.getAnalyzerType().getDisplayValue() + (text.isCaseSensitive()
                ? ", with case"
                : "");
    }


    // --------------------------------------------------------------------------------


    private record TypedCase(String name, String field, Condition condition, String value, List<Integer> rows) {

    }
}
