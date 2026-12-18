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
import stroom.pathways.shared.otel.trace.AnyValue;
import stroom.pathways.shared.otel.trace.KeyValue;
import stroom.pathways.shared.otel.trace.NanoTime;
import stroom.pathways.shared.otel.trace.SpanEvent;
import stroom.pathways.shared.otel.trace.SpanKind;
import stroom.pathways.shared.otel.trace.SpanLink;
import stroom.pathways.shared.otel.trace.SpanStatus;
import stroom.pathways.shared.otel.trace.StatusCode;
import stroom.pathways.shared.otel.trace.ValueType;
import stroom.planb.impl.dao.LmdbWriter;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.planb.impl.dao.trace.NanoTimeUtil;
import stroom.planb.impl.serde.Serde;
import stroom.planb.impl.serde.time.NanoTimeSerde;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.planb.impl.serde.trace.LookupSerde.LookupsRecorder;
import stroom.util.shared.NullSafe;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

public class SpanValueSerde implements Serde<SpanValue> {

    private final TimeSerde timeSerde;
    private final LookupSerde lookupSerde;

    private int bufferSize = 1024;

    public SpanValueSerde(final LookupSerde lookupSerde) {
        this.lookupSerde = lookupSerde;
        timeSerde = new NanoTimeSerde();
    }

    // An element count read from the value decides how much memory is reserved for the list, so it is
    // checked before it is used: a negative count throws NegativeArraySizeException, and an oversized
    // one reserves memory the value could never fill. Every element occupies at least one byte, so
    // what is left in the value is an upper bound on how many there can be. Values reaching here are
    // no longer only ones this node wrote — a shared file store carries them between nodes.
    static int readCount(final SegmentReader input, final String what) {
        final int count = input.readInt();
        if (count < 0 || count > input.remaining()) {
            throw new IllegalStateException(
                    "Cannot read " + count + " " + what + " from a buffer with "
                    + input.remaining() + " bytes remaining");
        }
        return count;
    }

    private void writeNanoTime(final NanoTime nanoTime, final SegmentWriter output) {
        final NanoTime time = Objects.requireNonNullElse(nanoTime, NanoTime.ZERO);
        timeSerde.write(output, NanoTimeUtil.toInstant(time));
    }

    private NanoTime readNanoTime(final SegmentReader input) {
        final Instant instant = timeSerde.read(input);
        return NanoTimeUtil.fromInstant(instant);
    }

    /// Reads only the `insertTime` field (the very first field in the serialised layout) from raw value
    /// bytes. Unlike [#read] this method does *not* touch the UID lookup table, so it is safe to call even
    /// when the lookup is incomplete or inconsistent.
    ///
    /// @param val The raw serialised value.
    /// @return The insert time.
    public NanoTime readInsertTime(final MemorySegment val) {
        return readNanoTime(new SegmentReader(val));
    }

    /// Reads the fields the bounded aggregate sweep needs — span `name`, `insertTime` (receipt), `endTime`
    /// and the `status` code — in a single pass, without materialising the full span. The status is the
    /// last field in the layout, so the intervening fields are consumed to reach it; this lets the merge
    /// quick-path fold a span's error state into the per-trace stats without a full [#read]. The name is
    /// resolved through the UID lookup table (so the lookup must be present).
    ///
    /// @param txn The transaction.
    /// @param val The raw serialised value.
    /// @return The summary.
    public SpanSummary readSummary(final Txn txn, final MemorySegment val) {
        final SegmentReader input = new SegmentReader(val);
        final NanoTime insertTime = readNanoTime(input);
        final String name = readString(txn, input);
        input.skip(1);                     // kind (1 byte) — skip
        skipNanoTime(input);               // startTimeUnixNano — skip
        final NanoTime endTime = readNanoTime(input);
        readString(txn, input);            // traceState
        input.skip(Integer.BYTES);         // flags
        readKvList(txn, input);            // attributes
        input.skip(Integer.BYTES);         // droppedAttributesCount
        readEvents(txn, input);            // events
        input.skip(Integer.BYTES);         // droppedEventsCount
        readLinks(txn, input);             // links
        input.skip(Integer.BYTES);         // droppedLinksCount
        final SpanStatus status = readStatus(txn, input);
        final StatusCode statusCode = status == null ? null : status.getCode();
        return new SpanSummary(name, insertTime, endTime, statusCode);
    }

    private void writeKvList(final Txn txn, final List<KeyValue> list, final SegmentWriter output) {
        final List<KeyValue> values = NullSafe.list(list);
        output.writeInt(values.size());
        for (final KeyValue keyValue : values) {
            writeString(txn, keyValue.getKey(), output);
            writeAnyValue(txn, keyValue.getValue(), output);
        }
    }

    private List<KeyValue> readKvList(final Txn txn,
                                      final SegmentReader input) {
        final int size = readCount(input, "attributes");
        if (size == 0) {
            return null;
        }

        final List<KeyValue> values = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            final String name = readString(txn, input);
            values.add(new KeyValue(name, readAnyValue(txn, input)));
        }
        return values;
    }

    private void writeValueList(final Txn txn,
                                final List<AnyValue> list,
                                final SegmentWriter output) {
        final List<AnyValue> values = NullSafe.list(list);
        output.writeInt(values.size());
        for (final AnyValue value : values) {
            writeAnyValue(txn, value, output);
        }
    }

    private List<AnyValue> readValueList(final Txn txn,
                                         final SegmentReader input) {
        final int size = readCount(input, "array values");
        if (size == 0) {
            return null;
        }

        final List<AnyValue> values = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            values.add(readAnyValue(txn, input));
        }
        return values;
    }

    private void writeString(final Txn txn,
                             final String string,
                             final SegmentWriter output) {
        final byte[] bytes = string == null
                ? new byte[0]
                : string.getBytes(StandardCharsets.UTF_8);
        lookupSerde.write(txn, bytes, output);
    }

    private String readString(final Txn txn,
                              final SegmentReader input) {
        final byte[] bytes = lookupSerde.read(txn, input);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private void writeAnyValue(final Txn txn,
                               final AnyValue anyValue,
                               final SegmentWriter output) {
        if (anyValue == null) {
            output.writeByte((byte) 128);

        } else {
            if (anyValue.getStringValue() != null) {
                output.writeByte(ValueType.STRING.getPrimitiveValue());
                writeString(txn, anyValue.getStringValue(), output);

            } else if (anyValue.getBoolValue() != null) {
                output.writeByte(ValueType.BOOLEAN.getPrimitiveValue());
                output.writeByte((byte) (anyValue.getBoolValue()
                        ? 1
                        : 0));

            } else if (anyValue.getIntValue() != null) {
                output.writeByte(ValueType.LONG.getPrimitiveValue());
                output.writeLong(anyValue.getIntValue());

            } else if (anyValue.getDoubleValue() != null) {
                output.writeByte(ValueType.DOUBLE.getPrimitiveValue());
                output.writeDouble(anyValue.getDoubleValue());

            } else if (anyValue.getArrayValue() != null) {
                output.writeByte(ValueType.ARRAY_VALUE.getPrimitiveValue());
                writeValueList(txn, anyValue.getArrayValue().getValues(), output);

            } else if (anyValue.getKvlistValue() != null) {
                output.writeByte(ValueType.KEY_VALUE_LIST.getPrimitiveValue());
                writeKvList(txn, anyValue.getKvlistValue().getValues(), output);

            } else if (anyValue.getBytesValue() != null) {
                output.writeByte(ValueType.BYTES.getPrimitiveValue());
                writeHexString(txn, anyValue.getBytesValue(), output);

            } else {
                output.writeByte((byte) 128);
            }
        }
    }

    private void writeHexString(final Txn txn,
                                final String string,
                                final SegmentWriter output) {
        final byte[] bytes = string == null
                ? new byte[0]
                : HexStringUtil.decode(string);
        lookupSerde.write(txn, bytes, output);
    }

    private String readHexString(final Txn txn,
                                 final SegmentReader input) {
        final byte[] bytes = lookupSerde.read(txn, input);
        return HexStringUtil.encode(bytes);
    }

    private AnyValue readAnyValue(final Txn txn,
                                  final SegmentReader input) {
        final byte type = input.readByte();
        if (type == ValueType.STRING.getPrimitiveValue()) {
            final String string = readString(txn, input);
            return AnyValue.stringValue(string);

        } else if (type == ValueType.BOOLEAN.getPrimitiveValue()) {
            return AnyValue.boolValue(input.readByte() == 1);

        } else if (type == ValueType.LONG.getPrimitiveValue()) {
            return AnyValue.intValue(input.readLong());

        } else if (type == ValueType.DOUBLE.getPrimitiveValue()) {
            return AnyValue.doubleValue(input.readDouble());

        } else if (type == ValueType.ARRAY_VALUE.getPrimitiveValue()) {
            final List<AnyValue> list = readValueList(txn, input);
            return AnyValue.arrayValue(list);

        } else if (type == ValueType.KEY_VALUE_LIST.getPrimitiveValue()) {
            final List<KeyValue> list = readKvList(txn, input);
            return AnyValue.kvlistValue(list);

        } else if (type == ValueType.BYTES.getPrimitiveValue()) {
            return AnyValue.bytesValue(readHexString(txn, input));
        }
        return null;
    }

    private void writeEvents(final Txn txn,
                             final List<SpanEvent> list,
                             final SegmentWriter output) {
        final List<SpanEvent> values = NullSafe.list(list);
        output.writeInt(values.size());
        for (final SpanEvent value : values) {
            writeEvent(txn, value, output);
        }
    }

    private List<SpanEvent> readEvents(final Txn txn,
                                       final SegmentReader input) {
        final int size = readCount(input, "events");
        if (size == 0) {
            return null;
        }

        final List<SpanEvent> values = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            values.add(readEvent(txn, input));
        }
        return values;
    }

    private void writeEvent(final Txn txn,
                            final SpanEvent event,
                            final SegmentWriter output) {
        writeNanoTime(NanoTime.fromString(event.getTimeUnixNano()), output);
        writeString(txn, event.getName(), output);
        writeKvList(txn, event.getAttributes(), output);
        output.writeInt(event.getDroppedAttributesCount());
    }

    private SpanEvent readEvent(final Txn txn,
                                final SegmentReader input) {
        return new SpanEvent(
                readNanoTime(input).toNanoEpochString(),
                readString(txn, input),
                readKvList(txn, input),
                input.readInt());
    }

    private void writeLinks(final Txn txn,
                            final List<SpanLink> list,
                            final SegmentWriter output) {
        final List<SpanLink> values = NullSafe.list(list);
        output.writeInt(values.size());
        for (final SpanLink value : values) {
            writeLink(txn, value, output);
        }
    }

    private List<SpanLink> readLinks(final Txn txn,
                                     final SegmentReader input) {
        final int size = readCount(input, "links");
        if (size == 0) {
            return null;
        }

        final List<SpanLink> values = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            values.add(readLink(txn, input));
        }
        return values;
    }

    private void writeLink(final Txn txn,
                           final SpanLink link,
                           final SegmentWriter output) {
        writeHexString(txn, link.getTraceId(), output);
        writeHexString(txn, link.getSpanId(), output);
        writeString(txn, link.getTraceState(), output);
        writeKvList(txn, link.getAttributes(), output);
        output.writeInt(link.getDroppedAttributesCount());
    }

    private SpanLink readLink(final Txn txn,
                              final SegmentReader input) {
        return new SpanLink(
                readHexString(txn, input),
                readHexString(txn, input),
                readString(txn, input),
                readKvList(txn, input),
                input.readInt());
    }

    private void writeStatus(final Txn txn,
                             final SpanStatus status,
                             final SegmentWriter output) {
        if (status != null) {
            writeString(txn, status.getMessage(), output);
            if (status.getCode() != null) {
                output.writeByte(status.getCode().getPrimitiveValue());
            }
        }
    }

    private SpanStatus readStatus(final Txn txn,
                                  final SegmentReader input) {
        if (!input.hasRemaining()) {
            return null;
        }

        final String message = readString(txn, input);
        final StatusCode statusCode;
        if (!input.hasRemaining()) {
            statusCode = null;
        } else {
            statusCode = StatusCode.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(input.readByte());
        }

        return new SpanStatus(message, statusCode);
    }

    @Override
    public void write(final Txn txn,
                      final SpanValue value,
                      final Consumer<MemorySegment> consumer) {
        final SegmentWriter output = new SegmentWriter(Segments.HEAP_ALLOCATOR, bufferSize);
        // insert time
        writeNanoTime(value.getInsertTime(), output);
        // name
        writeString(txn, value.getName(), output);
        // kind
        output.writeByte(Objects.requireNonNullElse(value.getKind(),
                SpanKind.SPAN_KIND_UNSPECIFIED).getPrimitiveValue());
        // startTimeUnixNano
        writeNanoTime(NanoTime.fromString(value.getStartTimeUnixNano()), output);
        // endTimeUnixNano
        writeNanoTime(NanoTime.fromString(value.getEndTimeUnixNano()), output);
        // traceState
        writeString(txn, value.getTraceState(), output);
        // flags
        output.writeInt(value.getFlags());
        // attributes
        writeKvList(txn, value.getAttributes(), output);
        // droppedAttributesCount
        output.writeInt(value.getDroppedAttributesCount());
        // events
        writeEvents(txn, value.getEvents(), output);
        // droppedEventsCount
        output.writeInt(value.getDroppedEventsCount());
        // links
        writeLinks(txn, value.getLinks(), output);
        // droppedLinksCount
        output.writeInt(value.getDroppedLinksCount());
        // status
        writeStatus(txn, value.getStatus(), output);

        bufferSize = Math.max(bufferSize, Math.toIntExact(output.offset()));
        consumer.accept(output.toSegment());
    }

    @Override
    public SpanValue read(final Txn txn, final MemorySegment segment) {
        final SegmentReader input = new SegmentReader(segment);
        // insert time
        final NanoTime insertTime = readNanoTime(input);
        // name
        final String name = readString(txn, input);
        // kind
        final SpanKind kind = SpanKind.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(input.readByte());
        // startTimeUnixNano
        final NanoTime start = readNanoTime(input);
        // endTimeUnixNano
        final NanoTime end = readNanoTime(input);
        // traceState
        final String traceState = readString(txn, input);
        // flags
        final int flags = input.readInt();
        // attributes
        final List<KeyValue> attributes = readKvList(txn, input);
        // droppedAttributesCount
        final int droppedAttributesCount = input.readInt();
        // events
        final List<SpanEvent> events = readEvents(txn, input);
        // droppedEventsCount
        final int droppedEventsCount = input.readInt();
        // links
        final List<SpanLink> links = readLinks(txn, input);
        // droppedLinksCount
        final int droppedLinksCount = input.readInt();
        // status
        final SpanStatus status = readStatus(txn, input);

        return SpanValue.builder()
                .insertTime(insertTime)
                .traceState(traceState)
                .flags(flags)
                .name(name)
                .kind(kind)
                .startTimeUnixNano(start)
                .endTimeUnixNano(end)
                .attributes(attributes)
                .droppedAttributesCount(droppedAttributesCount)
                .events(events)
                .droppedEventsCount(droppedEventsCount)
                .links(links)
                .droppedLinksCount(droppedLinksCount)
                .status(status)
                .build();
    }

    @Override
    public UsedLookupsRecorder getUsedLookupsRecorder(final PlanBEnv env) {
        return new UsedLookupsImpl(timeSerde, lookupSerde.getLookupsRecorder(env));
    }

    private void skipNanoTime(final SegmentReader input) {
        input.skip(timeSerde.getSize());
    }

    private boolean usesLookupKvList(final SegmentReader input) {
        final int size = input.readInt();
        if (size > 0) {
            for (int i = 0; i < size; i++) {
                if (usesLookupString(input)) {
                    return true;
                }
                if (usesLookupAnyValue(input)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean usesLookupValueList(final SegmentReader input) {
        final int size = input.readInt();
        if (size > 0) {
            for (int i = 0; i < size; i++) {
                if (usesLookupAnyValue(input)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean usesLookupString(final SegmentReader input) {
        return lookupSerde.usesLookup(input);
    }

    private boolean usesLookupBase64(final SegmentReader input) {
        return lookupSerde.usesLookup(input);
    }

    private boolean usesLookupAnyValue(final SegmentReader input) {
        final byte type = input.readByte();
        if (type == ValueType.STRING.getPrimitiveValue()) {
            return usesLookupString(input);

        } else if (type == ValueType.BOOLEAN.getPrimitiveValue()) {
            input.skip(1);

        } else if (type == ValueType.LONG.getPrimitiveValue()) {
            input.skip(Long.BYTES);

        } else if (type == ValueType.DOUBLE.getPrimitiveValue()) {
            input.skip(Double.BYTES);

        } else if (type == ValueType.ARRAY_VALUE.getPrimitiveValue()) {
            return usesLookupValueList(input);

        } else if (type == ValueType.KEY_VALUE_LIST.getPrimitiveValue()) {
            return usesLookupKvList(input);

        } else if (type == ValueType.BYTES.getPrimitiveValue()) {
            return usesLookupBase64(input);
        }
        return false;
    }

    private boolean usesLookupEvents(final SegmentReader input) {
        final int size = input.readInt();
        if (size > 0) {
            for (int i = 0; i < size; i++) {
                if (usesLookupEvent(input)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean usesLookupEvent(final SegmentReader input) {
        skipNanoTime(input);
        if (usesLookupString(input)) {
            return true;
        }
        if (usesLookupKvList(input)) {
            return true;
        }
        input.skip(Integer.BYTES);
        return false;
    }

    private boolean usesLookupLinks(final SegmentReader input) {
        final int size = input.readInt();
        if (size > 0) {
            for (int i = 0; i < size; i++) {
                if (usesLookupLink(input)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean usesLookupLink(final SegmentReader input) {
        if (usesLookupBase64(input)) {
            return true;
        }
        if (usesLookupBase64(input)) {
            return true;
        }
        if (usesLookupString(input)) {
            return true;
        }
        if (usesLookupKvList(input)) {
            return true;
        }
        input.skip(Integer.BYTES);
        return false;
    }

    private boolean usesLookupStatus(final SegmentReader input) {
        if (!input.hasRemaining()) {
            return false;
        }
        return usesLookupString(input);
    }

    @Override
    public boolean usesLookup(final MemorySegment segment) {
        final SegmentReader input = new SegmentReader(segment);
        // insert time
        skipNanoTime(input);
        // name
        if (usesLookupString(input)) {
            return true;
        }
        // kind
        input.skip(1);
        // startTimeUnixNano
        skipNanoTime(input);
        // endTimeUnixNano
        skipNanoTime(input);
        // traceState
        if (usesLookupString(input)) {
            return true;
        }
        // flags
        input.skip(Integer.BYTES);
        // attributes
        if (usesLookupKvList(input)) {
            return true;
        }
        // droppedAttributesCount
        input.skip(Integer.BYTES);
        // events
        if (usesLookupEvents(input)) {
            return true;
        }
        // droppedEventsCount
        input.skip(Integer.BYTES);
        // links
        if (usesLookupLinks(input)) {
            return true;
        }
        // droppedLinksCount
        input.skip(Integer.BYTES);
        // status
        return usesLookupStatus(input);
    }

    /// Lightweight subset of a span value read by [#readSummary].
    ///
    /// @param name       The span name.
    /// @param insertTime When the span was received.
    /// @param endTime    When the span ended.
    /// @param statusCode The span's status code, or null.
    public record SpanSummary(String name, NanoTime insertTime, NanoTime endTime, StatusCode statusCode) {
    }

    private static class UsedLookupsImpl implements UsedLookupsRecorder {

        private final TimeSerde timeSerde;
        private final LookupsRecorder lookupsRecorder;

        public UsedLookupsImpl(final TimeSerde timeSerde,
                               final LookupsRecorder lookupsRecorder) {
            this.timeSerde = timeSerde;
            this.lookupsRecorder = lookupsRecorder;
        }

        @Override
        public void recordUsed(final LmdbWriter writer, final MemorySegment segment) {
            record(writer, new SegmentReader(segment));
        }

        @Override
        public void deleteUnused(final Txn readTxn, final LmdbWriter writer) {
            lookupsRecorder.deleteUnused(readTxn, writer);
        }

        private void recordNanoTime(final SegmentReader input) {
            input.skip(timeSerde.getSize());
        }

        private void recordKvList(final LmdbWriter writer,
                                  final SegmentReader input) {
            final int size = input.readInt();
            if (size > 0) {
                for (int i = 0; i < size; i++) {
                    recordString(writer, input);
                    recordAnyValue(writer, input);
                }
            }
        }

        private void recordValueList(final LmdbWriter writer,
                                     final SegmentReader input) {
            final int size = input.readInt();
            if (size > 0) {
                for (int i = 0; i < size; i++) {
                    recordAnyValue(writer, input);
                }
            }
        }

        private void recordString(final LmdbWriter writer,
                                  final SegmentReader input) {
            lookupsRecorder.recordUsed(writer, input);
        }

        private void recordHexString(final LmdbWriter writer,
                                     final SegmentReader input) {
            lookupsRecorder.recordUsed(writer, input);
        }

        private void recordAnyValue(final LmdbWriter writer,
                                    final SegmentReader input) {
            final byte type = input.readByte();
            if (type == ValueType.STRING.getPrimitiveValue()) {
                recordString(writer, input);

            } else if (type == ValueType.BOOLEAN.getPrimitiveValue()) {
                input.skip(1);

            } else if (type == ValueType.LONG.getPrimitiveValue()) {
                input.skip(Long.BYTES);

            } else if (type == ValueType.DOUBLE.getPrimitiveValue()) {
                input.skip(Double.BYTES);

            } else if (type == ValueType.ARRAY_VALUE.getPrimitiveValue()) {
                recordValueList(writer, input);

            } else if (type == ValueType.KEY_VALUE_LIST.getPrimitiveValue()) {
                recordKvList(writer, input);

            } else if (type == ValueType.BYTES.getPrimitiveValue()) {
                recordHexString(writer, input);
            }
        }

        private void recordEvents(final LmdbWriter writer,
                                  final SegmentReader input) {
            final int size = input.readInt();
            if (size > 0) {
                for (int i = 0; i < size; i++) {
                    recordEvent(writer, input);
                }
            }
        }

        private void recordEvent(final LmdbWriter writer,
                                 final SegmentReader input) {
            recordNanoTime(input);
            recordString(writer, input);
            recordKvList(writer, input);
            input.skip(Integer.BYTES);
        }

        private void recordLinks(final LmdbWriter writer,
                                 final SegmentReader input) {
            final int size = input.readInt();
            if (size > 0) {
                for (int i = 0; i < size; i++) {
                    recordLink(writer, input);
                }
            }
        }

        private void recordLink(final LmdbWriter writer,
                                final SegmentReader input) {
            recordHexString(writer, input);
            recordHexString(writer, input);
            recordString(writer, input);
            recordKvList(writer, input);
            input.skip(Integer.BYTES);
        }

        private void recordStatus(final LmdbWriter writer,
                                  final SegmentReader input) {
            if (input.hasRemaining()) {
                recordString(writer, input);
            }
        }

        private void record(final LmdbWriter writer, final SegmentReader input) {
            // insert time
            recordNanoTime(input);
            // name
            recordString(writer, input);
            // kind
            input.skip(1);
            // startTimeUnixNano
            recordNanoTime(input);
            // endTimeUnixNano
            recordNanoTime(input);
            // traceState
            recordString(writer, input);
            // flags
            input.skip(Integer.BYTES);
            // attributes
            recordKvList(writer, input);
            // droppedAttributesCount
            input.skip(Integer.BYTES);
            // events
            recordEvents(writer, input);
            // droppedEventsCount
            input.skip(Integer.BYTES);
            // links
            recordLinks(writer, input);
            // droppedLinksCount
            input.skip(Integer.BYTES);
            // status
            recordStatus(writer, input);
        }
    }
}
