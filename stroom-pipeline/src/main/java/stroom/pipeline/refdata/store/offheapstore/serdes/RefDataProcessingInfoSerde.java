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

package stroom.pipeline.refdata.store.offheapstore.serdes;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.ProcessingState;
import stroom.pipeline.refdata.store.RefDataProcessingInfo;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.time.Instant;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * <pre>{@code
 * <createTimeEpochMs><lastAccessedTimeEpochMs><effectiveTimeEpochMs><processingState>
 * <8 bytes          ><8 bytes                ><8 bytes             ><1 byte         >
 * }</pre>
 */
public class RefDataProcessingInfoSerde implements SegmentSerde<RefDataProcessingInfo> {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(RefDataProcessingInfoSerde.class);

    public static final int CREATE_TIME_OFFSET = 0;
    public static final int LAST_ACCESSED_TIME_OFFSET = CREATE_TIME_OFFSET + Long.BYTES;
    public static final int EFFECTIVE_TIME_OFFSET = LAST_ACCESSED_TIME_OFFSET + Long.BYTES;
    public static final int PROCESSING_STATE_OFFSET = EFFECTIVE_TIME_OFFSET + Long.BYTES;

    private static final int BUFFER_CAPACITY = (Long.BYTES * 3) + 1;

    @Override
    public RefDataProcessingInfo read(final SegmentReader reader) {
        final long createTimeEpochMs = reader.readLong();
        final long lastAccessedTimeEpochMs = reader.readLong();
        final long effectiveTimeEpochMs = reader.readLong();
        final ProcessingState processingState = ProcessingState.fromByte(reader.readByte());
        return new RefDataProcessingInfo(
                createTimeEpochMs, lastAccessedTimeEpochMs, effectiveTimeEpochMs, processingState);
    }

    @Override
    public void write(final SegmentWriter writer, final RefDataProcessingInfo refDataProcessingInfo) {
        Objects.requireNonNull(refDataProcessingInfo);
        writer.writeLong(refDataProcessingInfo.getCreateTimeEpochMs());
        writer.writeLong(refDataProcessingInfo.getLastAccessedTimeEpochMs());
        writer.writeLong(refDataProcessingInfo.getEffectiveTimeEpochMs());
        writer.writeByte(refDataProcessingInfo.getProcessingState().getId());
    }

    /// @param bytes              A writable serialised [RefDataProcessingInfo], which is changed.
    /// @param newProcessingState The state to give it.
    public void updateState(final MemorySegment bytes,
                            final ProcessingState newProcessingState) {
        bytes.set(ValueLayout.JAVA_BYTE, PROCESSING_STATE_OFFSET, newProcessingState.getId());
    }

    /// @param bytes                      A writable serialised [RefDataProcessingInfo], which is
    ///                                   changed.
    /// @param newLastAccessedTimeEpochMs The time to give it, truncated as
    ///                                   [RefDataProcessingInfo#truncateLastAccessTime(long)] does.
    public void updateLastAccessedTime(final MemorySegment bytes, final long newLastAccessedTimeEpochMs) {
        bytes.set(Segments.BE_LONG,
                LAST_ACCESSED_TIME_OFFSET,
                RefDataProcessingInfo.truncateLastAccessTime(newLastAccessedTimeEpochMs));
    }

    /// @param bytes A writable serialised [RefDataProcessingInfo], whose last accessed time is set to
    ///              now.
    public void updateLastAccessedTime(final MemorySegment bytes) {
        updateLastAccessedTime(bytes, System.currentTimeMillis());
    }

    /// @param bytes A serialised [RefDataProcessingInfo].
    /// @return Its processing state.
    public static ProcessingState extractProcessingState(final MemorySegment bytes) {
        return ProcessingState.fromByte(bytes.get(ValueLayout.JAVA_BYTE, PROCESSING_STATE_OFFSET));
    }

    /// @param processingStates The states to match.
    /// @return A test of whether a serialised [RefDataProcessingInfo] is in any of the states.
    public static Predicate<MemorySegment> createProcessingStatePredicate(final ProcessingState... processingStates) {
        if (processingStates == null || processingStates.length == 0) {
            return bytes -> false;
        } else {
            final byte[] processingStateIds = new byte[processingStates.length];
            int i = 0;
            for (final ProcessingState processingState : processingStates) {
                processingStateIds[i++] = processingState.getId();
            }
            return bytes -> {
                final byte bState = bytes.get(ValueLayout.JAVA_BYTE, PROCESSING_STATE_OFFSET);
                for (final byte processingStateId : processingStateIds) {
                    if (processingStateId == bState) {
                        return true;
                    }
                }
                return false;
            };
        }
    }

    /// @param bytes A serialised [RefDataProcessingInfo].
    /// @return Its last accessed time.
    public static long extractLastAccessedTimeMs(final MemorySegment bytes) {
        return bytes.get(Segments.BE_LONG, LAST_ACCESSED_TIME_OFFSET);
    }

    /// @param processingInfoBytes A serialised [RefDataProcessingInfo].
    /// @param timeMs              A time.
    /// @return Whether it was last accessed after the time.
    public static boolean wasAccessedAfter(final MemorySegment processingInfoBytes, final long timeMs) {
        final long lastAccessedTimeMs = extractLastAccessedTimeMs(processingInfoBytes);
        final boolean wasAccessedAfter = lastAccessedTimeMs > timeMs;
        LOGGER.trace(() -> LogUtil.message("wasAccessedAfter returns {} for test time {} lastAccessed time {}",
                wasAccessedAfter,
                Instant.ofEpochMilli(timeMs),
                Instant.ofEpochMilli(lastAccessedTimeMs)));
        return wasAccessedAfter;
    }

    @Override
    public long initialCapacity() {
        return BUFFER_CAPACITY;
    }
}
