/*
 * Copyright 2018 Crown Copyright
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

package stroom.pipeline.refdata.store.offheapstore.databases;

import stroom.lmdb.AbstractLmdbDb;
import stroom.lmdb.LmdbTxn;
import stroom.lmdb.segment.Scratch;
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.ProcessingState;
import stroom.pipeline.refdata.store.RefDataProcessingInfo;
import stroom.pipeline.refdata.store.RefStreamDefinition;
import stroom.pipeline.refdata.store.offheapstore.RefDataLmdbEnv;
import stroom.pipeline.refdata.store.offheapstore.serdes.RefDataProcessingInfoSerde;
import stroom.pipeline.refdata.store.offheapstore.serdes.RefStreamDefinitionSerde;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import com.google.inject.assistedinject.Assisted;
import io.vavr.Tuple;
import io.vavr.Tuple2;
import jakarta.inject.Inject;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.KeyRange;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.function.Predicate;

/// Holds the [RefDataProcessingInfo] of each loaded stream.
public class ProcessingInfoDb extends AbstractLmdbDb<RefStreamDefinition, RefDataProcessingInfo> {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ProcessingInfoDb.class);

    public static final String DB_NAME = "ProcessingInfo";

    private final RefDataProcessingInfoSerde valueSerde;

    @Inject
    public ProcessingInfoDb(@Assisted final RefDataLmdbEnv lmdbEnvironment,
                            final RefStreamDefinitionSerde keySerde,
                            final RefDataProcessingInfoSerde valueSerde) {
        super(lmdbEnvironment.getEnvironment(), keySerde, valueSerde, DB_NAME);
        this.valueSerde = valueSerde;
        lmdbEnvironment.registerDatabases(this);
    }

    /// Sets the stream's last accessed time to now, in a new write transaction.
    ///
    /// @param refStreamDefinition The stream, which must have an entry.
    public void updateLastAccessedTime(final RefStreamDefinition refStreamDefinition) {
        updateLastAccessedTime(refStreamDefinition, System.currentTimeMillis());
    }

    /// Sets the stream's last accessed time, in a new write transaction.
    ///
    /// @param refStreamDefinition   The stream, which must have an entry.
    /// @param newLastAccessedTimeMs The time.
    public void updateLastAccessedTime(final RefStreamDefinition refStreamDefinition,
                                       final long newLastAccessedTimeMs) {
        getLmdbEnvironment().doWithWriteTxn(writeTxn ->
                updateValue(writeTxn,
                        refStreamDefinition,
                        valueBytes ->
                                valueSerde.updateLastAccessedTime(valueBytes, newLastAccessedTimeMs)));
    }

    /// @param writeTxn              The write transaction.
    /// @param refStreamDefinition   The stream, which must have an entry.
    /// @param newProcessingState    The state to give it.
    /// @param touchLastAccessedTime Whether to set its last accessed time to now too.
    public void updateProcessingState(final LmdbTxn writeTxn,
                                      final RefStreamDefinition refStreamDefinition,
                                      final ProcessingState newProcessingState,
                                      final boolean touchLastAccessedTime) {
        updateValue(writeTxn,
                refStreamDefinition, valueBytes -> {
                    valueSerde.updateState(valueBytes, newProcessingState);
                    if (touchLastAccessedTime) {
                        valueSerde.updateLastAccessedTime(valueBytes);
                    }
                });
    }

    /// @param writeTxn                 The write transaction.
    /// @param refStreamDefinitionBytes A serialised stream, which must have an entry.
    /// @param newProcessingState       The state to give it.
    /// @param touchLastAccessedTime    Whether to set its last accessed time to now too.
    public void updateProcessingState(final LmdbTxn writeTxn,
                                      final MemorySegment refStreamDefinitionBytes,
                                      final ProcessingState newProcessingState,
                                      final boolean touchLastAccessedTime) {
        updateValue(writeTxn,
                refStreamDefinitionBytes, valueBytes -> {
                    valueSerde.updateState(valueBytes, newProcessingState);
                    if (touchLastAccessedTime) {
                        valueSerde.updateLastAccessedTime(valueBytes);
                    }
                });
    }

    /// @param writeTxn                 The write transaction.
    /// @param refStreamDefinitionBytes A serialised stream, which must have an entry.
    /// @param expectedProcessingState  The state it must be in.
    /// @param newProcessingState       The state to give it.
    /// @param touchLastAccessedTime    Whether to set its last accessed time to now too.
    public void updateProcessingState(final LmdbTxn writeTxn,
                                      final MemorySegment refStreamDefinitionBytes,
                                      final ProcessingState expectedProcessingState,
                                      final ProcessingState newProcessingState,
                                      final boolean touchLastAccessedTime) {
        updateValue(writeTxn,
                refStreamDefinitionBytes, valueBytes -> {
                    final ProcessingState currentProcessingState =
                            RefDataProcessingInfoSerde.extractProcessingState(valueBytes);
                    if (!currentProcessingState.equals(expectedProcessingState)) {
                        throw new RuntimeException(LogUtil.message(
                                "currentProcessingState {} does not match expected {}. "
                                + "Another thread may have changed it.",
                                currentProcessingState, expectedProcessingState));
                    }
                    valueSerde.updateState(valueBytes, newProcessingState);
                    if (touchLastAccessedTime) {
                        valueSerde.updateLastAccessedTime(valueBytes);
                    }
                });
    }

    /// @param refStreamDefinition The stream, which must have an entry.
    /// @return Its processing state, read in a new read transaction.
    public ProcessingState getProcessingState(final RefStreamDefinition refStreamDefinition) {
        return getLmdbEnvironment().getWithReadTxn(readTxn ->
                getAsBytes(readTxn, refStreamDefinition)
                        .map(RefDataProcessingInfoSerde::extractProcessingState)
                        .orElseThrow(() -> new RuntimeException(LogUtil.message(
                                "No processing info found for {}", refStreamDefinition))));
    }

    /// Finds the first entry, from a key on, whose value matches.
    ///
    /// @param txn            The transaction.
    /// @param startKeyBytes  The key to start at, inclusive, or null to start at the first entry.
    /// @param valuePredicate Tests each value.
    /// @param allocator      Where the copies of the matching key and value go.
    /// @return Copies of the matching key and value, if one matches.
    public Optional<Entry> getNextEntryAsBytes(final LmdbTxn txn,
                                               final MemorySegment startKeyBytes,
                                               final Predicate<MemorySegment> valuePredicate,
                                               final SegmentAllocator allocator) {
        final KeyRange keyRange;
        if (startKeyBytes == null) {
            LOGGER.debug("Scanning from start of DB");
            keyRange = KeyRange.all();
        } else {
            LOGGER.debug(() -> LogUtil.message("Scanning from {}", Segments.info(startKeyBytes)));
            keyRange = KeyRange.builder().startInclusive(startKeyBytes).build();
        }
        Optional<Entry> optMatchedEntry = Optional.empty();
        int i = 0;
        try (final CursorIterable cursorIterable = iterate(txn, keyRange)) {
            for (final KeyVal keyVal : cursorIterable) {
                i++;
                if (valuePredicate.test(keyVal.val())) {
                    // The entry is used outside the cursor so we must copy it
                    optMatchedEntry = Optional.of(new Entry(
                            copy(allocator, keyVal.key()),
                            copy(allocator, keyVal.val())));
                    break;
                }
            }
        }
        LOGGER.debug("getNextEntryAsBytes returning {} after {} iterations", optMatchedEntry, i);
        return optMatchedEntry;
    }

    /// @return The earliest and latest last accessed times of all streams, read in a new read
    /// transaction.
    public Tuple2<Optional<Instant>, Optional<Instant>> getLastAccessedTimeRange() {
        final long earliestInitialValue = Long.MAX_VALUE;
        final long latestInitialValue = 0;
        final LongAccumulator earliestLastAccessedTime = new LongAccumulator(Long::min, earliestInitialValue);
        final LongAccumulator latestLastAccessedTime = new LongAccumulator(Long::max, latestInitialValue);

        getLmdbEnvironment().doWithReadTxn(txn ->
                forEachEntryAsBytes(txn, (key, val) -> {
                    final long lastAccessedTime = RefDataProcessingInfoSerde.extractLastAccessedTimeMs(val);
                    earliestLastAccessedTime.accumulate(lastAccessedTime);
                    latestLastAccessedTime.accumulate(lastAccessedTime);
                }));

        return Tuple.of(
                earliestLastAccessedTime.get() == earliestInitialValue
                        ? Optional.empty()
                        : Optional.of(Instant.ofEpochMilli(earliestLastAccessedTime.get())),
                latestLastAccessedTime.get() == latestInitialValue
                        ? Optional.empty()
                        : Optional.of(Instant.ofEpochMilli(latestLastAccessedTime.get())));
    }

    private static MemorySegment copy(final SegmentAllocator allocator, final MemorySegment source) {
        final MemorySegment copy = allocator.allocate(source.byteSize());
        MemorySegment.copy(source, 0, copy, 0, source.byteSize());
        return copy;
    }

    public interface Factory {

        ProcessingInfoDb create(final RefDataLmdbEnv lmdbEnvironment);
    }

    /// The bytes of an entry, copied out of LMDB.
    ///
    /// @param key   The key's bytes.
    /// @param value The value's bytes.
    public record Entry(MemorySegment key, MemorySegment value) {

        @Override
        public String toString() {
            return "Entry{key=" + Segments.info(key) + ", value=" + Segments.info(value) + "}";
        }
    }
}
