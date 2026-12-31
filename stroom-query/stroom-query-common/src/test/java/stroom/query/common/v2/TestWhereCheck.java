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

import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.WhereCheck.Outcome;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

class TestWhereCheck {

    private static final String NAME = "Name";
    private static final String COUNT = "Count";
    private static final String SIZE = "Size";

    // A source that ignores case could only narrow = on text, as an index whose analyser lowers case does.
    private static final Predicate<ExpressionItem> NARROWS_TEXT = item ->
            item instanceof final ExpressionTerm term && NAME.equals(term.getField());

    // Each part at the top-level and that has a narrowed condition is checked whole, an and inside an and is taken
    // apart, and the parts the source worked out exactly aren't checked.
    @Test
    void thePartsWithANarrowedConditionAreChecked() {
        final ExpressionOperator nameOrCount = or(typed(NAME, Condition.EQUALS, "'apple'"),
                typed(COUNT, Condition.EQUALS, "5"));
        final ExpressionTerm exactName = typed(NAME, Condition.NOT_EQUALS, "'pear'");
        final ExpressionOperator where = and(
                typed(COUNT, Condition.GREATER_THAN, "0"),
                nameOrCount,
                and(typed(SIZE, Condition.LESS_THAN, "1"), exactName));

        assertThat(WhereCheck.checkedParts(where, NARROWS_TEXT))
                .map(ExpressionOperator::getChildren)
                .contains(List.of(nameOrCount, exactName));
    }

    @Test
    void nothingIsCheckedIfNothingWasNarrowed() {
        final ExpressionOperator where = and(typed(COUNT, Condition.GREATER_THAN, "0"));

        assertThat(WhereCheck.checkedParts(where, NARROWS_TEXT)).isEmpty();
        assertThat(WhereCheck.checkedParts(null, NARROWS_TEXT)).isEmpty();
        assertThat(check(where, new ArrayList<>())).isEmpty();
    }

    @Test
    void aDisabledPartIsNotChecked() {
        final ExpressionOperator where = and(ExpressionTerm.builder()
                .field(NAME)
                .condition(Condition.EQUALS)
                .literal("'apple'")
                .enabled(false)
                .build());

        assertThat(WhereCheck.checkedParts(where, NARROWS_TEXT)).isEmpty();
    }

    // The source finds the rows whose name is apple in any case, and the check keeps the one that is exactly so.
    @Test
    void theRowsTheSourceNarrowedToAreChecked() {
        final ExpressionOperator where = and(
                typed(NAME, Condition.EQUALS, "'apple'"),
                typed(COUNT, Condition.GREATER_THAN, "0"));
        final WhereCheck check = check(where, new ArrayList<>()).orElseThrow();

        final List<String> kept = kept(check, sourceFinds(row("apple", 1), row("Apple", 2), row("APPLE", 3)));

        assertThat(kept).containsExactly("apple");
        // Only the field of the checked part is needed.
        assertThat(check.getFields()).containsExactly(NAME);
    }

    // A source that narrows a condition under not can't search by that part, as not of more rows is fewer, so it
    // finds every row, and the check works out the part.
    @Test
    void aNarrowedPartUnderNotIsCheckedWhole() {
        final ExpressionOperator where = and(not(typed(NAME, Condition.EQUALS, "'apple'")));
        final WhereCheck check = check(where, new ArrayList<>()).orElseThrow();

        final List<String> kept = kept(check, List.of(row("apple", 1), row("Apple", 2), row(null, 3)));

        // A row with no name is null under not, so isn't kept.
        assertThat(kept).containsExactly("Apple");
    }

    // A row whose checked part is an error isn't kept, and is reported.
    @Test
    void aRowThatIsAnErrorIsLeftOutAndReported() {
        final ExpressionOperator where = and(or(typed(NAME, Condition.EQUALS, "'apple'"),
                typed(COUNT, Condition.EQUALS, "5")));
        final List<String> errors = new ArrayList<>();
        final WhereCheck check = check(where, errors).orElseThrow();

        final Val[] bad = new Val[]{ValString.create("apple"), ValString.create("five")};

        assertThat(check.test(bad)).isFalse();
        assertThat(errors).hasSize(1);
    }

    // A term is true for a field with several values if it is for any of them, as an index finds it.
    @Test
    void aTermHoldsForAnyValue() {
        final WhereCheck check = check(and(typed(NAME, Condition.EQUALS, "'pear'")), new ArrayList<>()).orElseThrow();

        assertThat(check.testAny(values(List.of("apple", "pear")))).isEqualTo(Outcome.KEPT);
        assertThat(check.testAny(values(List.of("apple", "plum")))).isEqualTo(Outcome.LEFT_OUT);
    }

    // != and not are true only if no value makes the part true, as an index finds none equal.
    @Test
    void notEqualAndNotHoldForNoValue() {
        final WhereCheck notEqual = check(and(typed(NAME, Condition.NOT_EQUALS, "'pear'")), new ArrayList<>())
                .orElseThrow();
        final WhereCheck not = check(and(not(typed(NAME, Condition.EQUALS, "'pear'"))), new ArrayList<>())
                .orElseThrow();

        assertThat(notEqual.testAny(values(List.of("apple", "pear")))).isEqualTo(Outcome.LEFT_OUT);
        assertThat(notEqual.testAny(values(List.of("apple", "plum")))).isEqualTo(Outcome.KEPT);
        assertThat(not.testAny(values(List.of("apple", "pear")))).isEqualTo(Outcome.LEFT_OUT);
        assertThat(not.testAny(values(List.of("apple", "plum")))).isEqualTo(Outcome.KEPT);
    }

    // A term of a field with no value is null, which and leaves out, and or passes by its other part.
    @Test
    void aTermOfAFieldWithNoValueIsNull() {
        final WhereCheck check = check(and(or(
                typed(NAME, Condition.EQUALS, "'pear'"),
                typed(COUNT, Condition.NOT_EQUALS, "5"))), new ArrayList<>()).orElseThrow();

        assertThat(check.testAny(field -> NAME.equals(field)
                ? List.of(ValString.create("apple"), ValString.create("pear"))
                : List.of())).isEqualTo(Outcome.KEPT);
        assertThat(check.testAny(field -> NAME.equals(field)
                ? List.of(ValString.create("apple"), ValString.create("plum"))
                : List.of())).isEqualTo(Outcome.LEFT_OUT);
    }

    // A row whose values take too many tests is kept unchecked, for the source to count.
    @Test
    void aRowWithTooManyValuesIsNotChecked() {
        final WhereCheck check = check(and(or(
                typed(NAME, Condition.EQUALS, "'z'"),
                ExpressionCondition.builder().expression("Name = 'y' and Count = 0").build())), new ArrayList<>())
                .orElseThrow();
        final List<Val> names = new ArrayList<>();
        final List<Val> counts = new ArrayList<>();
        for (int i = 1; i <= 40; i++) {
            names.add(ValString.create("n" + i));
            counts.add(ValLong.create(i));
        }

        assertThat(check.testAny(field -> NAME.equals(field)
                ? names
                : counts)).isEqualTo(Outcome.NOT_CHECKED);
    }

    // The values of a row whose name has several values.
    private static Function<String, List<Val>> values(final List<String> names) {
        return field -> NAME.equals(field)
                ? names.stream().map(name -> (Val) ValString.create(name)).toList()
                : List.of();
    }

    private static Optional<WhereCheck> check(final ExpressionOperator where, final List<String> errors) {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create(NAME);
        fieldIndex.create(COUNT);
        return WhereCheck.create(
                where,
                NARROWS_TEXT,
                fieldIndex,
                field -> NAME.equals(field)
                        ? FieldType.TEXT
                        : FieldType.LONG,
                DateTimeSettings.builder().build(),
                new ExpressionPredicateFactory(),
                errors::add);
    }

    // The rows that a source whose index lowers case finds for name = 'apple'.
    private static List<Val[]> sourceFinds(final Val[]... rows) {
        final List<Val[]> found = new ArrayList<>();
        for (final Val[] row : rows) {
            if ("apple".equals(row[0].toString().toLowerCase(Locale.ROOT))) {
                found.add(row);
            }
        }
        return found;
    }

    private static List<String> kept(final WhereCheck check, final List<Val[]> rows) {
        final List<String> kept = new ArrayList<>();
        for (final Val[] row : rows) {
            if (check.test(row)) {
                kept.add(row[0].toString());
            }
        }
        return kept;
    }

    private static Val[] row(final String name, final long count) {
        return new Val[]{
                name == null
                        ? ValNull.INSTANCE
                        : ValString.create(name),
                ValLong.create(count)};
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
}
