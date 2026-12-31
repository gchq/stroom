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

package stroom.dashboard.client.query;

import stroom.dashboard.shared.ComponentSelectionHandler;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestSelectionHandlerExpressionBuilder {

    private static final String COMPONENT_ID = "table-abc";
    private static final String FIELD = "UserId";

    @Test
    @SuppressWarnings("deprecation")
    void literalHasItsParametersRenamedAndItsValuesKeptApart() {
        final ComponentSelectionHandler handler = ComponentSelectionHandler.builder()
                .id("h1")
                .componentId("table1")
                .expression(ExpressionOperator.builder()
                        .addTerm(ExpressionTerm.builder()
                                .field("Feed")
                                .condition(Condition.IN)
                                .literal("('a, b', ${Feed}, '${Feed}')")
                                .build())
                        .build())
                .build();

        final List<ComponentSelectionHandler> fixed = SelectionHandlerExpressionBuilder.fixLegacySelectionHandlers(
                List.of(handler));

        // A parameter in quotes is text, so is kept as it is.
        assertThat(((ExpressionTerm) fixed.getFirst().getExpression().getChildren().getFirst()).getLiteral())
                .isEqualTo("('a, b', ${component.table1.selection.Feed}, '${Feed}')");
    }

    @Test
    void legacyKeyWithSpaceIsNotQuoted() {
        // gh-6256
        final List<ComponentSelectionHandler> fixed = SelectionHandlerExpressionBuilder.fixLegacySelectionHandlers(
                List.of(selectionHandler(COMPONENT_ID, "${User Id}")));

        assertThat(fixed).extracting(ComponentSelectionHandler::getExpression)
                .containsExactly(operator("${component." + COMPONENT_ID + ".selection.User Id}"));
    }

    @Test
    void legacyKeyWithoutSpaceIsQualified() {
        final List<ComponentSelectionHandler> fixed = SelectionHandlerExpressionBuilder.fixLegacySelectionHandlers(
                List.of(selectionHandler(COMPONENT_ID, "${UserId}")));

        assertThat(fixed).extracting(ComponentSelectionHandler::getExpression)
                .containsExactly(operator("${component." + COMPONENT_ID + ".selection.UserId}"));
    }

    @Test
    void legacyKeyWithNoComponentUsesWildcard() {
        final List<ComponentSelectionHandler> fixed = SelectionHandlerExpressionBuilder.fixLegacySelectionHandlers(
                List.of(selectionHandler(null, "${User Id}")));

        assertThat(fixed).extracting(ComponentSelectionHandler::getExpression)
                .containsExactly(operator("${component.?.selection.User Id}"));
    }

    @Test
    void qualifiedKeyWithSpaceIsUnchanged() {
        final String value = "${component.other.selection.User Id}";
        final List<ComponentSelectionHandler> fixed = SelectionHandlerExpressionBuilder.fixLegacySelectionHandlers(
                List.of(selectionHandler(COMPONENT_ID, value)));

        assertThat(fixed).extracting(ComponentSelectionHandler::getExpression)
                .containsExactly(operator(value));
    }

    @Test
    void literalValueWithSpaceIsUnchanged() {
        final List<ComponentSelectionHandler> fixed = SelectionHandlerExpressionBuilder.fixLegacySelectionHandlers(
                List.of(selectionHandler(COMPONENT_ID, "jo bloggs")));

        assertThat(fixed).extracting(ComponentSelectionHandler::getExpression)
                .containsExactly(operator("jo bloggs"));
    }

    @Test
    void noHandlersGivesNoHandlers() {
        assertThat(SelectionHandlerExpressionBuilder.fixLegacySelectionHandlers(List.of())).isEmpty();
        assertThat(SelectionHandlerExpressionBuilder.fixLegacySelectionHandlers(null)).isNull();
    }

    private static ComponentSelectionHandler selectionHandler(final String componentId, final String value) {
        return ComponentSelectionHandler.builder()
                .id("handler")
                .componentId(componentId)
                .expression(operator(value))
                .enabled(true)
                .build();
    }

    private static ExpressionOperator operator(final String value) {
        return ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field(FIELD)
                        .condition(Condition.EQUALS)
                        .value(value)
                        .build())
                .build();
    }
}
