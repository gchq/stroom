/*
 * Copyright 2024 Crown Copyright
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

package stroom.dashboard.client.query;

import stroom.dashboard.shared.ComponentSelectionHandler;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.ParamUtil;
import stroom.query.api.StroomQLLiterals;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class SelectionHandlerExpressionBuilder {

    @Deprecated
    public static List<ComponentSelectionHandler> fixLegacySelectionHandlers(
            final List<ComponentSelectionHandler> selectionHandlers) {
        if (NullSafe.isEmptyCollection(selectionHandlers)) {
            return selectionHandlers;
        }

        final List<ComponentSelectionHandler> out = new ArrayList<>();
        for (final ComponentSelectionHandler selectionHandler : selectionHandlers) {
            if (selectionHandler.getExpression() == null) {
                out.add(selectionHandler);
            } else {
                final String componentId = NullSafe.getOrElse(selectionHandler,
                        ComponentSelectionHandler::getComponentId, "?");
                final ExpressionOperator expressionOperator = replaceExpressionParameters(
                        selectionHandler.getExpression(),
                        componentId);
                out.add(selectionHandler.copy().expression(expressionOperator).build());
            }
        }

        return out;
    }

    private static ExpressionOperator replaceExpressionParameters(final ExpressionOperator operator,
                                                                  final String componentId) {
        final ExpressionOperator.Builder builder = ExpressionOperator
                .builder()
                .enabled(operator.getEnabled())
                .op(operator.getOp());
        if (operator.getChildren() != null) {
            for (final ExpressionItem child : operator.getChildren()) {
                if (child instanceof final ExpressionOperator childOperator) {
                    builder.addOperator(replaceExpressionParameters(childOperator, componentId));

                } else if (child instanceof final ExpressionTerm term && !term.takesParams()) {
                    // Its text is as it is written.
                    builder.addTerm(term);
                } else if (child instanceof final ExpressionTerm term) {
                    final String value = term.getValue();
                    final List<String> keys = ParamUtil.getKeys(value);
                    if (!keys.isEmpty()) {
                        final Map<String, String> replacements = new HashMap<>();
                        for (final String key : keys) {
                            if (key.contains(".")) {
                                replacements.put(key, "${" + key + "}");
                            } else {
                                replacements.put(key, "${" + "component." + componentId + ".selection." + key + "}");
                            }
                        }
                        final ExpressionTerm.Builder termBuilder = ExpressionTerm.builder()
                                .enabled(term.enabled())
                                .field(term.getField())
                                .condition(term.getCondition())
                                .docRef(term.getDocRef())
                                .options(term.getOptions());
                        if (term.hasLiteral()) {
                            // Each value of the literal that is a parameter alone is renamed, which keeps the
                            // values apart and keeps their types; a parameter in quotes is text. No quotes are
                            // added around a key with spaces, as for a value (gh-6256).
                            termBuilder.literal(StroomQLLiterals.mapValues(term.getLiteral(), one -> List.of(
                                    ExpressionUtil.isParam(one)
                                            ? ParamUtil.replaceTermValueParameters(one, replacements::get, false)
                                            : one)));
                        } else {
                            // gh-6256 This is a term value so must not have quotes added around keys with spaces
                            termBuilder.value(ParamUtil.replaceTermValueParameters(value, replacements::get, false));
                        }
                        final ExpressionTerm expressionTerm = termBuilder.build();
                        if (ExpressionUtil.isValidTerm(expressionTerm, false)) {
                            builder.addTerm(expressionTerm);
                        }
                    } else {
                        builder.addTerm(term);
                    }
                } else {
                    // A condition is given its parameters by param(), so is kept as it is.
                    builder.addItem(child);
                }
            }
        }
        return builder.build();
    }
}
