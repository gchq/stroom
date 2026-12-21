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

package stroom.planb.impl.serde.temporalkey;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.planb.impl.dao.Db;
import stroom.planb.impl.dao.KeyLength;
import stroom.planb.impl.serde.keyprefix.KeyPrefix;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class LimitedStringKeySerde implements TemporalKeySerde {

    private final TimeSerde timeSerde;
    private final int limit;

    public LimitedStringKeySerde(final TimeSerde timeSerde) {
        this.timeSerde = timeSerde;
        this.limit = Db.MAX_KEY_LENGTH - timeSerde.getSize();
    }

    @Override
    public TemporalKey read(final Txn txn, final MemorySegment segment) {
        // The time is at the end.
        final long nameLength = segment.byteSize() - timeSerde.getSize();
        final Instant time = timeSerde.read(new SegmentReader(segment).offset(nameLength));

        final Val val = ValString.create(new SegmentReader(segment.asSlice(0, nameLength)).readUtf8Rest());
        return new TemporalKey(KeyPrefix.create(val), time);
    }

    @Override
    public void write(final Txn txn, final TemporalKey key, final Consumer<MemorySegment> consumer) {
        consumer.accept(toSegment(key));
    }

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final TemporalKey key,
                             final Function<Optional<MemorySegment>, R> function) {
        return function.apply(Optional.of(toSegment(key)));
    }

    private MemorySegment toSegment(final TemporalKey key) {
        final byte[] bytes = ValSerdeUtil.getBytes(key.getPrefix().getVal());
        KeyLength.check(bytes.length, limit);
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, bytes.length + timeSerde.getSize());
        writer.writeBytes(bytes);
        timeSerde.write(writer, key.getTime());
        return writer.toSegment();
    }
}
