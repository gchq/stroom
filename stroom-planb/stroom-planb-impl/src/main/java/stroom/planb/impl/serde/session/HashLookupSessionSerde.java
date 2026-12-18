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
import stroom.planb.impl.dao.HashLookupDb;
import stroom.planb.impl.dao.HashLookupRecorder;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.planb.impl.dao.UsedLookupsRecorderProxy;
import stroom.planb.impl.data.value.Session;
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

public class HashLookupSessionSerde implements SessionSerde {

    private final HashLookupDb hashLookupDb;
    private final TimeSerde timeSerde;
    private final int timeLength;

    public HashLookupSessionSerde(final HashLookupDb hashLookupDb,
                                  final TimeSerde timeSerde) {
        this.hashLookupDb = hashLookupDb;
        this.timeSerde = timeSerde;
        this.timeLength = timeSerde.getSize() + timeSerde.getSize();
    }

    @Override
    public Session read(final Txn txn, final MemorySegment segment) {
        final SegmentReader timeReader = new SegmentReader(segment).offset(segment.byteSize() - timeLength);
        final Instant start = timeSerde.read(timeReader);
        final Instant end = timeSerde.read(timeReader);

        // Read the key via the lookup.
        final MemorySegment value = hashLookupDb.getValue(txn, getPrefix(segment));
        final Val val = ValSerdeUtil.read(value);
        return new Session(KeyPrefix.create(val), start, end);
    }

    private MemorySegment getPrefix(final MemorySegment segment) {
        return segment.asSlice(0, segment.byteSize() - timeLength);
    }

    @Override
    public void write(final Txn txn, final Session session, final Consumer<MemorySegment> consumer) {
        ValSerdeUtil.write(session.getPrefix().getVal(), value -> {
            hashLookupDb.put(txn, value, id -> {
                consumer.accept(withTimes(id, session));
                return null;
            });
            return null;
        });
    }

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final Session session,
                             final Function<Optional<MemorySegment>, R> function) {
        // The lookup is keyed on the session key alone, without the start and end times.
        return ValSerdeUtil.write(session.getPrefix().getVal(), value -> {
            return hashLookupDb.get(txn, value, optionalId ->
                    optionalId
                            .map(id -> function.apply(Optional.of(withTimes(id, session))))
                            .orElse(null));
        });
    }

    private MemorySegment withTimes(final MemorySegment prefix, final Session session) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, prefix.byteSize() + timeLength);
        writer.writeBytes(prefix);
        timeSerde.write(writer, session.getStart());
        timeSerde.write(writer, session.getEnd());
        return writer.toSegment();
    }

    @Override
    public boolean usesLookup(final MemorySegment segment) {
        return true;
    }

    @Override
    public UsedLookupsRecorder getUsedLookupsRecorder(final PlanBEnv env) {
        return new UsedLookupsRecorderProxy(
                new HashLookupRecorder(env, hashLookupDb),
                this::getPrefix);
    }
}
