/*
 * Copyright 2017 Crown Copyright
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

package stroom.expression.matcher;

import stroom.data.shared.StreamTypeNames;
import stroom.dictionary.api.WordListProvider;
import stroom.dictionary.shared.DictionaryDoc;
import stroom.docref.DocRef;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.UserTimeZone;
import stroom.query.api.UserTimeZone.Use;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.cases.SourceCases;
import stroom.query.language.cases.SourceCases.SourceCase;
import stroom.query.language.cases.SourceCases.SourceRow;

import org.assertj.core.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * This ought to behave in a consistent way with CommonExpressionMapper
 */
@ExtendWith(MockitoExtension.class)
class TestExpressionMatcher {

    @Mock
    private WordListProvider mockWordListProvider;

    public static final QueryField FEED = QueryField.createDocRefByUniqueName("Feed", "Feed");
    private static final QueryField TYPE = QueryField.createText("Type");
    private static final QueryField FRUIT = QueryField.createText("Fruit");
    private static final Map<String, QueryField> FIELD_MAP = Map.of(
            FEED.getFldName(),
            FEED,
            TYPE.getFldName(),
            TYPE);

    // They have no value, as StroomQL makes them.
    @Test
    void nullConditionsNeedNoValue() {
        final Map<String, Object> attributeMap = new HashMap<>();
        attributeMap.put(TYPE.getFldName(), "type");
        for (final String value : Arrays.asList("", null, "x")) {
            for (final QueryField field : List.of(TYPE, FEED)) {
                final boolean isNull = field == FEED;
                test(attributeMap, nullTerm(field, Condition.IS_NULL, value), isNull);
                test(attributeMap, nullTerm(field, Condition.IS_NOT_NULL, value), !isNull);
            }
        }
    }

    private static ExpressionOperator nullTerm(final QueryField field, final Condition condition, final String value) {
        return ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field(field.getFldName())
                        .condition(condition)
                        .value(value)
                        .build())
                .build();
    }

    // A term with a literal is worked out by the rules of expressions, so = is exact, and a term without one keeps
    // its old meaning.
    @Test
    void aTypedTermIsExact() {
        final Map<String, Object> attributeMap = Map.of(TYPE.getFldName(), "Raw Events");

        test(attributeMap, typedType(Condition.EQUALS, "'Raw Events'"), true);
        test(attributeMap, typedType(Condition.EQUALS, "'raw events'"), false);
        test(attributeMap, typedType(Condition.IN, "('a, b', 'Raw Events')"), true);
    }

    // An item without the field has no value, which is null for a typed term, so neither it nor not of it matches,
    // where an untyped term refuses it.
    @Test
    void aTypedTermOfAMissingValueIsNull() {
        final Map<String, Object> attributeMap = Map.of();

        test(attributeMap, typedType(Condition.NOT_EQUALS, "'x'"), false);
        test(attributeMap, ExpressionOperator.builder()
                .op(Op.NOT)
                .addTerm(typedTerm(Condition.EQUALS, "'x'"))
                .build(), false);
    }

    // Null or true is true, and null and false is false, as in SQL.
    @Test
    void nullsInAndAndOr() {
        final Map<String, Object> attributeMap = Map.of(FRUIT.getFldName(), "apple");
        final Map<String, QueryField> fields = Map.of(TYPE.getFldName(), TYPE, FRUIT.getFldName(), FRUIT);
        final ExpressionMatcher matcher = new ExpressionMatcher(fields, null, null, DateTimeSettings.builder().build());
        final ExpressionTerm isNull = typedTerm(Condition.EQUALS, "'x'");
        final ExpressionTerm isTrue = ExpressionTerm.builder()
                .field(FRUIT.getFldName())
                .condition(Condition.EQUALS)
                .literal("'apple'")
                .build();

        assertThat(matcher.match(attributeMap, ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(isNull)
                .addTerm(isTrue)
                .build())).isTrue();
        assertThat(matcher.match(attributeMap, ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(ExpressionOperator.builder().op(Op.AND).addTerm(isNull).addTerm(isTrue).build())
                .build())).isFalse();
    }

    // A value of another kind than the literal's is an error, which has nowhere to be reported, so the item doesn't
    // match, under not too, and the error is logged.
    @Test
    void anErrorDoesNotMatch() {
        final QueryField count = QueryField.createText("Count");
        final ExpressionMatcher matcher = new ExpressionMatcher(Map.of("Count", count), null, null,
                DateTimeSettings.builder().build());
        final ExpressionTerm compare = ExpressionTerm.builder()
                .field("Count")
                .condition(Condition.EQUALS)
                .literal("5")
                .build();

        assertThat(matcher.match(Map.of("Count", "5"), ExpressionOperator.builder().addTerm(compare).build()))
                .isFalse();
        assertThat(matcher.match(Map.of("Count", "5"), ExpressionOperator.builder()
                .op(Op.NOT)
                .addTerm(compare)
                .build())).isFalse();
    }

    // Once an and or an or is decided, an untyped part isn't worked out, as before, so one whose attribute is
    // missing doesn't throw; a typed part still is, so that its error is reported.
    @Test
    void aDecidedTreeWorksOutOnlyWhatCanBeAnError() {
        final ExpressionMatcher matcher = new ExpressionMatcher(Map.of(
                "Feed", QueryField.createText("Feed"),
                "Component", QueryField.createText("Component"),
                "Count", QueryField.createText("Count")), null, null, DateTimeSettings.builder().build());
        final ExpressionTerm feedIsA = ExpressionTerm.builder()
                .field("Feed")
                .condition(Condition.EQUALS)
                .value("A")
                .build();
        final ExpressionTerm feedIsX = ExpressionTerm.builder()
                .field("Feed")
                .condition(Condition.EQUALS)
                .value("X")
                .build();
        final ExpressionTerm componentIsB = ExpressionTerm.builder()
                .field("Component")
                .condition(Condition.EQUALS)
                .value("B")
                .build();
        final ExpressionTerm countIsFive = ExpressionTerm.builder()
                .field("Count")
                .condition(Condition.EQUALS)
                .literal("5")
                .build();
        final Map<String, Object> noComponent = Map.of("Feed", "A", "Count", "5");

        assertThat(matcher.match(noComponent, ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(feedIsA)
                .addTerm(componentIsB)
                .build())).isTrue();
        assertThat(matcher.match(noComponent, ExpressionOperator.builder()
                .addTerm(feedIsX)
                .addTerm(componentIsB)
                .build())).isFalse();
        assertThat(matcher.match(noComponent, ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(feedIsA)
                .addTerm(countIsFive)
                .build())).isFalse();
    }

    // A typed part after an and or an or is decided that can't be worked out at all, as of a field the matcher
    // doesn't know, is an error, which doesn't match, rather than thrown.
    @Test
    void aDecidedTreeHasAnErrorForAPartThatCantBeWorkedOut() {
        final ExpressionMatcher matcher = new ExpressionMatcher(Map.of("Feed", QueryField.createText("Feed")),
                null, null, DateTimeSettings.builder().build());
        final ExpressionOperator feedOrUnknown = ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(ExpressionTerm.builder().field("Feed").condition(Condition.EQUALS).value("X").build())
                .addTerm(ExpressionTerm.builder().field("Unknown").condition(Condition.EQUALS).literal("'a'").build())
                .build();

        assertThat(matcher.match(Map.of("Feed", "X"), feedOrUnknown)).isFalse();
        assertThatThrownBy(() -> matcher.match(Map.of("Feed", "Y"), feedOrUnknown))
                .hasMessageContaining("Unknown");
    }

    private static ExpressionTerm typedTerm(final Condition condition, final String literal) {
        return ExpressionTerm.builder()
                .field(TYPE.getFldName())
                .condition(condition)
                .literal(literal)
                .build();
    }

    private static ExpressionOperator typedType(final Condition condition, final String literal) {
        return ExpressionOperator.builder().addTerm(typedTerm(condition, literal)).build();
    }

    @Test
    void testSimpleMatch_match() {
        test(createAttributeMap(), createExpression(Op.AND, "TEST_FEED"), true);
    }

    @Test
    void testSimpleMatch_noMatch() {
        test(createAttributeMap(), createExpression(Op.AND, "XXX"), false);
    }

    @Test
    void testEnabledState() {
        // TEST_FEED term is disabled so there should be no match
        final ExpressionOperator.Builder builder = ExpressionOperator.builder().op(Op.OR);
        builder.addTextTerm(FEED, Condition.EQUALS, "FOO");
        final ExpressionTerm disabledTerm = ExpressionTerm.builder()
                .field(FEED.getFldName())
                .condition(Condition.EQUALS)
                .value("TEST_FEED")
                .enabled(false)
                .build();
        builder.addTerm(disabledTerm);
        final ExpressionOperator expressionOperator = builder.build();

        test(createAttributeMap(), expressionOperator, false);
    }

    @TestFactory
    List<DynamicTest> makeEmptyOpTests() {
        return Arrays.stream(ExpressionOperator.Op.values())
                .map(opType -> DynamicTest.dynamicTest(opType.getDisplayValue(), () -> {
                    final ExpressionOperator expressionOperator = ExpressionOperator.builder().op(opType).build();

                    test(createAttributeMap(), expressionOperator, true);
                }))
                .collect(Collectors.toList());
    }

    @TestFactory
    List<DynamicTest> makeDisabledEmptyOpTests() {
        return Arrays.stream(ExpressionOperator.Op.values())
                .map(opType -> DynamicTest.dynamicTest(opType.getDisplayValue(), () -> {
                    final ExpressionOperator expressionOperator = ExpressionOperator.builder()
                            .op(opType)
                            .enabled(false)
                            .build();

                    test(createAttributeMap(), expressionOperator, true);
                }))
                .collect(Collectors.toList());
    }

    @Test
    void testLeadingWildcardMatch() {
        test(createAttributeMap(), createExpression(Op.AND, "*FEED"), true);
    }

    @Test
    void testTrailingWildcardMatch() {
        test(createAttributeMap(), createExpression(Op.AND, "TEST*"), true);
    }

    @Test
    void testNotMatch() {
        test(createAttributeMap(), createExpression(Op.NOT, "TEST_FEED"), false);
    }

    @Test
    void testMatchAll() {
        test(createAttributeMap(), ExpressionOperator.builder().build(), true);
    }

    @Test
    void testRootDisabled() {
        final ExpressionOperator rootOp = ExpressionOperator.builder()
                .op(Op.AND)
                .enabled(false)
                .build();

        test(createAttributeMap(), rootOp, true);
    }

    @Test
    void testMatchNone1() {
        // Null expression same as match all
        test(createAttributeMap(), null, true);
    }

    @Test
    void testMatchNone2() {
        test(createAttributeMap(),
                ExpressionOperator.builder()
                        .enabled(false)
                        .build(),
                true);
    }

    @Test
    void testInDictionary() {
        final DocRef docRef = DictionaryDoc.buildDocRef()
                .randomUuid()
                .name("foo")
                .build();

        final ExpressionMatcher expressionMatcher = new ExpressionMatcher(
                Map.of(FRUIT.getFldName(), FRUIT),
                mockWordListProvider,
                null,
                DateTimeSettings.builder()
                        .timeZone(UserTimeZone.builder()
                                .use(Use.UTC)
                                .build())
                        .build());

        Mockito.when(mockWordListProvider.getWords(Mockito.eq(docRef)))
                .thenReturn(new String[]{
                        "banana",
                        "orange",
                        "apple",
                        "kiwi fruit"});

        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field(FRUIT.getFldName())
                        .condition(Condition.IN_DICTIONARY)
                        .docRef(docRef)
                        .build())
                .build();

        final boolean match = expressionMatcher.match(
                Map.of(FRUIT.getFldName(), "orange"),
                expression);
        assertThat(match)
                .isTrue();

        // This probably ought to work, but stroom.expression.matcher.ExpressionMatcher#isIn
        // is splitting dictionary lines on spaces
//        match = expressionMatcher.match(
//                Map.of(FRUIT.getName(), "kiwi fruit"),
//                expression);
//        assertThat(match)
//                .isTrue();
    }

    // A date term is worked out once for many rows, and a function in it with commas is kept whole.
    @Test
    void testDateTerms() {
        final QueryField time = QueryField.createDate("Time");
        final ExpressionMatcher expressionMatcher = new ExpressionMatcher(
                Map.of(time.getFldName(), time),
                null,
                null,
                DateTimeSettings.builder()
                        .referenceTime(Instant.parse("2024-07-01T09:30:00Z").toEpochMilli())
                        .build());
        final ExpressionOperator between = ExpressionOperator.builder()
                .addTerm(time.getFldName(), Condition.BETWEEN, "floorTime(now(), 1h), now()")
                .build();
        final ExpressionOperator in = ExpressionOperator.builder()
                .addTerm(time.getFldName(), Condition.IN, "floorTime(now(), 1h), now()")
                .build();
        final ExpressionOperator after = ExpressionOperator.builder()
                .addTerm(time.getFldName(), Condition.GREATER_THAN, "now() - 1h")
                .build();

        for (int i = 0; i < 3; i++) {
            assertThat(expressionMatcher.match(timeAt(time, "2024-07-01T09:15:00Z"), between)).isTrue();
            assertThat(expressionMatcher.match(timeAt(time, "2024-07-01T08:59:59Z"), between)).isFalse();
            assertThat(expressionMatcher.match(timeAt(time, "2024-07-01T09:00:00Z"), in)).isTrue();
            assertThat(expressionMatcher.match(timeAt(time, "2024-07-01T09:15:00Z"), in)).isFalse();
            assertThat(expressionMatcher.match(timeAt(time, "2024-07-01T08:31:00Z"), after)).isTrue();
            assertThat(expressionMatcher.match(timeAt(time, "2024-07-01T08:29:00Z"), after)).isFalse();
        }
    }

    // A matcher that outlives a search, as one of a processor filter or a retention rule does, is given no time zone,
    // so its context zone is UTC, whatever the zone of the server.
    @Test
    void matcherWithNoSettingsIsInUtc() {
        final QueryField time = QueryField.createDate("Time");
        final TimeZone serverZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"));
        try {
            final ExpressionMatcher expressionMatcher = new ExpressionMatcher(Map.of(time.getFldName(), time));
            final ExpressionOperator after = ExpressionOperator.builder()
                    .addTerm(time.getFldName(), Condition.GREATER_THAN_OR_EQUAL_TO, "datetime('2024-07-01T09:00')")
                    .build();
            final ExpressionOperator day = ExpressionOperator.builder()
                    .addTerm(time.getFldName(), Condition.GREATER_THAN_OR_EQUAL_TO, "date('2024-07-01')")
                    .build();

            assertThat(expressionMatcher.match(timeAt(time, "2024-07-01T09:00:00Z"), after)).isTrue();
            assertThat(expressionMatcher.match(timeAt(time, "2024-07-01T08:59:59Z"), after)).isFalse();
            assertThat(expressionMatcher.match(timeAt(time, "2024-07-01T00:00:00Z"), day)).isTrue();
            assertThat(expressionMatcher.match(timeAt(time, "2024-06-30T23:59:59Z"), day)).isFalse();
        } finally {
            TimeZone.setDefault(serverZone);
        }
    }

    private static Map<String, Object> timeAt(final QueryField time, final String instant) {
        return Map.of(time.getFldName(), Instant.parse(instant).toEpochMilli());
    }

    private void test(final Map<String, Object> attributeMap,
                      final ExpressionOperator expression,
                      final boolean outcome) {
        final ExpressionMatcher expressionMatcher = new ExpressionMatcher(
                FIELD_MAP,
                null,
                null,
                DateTimeSettings.builder().build());
        assertThat(expressionMatcher.match(attributeMap, expression))
                .isEqualTo(outcome);
    }

    private ExpressionOperator createExpression(final Op op, final String feedName) {
        final ExpressionOperator.Builder builder = ExpressionOperator.builder().op(op);
        builder.addTextTerm(FEED, Condition.EQUALS, feedName);
        return builder.build();
    }

    private Map<String, Object> createAttributeMap() {
        final Map<String, Object> attributeMap = new HashMap<>();
        attributeMap.put(FEED.getFldName(), "TEST_FEED");
        attributeMap.put(TYPE.getFldName(), StreamTypeNames.RAW_EVENTS);
        return attributeMap;
    }

    // A field of durations is matched by its milliseconds, as a store of data holds them, and a term's value can be
    // a duration or a number of milliseconds, as it was when the field was a long.
    @Test
    void durationTermIsMatchedByItsMilliseconds() {
        final QueryField duration = QueryField.createDuration("Duration");
        final ExpressionMatcher matcher = new ExpressionMatcher(Map.of("Duration", duration));

        assertThat(matcher.match(Map.of("Duration", 3_600_000L), ExpressionOperator.builder()
                .addTerm("Duration", Condition.EQUALS, "1h")
                .build())).isTrue();
        assertThat(matcher.match(Map.of("Duration", 3_600_000L), ExpressionOperator.builder()
                .addTerm("Duration", Condition.EQUALS, "3600000")
                .build())).isTrue();
        assertThat(matcher.match(Map.of("Duration", 3_600_000L), ExpressionOperator.builder()
                .addTerm("Duration", Condition.GREATER_THAN, "30m")
                .build())).isTrue();
        assertThat(matcher.match(Map.of("Duration", 3_600_000L), ExpressionOperator.builder()
                .addTerm("Duration", Condition.LESS_THAN, "PT30M")
                .build())).isFalse();
        assertThat(matcher.match(Map.of("Duration", 3_600_000L), ExpressionOperator.builder()
                .addTerm("Duration", Condition.BETWEEN, "30m,2h")
                .build())).isTrue();
        assertThat(matcher.match(Map.of("Duration", 1_000L), ExpressionOperator.builder()
                .addTerm("Duration", Condition.EQUALS, "1e3")
                .build())).isTrue();
    }

    // A field held in milliseconds can't compare part of one, so a duration with part of one is refused.
    @Test
    void durationWithPartOfAMillisecondIsRefused() {
        final ExpressionMatcher matcher = new ExpressionMatcher(Map.of("Duration", QueryField.createDuration(
                "Duration")));

        assertThatThrownBy(() -> matcher.match(Map.of("Duration", 1L), ExpressionOperator.builder()
                .addTerm("Duration", Condition.GREATER_THAN_OR_EQUAL_TO, "1500us")
                .build()))
                .hasMessageContaining("The duration '1500us' has part of a millisecond");
        assertThat(matcher.match(Map.of("Duration", 2L), ExpressionOperator.builder()
                .addTerm("Duration", Condition.GREATER_THAN_OR_EQUAL_TO, "2000us")
                .build())).isTrue();
    }

    // An IP address is matched by its bytes, as every other source finds it.
    @Test
    void ipAddressIsMatchedByItsAddress() {
        final ExpressionMatcher matcher = new ExpressionMatcher(Map.of("Ip", QueryField.createIpV4Address("Ip")));

        assertThat(matchesIp(matcher, "10.0.0.1", Condition.EQUALS, "10.0.0.1")).isTrue();
        assertThat(matchesIp(matcher, "10.0.0.1", Condition.EQUALS, "::ffff:10.0.0.1")).isTrue();
        assertThat(matchesIp(matcher, "10.0.0.10", Condition.GREATER_THAN, "10.0.0.9")).isTrue();
        assertThat(matchesIp(matcher, "10.0.0.2", Condition.NOT_EQUALS, "10.0.0.1")).isTrue();
        assertThat(matchesIp(matcher, "10.0.0.2", Condition.IN, "10.0.0.1, 10.0.0.2")).isTrue();
        assertThat(matchesIp(matcher, "192.168.1.77", Condition.EQUALS, "192.168.1.0/24")).isTrue();
        assertThat(matchesIp(matcher, "192.168.2.1", Condition.EQUALS, "192.168.1.0/24")).isFalse();
        // An attribute that isn't an address meets no condition of one.
        assertThat(matchesIp(matcher, "unknown", Condition.EQUALS, "10.0.0.1")).isFalse();
        assertThatThrownBy(() -> matchesIp(matcher, "10.0.0.1", Condition.EQUALS, "10.0.0.256"))
                .hasMessageContaining("'10.0.0.256' can't be read as an IP address");
    }

    private static boolean matchesIp(final ExpressionMatcher matcher,
                                     final String attribute,
                                     final Condition condition,
                                     final String value) {
        return matcher.match(Map.of("Ip", attribute), ExpressionOperator.builder()
                .addTerm("Ip", condition, value)
                .build());
    }

    // Only a field of durations reads a duration, so 10m on a long field isn't 10 minutes.
    @Test
    void longFieldDoesNotReadADuration() {
        final ExpressionMatcher matcher = new ExpressionMatcher(Map.of("Size", QueryField.createLong("Size")));

        assertThatThrownBy(() -> matcher.match(Map.of("Size", 700_000L), ExpressionOperator.builder()
                .addTerm("Size", Condition.GREATER_THAN, "10m")
                .build()))
                .hasMessageContaining("Expected a numeric value");
        assertThat(matcher.match(Map.of("Size", 700_000L), ExpressionOperator.builder()
                .addTerm("Size", Condition.GREATER_THAN, "6e5")
                .build())).isTrue();
    }

    @Test
    void conditionIsWorkedOutFromTheValuesOfItsFields() {
        final Map<String, QueryField> fieldMap = Map.of(
                "Type", TYPE,
                "Size", QueryField.createLong("Size"),
                "Time", QueryField.createDate("Time"));
        final ExpressionMatcher matcher = new ExpressionMatcher(fieldMap);
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder()
                        .expression("lowerCase(Type) = 'raw' and Size * 2 > 10 "
                                    + "and Time > datetime('2024-01-01T00:00:00Z')")
                        .fields(List.of("Type", "Size", "Time"))
                        .build())
                .build();
        final long time = Instant.parse("2024-06-01T00:00:00Z").toEpochMilli();

        assertThat(matcher.match(Map.of("Type", "RAW", "Size", 6L, "Time", time), expression)).isTrue();
        assertThat(matcher.match(Map.of("Type", "RAW", "Size", "6", "Time", "2024-06-01T00:00:00.000Z"),
                expression)).isTrue();
        assertThat(matcher.match(Map.of("Type", "RAW", "Size", 5L, "Time", time), expression)).isFalse();
        // A value that is missing is null, so the condition isn't true.
        assertThat(matcher.match(Map.of("Size", 6L, "Time", time), expression)).isFalse();
    }

    @Test
    void conditionReadsDataDatesInUtcAndNotAsDateTerms() {
        final Map<String, QueryField> fieldMap = Map.of("Time", QueryField.createDate("Time"));
        final ExpressionMatcher matcher = new ExpressionMatcher(fieldMap, null, null, DateTimeSettings.builder()
                .timeZone(UserTimeZone.builder().use(Use.OFFSET).offsetHours(5).build())
                .build());
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder()
                        .expression("Time = datetime('2024-06-01T00:00:00Z')")
                        .fields(List.of("Time"))
                        .build())
                .build();
        final ExpressionOperator isNull = ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder()
                        .expression("Time is null")
                        .fields(List.of("Time"))
                        .build())
                .build();

        // Data with no offset is in UTC, whatever the time zone of the query.
        assertThat(matcher.match(Map.of("Time", "2024-06-01T00:00:00"), expression)).isTrue();
        // Data that is a date term is not a date.
        assertThat(matcher.match(Map.of("Time", "now()"), isNull)).isTrue();
    }

    @Test
    void conditionHasAFloatAttributeAsAFloat() {
        final Map<String, QueryField> fieldMap = Map.of("Ratio", QueryField.createFloat("Ratio"));
        final ExpressionMatcher matcher = new ExpressionMatcher(fieldMap);
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder()
                        .expression("Ratio = 0.1")
                        .fields(List.of("Ratio"))
                        .build())
                .build();

        assertThat(matcher.match(Map.of("Ratio", 0.1F), expression)).isTrue();
    }

    @Test
    void conditionHasTextThatCanNotBeReadAsTheTypeOfItsFieldAsNull() {
        final Map<String, QueryField> fieldMap = Map.of(
                "Flag", QueryField.createBoolean("Flag"),
                "Size", QueryField.createLong("Size"));
        final ExpressionMatcher matcher = new ExpressionMatcher(fieldMap);
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder()
                        .expression("Flag is null and Size is null")
                        .fields(List.of("Flag", "Size"))
                        .build())
                .build();

        assertThat(matcher.match(Map.of("Flag", "yes", "Size", "12abc"), expression)).isTrue();
        assertThat(matcher.match(Map.of("Flag", "TRUE", "Size", "12abc"), expression)).isFalse();
    }

    @Test
    void conditionWithNoTextIsRefused() {
        final ExpressionMatcher matcher = new ExpressionMatcher(Map.of());
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder().build())
                .build();

        assertThatThrownBy(() -> matcher.match(Map.of(), expression))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("A condition has nothing written in it");
    }

    @Test
    void matcherThatFollowsTheClockMovesNowOn() throws InterruptedException {
        final ExpressionMatcher matcher = new ExpressionMatcher(Map.of("Time", QueryField.createDate("Time")));
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder()
                        .expression("now() > Time")
                        .fields(List.of("Time"))
                        .build())
                .build();
        final long soon = System.currentTimeMillis() + 300;

        assertThat(matcher.match(Map.of("Time", soon), expression)).isFalse();
        Thread.sleep(1_200);
        assertThat(matcher.match(Map.of("Time", soon), expression)).isTrue();
    }

    @Test
    void matcherGivenAReferenceTimeKeepsIt() {
        final ExpressionMatcher matcher = new ExpressionMatcher(
                Map.of("Time", QueryField.createDate("Time")),
                null,
                null,
                DateTimeSettings.builder().referenceTime(1_000L).build());
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder()
                        .expression("now() > Time")
                        .fields(List.of("Time"))
                        .build())
                .build();

        assertThat(matcher.match(Map.of("Time", 500L), expression)).isTrue();
        assertThat(matcher.match(Map.of("Time", 2_000L), expression)).isFalse();
    }

    /// Runs the table of cases of data sources, `sources.md`, against the matcher of the sources that test each row's
    /// attributes, as tasks and the results of analytic rules are, which must find just the rows of each case.
    ///
    /// Each case finds just its rows.
    ///
    /// @return A test for each case.
    @TestFactory
    Stream<DynamicTest> sourceCases() {
        final List<SourceRow> rows = SourceCases.rows();
        return SourceCases.cases()
                .stream()
                .map(sourceCase -> DynamicTest.dynamicTest(sourceCase.name(), () -> testCase(sourceCase, rows)));
    }

    private static void testCase(final SourceCase sourceCase, final List<SourceRow> rows) {
        Assumptions.assumeThat(sourceCase.isDue()).as(sourceCase.c().due()).isTrue();
        final Map<String, QueryField> fields = SourceCases.FIELDS.stream()
                .collect(Collectors.toMap(QueryField::getFldName, field -> field));
        final ExpressionMatcher matcher = new ExpressionMatcher(fields, null, null,
                SourceCases.dateTimeSettings());
        SourceCases.assertFindsExactly(sourceCase,
                SourceCases.matching(rows, row -> matcher.match(attributes(row), sourceCase.expression())));
    }

    // The attributes of a row, as a store of data holds them. A field with no value isn't an attribute.
    private static Map<String, Object> attributes(final SourceRow row) {
        final Map<String, Object> attributes = new HashMap<>();
        for (final QueryField field : SourceCases.FIELDS) {
            final Object value = row.plain(field.getFldName());
            if (value != null) {
                attributes.put(field.getFldName(), value);
            }
        }
        return attributes;
    }
}
