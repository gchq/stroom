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
}
