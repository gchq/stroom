/*
 * Copyright 2016 Crown Copyright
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
import stroom.query.client.ConditionItem;
import stroom.query.client.Item;
import stroom.query.client.Operator;
import stroom.query.client.Term;
import stroom.util.shared.StringUtil;
import stroom.widget.htree.client.treelayout.util.DefaultTreeForTreeLayout;

import java.util.List;

public class ExpressionModel {

    public DefaultTreeForTreeLayout<Item> getTreeFromExpression(final ExpressionOperator expression) {
        Item root = null;

        if (expression != null) {
            root = convert(expression);
        }

        final DefaultTreeForTreeLayout<Item> tree = new DefaultTreeForTreeLayout<>(root);
        addChildrenToTree(tree, root, expression);
        return tree;
    }

    public ExpressionOperator getExpressionFromTree(final DefaultTreeForTreeLayout<Item> tree) {
        final Item item = tree.getRoot();
        if (item instanceof Operator) {
            final Operator source = (Operator) item;
            final ExpressionOperator.Builder dest = ExpressionOperator.builder()
                    .enabled(source.isEnabled())
                    .op(source.getOp());
            addChildrenFromTree(source, dest, tree);
            return dest.build();
        }
        return null;
    }

    private Item convert(final ExpressionItem expressionItem) {
        if (expressionItem != null) {
            if (expressionItem instanceof ExpressionOperator) {
                final ExpressionOperator expressionOperator = (ExpressionOperator) expressionItem;

                final Operator operator = new Operator();
                operator.setOp(expressionOperator.op());
                operator.setEnabled(expressionOperator.enabled());
                return operator;

            } else if (expressionItem instanceof ExpressionTerm) {
                final ExpressionTerm expressionTerm = (ExpressionTerm) expressionItem;

                final Term term = new Term();
                term.setField(expressionTerm.getField());
                term.setCondition(expressionTerm.getCondition());
                term.setValue(StringUtil.trimWhitespace(expressionTerm.getValue()));
                term.setLiteral(expressionTerm.getLiteral());
                term.setDocRef(expressionTerm.getDocRef());
                term.setOptions(expressionTerm.getOptions());
                term.setEnabled(expressionTerm.enabled());

                return term;
            } else if (expressionItem instanceof final ExpressionCondition expressionCondition) {
                final ConditionItem condition = new ConditionItem(expressionCondition.getExpression(),
                        expressionCondition.getFields());
                condition.setEnabled(expressionCondition.enabled());
                return condition;
            }
        }

        return null;
    }

    private void addChildrenToTree(final DefaultTreeForTreeLayout<Item> tree,
                                   final Item parent, final ExpressionOperator expressionOperator) {
        if (expressionOperator != null) {
            final List<ExpressionItem> children = expressionOperator.getChildren();
            if (children != null) {
                for (final ExpressionItem child : children) {
                    final Item item = convert(child);
                    tree.addChild(parent, item);
                    if (child instanceof ExpressionOperator) {
                        addChildrenToTree(tree, item, (ExpressionOperator) child);
                    }
                }
            }
        }
    }

    private void addChildrenFromTree(final Operator source,
                                     final ExpressionOperator.Builder dest,
                                     final DefaultTreeForTreeLayout<Item> tree) {
        final List<Item> children = tree.getChildren(source);
        if (children != null) {
            for (final Item child : children) {
                if (child instanceof Operator) {
                    final Operator operator = (Operator) child;
                    final ExpressionOperator.Builder childDest = ExpressionOperator
                            .builder()
                            .enabled(operator.isEnabled())
                            .op(operator.getOp());
                    addChildrenFromTree(operator, childDest, tree);
                    dest.addOperator(childDest.build());
                } else if (child instanceof Term) {
                    final Term term = (Term) child;
                    final String termValue = StringUtil.trimWhitespace(term.getValue());

                    final ExpressionTerm.Builder builder = ExpressionTerm.builder()
                            .enabled(term.isEnabled())
                            .field(term.getField())
                            .condition(term.getCondition())
                            .docRef(term.getDocRef())
                            .options(term.getOptions());
                    // A literal is kept while the value is still its plain text, and is plain text once edited.
                    if (term.getLiteral() != null && isTextOf(termValue, term.getLiteral())) {
                        builder.literal(term.getLiteral());
                    } else {
                        builder.value(termValue);
                    }
                    dest.addTerm(builder.build());
                } else if (child instanceof final ConditionItem condition) {
                    dest.addItem(ExpressionCondition.builder()
                            .enabled(condition.isEnabled())
                            .expression(condition.getExpression())
                            .fields(condition.getFields())
                            .build());
                }
            }
        }
    }

    // Whether a value is the plain text of a literal, as the editor shows it.
    private static boolean isTextOf(final String value, final String literal) {
        final String text = ExpressionTerm.builder().literal(literal).build().getValue();
        return StringUtil.trimWhitespace(text).equals(value);
    }
}
