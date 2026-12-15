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

package stroom.search.extraction;

import stroom.query.common.v2.ErrorConsumerImpl;
import stroom.query.common.v2.RerankScoringFilter;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskTerminatedException;
import stroom.util.shared.ErrorMessage;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TestExtractionDecorator {

    @Test
    void testFailureClosingARerankFilterIsReportedAndTheOthersAreClosed() {
        final RerankScoringFilter failing = Mockito.mock(RerankScoringFilter.class);
        doThrow(new RuntimeException("rerank failed")).when(failing).close();
        final RerankScoringFilter other = Mockito.mock(RerankScoringFilter.class);
        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();

        ExtractionDecorator.closeRerankScoringFilters(List.of(failing, other), errorConsumer);

        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getMessage)
                .singleElement()
                .asString()
                .contains("rerank failed");
        verify(other).close();
    }

    @Test
    void testStoppedSearchIsPassedOnAndNoMoreFiltersAreClosed() {
        final RerankScoringFilter stopped = Mockito.mock(RerankScoringFilter.class);
        doThrow(new TaskTerminatedException()).when(stopped).close();
        final RerankScoringFilter other = Mockito.mock(RerankScoringFilter.class);
        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();

        assertThatThrownBy(() -> ExtractionDecorator.closeRerankScoringFilters(List.of(stopped, other),
                errorConsumer))
                .isInstanceOf(TaskTerminatedException.class);

        assertThat(errorConsumer.getErrorMessages())
                .isEmpty();
        verify(other, never()).close();
    }

    @Test
    void testFiltersAreClosedWhenExtractionFailed() {
        final RerankScoringFilter filter = Mockito.mock(RerankScoringFilter.class);
        final TaskContext taskContext = Mockito.mock(TaskContext.class);
        final CompletableFuture<Void> extractions = CompletableFuture.failedFuture(
                new RuntimeException("extraction failed"));

        assertThatThrownBy(() -> ExtractionDecorator.awaitThenCloseRerankScoringFilters(extractions,
                taskContext,
                List.of(filter),
                new ErrorConsumerImpl()))
                .hasRootCauseMessage("extraction failed");

        // The rows the filter holds are scored and passed on.
        verify(filter).close();
    }

    @Test
    void testFiltersAreNotClosedWhenTheSearchWasStopped() {
        final RerankScoringFilter filter = Mockito.mock(RerankScoringFilter.class);
        final TaskContext taskContext = Mockito.mock(TaskContext.class);
        when(taskContext.isTerminated()).thenReturn(true);

        ExtractionDecorator.awaitThenCloseRerankScoringFilters(CompletableFuture.completedFuture(null),
                taskContext,
                List.of(filter),
                new ErrorConsumerImpl());

        verify(filter, never()).close();
    }

    @Test
    void testFiltersAreClosedWhenExtractionFinished() {
        final RerankScoringFilter filter = Mockito.mock(RerankScoringFilter.class);

        ExtractionDecorator.awaitThenCloseRerankScoringFilters(CompletableFuture.completedFuture(null),
                Mockito.mock(TaskContext.class),
                List.of(filter),
                new ErrorConsumerImpl());

        verify(filter).close();
    }

    @Test
    void testFiltersThatCloseCleanlyReportNothing() {
        final RerankScoringFilter filter = Mockito.mock(RerankScoringFilter.class);
        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();

        ExtractionDecorator.closeRerankScoringFilters(List.of(filter), errorConsumer);

        assertThat(errorConsumer.getErrorMessages())
                .isEmpty();
        verify(filter).close();
    }
}
