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
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UidLookupDb;
import stroom.planb.impl.dao.UidLookupRecorder;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.planb.impl.dao.UsedLookupsRecorderProxy;
import stroom.planb.impl.serde.keyprefix.KeyPrefix;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.query.language.functions.Val;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class UidLookupKeySerde implements TemporalKeySerde {

    private final UidLookupDb uidLookupDb;
    private final TimeSerde timeSerde;

    public UidLookupKeySerde(final UidLookupDb uidLookupDb, final TimeSerde timeSerde) {
        this.uidLookupDb = uidLookupDb;
        this.timeSerde = timeSerde;
    }

    @Override
    public TemporalKey read(final Txn txn, final MemorySegment segment) {
        // The time is at the end.
        final Instant time = timeSerde.read(new SegmentReader(segment).offset(prefixLength(segment)));

        // Read the name via the lookup.
        final MemorySegment value = uidLookupDb.getValue(txn, getPrefix(segment));
        final Val val = ValSerdeUtil.read(value);
        return new TemporalKey(KeyPrefix.create(val), time);
    }

    private long prefixLength(final MemorySegment segment) {
        return segment.byteSize() - timeSerde.getSize();
    }

    private MemorySegment getPrefix(final MemorySegment segment) {
        return segment.asSlice(0, prefixLength(segment));
    }

    @Override
    public void write(final Txn txn, final TemporalKey key, final Consumer<MemorySegment> consumer) {
        ValSerdeUtil.write(key.getPrefix().getVal(), value -> {
            KeyLength.check(value, Db.MAX_KEY_LENGTH);

            uidLookupDb.put(txn, value, id -> {
                consumer.accept(withTime(id, key));
                return null;
            });
            return null;
        });
    }

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final TemporalKey key,
                             final Function<Optional<MemorySegment>, R> function) {
        return ValSerdeUtil.write(key.getPrefix().getVal(), value -> {
            KeyLength.check(value, Db.MAX_KEY_LENGTH);

            return uidLookupDb.get(txn, value, optionalId ->
                    optionalId
                            .map(id -> function.apply(Optional.of(withTime(id, key))))
                            .orElse(null));
        });
    }

    private MemorySegment withTime(final MemorySegment id, final TemporalKey key) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, id.byteSize() + timeSerde.getSize());
        writer.writeBytes(id);
        timeSerde.write(writer, key.getTime());
        return writer.toSegment();
    }

    @Override
    public boolean usesLookup(final MemorySegment segment) {
        return true;
    }

    @Override
    public UsedLookupsRecorder getUsedLookupsRecorder(final PlanBEnv env) {
        return new UsedLookupsRecorderProxy(
                new UidLookupRecorder(env, uidLookupDb),
                this::getPrefix);
    }
}
