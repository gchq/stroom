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

package stroom.query.language;

import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionUtil;
import stroom.query.language.JoinWhereSplitter.JoinedSource;
import stroom.query.language.JoinWhereSplitter.Split;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestJoinWhereSplitter {

    private static final List<JoinedSource> HR_INNER = List.of(new JoinedSource("hr", true));
    private static final List<JoinedSource> HR_LEFT = List.of(new JoinedSource("hr", false));

    @Test
    void firstSourceConditionsStayOnTheJoinedRowsWhenTheyCantBePushedDown() {
        // As with a right or full join, which gives rows with blank first-source fields.
        final Split split = JoinWhereSplitter.split(
                and(term("e.Host"), term("Type"), term("hr.Department")), "e", false, false, HR_INNER);

        assertThat(split.first()).isNull();
        assertThat(split.joined()).containsOnlyKeys("hr");
        assertThat(fields(split.postJoin())).containsExactly("e.Host", "Type");
    }

    @Test
    void noWhereGivesNoConditions() {
        final Split split = JoinWhereSplitter.split(null, "e", false, true, HR_INNER);

        assertThat(split.first()).isNull();
        assertThat(split.joined()).isEmpty();
        assertThat(split.postJoin()).isNull();
    }

    @Test
    void nestedAndsAreSplitIntoTheirParts() {
        // 'a and b and c' as the parser builds it: AND {AND {a, b}, c}.
        final ExpressionOperator where = and(
                and(term("e.Type"), term("hr.Department")),
                term("Host"));

        final Split split = JoinWhereSplitter.split(where, "e", false, true, HR_INNER);

        assertThat(fields(split.first())).containsExactly("Type", "Host");
        assertThat(fields(split.joined().get("hr"))).containsExactly("Department");
        assertThat(split.postJoin()).isNull();
    }

    @Test
    void joinedConditionStaysOnJoinedRowsWhenPushDownIsNotAllowed() {
        final Split split = JoinWhereSplitter.split(
                and(term("Host"), term("hr.Department")), null, false, true, HR_LEFT);

        assertThat(fields(split.first())).containsExactly("Host");
        assertThat(split.joined()).isEmpty();
        assertThat(fields(split.postJoin())).containsExactly("hr.Department");
    }

    @Test
    void orAcrossSourcesRunsOnJoinedRows() {
        final ExpressionOperator or = ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(term("Host"))
                .addTerm(term("hr.Department"))
                .build();

        final Split split = JoinWhereSplitter.split(or, null, false, true, HR_INNER);

        assertThat(split.first()).isNull();
        assertThat(fields(split.postJoin())).containsExactly("Host", "hr.Department");
    }

    @Test
    void everythingRunsOnJoinedRowsForABracketedFirstSource() {
        final Split split = JoinWhereSplitter.split(
                and(term("Host"), term("hr.Department")), "x", true, true, HR_INNER);

        assertThat(split.first()).isNull();
        assertThat(split.joined()).isEmpty();
        assertThat(fields(split.postJoin())).containsExactly("Host", "hr.Department");
    }

    @Test
    void longestAliasOwnsTheField() {
        // An alias may contain a dot, as a data source name used as the alias can.
        final List<JoinedSource> joined = List.of(
                new JoinedSource("hr", true),
                new JoinedSource("hr.users", true));

        final Split split = JoinWhereSplitter.split(
                and(term("hr.users.Name"), term("hr.Department")), null, false, true, joined);

        assertThat(fields(split.joined().get("hr.users"))).containsExactly("Name");
        assertThat(fields(split.joined().get("hr"))).containsExactly("Department");
    }

    @Test
    void fieldThatIsOnlyTheAliasAndADotIsNotJoined() {
        final Split split = JoinWhereSplitter.split(and(term("hr.")), null, false, true, HR_INNER);

        assertThat(fields(split.first())).containsExactly("hr.");
    }

    @Test
    void disabledConditionsAreLeftOut() {
        final ExpressionOperator where = ExpressionOperator.builder()
                .addTerm(term("Host"))
                .addTerm(term("Type").copy().enabled(false).build())
                .build();

        final Split split = JoinWhereSplitter.split(where, null, false, true, HR_INNER);

        assertThat(fields(split.first())).containsExactly("Host");
    }

    @Test
    void findAliasFindsTheLongestPrefix() {
        final List<String> aliases = List.of("hr", "hr.users", "x");

        assertThat(JoinWhereSplitter.findAlias("hr.users.Name", aliases)).isEqualTo("hr.users");
        assertThat(JoinWhereSplitter.findAlias("hr.Name", aliases)).isEqualTo("hr");
        assertThat(JoinWhereSplitter.findAlias("hrx.Name", aliases)).isNull();
        assertThat(JoinWhereSplitter.findAlias("Name", aliases)).isNull();
        assertThat(JoinWhereSplitter.findAlias(null, aliases)).isNull();
    }

    @Test
    void conditionGoesToTheSourceOfItsFieldsWithoutTheAlias() {
        final Split split = JoinWhereSplitter.split(
                and(condition("lowerCase(hr.Department) = 'it'", "hr.Department"),
                        condition("lowerCase(${e.Host}) = Type", "e.Host", "Type")),
                "e", false, true, HR_INNER);

        assertThat(split.joined().get("hr").getChildren())
                .containsExactly(condition("lowerCase(Department) = 'it'", "Department"));
        assertThat(split.first().getChildren())
                .containsExactly(condition("lowerCase(Host) = Type", "Host", "Type"));
        assertThat(split.postJoin()).isNull();
    }

    @Test
    void conditionOfTwoSourcesRunsOnTheJoinedRows() {
        final Split split = JoinWhereSplitter.split(
                and(condition("Host = hr.Host", "Host", "hr.Host")), "e", false, true, HR_INNER);

        assertThat(split.first()).isNull();
        assertThat(split.joined()).isEmpty();
        assertThat(fields(split.postJoin())).containsExactly("Host", "hr.Host");
    }

    @Test
    void renameFieldsRenamesTheNamesOfConditionsButNotOfParamsOrText() {
        final ExpressionOperator renamed = JoinWhereSplitter.renameFields(
                and(condition("concat(a, 'a', param(a)) = ${b c}", "a", "b c")), field -> "_" + field + " x");

        assertThat(renamed.getChildren()).containsExactly(
                condition("concat(${_a x}, 'a', param(a)) = ${_b c x}", "_a x", "_b c x"));
    }

    @Test
    void renameFieldsRenamesEveryTerm() {
        final ExpressionOperator renamed = JoinWhereSplitter.renameFields(
                and(term("a"), and(term("b"))), field -> "_" + field);

        assertThat(fields(renamed)).containsExactly("_a", "_b");
        assertThat(JoinWhereSplitter.renameFields(null, field -> field)).isNull();
    }

    private static ExpressionOperator and(final Object... items) {
        final ExpressionOperator.Builder builder = ExpressionOperator.builder();
        for (final Object item : items) {
            if (item instanceof final ExpressionTerm term) {
                builder.addTerm(term);
            } else if (item instanceof final ExpressionCondition condition) {
                builder.addItem(condition);
            } else {
                builder.addOperator((ExpressionOperator) item);
            }
        }
        return builder.build();
    }

    private static ExpressionCondition condition(final String expression, final String... fields) {
        return ExpressionCondition.builder().expression(expression).fields(List.of(fields)).build();
    }

    private static ExpressionTerm term(final String field) {
        return ExpressionTerm.equals(field, "x");
    }

    private static List<String> fields(final ExpressionOperator expression) {
        return expression == null
                ? List.of()
                : ExpressionUtil.fields(expression);
    }
}
