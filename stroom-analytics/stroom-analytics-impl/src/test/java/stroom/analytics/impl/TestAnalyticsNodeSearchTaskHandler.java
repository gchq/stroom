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

package stroom.analytics.impl;

import stroom.analytics.impl.AnalyticsNodeSearchTaskHandler.TableResultConsumer;
import stroom.analytics.shared.AnalyticRuleDoc;
import stroom.expression.matcher.ExpressionMatcher;
import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Row;
import stroom.query.api.UserTimeZone;
import stroom.query.api.UserTimeZone.Use;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.ErrorConsumerImpl;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.util.shared.ErrorMessage;
import stroom.util.shared.Severity;

import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestAnalyticsNodeSearchTaskHandler {

    private static final List<String> TIMES = Arrays.asList(
            "2024-02-29T10:00:00.000Z",
            "2024-02-30T10:00:00.000Z",
            "N/A",
            "",
            null,
            "+999999999-06-10T00:00:00Z",
            "2024-03-01T10:00:00.000Z");
    private static final Val FIRST = ValDateTime.create(1_709_200_800_000L);
    private static final Val LAST = ValDateTime.create(1_709_287_200_000L);

    private final ErrorConsumer errorConsumer = new ErrorConsumerImpl();

    // One row whose time can't be read must not lose the others.
    @Test
    void timeThatIsNotADate() {
        assertThat(search(ExpressionOperator.builder().build())).containsExactly(
                FIRST,
                ValNull.INSTANCE,
                ValNull.INSTANCE,
                ValNull.INSTANCE,
                ValNull.INSTANCE,
                ValNull.INSTANCE,
                LAST);
        assertThat(search(null)).hasSize(TIMES.size());
    }

    // As a search with a time range has.
    @ParameterizedTest
    @EnumSource(names = {
            "EQUALS", "GREATER_THAN", "GREATER_THAN_OR_EQUAL_TO", "LESS_THAN", "LESS_THAN_OR_EQUAL_TO", "BETWEEN"})
    void rowWithNoTimeDoesNotMatchATime(final Condition condition) {
        final String value = Condition.BETWEEN.equals(condition)
                ? "2024-02-29T10:00:00.000Z,2024-02-29T11:00:00.000Z"
                : "2024-02-29T10:00:00.000Z";
        assertThat(search(time(condition, value)))
                .doesNotContain(ValNull.INSTANCE)
                .containsExactlyElementsOf(switch (condition) {
                    case GREATER_THAN -> List.of(LAST);
                    case GREATER_THAN_OR_EQUAL_TO -> List.of(FIRST, LAST);
                    case LESS_THAN -> List.of();
                    default -> List.of(FIRST);
                });
    }

    @Test
    void rowWithNoTimeInOtherExpressions() {
        final ExpressionOperator late = time(Condition.GREATER_THAN, "2024-02-29T10:00:00.000Z");
        final ExpressionTerm name = ExpressionTerm.builder()
                .field(AnalyticFields.NAME)
                .condition(Condition.EQUALS)
                .value("rule")
                .build();
        final ExpressionTerm otherName = name.copy().value("other").build();
        // The rest of the expression still counts.
        assertThat(search(operator(Op.OR, late, name))).hasSize(TIMES.size());
        assertThat(search(operator(Op.OR, late, otherName))).containsExactly(LAST);
        assertThat(search(operator(Op.AND, late, name))).containsExactly(LAST);
        assertThat(search(operator(Op.AND, late, otherName))).isEmpty();
        assertThat(search(operator(Op.NOT, late))).hasSize(TIMES.size() - 1).contains(ValNull.INSTANCE);
        assertThat(search(operator(Op.NOT, name))).isEmpty();
        // It is not equal to any time.
        assertThat(search(time(Condition.NOT_EQUALS, "2024-02-29T10:00:00.000Z")))
                .hasSize(TIMES.size() - 1)
                .contains(ValNull.INSTANCE);
        // With no value, as StroomQL makes them.
        assertThat(search(time(Condition.IS_NULL, ""))).hasSize(TIMES.size() - 2).containsOnly(ValNull.INSTANCE);
        assertThat(search(time(Condition.IS_NOT_NULL, ""))).containsExactly(FIRST, LAST);
        // Nothing reads a disabled term.
        assertThat(search(operator(Op.AND, late.copy().enabled(false).build(), name))).hasSize(TIMES.size());
        assertThat(search(ExpressionOperator.builder()
                .addTerm(((ExpressionTerm) late.getChildren().getFirst()).copy().enabled(false).build())
                .build())).hasSize(TIMES.size());
    }

    // A typed term of a time that a row hasn't got is null, so neither `!=` nor a `not` of one finds the row.
    @Test
    void rowWithNoTimeIsNullForATypedTerm() {
        final ExpressionTerm notEqual = ExpressionTerm.builder()
                .field(AnalyticFields.TIME)
                .condition(Condition.NOT_EQUALS)
                .literal("datetime('2024-02-29T10:00:00Z')")
                .build();
        final ExpressionTerm equal = notEqual.copy().condition(Condition.EQUALS).build();

        assertThat(search(operator(Op.AND, notEqual))).containsExactly(LAST);
        assertThat(search(operator(Op.NOT, equal))).containsExactly(LAST);
        assertThat(search(operator(Op.AND, equal))).containsExactly(FIRST);
    }

    @Test
    void searcherIsToldOfTimesThatCannotBeRead() {
        search(ExpressionOperator.builder().build());

        // Once for a rule, and not for a row that has no time.
        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getSeverity, ErrorMessage::getMessage)
                .containsExactly(Tuple.tuple(
                        Severity.WARNING,
                        "Some results of rule 'rule' have no time, as their times can't be read: Unable to parse date: "
                        + "\"2024-02-30T10:00:00.000Z\": Text '2024-02-30T10:00:00.000Z' could not be parsed: Invalid "
                        + "date 'FEBRUARY 30'"));
    }

    // A row that is left out because its time can't be read, so that the searcher knows why it isn't found.
    @Test
    void searcherIsToldOfRowsLeftOutForTheirTime() {
        assertThat(search(time(Condition.GREATER_THAN, "2024-02-29T10:00:00.000Z"))).containsExactly(LAST);
        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getSeverity, ErrorMessage::getMessage)
                .containsExactly(Tuple.tuple(
                        Severity.WARNING,
                        "Some results of rule 'rule' have no time, as their times can't be read: Unable to parse date: "
                        + "\"2024-02-30T10:00:00.000Z\": Text '2024-02-30T10:00:00.000Z' could not be parsed: Invalid "
                        + "date 'FEBRUARY 30'"));
    }

    // A time outside the years 1 to 9999 is one that can't be read, so leaves out only its own row.
    @Test
    void timeOutsideTheRangeLeavesOutOnlyItsRow() {
        final List<String> rowTimes = List.of("+10000-01-01T00:00:00.000Z", "2024-02-29T10:00:00.000Z");
        assertThat(search(time(Condition.IS_NULL, ""), rowTimes)).containsExactly(ValNull.INSTANCE);
        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getMessage)
                .containsExactly("Some results of rule 'rule' have no time, as their times can't be read: "
                                 + "'+10000-01-01T00:00:00.000Z' is not in the years 1 to 9999");
    }

    // Nor is it told of a row that a condition that isn't on time leaves out.
    @Test
    void searcherIsNotToldOfRowsThatDoNotMatchOtherwise() {
        final ExpressionOperator otherName = ExpressionOperator.builder()
                .addTerm(AnalyticFields.NAME, Condition.EQUALS, "other")
                .build();
        assertThat(search(otherName)).isEmpty();
        assertThat(errorConsumer.getErrorMessages()).isNullOrEmpty();
    }

    // Not in UTC, nor at the time that each row is read.
    @Test
    void datesAreReadWithTheSettingsOfTheQuery() {
        final DateTimeSettings settings = DateTimeSettings.builder()
                .referenceTime(Instant.parse("2024-07-01T02:00:00Z").toEpochMilli())
                .timeZone(UserTimeZone.builder().use(Use.ID).id("America/New_York").build())
                .build();
        final ExpressionOperator expression =
                operator(Op.AND, time(Condition.GREATER_THAN_OR_EQUAL_TO, "startOfDay()"));
        assertThat(AnalyticsNodeSearchTaskHandler.createExpression(expression, settings))
                .isEqualTo(operator(Op.AND, time(Condition.GREATER_THAN_OR_EQUAL_TO, "2024-06-30T04:00:00.000Z")));
        assertThat(AnalyticsNodeSearchTaskHandler.createExpression(expression, null)).isEqualTo(expression);
        assertThatThrownBy(() -> AnalyticsNodeSearchTaskHandler.createExpression(expression, settings.copy()
                .timeZone(UserTimeZone.builder().use(Use.ID).id("Mars/Base").build())
                .build()))
                .hasMessageContaining("'Mars/Base' is not a time zone that is known");
        // A name is not a date.
        final ExpressionOperator name = ExpressionOperator.builder()
                .addTerm(AnalyticFields.NAME, Condition.EQUALS, "startOfDay()")
                .build();
        assertThat(AnalyticsNodeSearchTaskHandler.createExpression(name, settings)).isEqualTo(name);
    }

    private static ExpressionOperator time(final Condition condition, final String value) {
        return ExpressionOperator.builder().addTerm(AnalyticFields.TIME, condition, value).build();
    }

    private static ExpressionOperator operator(final Op op, final ExpressionItem... children) {
        return ExpressionOperator.builder().op(op).children(List.of(children)).build();
    }

    @Test
    void searcherIsNotToldOfRowsWithNoTime() {
        search(ExpressionOperator.builder().build(), Arrays.asList("", null, " ", "2024-02-29T10:00:00.000Z"));
        assertThat(errorConsumer.getErrorMessages()).isNullOrEmpty();
    }

    // Its results have no time, so the searcher is told why a condition on time finds none of them.
    @Test
    void ruleWithNoColumnOfTime() {
        final ExpressionOperator late = time(Condition.GREATER_THAN, "2024-02-29T10:00:00.000Z");
        // Once for a rule, not for each row.
        assertThat(search(operator(Op.OR, late, late), TIMES, "Date")).isEmpty();

        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getSeverity, ErrorMessage::getMessage)
                .containsExactly(Tuple.tuple(
                        Severity.WARNING,
                        "The results of rule 'rule' have no time, as it has no column '__time__' or 'EventTime'"));
    }

    // Nor told when it doesn't matter.
    @Test
    void ruleWithNoColumnOfTimeAndNoConditionOnTime() {
        assertThat(search(ExpressionOperator.builder().build(), TIMES, "Date")).hasSize(TIMES.size());
        assertThat(search(time(Condition.IS_NULL, ""), TIMES, "Date")).hasSize(TIMES.size());
        assertThat(search(operator(Op.AND, ExpressionOperator.builder()
                .enabled(false)
                .addTerm(AnalyticFields.TIME, Condition.GREATER_THAN, "2024-02-29T10:00:00.000Z")
                .build()), TIMES, "Date")).hasSize(TIMES.size());
        assertThat(errorConsumer.getErrorMessages()).isNullOrEmpty();
    }

    private List<Val> search(final ExpressionOperator expression) {
        return search(expression, TIMES);
    }

    private List<Val> search(final ExpressionOperator expression, final List<String> rowTimes) {
        return search(expression, rowTimes, "__time__");
    }

    private List<Val> search(final ExpressionOperator expression,
                             final List<String> rowTimes,
                             final String timeColumn) {
        final List<Val> times = new ArrayList<>();
        final LongAdder hitCount = new LongAdder();
        final TableResultConsumer consumer = new TableResultConsumer(
                AnalyticRuleDoc.builder().uuid("uuid").name("rule").build(),
                new QueryField[]{AnalyticFields.TIME_FIELD},
                hitCount,
                values -> times.add(values[0]),
                expression,
                new ExpressionMatcher(AnalyticFields.getFieldMap()),
                errorConsumer);
        consumer.columns(List.of(Column.builder().id("time").name(timeColumn).build()));
        for (final String time : rowTimes) {
            consumer.addRow(Row.builder().values(Arrays.asList(time)).build());
        }
        assertThat(hitCount.sum()).isEqualTo(times.size());
        return times;
    }
}
