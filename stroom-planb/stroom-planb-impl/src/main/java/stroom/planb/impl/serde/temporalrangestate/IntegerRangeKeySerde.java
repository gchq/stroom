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

package stroom.planb.impl.serde.temporalrangestate;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.lmdb.serde.UnsignedBytes;
import stroom.lmdb.serde.UnsignedBytesInstances;
import stroom.planb.impl.data.value.TemporalRangeState.Key;
import stroom.planb.impl.serde.time.TimeSerde;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class IntegerRangeKeySerde implements TemporalRangeKeySerde {

    private static final UnsignedBytes UNSIGNED_BYTES = UnsignedBytesInstances.ofLength(4);

    private final TimeSerde timeSerde;
    private final int length;

    public IntegerRangeKeySerde(final TimeSerde timeSerde) {
        this.timeSerde = timeSerde;
        length = Integer.BYTES + Integer.BYTES + timeSerde.getSize();
    }

    @Override
    public Key read(final Txn txn, final MemorySegment segment) {
        final SegmentReader reader = new SegmentReader(segment);
        final long start = reader.readUnsigned(UNSIGNED_BYTES.length());
        final long end = reader.readUnsigned(UNSIGNED_BYTES.length());
        final Instant effectiveTime = timeSerde.read(reader);
        return new Key(start, end, effectiveTime);
    }

    @Override
    public void write(final Txn txn, final Key key, final Consumer<MemorySegment> consumer) {
        consumer.accept(toSegment(key));
    }

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final Key key,
                             final Function<Optional<MemorySegment>, R> function) {
        return function.apply(Optional.of(toSegment(key)));
    }

    @Override
    public <R> R toKeyStart(final long key, final Function<MemorySegment, R> function) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, length);
        writeInteger(key, writer);
        // Fill the end and time slots with 0xFF so the key sorts after every stored key with this start.
        padMax(writer, Integer.BYTES + timeSerde.getSize());
        return function.apply(writer.toSegment());
    }

    private MemorySegment toSegment(final Key key) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, length);
        writeInteger(key.getKeyStart(), writer);
        writeInteger(key.getKeyEnd(), writer);
        timeSerde.write(writer, key.getTime());
        return writer.toSegment();
    }

    private void writeInteger(final long l, final SegmentWriter writer) {
        writer.writeUnsigned(l, UNSIGNED_BYTES.length());
    }

    private static void padMax(final SegmentWriter writer, final int length) {
        for (int i = 0; i < length; i++) {
            writer.writeByte((byte) 0xFF);
        }
    }
}
