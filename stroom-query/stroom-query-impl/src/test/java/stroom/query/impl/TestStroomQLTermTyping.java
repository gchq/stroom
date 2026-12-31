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

package stroom.query.impl;

import stroom.index.shared.IndexFieldImpl;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

class TestStroomQLTermTyping {

    private static final Map<String, FieldType> TYPES = Map.ofEntries(
            Map.entry("Id", FieldType.ID),
            Map.entry("Count", FieldType.LONG),
            Map.entry("Size", FieldType.DOUBLE),
            Map.entry("Time", FieldType.DATE),
            Map.entry("Took", FieldType.DURATION),
            Map.entry("Ok", FieldType.BOOLEAN),
            Map.entry("Ip", FieldType.IPV4_ADDRESS),
            Map.entry("Day", FieldType.DAY),
            Map.entry("Message", FieldType.TEXT),
            Map.entry("User", FieldType.KEYWORD),
            Map.entry("Int", FieldType.INTEGER));
    private static final Map<String, FieldType> TYPES_WITH_FLOAT = Map.of(
            "Count", FieldType.LONG,
            "Time", FieldType.DATE,
            "Float", FieldType.FLOAT,
            "Ip", FieldType.IPV4_ADDRESS);
    private static final Function<String, IndexField> NO_INDEX = name -> null;

    /// An old term of a number, ID, datetime, duration, boolean or IP address field whose value reads as the type
    /// becomes typed, and one that doesn't read, or whose condition isn't one that compares as the type, is left.
    ///
    /// @param field     The field.
    /// @param condition The condition.
    /// @param value     The old value.
    /// @param literal   The literal of the typed term, or blank if it is left.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', nullValues = "-", textBlock = """
            Id    | EQUALS                   | 123                      | 123
            Count | GREATER_THAN             | 10                       | 10
            Count | BETWEEN                  | 1,5                      | (1, 5)
            Count | IN                       | 1, 2,3                   | (1, 2, 3)
            Size  | LESS_THAN_OR_EQUAL_TO    | 2.5                      | 2.5
            Time  | GREATER_THAN_OR_EQUAL_TO | 2024-01-01T00:00:00.000Z | datetime('2024-01-01T00:00:00.000Z')
            Took  | LESS_THAN                | 5m                       | 5m
            Ok    | EQUALS                   | true                     | true
            Ip    | EQUALS                   | 10.0.0.1                 | '10.0.0.1'
            Ip    | EQUALS                   | 10.0.0.0/8               | '10.0.0.0/8'
            Ip    | EQUALS                   | 10.0.0                   | -
            Count | EQUALS                   | ten                      | -
            Count | BETWEEN                  | 1                        | -
            Count | CONTAINS                 | 1                        | -
            Count | NOT_EQUALS               | 1                        | -
            Count | EQUALS                   | ${n}                     | -
            Count | EQUALS                   | '10'                     | -
            Count | EQUALS                   | 0x10                     | -
            Count | BETWEEN                  | 5,1                      | -
            Count | BETWEEN                  | 5,5                      | -
            Int   | EQUALS                   | 3000000000               | -
            Int   | EQUALS                   | 30                       | 30
            Time  | BETWEEN                  | startOfDay(), startOfDay() - 1d        | -
            Day   | EQUALS                   | 2024-01-01               | -
            User  | EQUALS                   | 123                      | -
            Nope  | EQUALS                   | 123                      | -
            """)
    void testType(final String field, final Condition condition, final String value, final String literal) {
        final ExpressionTerm term = ExpressionTerm.builder().field(field).condition(condition).value(value).build();
        final ExpressionOperator tree = ExpressionOperator.builder().addTerm(term).build();
        final List<String> fixes = new ArrayList<>();

        final ExpressionOperator typed = StroomQLTermTyping.type(tree, TYPES, NO_INDEX,
                (was, now) -> fixes.add(was + " -> " + now));

        if (literal == null) {
            assertThat(typed).isSameAs(tree);
            assertThat(fixes).isEmpty();
        } else {
            final ExpressionTerm typedTerm = (ExpressionTerm) typed.getChildren().getFirst();
            assertThat(typedTerm.getLiteral()).isEqualTo(literal);
            assertThat(typedTerm.getCondition()).isEqualTo(condition);
            assertThat(fixes).containsExactly(field + " " + condition.getDisplayValue() + " " + value + " -> "
                                              + field + " " + condition.getDisplayValue() + " " + literal
                                              + " (typed)");
        }
    }

    /// A date term of between can have expressions, which are split as the old term split them.
    @Test
    void testDateBetweenOfExpressions() {
        final ExpressionOperator tree = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field("Time")
                        .condition(Condition.BETWEEN)
                        .value("startOfDay() - 1w, startOfDay()")
                        .build())
                .build();

        final ExpressionTerm typed = (ExpressionTerm) StroomQLTermTyping.type(tree, TYPES, NO_INDEX,
                (was, now) -> {
                }).getChildren().getFirst();

        assertThat(typed.hasLiteral()).isTrue();
        assertThat(typed.getValues()).hasSize(2);
    }

    /// A term under a not, at any depth, is left, as is a disabled one, and the terms beside them are still typed.
    @Test
    void testLeftUnderNotAndDisabled() {
        final ExpressionTerm underNot = ExpressionTerm.equals("Count", "1");
        final ExpressionTerm disabled = ExpressionTerm.builder()
                .enabled(false).field("Count").condition(Condition.EQUALS).value("2").build();
        final ExpressionOperator tree = ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder().op(Op.NOT)
                        .addOperator(ExpressionOperator.builder().op(Op.OR).addTerm(underNot).build())
                        .build())
                .addTerm(disabled)
                .addTerm(ExpressionTerm.equals("Count", "3"))
                .build();

        final ExpressionOperator typed = StroomQLTermTyping.type(tree, TYPES, NO_INDEX, (was, now) -> {
        });

        assertThat(((ExpressionOperator) ((ExpressionOperator) typed.getChildren().get(0)).getChildren().getFirst())
                .getChildren().getFirst()).isSameAs(underNot);
        assertThat(typed.getChildren().get(1)).isSameAs(disabled);
        assertThat(((ExpressionTerm) typed.getChildren().get(2)).getLiteral()).isEqualTo("3");
    }

    /// On an index, a term is typed only where the index searches the typed term exactly, as one that it narrows,
    /// or leaves to Stroom, needs the field's value to be fetched, so a search that runs could be refused.
    @Test
    void testIndexSearchesTypedTermExactly() {
        final Function<String, IndexField> index = name -> IndexFieldImpl.builder()
                .fldName(name)
                .fldType(TYPES_WITH_FLOAT.get(name))
                .build();

        assertThat(typedOn(index, "Count", Condition.GREATER_THAN, "10")).isEqualTo("10");
        assertThat(typedOn(index, "Time", Condition.LESS_THAN, "2024-01-01T00:00:00.000Z"))
                .isEqualTo("datetime('2024-01-01T00:00:00.000Z')");
        assertThat(typedOn(index, "Time", Condition.LESS_THAN, "2024-01-01T00:00:00.0001Z")).isNull();
        assertThat(typedOn(index, "Float", Condition.GREATER_THAN, "1.5")).isNull();
        assertThat(typedOn(index, "Float", Condition.EQUALS, "1.5")).isNull();
        assertThat(typedOn(index, "Ip", Condition.EQUALS, "10.0.0.1")).isNull();
        assertThat(typedOn(NO_INDEX, "Float", Condition.GREATER_THAN, "1.5")).isEqualTo("1.5");
        assertThat(typedOn(NO_INDEX, "Ip", Condition.EQUALS, "10.0.0.1")).isEqualTo("'10.0.0.1'");
    }

    /// `=` on an analysed field of an index is left, as the index's query parser and analyser read its value, which
    /// can't be run here, so its meaning as has isn't certain.
    @Test
    void testAnalysedLeft() {
        final ExpressionOperator tree = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.equals("Message", "failed login"))
                .build();
        final Function<String, IndexField> index = name -> IndexFieldImpl.builder()
                .fldName(name)
                .fldType(FieldType.TEXT)
                .analyzerType(AnalyzerType.STANDARD)
                .build();

        assertThat(StroomQLTermTyping.type(tree, TYPES, index, (was, now) -> {
        })).isSameAs(tree);
        assertThat(StroomQLTermTyping.notes(tree, TYPES, index)).singleElement().asString()
                .startsWith("'Message = failed login' is left")
                .contains("use has");
    }

    /// Each old term that is left, and would find other rows once typed, has a note that says why.
    @Test
    void testNotes() {
        final ExpressionOperator tree = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field("Count").condition(Condition.NOT_EQUALS).value("1").build())
                .addOperator(ExpressionOperator.builder().op(Op.NOT)
                        .addTerm(ExpressionTerm.equals("Count", "2"))
                        .build())
                .addTerm(ExpressionTerm.equals("User", "J*"))
                .addTerm(ExpressionTerm.equals("User", "jbloggs"))
                .addTerm(ExpressionTerm.equals("User", "123"))
                .addTerm(ExpressionTerm.equals("Count", "3"))
                .addTerm(ExpressionTerm.builder().field("Count").condition(Condition.NOT_EQUALS).value("x").build())
                .addTerm(ExpressionTerm.builder().field("User").condition(Condition.NOT_EQUALS).value("123").build())
                .addTerm(ExpressionTerm.equals("Day", "2024-01-01"))
                .build();

        final List<String> notes = StroomQLTermTyping.notes(tree, TYPES, NO_INDEX);

        assertThat(notes).satisfiesExactly(
                note -> assertThat(note).startsWith("'Count != 1' is left").contains("as it is !=")
                        .contains("add is null"),
                note -> assertThat(note).startsWith("'Count = 2' is left").contains("as it is under a not"),
                note -> assertThat(note).startsWith("'User = J*' is left").contains("not wildcards"),
                note -> assertThat(note).startsWith("'User = jbloggs' is left").contains("case matters"),
                note -> assertThat(note).startsWith("'User != 123' is left").contains("as it is !="),
                note -> assertThat(note).startsWith("'Day = 2024-01-01' is left").contains("midnight"));
    }

    // The literal of the typed term of an old term on a source, or null if it is left.
    private static String typedOn(final Function<String, IndexField> indexFields,
                                  final String field,
                                  final Condition condition,
                                  final String value) {
        final ExpressionOperator tree = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field(field).condition(condition).value(value).build())
                .build();
        final ExpressionOperator typed = StroomQLTermTyping.type(tree, TYPES_WITH_FLOAT, indexFields, (was, now) -> {
        });
        return typed == tree
                ? null
                : ((ExpressionTerm) typed.getChildren().getFirst()).getLiteral();
    }
}
