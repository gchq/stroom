/*
 * Copyright 2020 Crown Copyright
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

import stroom.docref.DocRef;
import stroom.query.api.TableSettings;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.Severity;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiConsumer;

public final class CoprocessorsImpl implements Coprocessors, HasCompletionState {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(CoprocessorsImpl.class);

    private final Map<Integer, Coprocessor> coprocessorMap;
    private final Map<String, TableCoprocessor> componentIdCoprocessorMap;
    private final Map<DocRef, Set<Coprocessor>> extractionPipelineCoprocessorMap;
    private final FieldIndex fieldIndex;
    private final LongAdder counter = new LongAdder();
    private final ErrorConsumer errorConsumer;
    private final ExpressionContext expressionContext;
    // The joins rows go through before the coprocessors, if the query has any.
    private volatile JoiningCoprocessors joins;
    // Run once, when the coprocessors are first cleared, to release the joins' tables. Coprocessors
    // can be cleared more than once, but the tables were only used once.
    private final AtomicReference<Runnable> onClear = new AtomicReference<>();
    // True for the coprocessors of the node that built the join tables, not those of a node with a
    // copy. Only these give a right or full join's unmatched rows when they complete.
    private volatile boolean ownsJoinTables;
    // True once the search was stopped or failed, when a right or full join's matches aren't all
    // known, so its unmatched rows aren't given.
    private volatile boolean unmatchedJoinedRowsWithheld;
    // True once a right or full join's unmatched rows have been dealt with, which only happens once.
    private final AtomicBoolean unmatchedJoinedRowsDone = new AtomicBoolean();

    CoprocessorsImpl(final Map<Integer, Coprocessor> coprocessorMap,
                     final Map<String, TableCoprocessor> componentIdCoprocessorMap,
                     final Map<DocRef, Set<Coprocessor>> extractionPipelineCoprocessorMap,
                     final FieldIndex fieldIndex,
                     final ErrorConsumer errorConsumer,
                     final ExpressionContext expressionContext) {
        this.coprocessorMap = coprocessorMap;
        this.componentIdCoprocessorMap = componentIdCoprocessorMap;
        this.extractionPipelineCoprocessorMap = extractionPipelineCoprocessorMap;
        this.fieldIndex = fieldIndex;
        this.errorConsumer = errorConsumer;
        this.expressionContext = expressionContext;
    }

    @Override
    public void readPayloads(final Input input) {
        // Payloads from other nodes are already joined: each node applies a search's joins to its own
        // rows, with a copy of the join tables (see JoinTableTransfer).
        // If the remote node hasn't started yet it will return 0 results so by default we need to tell the calling
        // process that we still want to keep polling by returning true by default.
        final int length = input.readInt();
        for (int i = 0; i < length; i++) {
            final int coprocessorId = input.readInt();
            final Coprocessor coprocessor = coprocessorMap.get(coprocessorId);
            coprocessor.readPayload(input);
        }
        // A right or full join's rows that the other node's rows matched follow, so they aren't given
        // as unmatched.
        final JoiningCoprocessors joins = this.joins;
        if (joins != null) {
            joins.readMatched(input);
        }
    }

    @Override
    public void writePayloads(final Output output) {
        output.writeInt(coprocessorMap.size());
        for (final Entry<Integer, Coprocessor> entry : coprocessorMap.entrySet()) {
            final int coprocessorId = entry.getKey();
            final Coprocessor coprocessor = entry.getValue();
            output.writeInt(coprocessorId);
            coprocessor.writePayload(output);
        }
        final JoiningCoprocessors joins = this.joins;
        if (joins != null) {
            joins.writeMatched(output);
        }
    }

    // Gives the rows of a right or full join's table that never matched, as the join's last rows, now
    // that the first source has been searched on every node and its matches are all known. They are
    // only given once, and not if the search was stopped or failed.
    private void giveUnmatchedJoinedRows() {
        final JoiningCoprocessors joins = this.joins;
        if (joins == null
            || !ownsJoinTables
            || !joins.givesUnmatchedJoinedRows()
            || !unmatchedJoinedRowsDone.compareAndSet(false, true)) {
            return;
        }
        if (unmatchedJoinedRowsWithheld || hasFailed()) {
            errorConsumer.add(Severity.WARNING, () -> "The joined rows with no match were left out, as the "
                                                      + "search didn't finish");
            return;
        }
        try {
            joins.giveUnmatchedJoinedRows(this::acceptUnjoined);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Error giving unmatched joined rows: " + e.getMessage(), e);
            errorConsumer.add(e);
        }
    }

    private boolean hasFailed() {
        return errorConsumer.getErrorMessages()
                .stream()
                .anyMatch(message -> message.getSeverity().greaterThanOrEqual(Severity.ERROR));
    }

    /// Makes every row go through a query's joins before the coprocessors. Set this before the
    /// search starts.
    ///
    /// @param joins                    The joins, made with [#getUnjoined()] as their coprocessors.
    /// @param onClear                  Run when these coprocessors are cleared, e.g. to delete the joins'
    ///                                 tables.
    /// @param ownsJoinTables           True if these are the coprocessors of the node that built the
    ///                                 join tables, not a node with a copy, so give a right or full
    ///                                 join's unmatched rows when they complete.
    void setJoins(final JoiningCoprocessors joins,
                  final Runnable onClear,
                  final boolean ownsJoinTables) {
        this.joins = joins;
        this.onClear.set(onClear);
        this.ownsJoinTables = ownsJoinTables;
    }

    /// Stops a right or full join's unmatched rows being given when these coprocessors complete, as
    /// the search was stopped or failed, so not every match is known.
    void withholdUnmatchedJoinedRows() {
        unmatchedJoinedRowsWithheld = true;
    }

    /// Gets the settings of each table these coprocessors fill, as the parsed query made them.
    ///
    /// @return The settings.
    List<TableSettings> getTableSettings() {
        return componentIdCoprocessorMap.values()
                .stream()
                .map(TableCoprocessor::getTableSettings)
                .toList();
    }

    /// Gets a view of these coprocessors that takes rows straight to the coprocessors, without the
    /// joins of [#setJoins(JoiningCoprocessors, Runnable, boolean)].
    ///
    /// @return The view.
    Coprocessors getUnjoined() {
        return new UnjoinedCoprocessors();
    }

    @Override
    public void accept(final Val[] values) {
        final JoiningCoprocessors joins = this.joins;
        if (joins != null) {
            joins.accept(values);
        } else {
            acceptUnjoined(values);
        }
    }

    private void acceptUnjoined(final Val[] values) {
        counter.increment();
        LOGGER.trace(() -> String.format("data: [%s]", Arrays.toString(values)));
        // Give the data array to each of our coprocessors
        coprocessorMap.values().forEach(coprocessor -> coprocessor.accept(values));
    }

    @Override
    public ErrorConsumer getErrorConsumer() {
        return errorConsumer;
    }

    @Override
    public ExpressionContext getExpressionContext() {
        return expressionContext;
    }

    @Override
    public CompletionState getCompletionState() {
        return new CompletionState() {
            @Override
            public void signalComplete() {
                // A right or full join's unmatched rows are only known once the search is done.
                giveUnmatchedJoinedRows();
                // What the conditions and aggregates of every table of this node left out because it was an error,
                // once for each reason, now that no more rows will be added.
                if (expressionContext != null) {
                    expressionContext.getLeftOut().report(errorConsumer);
                }
                for (final Coprocessor coprocessor : coprocessorMap.values()) {
                    getCompletionState(coprocessor).signalComplete();
                }
            }

            @Override
            public boolean isComplete() {
                for (final Coprocessor coprocessor : coprocessorMap.values()) {
                    if (!getCompletionState(coprocessor).isComplete()) {
                        return false;
                    }
                }
                return true;
            }

            @Override
            public void awaitCompletion() throws InterruptedException {
                for (final Coprocessor coprocessor : coprocessorMap.values()) {
                    getCompletionState(coprocessor).awaitCompletion();
                }
            }

            @Override
            public boolean awaitCompletion(final long timeout, final TimeUnit unit) throws InterruptedException {
                for (final Coprocessor coprocessor : coprocessorMap.values()) {
                    if (!getCompletionState(coprocessor).awaitCompletion(timeout, unit)) {
                        return false;
                    }
                }
                return true;
            }
        };
    }

    public void clear() {
        // Per coprocessor catch so one failed clear (e.g. an LMDB env delete failing) can't
        // leave the remaining coprocessors' stores open with their transfer threads running.
        for (final Coprocessor coprocessor : coprocessorMap.values()) {
            try {
                getCompletionState(coprocessor).signalComplete();
                coprocessor.clear();
            } catch (final RuntimeException e) {
                LOGGER.error(() -> "Error clearing coprocessor: " + e.getMessage(), e);
            }
        }
        final Runnable onClear = this.onClear.getAndSet(null);
        if (onClear != null) {
            try {
                onClear.run();
            } catch (final RuntimeException e) {
                LOGGER.error(() -> "Error clearing joins: " + e.getMessage(), e);
            }
        }
    }

    private CompletionState getCompletionState(final Coprocessor coprocessor) {
        return ((HasCompletionState) coprocessor).getCompletionState();
    }

    @Override
    public Coprocessor get(final int coprocessorId) {
        return coprocessorMap.get(coprocessorId);
    }

    public DataStore getData(final String componentId) {
        LOGGER.debug(() -> LogUtil.message("getData called for componentId {}", componentId));
        final TableCoprocessor tableCoprocessor = componentIdCoprocessorMap.get(componentId);
        if (tableCoprocessor != null) {
            return tableCoprocessor.getData();
        }
        return null;
    }

    @Override
    public boolean isPresent() {
        return !coprocessorMap.isEmpty();
    }

    public long getValueCount() {
        return counter.longValue();
    }

    @Override
    public FieldIndex getFieldIndex() {
        return fieldIndex;
    }

    @Override
    public void forEachExtractionCoprocessor(final BiConsumer<DocRef, Set<Coprocessor>> consumer) {
        final JoiningCoprocessors joins = this.joins;
        if (joins != null) {
            joins.forEachExtractionCoprocessor(consumer);
        } else {
            extractionPipelineCoprocessorMap.forEach(consumer);
        }
    }

    @Override
    public long getByteSize() {
        return coprocessorMap
                .values()
                .stream()
                .map(Coprocessor::getByteSize)
                .reduce(0L, Long::sum);
    }


    // --------------------------------------------------------------------------------


    // These coprocessors without their joins, for the joins to give joined rows to.
    private final class UnjoinedCoprocessors implements Coprocessors {

        @Override
        public void accept(final Val[] values) {
            acceptUnjoined(values);
        }

        @Override
        public void forEachExtractionCoprocessor(final BiConsumer<DocRef, Set<Coprocessor>> consumer) {
            extractionPipelineCoprocessorMap.forEach(consumer);
        }

        @Override
        public void readPayloads(final Input input) {
            CoprocessorsImpl.this.readPayloads(input);
        }

        @Override
        public void writePayloads(final Output output) {
            CoprocessorsImpl.this.writePayloads(output);
        }

        @Override
        public ErrorConsumer getErrorConsumer() {
            return errorConsumer;
        }

        @Override
        public ExpressionContext getExpressionContext() {
            return expressionContext;
        }

        @Override
        public Coprocessor get(final int coprocessorId) {
            return coprocessorMap.get(coprocessorId);
        }

        @Override
        public boolean isPresent() {
            return CoprocessorsImpl.this.isPresent();
        }

        @Override
        public FieldIndex getFieldIndex() {
            return fieldIndex;
        }

        @Override
        public long getByteSize() {
            return CoprocessorsImpl.this.getByteSize();
        }
    }
}
