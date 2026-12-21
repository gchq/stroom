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
import stroom.planb.impl.dao.Db;
import stroom.planb.impl.dao.KeyLength;
import stroom.planb.impl.data.value.Session;
import stroom.planb.impl.serde.keyprefix.KeyPrefix;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class LimitedStringSessionSerde implements SessionSerde {

    private final TimeSerde timeSerde;
    private final int timeLength;
    private final int limit;

    public LimitedStringSessionSerde(final int limit,
                                     final TimeSerde timeSerde) {
        this.timeSerde = timeSerde;
        this.timeLength = timeSerde.getSize() + timeSerde.getSize();
        this.limit = Db.MAX_KEY_LENGTH - timeLength;
    }

    @Override
    public Session read(final Txn txn, final MemorySegment segment) {
        final SegmentReader timeReader = new SegmentReader(segment).offset(segment.byteSize() - timeLength);
        final Instant start = timeSerde.read(timeReader);
        final Instant end = timeSerde.read(timeReader);

        // Slice off the key.
        final MemorySegment keySlice = segment.asSlice(0, segment.byteSize() - timeLength);
        final Val key = ValString.create(new SegmentReader(keySlice).readUtf8Rest());
        return new Session(KeyPrefix.create(key), start, end);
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
        final byte[] bytes = session.getPrefix().toString().getBytes(StandardCharsets.UTF_8);
        KeyLength.check(bytes.length, limit);
        return withTimes(MemorySegment.ofArray(bytes), session);
    }

    private MemorySegment withTimes(final MemorySegment prefix, final Session session) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, prefix.byteSize() + timeLength);
        writer.writeBytes(prefix);
        timeSerde.write(writer, session.getStart());
        timeSerde.write(writer, session.getEnd());
        return writer.toSegment();
    }
}
