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

package stroom.query.common.v2;

import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.util.shared.ErrorMessage;
import stroom.util.shared.Severity;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;

class TestResultStore {

    private static final String NODE = "node1";

    @Test
    void searchWithNoMessages() {
        final ResultStore resultStore = resultStore(ExpressionContext.builder().build(), new ErrorConsumerImpl());
        assertThat(resultStore.getErrors()).isEmpty();
    }

    // What compiles the expressions of a search gives its hints to the context of the search.
    @Test
    void hintsOfCompilingAreWarningsOfTheSearch() {
        final ExpressionContext expressionContext = ExpressionContext.builder().build();
        final ResultStore resultStore = resultStore(expressionContext, new ErrorConsumerImpl());

        expressionContext.getHints().add("One hint");
        expressionContext.getHints().add("Another hint");

        assertThat(resultStore.getErrors()).containsExactly(
                new ErrorMessage(Severity.WARNING, "One hint"),
                new ErrorMessage(Severity.WARNING, "Another hint"));
        // They are part of every answer of the search, as its other messages are.
        assertThat(resultStore.getErrors()).hasSize(2);
    }

    @Test
    void hintsComeAfterTheOtherMessagesOfTheSearch() {
        final ExpressionContext expressionContext = ExpressionContext.builder().build();
        final ErrorConsumer errorConsumer = new ErrorConsumerImpl();
        final ResultStore resultStore = resultStore(expressionContext, errorConsumer);

        errorConsumer.add(Severity.ERROR, () -> "An error");
        resultStore.addError(new RuntimeException("An error of a node"));
        expressionContext.getHints().add("A hint");

        assertThat(resultStore.getErrors()).containsExactlyInAnyOrder(
                new ErrorMessage(Severity.ERROR, "An error"),
                new ErrorMessage(Severity.ERROR, "An error of a node", NODE),
                new ErrorMessage(Severity.WARNING, "A hint"));
        assertThat(resultStore.getErrors().getLast()).isEqualTo(new ErrorMessage(Severity.WARNING, "A hint"));
    }

    @Test
    void hintThatIsAlreadyAMessageIsNotGivenTwice() {
        final ExpressionContext expressionContext = ExpressionContext.builder().build();
        final ErrorConsumer errorConsumer = new ErrorConsumerImpl();
        final ResultStore resultStore = resultStore(expressionContext, errorConsumer);

        errorConsumer.add(Severity.WARNING, () -> "A hint");
        expressionContext.getHints().add("A hint");

        assertThat(resultStore.getErrors()).containsExactly(new ErrorMessage(Severity.WARNING, "A hint"));
    }

    @Test
    void searchWithNoContextHasNoHints() {
        final ErrorConsumer errorConsumer = new ErrorConsumerImpl();
        final ResultStore resultStore = resultStore(null, errorConsumer);
        assertThat(resultStore.getErrors()).isEmpty();

        errorConsumer.add(Severity.ERROR, () -> "An error");
        assertThat(resultStore.getErrors()).containsExactly(new ErrorMessage(Severity.ERROR, "An error"));
    }

    private static ResultStore resultStore(final ExpressionContext expressionContext,
                                           final ErrorConsumer errorConsumer) {
        final CoprocessorsImpl coprocessors = Mockito.mock(CoprocessorsImpl.class);
        Mockito.when(coprocessors.getExpressionContext()).thenReturn(expressionContext);
        Mockito.when(coprocessors.getErrorConsumer()).thenReturn(errorConsumer);
        return new ResultStore(null, null, null, coprocessors, NODE, null, null, null, null);
    }
}
