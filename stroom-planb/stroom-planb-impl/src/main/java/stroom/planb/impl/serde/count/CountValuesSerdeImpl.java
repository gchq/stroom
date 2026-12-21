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

package stroom.planb.impl.serde.count;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.planb.impl.serde.temporalkey.TemporalKey;
import stroom.planb.impl.serde.valtime.InsertTimeSerde;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.Values;

import java.lang.foreign.MemorySegment;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.function.Consumer;

public final class CountValuesSerdeImpl<T> implements CountValuesSerde<T> {

    private final CountSerde<T> countSerde;
    private final InsertTimeSerde insertTimeSerde;
    final ZoneId zoneId;
    private final TemporalIndex temporalIndex;
    private final int bufferLength;

    public CountValuesSerdeImpl(final CountSerde<T> countSerde,
                                final InsertTimeSerde insertTimeSerde,
                                final ZoneId zoneId,
                                final TemporalIndex temporalIndex) {
        this.countSerde = countSerde;
        this.insertTimeSerde = insertTimeSerde;
        this.zoneId = zoneId;
        this.temporalIndex = temporalIndex;
        bufferLength = (temporalIndex.getEntries() * countSerde.length()) + insertTimeSerde.getSize();
    }

    @Override
    public void newSingleValue(final Instant instant, final long value, final Consumer<MemorySegment> consumer) {
        // A new heap segment starts zeroed.
        final MemorySegment segment = MemorySegment.ofArray(new byte[bufferLength]);
        countSerde.put(segment, getPosition(instant), value);
        writeInsertTime(segment);
        consumer.accept(segment);
    }

    @Override
    public void addSingleValue(final MemorySegment existing,
                               final Instant instant,
                               final long value,
                               final Consumer<MemorySegment> consumer) {
        // Copy the existing value, which may be LMDB's own memory, so it can be changed.
        final MemorySegment segment = Segments.heapCopy(existing);
        countSerde.add(segment, getPosition(instant), value);
        writeInsertTime(segment);
        consumer.accept(segment);
    }

    @Override
    public void merge(final MemorySegment source,
                      final MemorySegment destination,
                      final Consumer<MemorySegment> consumer) {
        final SegmentReader sourceReader = new SegmentReader(source);
        final SegmentReader destinationReader = new SegmentReader(destination);
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, bufferLength);
        for (int entry = 0; entry < temporalIndex.getEntries(); entry++) {
            countSerde.merge(sourceReader, destinationReader, writer);
        }
        insertTimeSerde.write(writer, Instant.now());
        consumer.accept(writer.toSegment());
    }

    private void writeInsertTime(final MemorySegment segment) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, insertTimeSerde.getSize());
        insertTimeSerde.write(writer, Instant.now());
        MemorySegment.copy(writer.toSegment(), 0, segment,
                segment.byteSize() - insertTimeSerde.getSize(), insertTimeSerde.getSize());
    }

    @Override
    public Instant readInsertTime(final MemorySegment segment) {
        final SegmentReader reader = new SegmentReader(segment);
        reader.offset(segment.byteSize() - insertTimeSerde.getSize());
        return insertTimeSerde.read(reader);
    }

    @Override
    public Long getVal(final Instant instant, final MemorySegment segment) {
        final SegmentReader reader = new SegmentReader(segment);
        reader.offset(getPosition(instant));
        return countSerde.getVal(reader);
    }

    private int getPosition(final Instant instant) {
        final int entryIndex = temporalIndex.getEntryIndex(instant, zoneId);
        return entryIndex * countSerde.length();
    }

    @Override
    public void getValues(final TemporalKey key,
                          final MemorySegment segment,
                          final List<ValConverter<T>> valConverters,
                          final Consumer<Values> consumer) {
        final SegmentReader reader = new SegmentReader(segment);
        final ZonedDateTime zonedDateTime = ZonedDateTime.ofInstant(key.getTime(), zoneId);
        for (int entry = 0; entry < temporalIndex.getEntries(); entry++) {
            final T value = countSerde.get(reader);
            final Instant time = zonedDateTime.plus(entry, temporalIndex.getTemporalUnit()).toInstant();
            final TemporalKey temporalKey = new TemporalKey(key.getPrefix(), time);
            final Val[] vals = new Val[valConverters.size()];
            int i = 0;
            for (final ValConverter<T> valConverter : valConverters) {
                vals[i] = valConverter.convert(temporalKey, value);
                i++;
            }
            consumer.accept(Values.of(vals));
        }
    }
}
