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
import stroom.planb.impl.dao.Db;
import stroom.planb.impl.dao.KeyLength;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UidLookupDb;
import stroom.planb.impl.dao.UidLookupRecorder;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.planb.impl.dao.UsedLookupsRecorderProxy;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.query.language.functions.Val;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.time.Instant;
import java.util.function.Consumer;

public class UidLookupValTimeSerde implements ValTimeSerde {

    private final UidLookupDb uidLookupDb;
    private final TimeSerde timeSerde;

    public UidLookupValTimeSerde(final UidLookupDb uidLookupDb,
                                 final TimeSerde timeSerde) {
        this.uidLookupDb = uidLookupDb;
        this.timeSerde = timeSerde;
    }

    @Override
    public ValTime read(final Txn txn, final MemorySegment segment) {
        final MemorySegment value = uidLookupDb.getValue(txn, getPrefix(segment));
        final Val val = ValSerdeUtil.read(value);
        final Instant insertTime = timeSerde.read(new SegmentReader(segment)
                .offset(segment.byteSize() - timeSerde.getSize()));
        return new ValTime(val, insertTime);
    }

    private MemorySegment getPrefix(final MemorySegment segment) {
        return segment.asSlice(0, segment.byteSize() - timeSerde.getSize());
    }

    @Override
    public void write(final Txn txn, final ValTime value, final Consumer<MemorySegment> consumer) {
        ValSerdeUtil.write(value.val(), valueSegment -> {
            KeyLength.check(valueSegment, Db.MAX_KEY_LENGTH);

            uidLookupDb.put(txn, valueSegment, id -> {
                final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR,
                        id.byteSize() + timeSerde.getSize());
                writer.writeBytes(id);
                timeSerde.write(writer, value.insertTime());
                consumer.accept(writer.toSegment());
                return null;
            });
            return null;
        });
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
