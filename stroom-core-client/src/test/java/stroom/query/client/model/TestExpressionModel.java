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
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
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

    @Test
    void aLiteralWhoseValueIsEditedBecomesPlainText() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field("Feed")
                        .condition(Condition.EQUALS)
                        .literal("'a'")
                        .build())
                .build();
        final ExpressionModel model = new ExpressionModel();
        final DefaultTreeForTreeLayout<Item> tree = model.getTreeFromExpression(expression);
        final Term term = (Term) tree.getChildren(tree.getRoot()).getFirst();
        term.setValue("b");

        final ExpressionTerm saved = (ExpressionTerm) model.getExpressionFromTree(tree).getChildren().getFirst();
        assertThat(saved.getLiteral()).isNull();
        assertThat(saved.getValue()).isEqualTo("b");
    }
}
