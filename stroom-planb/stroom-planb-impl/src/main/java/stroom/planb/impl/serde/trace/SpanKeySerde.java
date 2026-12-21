/*
 * Copyright 2025 Crown Copyright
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

package stroom.planb.impl.serde.trace;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.planb.impl.serde.KeySerde;
import stroom.util.shared.NullSafe;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.Arrays;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class SpanKeySerde implements KeySerde<SpanKey> {

    private static final int TRACE_ID_LENGTH = 16;
    private static final int PARENT_SPAN_ID_LENGTH = 8;
    private static final int START_TIME_LENGTH = 8;
    private static final int SPAN_ID_LENGTH = 8;
    // Key layout: traceId ∥ parentSpanId ∥ startTime ∥ spanId. startTime precedes spanId so that a
    // parent's children (prefix traceId ∥ parentSpanId) scan in start-time order — the order the
    // waterfall displays them in. startTime is a big-endian epoch-nanos long (positive, so unsigned
    // byte order == chronological order).
    private static final int LENGTH =
            TRACE_ID_LENGTH + PARENT_SPAN_ID_LENGTH + START_TIME_LENGTH + SPAN_ID_LENGTH;
    private static final byte[] NO_PARENT_SPAN_ID = new byte[PARENT_SPAN_ID_LENGTH];

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final SpanKey value,
                             final Function<Optional<MemorySegment>, R> function) {
        return function.apply(Optional.of(write(value)));
    }

    @Override
    public void write(final Txn txn, final SpanKey value, final Consumer<MemorySegment> consumer) {
        consumer.accept(write(value));
    }

    private MemorySegment write(final SpanKey spanKey) {
        final byte[] traceId = HexStringUtil.decode(spanKey.getTraceId());
        final byte[] parentSpanId = spanIdStringToBytes(spanKey.getParentSpanId());
        final byte[] spanId = HexStringUtil.decode(spanKey.getSpanId());

        if (traceId.length != TRACE_ID_LENGTH) {
            throw new IllegalArgumentException("Trace id not " + TRACE_ID_LENGTH + " bytes long");
        }
        if (parentSpanId.length != PARENT_SPAN_ID_LENGTH) {
            throw new IllegalArgumentException("Parent span id not " + PARENT_SPAN_ID_LENGTH + " bytes long");
        }
        if (spanId.length != SPAN_ID_LENGTH) {
            throw new IllegalArgumentException("Span id not " + SPAN_ID_LENGTH + " bytes long");
        }
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, LENGTH);
        writer.writeBytes(traceId);
        writer.writeBytes(parentSpanId);
        writer.writeLong(parseStartTime(spanKey.getStartTimeUnixNano()));
        writer.writeBytes(spanId);
        return writer.toSegment();
    }

    @Override
    public SpanKey read(final Txn txn, final MemorySegment segment) {
        final SegmentReader reader = new SegmentReader(segment);
        final byte[] traceId = reader.readBytes(TRACE_ID_LENGTH);
        final byte[] parentSpanId = reader.readBytes(PARENT_SPAN_ID_LENGTH);
        final long startTime = reader.readLong();
        final byte[] spanId = reader.readBytes(SPAN_ID_LENGTH);
        return new SpanKey(HexStringUtil.encode(traceId),
                HexStringUtil.encode(spanId),
                spanIdBytesToString(parentSpanId),
                Long.toString(startTime));
    }

    private static long parseStartTime(final String startTimeUnixNano) {
        if (NullSafe.isEmptyString(startTimeUnixNano)) {
            return 0L;
        }
        try {
            return Long.parseLong(startTimeUnixNano);
        } catch (final NumberFormatException e) {
            return 0L;
        }
    }

    private byte[] spanIdStringToBytes(final String spanId) {
        return NullSafe.isEmptyString(spanId)
                ? NO_PARENT_SPAN_ID
                : HexStringUtil.decode(spanId);
    }

    private String spanIdBytesToString(final byte[] bytes) {
        if (Arrays.equals(bytes, NO_PARENT_SPAN_ID)) {
            return "";
        }
        return HexStringUtil.encode(bytes);
    }
}
