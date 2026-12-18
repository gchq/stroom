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
import stroom.planb.impl.dao.HashLookupDb;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UidLookupDb;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.planb.impl.dao.UsedLookupsRecorderProxy;
import stroom.planb.impl.dao.VariableUsedLookupsRecorder;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.planb.impl.serde.val.ValSerdeUtil.Addition;
import stroom.planb.impl.serde.val.VariableValType;
import stroom.query.language.functions.Val;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.time.Instant;
import java.util.function.Consumer;

public class VariableValTimeSerde implements ValTimeSerde {

    private static final int USE_UID_LOOKUP_THRESHOLD = 32;
    private static final int USE_HASH_LOOKUP_THRESHOLD = Db.MAX_KEY_LENGTH;

    private final UidLookupDb uidLookupDb;
    private final HashLookupDb hashLookupDb;
    private final TimeSerde timeSerde;

    public VariableValTimeSerde(final UidLookupDb uidLookupDb,
                                final HashLookupDb hashLookupDb,
                                final TimeSerde timeSerde) {
        this.uidLookupDb = uidLookupDb;
        this.hashLookupDb = hashLookupDb;
        this.timeSerde = timeSerde;
    }

    @Override
    public ValTime read(final Txn txn, final MemorySegment segment) {
        final SegmentReader valReader = new SegmentReader(getPrefix(segment));

        // Read the variable type.
        final VariableValType valType = VariableValType.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(
                valReader.readByte());
        final Val val = switch (valType) {
            case DIRECT -> {
                // Read direct.
                yield ValSerdeUtil.read(valReader);
            }
            case UID_LOOKUP -> {
                // Read via UID lookup.
                yield ValSerdeUtil.read(uidLookupDb.getValue(txn, valReader.readRest()));
            }
            case HASH_LOOKUP -> {
                // Read via hash lookup.
                yield ValSerdeUtil.read(hashLookupDb.getValue(txn, valReader.readRest()));
            }
        };

        final Instant insertTime = timeSerde.read(new SegmentReader(segment)
                .offset(segment.byteSize() - timeSerde.getSize()));
        return new ValTime(val, insertTime);
    }

    private MemorySegment getPrefix(final MemorySegment segment) {
        return segment.asSlice(0, segment.byteSize() - timeSerde.getSize());
    }

    @Override
    public void write(final Txn txn, final ValTime val, final Consumer<MemorySegment> consumer) {
        final Addition prefix = new Addition(1, writer -> writer.writeByte(VariableValType.DIRECT.getPrimitiveValue()));
        final Addition suffix = Addition.NONE;

        ValSerdeUtil.write(val.val(), value -> {
            if (value.byteSize() > USE_HASH_LOOKUP_THRESHOLD) {
                // We are going to store as a lookup so take off the variable type prefix.
                hashLookupDb.put(txn, getValueSlice(value), id -> {
                    consumer.accept(withTime(VariableValType.HASH_LOOKUP, id, val));
                    return null;
                });
            } else if (value.byteSize() > USE_UID_LOOKUP_THRESHOLD) {
                // We are going to store as a lookup so take off the variable type prefix.
                uidLookupDb.put(txn, getValueSlice(value), id -> {
                    consumer.accept(withTime(VariableValType.UID_LOOKUP, id, val));
                    return null;
                });
            } else {
                // We have already added the direct variable prefix so just add the time.
                final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR,
                        value.byteSize() + timeSerde.getSize());
                writer.writeBytes(value);
                timeSerde.write(writer, val.insertTime());
                consumer.accept(writer.toSegment());
            }
            return null;
        }, prefix, suffix);
    }

    // The variable type, then the lookup id, then the insert time.
    private MemorySegment withTime(final VariableValType valType, final MemorySegment id, final ValTime val) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR,
                1 + id.byteSize() + timeSerde.getSize());
        writer.writeByte(valType.getPrimitiveValue());
        writer.writeBytes(id);
        timeSerde.write(writer, val.insertTime());
        return writer.toSegment();
    }

    private MemorySegment getValueSlice(final MemorySegment segment) {
        return segment.asSlice(1, segment.byteSize() - 1);
    }

    @Override
    public boolean usesLookup(final MemorySegment segment) {
        // Read the variable type.
        final VariableValType valType = VariableValType.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(
                segment.get(ValueLayout.JAVA_BYTE, 0));
        return !VariableValType.DIRECT.equals(valType);
    }

    @Override
    public UsedLookupsRecorder getUsedLookupsRecorder(final PlanBEnv env) {
        return new UsedLookupsRecorderProxy(
                new VariableUsedLookupsRecorder(env, uidLookupDb, hashLookupDb),
                this::getPrefix);
    }
}
