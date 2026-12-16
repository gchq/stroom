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

package stroom.query.client.model;

import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;
import stroom.query.client.ConditionItem;
import stroom.query.client.Item;
import stroom.query.client.Term;
import stroom.widget.htree.client.treelayout.util.DefaultTreeForTreeLayout;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestExpressionModel {

    @Test
    void conditionsAndLiteralsAreKeptWhenNothingIsEdited() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field("Feed")
                        .condition(Condition.IN)
                        .literal("('a, b', 'c')")
                        .build())
                .addItem(ExpressionCondition.builder()
                        .expression("lowerCase(Feed) = 'x'")
                        .fields(List.of("Feed"))
                        .enabled(false)
                        .build())
                .build();
        final ExpressionModel model = new ExpressionModel();

        assertThat(model.getExpressionFromTree(model.getTreeFromExpression(expression))).isEqualTo(expression);
    }

    // A typed term whose value is edited is written as a literal of its field's type, and one that isn't keeps
    // what it was saved with
    @Test
    void anEditedValueIsWrittenAsALiteral() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field("Feed")
                        .condition(Condition.EQUALS)
                        .literal("'a'")
                        .build())
                .addTerm("Count", Condition.EQUALS, "5")
                .build();
        final ExpressionModel model = new ExpressionModel();
        final DefaultTreeForTreeLayout<Item> tree = model.getTreeFromExpression(expression);
        final Term term = (Term) tree.getChildren(tree.getRoot()).getFirst();
        term.write("Feed", Condition.EQUALS, FieldType.TEXT, List.of("b"));

        final List<ExpressionItem> saved = model.getExpressionFromTree(tree).getChildren();
        assertThat(((ExpressionTerm) saved.getFirst()).getLiteral()).isEqualTo("'b'");
        assertThat(((ExpressionTerm) saved.get(1)).getLiteral()).isNull();
        assertThat(((ExpressionTerm) saved.get(1)).getValue()).isEqualTo("5");
    }

    // A condition's text is saved as it is edited, with the fields that the server read it to use
    @Test
    void anEditedConditionIsSavedWithItsFields() {
        final ExpressionModel model = new ExpressionModel();
        final DefaultTreeForTreeLayout<Item> tree = model.getTreeFromExpression(ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder().expression("lowerCase(Feed) = 'x'").fields(List.of("Feed"))
                        .build())
                .build());
        final ConditionItem condition = (ConditionItem) tree.getChildren(tree.getRoot()).getFirst();

        assertThat(condition.write("lowerCase(System) = 'y'")).isTrue();
        assertThat(condition.isUnchecked()).isTrue();
        condition.checked("lowerCase(System) = 'y'", List.of("System"), null);

        final ExpressionCondition saved = (ExpressionCondition) model.getExpressionFromTree(tree).getChildren()
                .getFirst();
        assertThat(saved.getExpression()).isEqualTo("lowerCase(System) = 'y'");
        assertThat(saved.getFields()).containsExactly("System");
    }

    // What the server read of text that has since changed is left out, and a reason it gave is kept until the text
    // changes
    @Test
    void aConditionKeepsWhatTheServerReadOfItsTextAsItIsNow() {
        final ConditionItem condition = new ConditionItem("a", List.of());
        condition.write("b(");
        condition.checked("a", List.of("A"), null);
        assertThat(condition.isUnchecked()).isTrue();

        condition.checked("b(", null, "Can't be read");
        assertThat(condition.getInvalidReason()).isEqualTo("Can't be read");
        // Until the server has read the new text, its fields aren't known, so it can't be kept
        condition.write("b()");
        assertThat(condition.getInvalidReason()).startsWith("The condition is still being read");
        condition.checked("b()", List.of(), null);
        assertThat(condition.getInvalidReason()).isNull();

        assertThat(new ConditionItem("", null).getInvalidReason()).startsWith("Must have a condition");
    }
}
