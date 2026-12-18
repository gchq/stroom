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
import stroom.planb.impl.serde.Serde;
import stroom.planb.impl.serde.time.TimeSerde;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.time.Instant;
import java.util.function.Consumer;

public class InstantSerde implements Serde<Instant> {

    final TimeSerde timeSerde;

    public InstantSerde(final TimeSerde timeSerde) {
        this.timeSerde = timeSerde;
    }

    @Override
    public final Instant read(final Txn txn,
                              final MemorySegment segment) {
        return this.timeSerde.read(new SegmentReader(segment));
    }

    @Override
    public final void write(final Txn txn, final Instant value, final Consumer<MemorySegment> consumer) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, timeSerde.getSize());
        timeSerde.write(writer, value);
        consumer.accept(writer.toSegment());
    }
}
