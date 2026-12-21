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

import stroom.index.shared.IndexConstants;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.ErrorConsumerImpl;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.RerankScoringFilter;
import stroom.query.common.v2.WhereCheck;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.search.extraction.ExtractionDecorator.CheckedField;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskTerminatedException;
import stroom.util.shared.ErrorMessage;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TestExtractionDecorator {

    private static final FieldIndex FIELD_INDEX = new FieldIndex();
    private static final int EVENT_ID = FIELD_INDEX.create(IndexConstants.EVENT_ID);
    private static final int COUNT = FIELD_INDEX.create("Count");
    private static final int USER = FIELD_INDEX.create("UserId");
    // Count is stored in the index, UserId isn't.
    private static final List<CheckedField> CHECKED = List.of(
            new CheckedField("Count", COUNT, true),
            new CheckedField("UserId", USER, false));

    // A field the pipeline doesn't give is taken from the values the index stored for the row's event.
    @Test
    void anExtractedRowIsGivenTheStoredValueOfItsEvent() {
        final Val[] row = row(ValLong.create(7));
        final Val[] stored = storedOf(row, Map.of(7L, stored(ValLong.create(5))));

        assertThat(ExtractionDecorator.withStored(row, stored, CHECKED)[COUNT]).isEqualTo(ValLong.create(5));
    }

    // A stored field that the event has no value of is null, so the check reads it as null.
    @Test
    void aStoredFieldWithNoValueIsNull() {
        final Val[] row = row(ValLong.create(7));
        final Val[] stored = storedOf(row, Map.of(7L, stored(null)));

        final Val[] checked = ExtractionDecorator.withStored(row, stored, CHECKED);

        assertThat(checked[COUNT]).isEqualTo(ValNull.INSTANCE);
        assertThat(checked[USER]).isNull();
    }

    // Where the pipeline doesn't give the event id, the stored values can't be found, so a field that the row has
    // no value of stays missing and the row is kept unchecked, rather than being checked as null and left out.
    @Test
    void anExtractedRowWithNoEventIdKeepsItsMissingFieldsMissing() {
        final Val[] row = row(null);
        final Val[] stored = storedOf(row, Map.of(7L, stored(ValLong.create(5))));

        assertThat(stored).isNull();
        assertThat(ExtractionDecorator.withStored(row, stored, CHECKED)[COUNT]).isNull();
    }

    // A value that the pipeline gives is kept.
    @Test
    void anExtractedValueIsKept() {
        final Val[] row = row(ValLong.create(7));
        row[USER] = ValString.create("bob");
        final Val[] stored = storedOf(row, Map.of(7L, stored(ValLong.create(5))));

        assertThat(ExtractionDecorator.withStored(row, stored, CHECKED)[USER]).isEqualTo(ValString.create("bob"));
    }

    // A row with a list of values of a field that the check reads, as a field that can have many values gives, is
    // kept if any of them passes, as the index found it, rather than the list being compared whole.
    @Test
    void aRowWithAListIsKeptIfAnyOfItsValuesPasses() {
        final WhereCheck check = check(ExpressionTerm.equals("UserId", "bob"));
        final Val[] row = row(ValLong.create(7));
        row[USER] = ValList.ofAny(List.of(ValString.create("alice"), ValString.create("bob")));

        assertThat(ExtractionDecorator.passes(check, row, CHECKED, null, () -> "example")).isTrue();

        row[USER] = ValList.ofAny(List.of(ValString.create("alice"), ValString.create("carol")));
        assertThat(ExtractionDecorator.passes(check, row, CHECKED, null, () -> "example")).isFalse();
    }

    // != of a list is true only if no value is the value, as not of a part is for a field with many values.
    @Test
    void aRowWithAListFailsNotEqualsIfAnyValueIsTheValue() {
        final WhereCheck check = check(ExpressionTerm.builder()
                .field("UserId")
                .condition(Condition.NOT_EQUALS)
                .value("bob")
                .build());
        final Val[] row = row(ValLong.create(7));
        row[USER] = ValList.ofAny(List.of(ValString.create("alice"), ValString.create("bob")));

        assertThat(ExtractionDecorator.passes(check, row, CHECKED, null, () -> "example")).isFalse();
    }

    // A row with no lists is checked as it always was.
    @Test
    void aRowWithoutAListIsCheckedAsBefore() {
        final WhereCheck check = check(ExpressionTerm.equals("UserId", "bob"));
        final Val[] row = row(ValLong.create(7));
        row[USER] = ValString.create("bob");
        row[COUNT] = ValLong.create(1);

        assertThat(ExtractionDecorator.passes(check, row, CHECKED, null, () -> "example")).isTrue();
    }

    @Test
    void exampleOfNamesTheRowsStreamAndEvent() {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create(IndexConstants.STREAM_ID);
        fieldIndex.create(IndexConstants.EVENT_ID);

        assertThat(ExtractionDecorator.exampleOf(new Val[]{ValLong.create(3), ValLong.create(9)}, fieldIndex))
                .isEqualTo("Stream 3, event 9");
        assertThat(ExtractionDecorator.exampleOf(new Val[]{ValLong.create(3)}, fieldIndex))
                .isEqualTo("Stream 3, event null");
        assertThat(ExtractionDecorator.exampleOf(new Val[0], new FieldIndex()))
                .isEqualTo("Stream null, event null");
    }

    private static WhereCheck check(final ExpressionTerm term) {
        return WhereCheck.create(
                        ExpressionOperator.builder().addTerm(term).build(),
                        item -> true,
                        FIELD_INDEX,
                        field -> "Count".equals(field)
                                ? FieldType.LONG
                                : FieldType.TEXT,
                        DateTimeSettings.builder().build(),
                        new ExpressionPredicateFactory(),
                        message -> {
                            throw new AssertionError(message);
                        })
                .orElseThrow();
    }

    private static Val[] row(final Val eventId) {
        final Val[] row = new Val[FIELD_INDEX.size()];
        row[EVENT_ID] = eventId;
        return row;
    }

    private static Val[] stored(final Val count) {
        final Val[] stored = new Val[FIELD_INDEX.size()];
        stored[COUNT] = count;
        return stored;
    }

    private static Val[] storedOf(final Val[] row, final Map<Long, Val[]> storedValues) {
        return ExtractionDecorator.storedOf(row, storedValues, FIELD_INDEX);
    }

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
