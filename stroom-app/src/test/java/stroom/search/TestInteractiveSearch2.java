/*
 * Copyright 2022 Crown Copyright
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

package stroom.search;

import stroom.annotation.shared.AnnotationDecorationFields;
import stroom.dictionary.api.DictionaryStore;
import stroom.docref.DocRef;
import stroom.index.impl.IndexStore;
import stroom.index.shared.IndexConstants;
import stroom.query.api.Column;
import stroom.query.api.Format;
import stroom.query.api.ParamUtil;
import stroom.query.api.Row;
import stroom.query.api.TableSettings;
import stroom.search.impl.EventSearchTaskHandler;
import stroom.task.api.TaskContextFactory;
import stroom.task.impl.ExecutorProviderImpl;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestInteractiveSearch2 extends AbstractSearchTest2 {

    private static boolean doneSetup;
    @Inject
    private CommonIndexingTestHelper commonIndexingTestHelper;
    @Inject
    private IndexStore indexStore;
    @Inject
    private DictionaryStore dictionaryStore;
    @Inject
    private Executor executor;
    @Inject
    private TaskContextFactory taskContextFactory;
    @Inject
    private Provider<EventSearchTaskHandler> eventSearchTaskHandlerProvider;
    @Inject
    private ExecutorProviderImpl executorProvider;

    @BeforeEach
    void setup() {
        if (!doneSetup) {
            commonIndexingTestHelper.setup();
            doneSetup = true;
        }
    }

    @Override
    protected boolean cleanupBetweenTests() {
        return false;
    }

    /**
     * Positive case insensitive test.
     */
    @Test
    void positiveCaseInsensitiveTest() {
        final String queryString = """
                from "Test index"
                where UserId = 'user5' and Description contains 'e0567'
                and EventTime >= datetime('2000-01-01T00:00:00.000Z')
                and EventTime <= datetime('2016-01-02T00:00:00.000Z')
                select
                 StreamId as "Stream Id",
                 EventId as "Event Id",
                 EventTime as "Event Time",
                 ${annotation:Status} as Status
                """;
        test(queryString, 5);
    }

    /// A query with aliases, filter and having, run through a real search, so that each condition is seen to
    /// keep or drop the rows, and not only to be read. Each is given a condition that keeps every row and one that
    /// keeps none. Only StreamId, EventId and EventTime have values in the test index.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // A whole condition that isn't a field compared with a value is a hidden column, tested for true.
            // Stream ids depend on what other tests made, so each condition holds or fails whatever they are.
            "filter EventId + StreamId > StreamId                      | 5",
            "filter EventId + StreamId < StreamId                      | 0",
            // An expression on the left is a hidden column, which the term tests.
            "filter EventId * 2 >= 2                                   | 5",
            "filter EventId * 2 < 0                                    | 0",
            // The alias of a column.
            "having ${Event Time} >= datetime('2000-01-01T00:00:00Z') | 5",
            "having ${Event Time} > datetime('2100-01-01T00:00:00Z')  | 0",
            // The field of a column that has an alias.
            "having EventTime >= datetime('2000-01-01T00:00:00Z')     | 5",
            "having EventTime > datetime('2100-01-01T00:00:00Z')      | 0",
            // A date term with a function, which is worked out again when the query runs.
            "having ${Event Time} > now() - toDuration(36500d)         | 5",
            "having ${Event Time} > now() + toDuration(1d)             | 0"})
    void conditionsOnAliasesAndHiddenColumns(final String conditions, final int expectResultCount) {
        test(query(conditions, "EventId as \"Event Id\""), expectResultCount);
    }

    /// A condition on a field that isn't selected tests a hidden column of it.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "filter EventId > 0                                        | 5",
            "filter EventId < 0                                        | 0",
            "having EventId > 0                                        | 5",
            "having EventId < 0                                        | 0"})
    void conditionOnAFieldThatIsNotSelected(final String conditions, final int expectResultCount) {
        test(query(conditions, "StreamId as Again"), expectResultCount);
    }

    /// A where condition that isn't a field compared with a value is a condition item, which an index can't search
    /// by, so Stroom checks it on each row that the rest of the where finds, from the values that the extraction
    /// pipeline gives, here of `User`.
    @Test
    void whereConditionItemIsCheckedByStroom() {
        test("""
                from "Test index"
                where lowerCase(User) = 'user5' and Description contains 'e0567'
                and EventTime >= datetime('2000-01-01T00:00:00.000Z')
                and EventTime <= datetime('2016-01-02T00:00:00.000Z')
                select
                 StreamId as "Stream Id",
                 EventId as "Event Id",
                 EventTime as "Event Time"
                """, 5);
        test("""
                from "Test index"
                where lowerCase(User) = 'nobody' and Description contains 'e0567'
                select StreamId as "Stream Id"
                """, 0);
    }

    /// A condition that Stroom checks needs the values of its fields, so a search whose rows aren't extracted, of a
    /// field that the index doesn't store, is refused before it starts, with the reason.
    @Test
    void whereConditionItemOfAFieldThatCantBeFetchedIsRefused() {
        assertThatThrownBy(() -> searchErrors("""
                from "Test index"
                where lowerCase(UserId) = 'user5'
                select StreamId
                """))
                .hasMessageContaining("The index can only narrow the conditions on 'UserId'");
    }

    // A query of the 5 events of user5 with the description e0567, whose second column is given.
    private static String query(final String conditions, final String secondColumn) {
        return """
                from "Test index"
                where UserId = 'user5' and Description contains 'e0567'
                and EventTime >= datetime('2000-01-01T00:00:00.000Z')
                and EventTime <= datetime('2016-01-02T00:00:00.000Z')
                %s
                select
                 StreamId as "Stream Id",
                 %s,
                 EventTime as "Event Time"
                """.formatted(conditions, secondColumn);
    }

    /**
     * Test the having clause.
     */
    @Test
    void testHavingEquals() {
        final String queryString = """
                from "Test index"
                where UserId = 'user5' and Description contains 'e0567'
                and EventTime >= datetime('2000-01-01T00:00:00.000Z')
                and EventTime <= datetime('2016-01-02T00:00:00.000Z')
                eval my_num = 3
                having my_num = 3
                select
                 StreamId as "Stream Id",
                 EventId as "Event Id",
                 EventTime as "Event Time",
                 ${annotation:Status} as Status
                """;
        test(queryString, 5);
    }

//    @Test
//    void positiveCaseInsensitiveTestMultiComponent() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "user5", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Description", "e0567");
//        final List<String> componentIds = Arrays.asList("table-1", "table-2");
//        test(expression, 5, componentIds, true);
//    }
//
//    /**
//     * Positive case insensitive test.
//     */
//    @Test
//    void positiveCaseInsensitiveTestWithoutExtraction() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "user5", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Description", "e0567");
//        final List<String> componentIds = Collections.singletonList("table-1");
//        test(expression, 5, componentIds, false);
//    }
//
//    /**
//     * Positive case insensitive test with wildcard.
//     */
//    @Test
//    void positiveCaseInsensitiveTest2() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "user*", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Description", "e0567");
//        test(expression, 25);
//    }
//
//    /**
//     * Negative test for case sensitive field.
//     */
//    @Test
//    void negativeCaseSensitiveTest() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "user*", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Description (Case Sensitive)", "e0567");
//        test(expression, 0);
//    }
//
//    /**
//     * Negative test for case sensitive field.
//     */
//    @Test
//    void negativeCaseSensitiveTest2() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "user5", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Description (Case Sensitive)", "e0567");
//        test(expression, 0);
//    }
//
//    /**
//     * Positive test case sensitive field.
//     */
//    @Test
//    void positiveCaseSensitiveTest() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "user*", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Description (Case Sensitive)", "E0567");
//        test(expression, 25);
//    }
//
//    /**
//     * Test case sensitive field plus other field.
//     */
//    @Test
//    void positiveCaseSensitiveTest2() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "user5", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Description (Case Sensitive)", "E0567");
//        test(expression, 5);
//    }
//
//    /**
//     * Test case sensitive field plus other field.
//     */
//    @Test
//    void positiveCaseSensitiveTest3() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "use*5", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Description (Case Sensitive)", "E0567");
//        test(expression, 5);
//    }
//
//    /**
//     * Test analysed field search.
//     */
//    @Test
//    void positiveAnalysedFieldTest() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "use*5", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Command", "msg");
//        test(expression, 4);
//    }
//
//    /**
//     * Test analysed field search.
//     */
//    @Test
//    void positiveAnalysedFieldTestWithLeadingWildcard() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "use*5", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Command", "*msg");
//        test(expression, 4);
//    }
//
//    /**
//     * Test analysed field search.
//     */
//    @Test
//    void negativeAnalysedFieldTest() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "use*5", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Command", "msg foobar");
//        test(expression, 0);
//    }
//
//    /**
//     * Test analysed field search.
//     */
//    @Test
//    void positiveAnalysedFieldTestWithIn() {
//        final ExpressionOperator.Builder expression = buildInExpression("UserId", "use*5", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Command", "msg foo bar");
//        test(expression, 4);
//    }
//
//    /**
//     * Negative test on keyword field.
//     */
//    @Test
//    void negativeKeywordFieldTest() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "use*5", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Command (Keyword)", "foo");
//        test(expression, 0);
//    }
//
//    /**
//     * Positive test on keyword field.
//     */
//    @Test
//    void positiveKeywordFieldTest() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "use*5", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Command (Keyword)", "msg=foo bar");
//        test(expression, 4);
//    }
//
//    /**
//     * Positive test on keyword field.
//     */
//    @Test
//    void positiveKeywordFieldTestWithLeadingWildcard() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "use*5", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Command (Keyword)", "*foo bar");
//        test(expression, 4);
//    }
//
//    /**
//     * Test not equals.
//     */
//    @Test
//    void notEqualsTest() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "user*", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Description (Case Sensitive)", "E0567");
//        expression.addOperator(ExpressionOperator.builder().op(Op.NOT)
//                .addTerm("EventTime", Condition.EQUALS, "2007-08-18T13:50:56.000Z")
//                .build());
//        test(expression, 24);
//    }
//
//    /**
//     * Test exclusion of multiple items.
//     */
//    @Test
//    void notEqualsTest2() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "user*", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Description (Case Sensitive)", "E0567")
//                .addOperator(ExpressionOperator.builder().op(Op.NOT)
//                        .addOperator(ExpressionOperator.builder().op(Op.OR)
//                                .addTerm("EventTime", Condition.EQUALS, "2007-08-18T13:50:56.000Z")
//                                .addTerm("EventTime", Condition.EQUALS, "2007-01-18T13:56:42.000Z")
//                                .build())
//                        .build());
//        test(expression, 23);
//    }
//
//    /**
//     * Test exclusion of multiple items.
//     */
//    @Test
//    void notEqualsTest3() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "user*", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Description (Case Sensitive)", "E0567")
//                .addOperator(ExpressionOperator.builder().op(Op.NOT)
//                        .addOperator(ExpressionOperator.builder()
//                                .addTerm("EventTime", Condition.EQUALS, "2007-08-18T13:50:56.000Z")
//                                .addTerm("UserId", Condition.EQUALS, "user4")
//                                .build())
//                        .build());
//        test(expression, 24);
//    }
//
//    /**
//     * Test more complex exclusion of multiple items.
//     */
//    @Test
//    void notEqualsTest4() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "user*", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Description (Case Sensitive)", "E0567")
//                .addOperator(ExpressionOperator.builder().op(Op.NOT)
//                        .addOperator(ExpressionOperator.builder().op(Op.OR)
//                                .addOperator(ExpressionOperator.builder()
//                                        .addTerm("EventTime", Condition.EQUALS, "2007-08-18T13:50:56.000Z")
//                                        .addTerm("UserId", Condition.EQUALS, "user4")
//                                        .build())
//                                .addTerm("EventTime", Condition.EQUALS, "2007-01-18T13:56:42.000Z")
//                                .build())
//                        .build());
//        test(expression, 23);
//    }
//
//    /**
//     * Test the use of a dictionary.
//     */
//    @Test
//    void dictionaryTest1() {
//        final DocRef docRef = dictionaryStore.createDocument("users");
//        final DictionaryDoc dic = dictionaryStore.readDocument(docRef);
//        dic.setData("user1\nuser2\nuser5");
//        dictionaryStore.writeDocument(dic);
//
//        final ExpressionOperator.Builder and = ExpressionOperator.builder();
//        and.addTerm("UserId", Condition.IN_DICTIONARY, stroom.docstore.shared.DocRefUtil.create(dic));
//
//        test(and, 15);
//
//        dictionaryStore.deleteDocument(dic.getUuid());
//    }
//
//    /**
//     * Test the use of a dictionary.
//     */
//    @Test
//    void dictionaryTest2() {
//        final DocRef docRef1 = dictionaryStore.createDocument("users");
//        DictionaryDoc dic1 = dictionaryStore.readDocument(docRef1);
//        dic1.setData("user1\nuser2\nuser5");
//        dictionaryStore.writeDocument(dic1);
//
//        final DocRef docRef2 = dictionaryStore.createDocument("command");
//        DictionaryDoc dic2 = dictionaryStore.readDocument(docRef2);
//        dic2.setData("msg");
//        dictionaryStore.writeDocument(dic2);
//
//        final ExpressionOperator.Builder and = ExpressionOperator.builder();
//        and.addTerm("UserId", Condition.IN_DICTIONARY, stroom.docstore.shared.DocRefUtil.create(dic1));
//        and.addTerm("Command", Condition.IN_DICTIONARY, stroom.docstore.shared.DocRefUtil.create(dic2));
//
//        test(and, 10);
//
//        dictionaryStore.deleteDocument(dic1.getUuid());
//        dictionaryStore.deleteDocument(dic2.getUuid());
//    }
//
//    /**
//     * Test the use of a dictionary.
//     */
//    @Test
//    void dictionaryTest3() {
//        final DocRef docRef1 = dictionaryStore.createDocument("users");
//        DictionaryDoc dic1 = dictionaryStore.readDocument(docRef1);
//        dic1.setData("user1\nuser2\nuser5");
//        dictionaryStore.writeDocument(dic1);
//
//        final DocRef docRef2 = dictionaryStore.createDocument("command");
//        DictionaryDoc dic2 = dictionaryStore.readDocument(docRef2);
//        dic2.setData("msg foo bar");
//        dictionaryStore.writeDocument(dic2);
//
//        final ExpressionOperator.Builder and = ExpressionOperator.builder();
//        and.addTerm("UserId", Condition.IN_DICTIONARY, stroom.docstore.shared.DocRefUtil.create(dic1));
//        and.addTerm("Command", Condition.IN_DICTIONARY, stroom.docstore.shared.DocRefUtil.create(dic2));
//
//        test(and, 10);
//
//        dictionaryStore.deleteDocument(dic1.getUuid());
//        dictionaryStore.deleteDocument(dic2.getUuid());
//    }
//
//    /**
//     * Test analysed field search.
//     */
//    @Test
//    void testBug173() {
//        final ExpressionOperator.Builder expression = buildExpression("UserId", "use*5", "2000-01-01T00:00:00.000Z",
//                "2016-01-02T00:00:00.000Z", "Command", "!");
//        test(expression, 5);
//    }

    private void test(final String queryString, final int expectResultCount) {
        final List<String> componentIds = Collections.singletonList("table-1");
        test(queryString, expectResultCount, componentIds, true);
    }

    private void test(final String queryString,
                      final int expectResultCount,
                      final List<String> componentIds,
                      final boolean extractValues) {
        testInteractive(queryString, expectResultCount, componentIds, extractValues);
    }

    private void testInteractive(final String queryString,
                                 final int expectResultCount,
                                 final List<String> componentIds,
                                 final boolean extractValues) {

        // code to test the results when they come back
        final Consumer<Map<String, List<Row>>> resultMapConsumer = resultMap -> {
            for (final List<Row> values : resultMap.values()) {
                if (expectResultCount == 0) {
                    assertThat(values.size()).isEqualTo(0);

                } else {
                    // Make sure we got what we expected.
                    Row firstResult = null;
                    if (values != null && values.size() > 0) {
                        firstResult = values.get(0);
                    }
                    assertThat(firstResult).as("No results found").isNotNull();

                    if (extractValues) {
                        final String time = firstResult.getValues().get(1);
                        assertThat(time).as("Incorrect heading").isNotNull();
                        assertThat(values.size()).as("Incorrect number of hits found").isEqualTo(expectResultCount);
                        boolean found = false;
                        for (final Row hit : values) {
                            final String str = hit.getValues().get(2);
                            if ("2007-03-18T14:34:41.000Z".equals(str)) {
                                found = true;
                            }
                        }
                        assertThat(found).as("Unable to find expected hit").isTrue();
                    }
                }
            }
        };

        testInteractive(queryString,
                expectResultCount,
                componentIds,
                this::createTableSettings,
                extractValues,
                resultMapConsumer,
                indexStore);
    }

    private TableSettings createTableSettings(final boolean extractValues) {
        final Column streamIdColumn = Column.builder()
                .id("Stream Id")
                .name("Stream Id")
                .expression(ParamUtil.create(IndexConstants.STREAM_ID))
                .build();

        final Column eventIdColumn = Column.builder()
                .id("Event Id")
                .name("Event Id")
                .expression(ParamUtil.create(IndexConstants.EVENT_ID))
                .build();

        final Column timeColumn = Column.builder()
                .id("Event Time")
                .name("Event Time")
                .expression(ParamUtil.create("EventTime"))
                .format(Format.DATE_TIME)
                .build();

        final Column statusColumn = Column.builder()
                .id("Status")
                .name("Status")
                .expression(ParamUtil.create(AnnotationDecorationFields.ANNOTATION_STATUS))
                .build();

        final DocRef resultPipeline = commonIndexingTestHelper.getSearchResultPipeline();
        return TableSettings.builder()
                .addColumns(streamIdColumn)
                .addColumns(eventIdColumn)
                .addColumns(timeColumn)
                .addColumns(statusColumn)
                .extractValues(extractValues)
                .extractionPipeline(resultPipeline)
                .build();
    }
//
//    private ExpressionOperator.Builder buildExpression(final String userField,
//                                                       final String userTerm,
//                                                       final String from,
//                                                       final String to,
//                                                       final String wordsField,
//                                                       final String wordsTerm) {
//        final ExpressionOperator.Builder operator = ExpressionOperator.builder();
//        operator.addTerm(userField, Condition.EQUALS, userTerm);
//        operator.addTerm("EventTime", Condition.BETWEEN, from + "," + to);
//        operator.addTerm(wordsField, Condition.EQUALS, wordsTerm);
//        return operator;
//    }
//
//    private ExpressionOperator.Builder buildInExpression(final String userField,
//                                                         final String userTerm,
//                                                         final String from,
//                                                         final String to,
//                                                         final String wordsField,
//                                                         final String wordsTerm) {
//        final ExpressionOperator.Builder operator = ExpressionOperator.builder();
//        operator.addTerm(userField, Condition.EQUALS, userTerm);
//        operator.addTerm("EventTime", Condition.BETWEEN, from + "," + to);
//        operator.addTerm(wordsField, Condition.IN, wordsTerm);
//
//        return operator;
//    }
}
