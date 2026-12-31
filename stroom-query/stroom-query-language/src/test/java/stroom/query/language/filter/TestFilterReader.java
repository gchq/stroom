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

package stroom.query.language.filter;

import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.datasource.ConditionSet;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.token.TokenException;
import stroom.query.language.cases.CaseTable;
import stroom.query.language.cases.CaseTable.Case;

import org.assertj.core.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestFilterReader {

    private static final QueryField NAME = QueryField.createUiText("name");
    private static final QueryField TYPE = QueryField.createUiText("type");
    private static final QueryField STATUS = QueryField.builder()
            .fldName("status")
            .fldType(FieldType.TEXT)
            .conditionSet(ConditionSet.SQL_ENUM_TEXT)
            .build();
    private static final QueryField CREATED = QueryField.createDate("created");
    private static final QueryField ENABLED = QueryField.createBoolean("enabled");
    private static final QueryField ID = QueryField.createId("id");
    private static final FieldProviderImpl FIELDS = new FieldProviderImpl(
            List.of(NAME),
            List.of(NAME, TYPE, STATUS, CREATED, ENABLED, ID));

    @TestFactory
    Stream<DynamicTest> cases() {
        return CaseTable.read("filters.md")
                .stream()
                .map(c -> DynamicTest.dynamicTest(c.name(), () -> test(c)));
    }

    @Test
    void nothingTypedIsNoFilter() {
        assertThat(FilterReader.readQuickFilter(null, FIELDS)).isEmpty();
        assertThat(FilterReader.readQuickFilter("  ", FIELDS)).isEmpty();
        assertThat(FilterReader.readColumnFilter("", NAME)).isEmpty();
    }

    // A term with no name looks in each default field, and is found if any matches
    @Test
    void termLooksInEachDefaultField() {
        final FieldProviderImpl fields = new FieldProviderImpl(List.of(NAME, TYPE), List.of(NAME, TYPE));
        assertThat(print(FilterReader.readQuickFilter("abc", fields)))
                .isEqualTo("or(name contains abc, type contains abc)");
        assertThat(print(FilterReader.readQuickFilter("!abc", fields)))
                .isEqualTo("not(or(name contains abc, type contains abc))");
    }

    // A list with no fields that a term with no name looks in leaves such a term out, so it neither keeps nor drops
    // anything, as before
    @Test
    void termWithNoFieldToLookInIsLeftOut() {
        final FieldProviderImpl fields = new FieldProviderImpl(List.of(), List.of(TYPE));
        assertThat(FilterReader.readQuickFilter("abc", fields)).contains(ExpressionOperator.builder().build());
        assertThat(FilterReader.readQuickFilter("!abc", fields)).contains(ExpressionOperator.builder().build());
        assertThat(print(FilterReader.readQuickFilter("abc type:x", fields))).isEqualTo("type contains x");
        assertThat(print(FilterReader.readQuickFilter("not (abc or def) type:x", fields)))
                .isEqualTo("type contains x");
    }

    // Equals and order compare values, so a bare term looks only in the default fields whose types can read it
    @Test
    void bareTermLooksInFieldsThatCanReadIt() {
        final FieldProviderImpl fields = new FieldProviderImpl(List.of(NAME, ID), List.of(NAME, ID));
        assertThat(print(FilterReader.readQuickFilter("=5", fields)))
                .isEqualTo("or(name = 5, id = 5)");
        assertThat(print(FilterReader.readQuickFilter("=abc", fields)))
                .isEqualTo("name = abc");
        assertThat(print(FilterReader.readQuickFilter(">1e3", fields)))
                .isEqualTo("or(name > 1e3, id > 1000)");
    }

    // Where none of the fields that a term looks in can read it, it is a mistake, rather than a term that matches
    // nothing without saying why
    @Test
    void bareTermThatNoFieldCanReadIsAMistake() {
        final FieldProviderImpl fields = new FieldProviderImpl(List.of(ID, ENABLED), List.of(ID, ENABLED));
        assertThatThrownBy(() -> FilterReader.readQuickFilter("=abc", fields))
                .isInstanceOfSatisfying(TokenException.class, e -> {
                    assertThat(e.getMessage()).isEqualTo("'abc' can't be read as 'id', which is a whole number, "
                                                         + "or 'enabled', which is true or false.");
                    assertThat(e.getToken().getText()).isEqualTo("=abc");
                });
    }

    // A column filter has no names of fields, so what looks like one is part of the value
    @Test
    void columnFilterHasNoNames() {
        assertThat(print(FilterReader.readColumnFilter("name:abc", NAME))).isEqualTo("name contains name:abc");
        assertThat(print(FilterReader.readColumnFilter(">5 <10", CREATED))).isEqualTo("and(created > 5, created < 10)");
        // A field that can't contain is equal to what is typed
        assertThat(print(FilterReader.readColumnFilter("2024-07-01", CREATED))).isEqualTo("created = 2024-07-01");
    }

    // Where a mistake is, in the text, for the box to show it
    @Test
    void mistakeIsAtItsPlace() {
        assertThatThrownBy(() -> FilterReader.readQuickFilter("a b and", FIELDS))
                .isInstanceOfSatisfying(TokenException.class, e -> {
                    assertThat(e.getToken().getStart()).isEqualTo(4);
                    assertThat(e.getToken().getEnd()).isEqualTo(6);
                });
        // Past a character that isn't in the basic plane, which ANTLR counts as one
        assertThatThrownBy(() -> FilterReader.readQuickFilter("😀 or", FIELDS))
                .isInstanceOfSatisfying(TokenException.class, e ->
                        assertThat(e.getToken().getText()).isEqualTo("or"));
        // Ending in one, which is two chars, both in the mistake
        assertThatThrownBy(() -> FilterReader.readQuickFilter("status:^😀", FIELDS))
                .isInstanceOfSatisfying(TokenException.class, e ->
                        assertThat(e.getToken().getText()).isEqualTo("status:^😀"));
        assertThatThrownBy(() -> FilterReader.readQuickFilter("😀 \"😀\"x", FIELDS))
                .isInstanceOfSatisfying(TokenException.class, e ->
                        assertThat(e.getToken().getText()).isEqualTo("x"));
    }

    private static void test(final Case c) {
        c.requireNoZone();
        Assumptions.assumeThat(c.isDue()).as(c.due()).isTrue();
        final String typed = c.get("Typed");
        if (c.get("Says").isEmpty()) {
            assertThat(print(FilterReader.readQuickFilter(typed, FIELDS))).as(c.where()).isEqualTo(c.get("Reads"));
        } else {
            assertThatThrownBy(() -> FilterReader.readQuickFilter(typed, FIELDS))
                    .as(c.where())
                    .isInstanceOfSatisfying(TokenException.class, e -> {
                        assertThat(e.getMessage()).as(c.where()).contains(c.get("Says"));
                        assertThat(e.getToken().getText()).as(c.where()).isEqualTo(c.get("At"));
                    });
        }
    }

    // A lone term, which is the one item of `and`, as itself
    private static String print(final Optional<ExpressionOperator> expression) {
        assertThat(expression).isPresent();
        final ExpressionOperator operator = expression.get();
        if (operator.op() == ExpressionOperator.Op.AND
            && operator.getChildren().size() == 1
            && operator.getChildren().getFirst() instanceof ExpressionTerm) {
            return print(operator.getChildren().getFirst());
        }
        return print(operator);
    }

    private static String print(final ExpressionItem item) {
        if (item instanceof final ExpressionTerm term) {
            return term.getField() + " " + term.getCondition().getDisplayValue() + " " + term.getValue();
        }
        final ExpressionOperator operator = (ExpressionOperator) item;
        return operator.op().name().toLowerCase()
               + operator.getChildren()
                       .stream()
                       .map(TestFilterReader::print)
                       .collect(Collectors.joining(", ", "(", ")"));
    }
}
