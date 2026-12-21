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

package stroom.query.client;

import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestTerm {

    private static final String LITERAL = "('a, b', 'c')";

    @Test
    void typedTermShowsItsLiteralAndItsValuesInItsBoxes() {
        final Term term = typed();

        assertThat(term.toString()).isEqualTo("Feed in ('a, b', 'c')");
        // A value with a comma is in quotes in the box of in, so that it is one value
        assertThat(term.getBoxes()).containsExactly("'a, b', c");
    }

    @Test
    void termThatIsntEditedKeepsWhatItWasSavedWith() {
        final Term typed = typed();
        typed.write("Feed", Condition.IN, FieldType.TEXT, typed.getBoxes());
        assertThat(typed.toExpressionTerm()).isEqualTo(typedExpressionTerm());

        final Term untyped = untyped("ab*");
        untyped.write("Feed", Condition.EQUALS, FieldType.TEXT, List.of("ab*"));
        assertThat(untyped.getLiteral()).isNull();
        assertThat(untyped.toExpressionTerm().getValue()).isEqualTo("ab*");
        assertThat(untyped.getNote()).isNull();
    }

    @Test
    void editedValueIsWrittenAsALiteralOfTheFieldsType() {
        final Term term = typed();
        term.write("Feed", Condition.IN, FieldType.TEXT, List.of("'a, b', d"));
        assertThat(term.getLiteral()).isEqualTo("('a, b', 'd')");

        final Term count = untyped("5");
        count.write("Count", Condition.GREATER_THAN, FieldType.LONG, List.of("10"));
        assertThat(count.toExpressionTerm().getLiteral()).isEqualTo("10");
        assertThat(count.toString()).isEqualTo("Count > 10");
    }

    // Changing the condition or the field is an edit too
    @Test
    void changedConditionIsAnEdit() {
        final Term term = untyped("abc");
        term.write("Feed", Condition.CONTAINS, FieldType.TEXT, List.of("abc"));
        assertThat(term.getLiteral()).isEqualTo("'abc'");
    }

    // Text that can't be read as the type is kept as it is typed, with the reason, until it is put right
    @Test
    void valueThatCantBeReadIsKeptWithTheReason() {
        final Term term = untyped("5");
        term.write("Count", Condition.EQUALS, FieldType.LONG, List.of("lots"));
        assertThat(term.getLiteral()).isNull();
        assertThat(term.getValue()).isEqualTo("lots");
        assertThat(term.getInvalidReason()).isEqualTo("Must be a whole number, as 10");
        assertThat(term.getBoxes()).containsExactly("lots");

        term.write("Count", Condition.EQUALS, FieldType.LONG, List.of("7"));
        assertThat(term.getInvalidReason()).isNull();
        assertThat(term.getLiteral()).isEqualTo("7");
    }

    // An old term's = had wildcards and ignored case; once typed it is exact, which a note says
    @Test
    void editedOldTermSaysWhatItNowMeans() {
        final Term term = untyped("ab*");
        term.write("Feed", Condition.EQUALS, FieldType.TEXT, List.of("ab*c"));
        assertThat(term.getLiteral()).isEqualTo("'ab*c'");
        assertThat(term.getNote()).contains("* and ? are characters");

        final Term typed = typed();
        typed.write("Feed", Condition.IN, FieldType.TEXT, List.of("x*"));
        assertThat(typed.getNote()).isNull();
    }

    // The note shows as the value is typed, before it is written
    @Test
    void noteIsGivenForWhatIsTypedWithoutWritingIt() {
        final Term term = untyped("ab");
        assertThat(term.noteFor("Feed", Condition.EQUALS, FieldType.TEXT, List.of("ab"))).isNull();
        assertThat(term.noteFor("Feed", Condition.EQUALS, FieldType.TEXT, List.of("ab?")))
                .contains("* and ? are characters");
        assertThat(term.getLiteral()).isNull();
        assertThat(term.noteFor("Count", Condition.EQUALS, FieldType.LONG, List.of("x"))).isNull();
        assertThat(typed().noteFor("Feed", Condition.IN, FieldType.TEXT, List.of("x*"))).isNull();
    }

    @Test
    void termTakesNoParametersWhileItIsntEdited() {
        final Term term = Term.of(ExpressionTerm.builder()
                .field("Feed")
                .condition(Condition.EQUALS)
                .literal("'${x}'")
                .takesParams(false)
                .build());
        assertThat(term.toExpressionTerm().takesParams()).isFalse();
        assertThat(term.copy().toExpressionTerm().takesParams()).isFalse();

        term.write("Feed", Condition.EQUALS, FieldType.TEXT, List.of("${y}"));
        assertThat(term.toExpressionTerm().takesParams()).isTrue();
        assertThat(term.getLiteral()).isEqualTo("${y}");
    }

    // Changing only its field or condition doesn't make the text ${x} a parameter
    @Test
    void termKeepsItsParametersAsTextWhileItsValueIsntEdited() {
        final Term term = Term.of(ExpressionTerm.builder()
                .field("Message")
                .condition(Condition.EQUALS)
                .literal("'price ${x}'")
                .takesParams(false)
                .build());
        term.write("Message", Condition.CONTAINS, FieldType.TEXT, term.getBoxes());
        assertThat(term.toExpressionTerm().takesParams()).isFalse();
        assertThat(term.getLiteral()).isEqualTo("'price ${x}'");

        final Term whole = Term.of(ExpressionTerm.builder()
                .field("Message")
                .condition(Condition.EQUALS)
                .literal("'${x}'")
                .takesParams(false)
                .build());
        whole.write("Other", Condition.EQUALS, FieldType.TEXT, whole.getBoxes());
        assertThat(whole.toExpressionTerm().takesParams()).isFalse();
        assertThat(whole.getLiteral()).isEqualTo("'${x}'");
    }

    // An old between is shown in two boxes, trimmed as the editor's are, so isn't taken to be edited
    @Test
    void oldBetweenThatIsntEditedKeepsWhatItWasSavedWith() {
        final Term term = Term.of(ExpressionTerm.builder()
                .field("Feed")
                .condition(Condition.BETWEEN)
                .value("a, m")
                .build());
        assertThat(term.getBoxes()).containsExactly("a", "m");
        term.write("Feed", Condition.BETWEEN, FieldType.TEXT, List.of("a", "m"));
        assertThat(term.getLiteral()).isNull();
        assertThat(term.toExpressionTerm().getValue()).isEqualTo("a, m");
    }

    private static ExpressionTerm typedExpressionTerm() {
        return ExpressionTerm.builder().field("Feed").condition(Condition.IN).literal(LITERAL).build();
    }

    private static Term typed() {
        return Term.of(typedExpressionTerm());
    }

    private static Term untyped(final String value) {
        return Term.of(ExpressionTerm.builder().field("Feed").condition(Condition.EQUALS).value(value).build());
    }
}
