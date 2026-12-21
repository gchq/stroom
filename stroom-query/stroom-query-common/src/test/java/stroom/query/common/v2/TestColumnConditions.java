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

import stroom.query.api.Column;
import stroom.query.api.DateTimeFormatSettings;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Format;
import stroom.query.api.UserTimeZone;
import stroom.query.language.functions.Type;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.Values;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestColumnConditions {

    // The column of each kind, and its value on each row.
    private static final List<Column> COLUMNS = List.of(
            Column.builder().id("number").name("Number").format(Format.NUMBER).build(),
            Column.builder().id("text").name("Text").format(Format.TEXT).build(),
            Column.builder().id("general").name("General").format(Format.GENERAL).build(),
            Column.builder().id("time").name("Time").format(Format.builder()
                    .type(Format.Type.DATE_TIME)
                    .settings(DateTimeFormatSettings.builder()
                            .usePreferences(false)
                            .pattern("dd/MM/yyyy")
                            .timeZone(UserTimeZone.utc())
                            .build())
                    .build()).build(),
            Column.builder().id("duration").name("Duration").format(Format.DURATION).build());
    private static final List<List<Val>> ROWS = List.of(
            List.of(ValLong.create(5), ValString.create("Apple"), ValString.create("5"),
                    ValDateTime.create(Instant.parse("2024-07-01T10:00:00Z")),
                    ValDuration.create(Duration.ofMinutes(90))),
            List.of(ValDouble.create(2.5), ValString.create("apple pie"), ValLong.create(5),
                    ValDateTime.create(Instant.parse("2024-06-30T10:00:00Z")),
                    ValDuration.create(Duration.ofMinutes(30))),
            List.of(ValString.create("N/A"), ValString.create("Banana"), ValString.create("a*b"),
                    ValString.create("02/07/2024"), ValString.create("02:00:00")),
            List.of(ValNull.INSTANCE, ValNull.INSTANCE, ValNull.INSTANCE, ValNull.INSTANCE, ValNull.INSTANCE),
            List.of(ValErr.create("Bad"), ValString.create("a, b"), ValString.create("c:\\temp"),
                    ValErr.create("Bad"), ValErr.create("Bad")));

    // Rows of lists: the third has empty lists, and the fourth lists of nothing but nulls.
    private static final List<List<Val>> LIST_ROWS = List.of(
            List.of(ValList.create(Type.LONG, List.of(ValLong.create(5), ValLong.create(10))),
                    ValList.create(Type.STRING, List.of(ValString.create("admin"), ValString.create("ops"))),
                    ValString.create("x"),
                    ValList.create(Type.DATETIME, List.of(
                            ValDateTime.create(Instant.parse("2024-06-01T00:00:00Z")),
                            ValDateTime.create(Instant.parse("2024-07-01T10:00:00Z")))),
                    ValList.create(Type.DURATION, List.of(ValDuration.create(Duration.ofMinutes(90))))),
            List.of(ValList.create(Type.LONG, List.of(ValLong.create(1), ValLong.create(7))),
                    ValList.create(Type.STRING, List.of(ValString.create("dev"), ValString.create("devops"))),
                    ValString.create("x"),
                    ValNull.INSTANCE,
                    ValNull.INSTANCE),
            List.of(ValList.create(Type.LONG, List.of()),
                    ValList.create(Type.STRING, List.of()),
                    ValString.create("x"),
                    ValNull.INSTANCE,
                    ValNull.INSTANCE),
            List.of(ValList.ofAny(Arrays.asList(ValNull.INSTANCE, ValNull.INSTANCE)),
                    ValList.ofAny(Arrays.asList(ValNull.INSTANCE)),
                    ValString.create("x"),
                    ValNull.INSTANCE,
                    ValNull.INSTANCE));

    // A term matches as a column filter does: by the column's format, ignoring case, with = finding what can't be
    // read by the text that the column shows, and != finding a row with no value.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Number   | EQUALS                    | 5          | 1",
            "Number   | EQUALS                    | 5.0        | 1",
            "Number   | GREATER_THAN              | 2          | 1, 2, 5",
            "Number   | LESS_THAN                 | 2.5        | ''",
            "Number   | EQUALS                    | n/a        | 3",
            "Number   | NOT_EQUALS                | 5          | 2, 3, 4, 5",
            "Number   | IS_NULL                   |            | 3, 4",
            // An error is compared as the text it shows whatever the format, in an order too.
            "Number   | EQUALS                    | err: bad   | 5",
            "Time     | EQUALS                    | ERR: Bad   | 5",
            "Text     | EQUALS                    | apple      | 1",
            "Text     | EQUALS_CASE_SENSITIVE     | apple      | ''",
            "Text     | EQUALS                    | apple*     | 1, 2",
            "Text     | NOT_EQUALS                | apple      | 2, 3, 4, 5",
            "Text     | GREATER_THAN              | apple      | 2, 3",
            "Text     | CONTAINS                  | PIE        | 2",
            "Text     | STARTS_WITH_CASE_SENSITIVE | B         | 3",
            "Text     | MATCHES_REGEX             | ^b.n       | 3",
            "Text     | IN                        | banana,x   | 3",
            // With no format, each value is compared as its own type: the number 5, and the text '5'.
            "General  | EQUALS                    | 5          | 1, 2",
            "General  | GREATER_THAN              | 4          | 1, 2, 3, 5",
            // A wildcard can be typed as itself.
            "General  | EQUALS                    | a\\*b      | 3",
            // A backslash before anything other than a wildcard is itself.
            "General  | EQUALS                    | c:\\temp   | 5",
            "General  | EQUALS                    | c:\\t*     | 5",
            // A datetime typed as the column shows it, or as one is written.
            "Time     | EQUALS                    | 01/07/2024 | ''",
            "Time     | GREATER_THAN              | 01/07/2024 | 1, 3, 5",
            "Time     | LESS_THAN                 | 2024-07-01T00:00:00Z | 2",
            "Duration | GREATER_THAN              | 1h         | 1, 3, 5",
            "Duration | EQUALS                    | 01:30:00   | 1",
            "Duration | BETWEEN                   | 30m,90m    | 1, 2"})
    void termMatchesAsAColumnFilterDoes(final String column,
                                        final Condition condition,
                                        final String value,
                                        final String rows) {
        final ExpressionTerm term = ExpressionTerm.builder()
                .field(column)
                .condition(condition)
                .value(value)
                .build();
        assertThat(rows(term)).isEqualTo(rows);
    }

    // Plain text is one value, commas and all, other than the values of in and between.
    @Test
    void plainTextWithACommaIsOneValue() {
        assertThat(rows(term("Text", Condition.EQUALS, "a, b"))).isEqualTo("5");
        assertThat(rows(term("Text", Condition.CONTAINS, "a, b"))).isEqualTo("5");
    }

    // A typed term matches as the untyped one does, as its value is what a person typed.
    @Test
    void typedTermMatchesAsTheUntypedOneDoes() {
        assertThat(rows(ExpressionTerm.builder().field("Text").condition(Condition.EQUALS).literal("'apple'")
                .build())).isEqualTo("1");
        assertThat(rows(ExpressionTerm.builder().field("Number").condition(Condition.IN).literal("(5, 2.5)")
                .build())).isEqualTo("1, 2");
    }

    @Test
    void logicOfAndOrAndNot() {
        final ExpressionTerm apple = term("Text", Condition.STARTS_WITH, "apple");
        final ExpressionTerm five = term("Number", Condition.EQUALS, "5");
        assertThat(rows(op(Op.AND, apple, five))).isEqualTo("1");
        assertThat(rows(op(Op.OR, five, term("Text", Condition.EQUALS, "banana")))).isEqualTo("1, 3");
        // A not of several children is that none of them is true.
        assertThat(rows(op(Op.NOT, apple, term("Text", Condition.EQUALS, "banana")))).isEqualTo("4, 5");
        // A disabled item is left out.
        assertThat(rows(op(Op.AND, apple, five.copy().enabled(false).build()))).isEqualTo("1, 2");
    }

    // A condition item is worked out as an expression is.
    @Test
    void conditionItemIsWorkedOutAsAnExpressionIs() {
        assertThat(rows(op(Op.AND, ExpressionCondition.builder()
                .expression("lowerCase(${Text}) = 'banana'")
                .fields(List.of("Text"))
                .build()))).isEqualTo("3");
    }

    @Test
    void termThatCantBeWorkedOutIsRefused() {
        assertThatThrownBy(() -> rows(term("Number", Condition.GREATER_THAN, "lots")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("can't be read as the format of the column, Number, so can't be put in order");
        assertThatThrownBy(() -> rows(term("Missing", Condition.EQUALS, "x")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("names no column of the table");
        assertThatThrownBy(() -> rows(term("Text", Condition.EQUALS, "")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("has no value");
    }

    // A list passes where any of its values does, != only where none is equal, and between where one value is in the
    // range, as a where on a field with many values does. A list has no value where none of its values has one.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Number   | EQUALS                | 5          | 1",
            "Number   | GREATER_THAN          | 8          | 1",
            "Number   | NOT_EQUALS            | 5          | 2, 3, 4",
            "Number   | BETWEEN               | 6,9        | 2",
            "Number   | BETWEEN               | 9,10       | 1",
            "Number   | IN                    | 7,10       | 1, 2",
            "Number   | IS_NULL               |            | 3, 4",
            "Number   | IS_NOT_NULL           |            | 1, 2",
            "Text     | EQUALS                | admin      | 1",
            "Text     | NOT_EQUALS            | admin      | 2, 3, 4",
            "Text     | CONTAINS              | OPS        | 1, 2",
            "Text     | STARTS_WITH           | dev        | 2",
            "Time     | GREATER_THAN          | 15/06/2024 | 1",
            "Duration | GREATER_THAN          | 1h         | 1"})
    void aListPassesWhereAnyOfItsValuesDoes(final String column,
                                            final Condition condition,
                                            final String value,
                                            final String rows) {
        assertThat(rows(term(column, condition, value), LIST_ROWS)).isEqualTo(rows);
    }

    // A day in a column of datetimes starts at midnight in the zone of the column's format, not the table's.
    @Test
    void zoneIsTheColumnFormatsNotTheTables() {
        final List<Column> columns = List.of(Column.builder().id("time").name("Time").format(Format.builder()
                .type(Format.Type.DATE_TIME)
                .settings(DateTimeFormatSettings.builder()
                        .usePreferences(false)
                        .timeZone(UserTimeZone.utc())
                        .build())
                .build()).build());
        final Predicate<Values> predicate = ColumnConditions.create(
                ExpressionOperator.builder()
                        .addItem(term("Time", Condition.EQUALS, "2024-07-01T00:00:00.000Z"))
                        .build(),
                columns,
                DateTimeSettings.builder().timeZone(UserTimeZone.fromOffset(10, 0)).build(),
                new ExpressionPredicateFactory());

        assertThat(predicate.test(row(List.of(ValDate.create(LocalDate.of(2024, 7, 1)))))).isTrue();
        assertThat(predicate.test(row(List.of(ValList.create(Type.DATE, List.of(
                ValDate.create(LocalDate.of(2024, 7, 1)))))))).isTrue();
    }

    private static String rows(final ExpressionItem item) {
        return rows(item, ROWS);
    }

    private static String rows(final ExpressionItem item, final List<List<Val>> rows) {
        final ExpressionOperator expression = item instanceof final ExpressionOperator operator
                ? operator
                : ExpressionOperator.builder().addItem(item).build();
        final Predicate<Values> predicate = ColumnConditions.create(expression, COLUMNS,
                DateTimeSettings.builder().timeZone(UserTimeZone.utc()).build(),
                new ExpressionPredicateFactory());
        final List<String> found = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            if (predicate.test(row(rows.get(i)))) {
                found.add(String.valueOf(i + 1));
            }
        }
        return String.join(", ", found);
    }

    private static Values row(final List<Val> values) {
        return Values.of(values.toArray(new Val[0]));
    }

    private static ExpressionTerm term(final String field, final Condition condition, final String value) {
        return ExpressionTerm.builder().field(field).condition(condition).value(value).build();
    }

    private static ExpressionOperator op(final Op op, final ExpressionItem... items) {
        return ExpressionOperator.builder().op(op).add(List.of(items)).build();
    }
}
