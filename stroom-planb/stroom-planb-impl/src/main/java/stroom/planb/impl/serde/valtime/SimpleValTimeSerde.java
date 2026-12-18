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

package stroom.planb.impl.serde.valtime;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.query.language.functions.Val;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.time.Instant;
import java.util.function.Consumer;

public abstract class SimpleValTimeSerde implements ValTimeSerde {

    final TimeSerde timeSerde;
    private final int totalSize;

    public SimpleValTimeSerde(final TimeSerde timeSerde) {
        this.timeSerde = timeSerde;
        totalSize = size() + timeSerde.getSize();
    }

    @Override
    public final ValTime read(final Txn txn,
                              final MemorySegment segment) {
        final SegmentReader reader = new SegmentReader(segment);
        final Val val = readVal(reader);
        final Instant insertTime = this.timeSerde.read(reader);
        return new ValTime(val, insertTime);
    }

    @Override
    public final void write(final Txn txn, final ValTime value, final Consumer<MemorySegment> consumer) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, totalSize);
        writeVal(writer, value.val());
        timeSerde.write(writer, value.insertTime());
        consumer.accept(writer.toSegment());
    }

    abstract Val readVal(SegmentReader reader);

    abstract void writeVal(SegmentWriter writer, Val val);

    abstract int size();
}
