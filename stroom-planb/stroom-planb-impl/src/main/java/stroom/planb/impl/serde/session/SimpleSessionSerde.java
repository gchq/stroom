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

package stroom.planb.impl.serde.session;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.planb.impl.data.value.Session;
import stroom.planb.impl.serde.keyprefix.KeyPrefix;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.query.language.functions.Val;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public abstract class SimpleSessionSerde implements SessionSerde {

    private final TimeSerde timeSerde;
    private final int length;

    public SimpleSessionSerde(final TimeSerde timeSerde,
                              final int prefixLength) {
        this.timeSerde = timeSerde;
        length = prefixLength + timeSerde.getSize() + timeSerde.getSize();
    }

    abstract Val readPrefix(final Txn txn, final SegmentReader reader);

    abstract void writePrefix(final Val val, final SegmentWriter writer);

    @Override
    public Session read(final Txn txn, final MemorySegment segment) {
        final SegmentReader reader = new SegmentReader(segment);
        final Val val = readPrefix(txn, reader);
        final Instant start = timeSerde.read(reader);
        final Instant end = timeSerde.read(reader);
        return new Session(KeyPrefix.create(val), start, end);
    }

    @Override
    public void write(final Txn txn, final Session session, final Consumer<MemorySegment> consumer) {
        consumer.accept(toSegment(session));
    }

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final Session session,
                             final Function<Optional<MemorySegment>, R> function) {
        return function.apply(Optional.of(toSegment(session)));
    }

    private MemorySegment toSegment(final Session session) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, length);
        writePrefix(session.getPrefix().getVal(), writer);
        timeSerde.write(writer, session.getStart());
        timeSerde.write(writer, session.getEnd());
        return writer.toSegment();
    }
}
