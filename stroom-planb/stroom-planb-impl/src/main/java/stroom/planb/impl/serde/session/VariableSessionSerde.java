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
import stroom.planb.impl.dao.HashLookupDb;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UidLookupDb;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.planb.impl.dao.UsedLookupsRecorderProxy;
import stroom.planb.impl.dao.VariableUsedLookupsRecorder;
import stroom.planb.impl.data.value.Session;
import stroom.planb.impl.serde.keyprefix.KeyPrefix;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.planb.impl.serde.val.ValSerdeUtil.Addition;
import stroom.planb.impl.serde.val.VariableValType;
import stroom.query.language.functions.Val;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class VariableSessionSerde implements SessionSerde {

    private static final int USE_HASH_LOOKUP_THRESHOLD = Db.MAX_KEY_LENGTH;

    private final int uidLookupThreshold;
    private final UidLookupDb uidLookupDb;
    private final HashLookupDb hashLookupDb;
    private final TimeSerde timeSerde;
    private final int timeLength;

    public VariableSessionSerde(final UidLookupDb uidLookupDb,
                                final HashLookupDb hashLookupDb,
                                final TimeSerde timeSerde) {
        this.uidLookupDb = uidLookupDb;
        this.hashLookupDb = hashLookupDb;
        this.timeSerde = timeSerde;
        this.timeLength = timeSerde.getSize() + timeSerde.getSize();
        uidLookupThreshold = 32 + timeLength;
    }

    @Override
    public Session read(final Txn txn, final MemorySegment segment) {
        final SegmentReader timeReader = new SegmentReader(segment).offset(segment.byteSize() - timeLength);
        final Instant start = timeSerde.read(timeReader);
        final Instant end = timeSerde.read(timeReader);

        // Slice off the key.
        final SegmentReader keyReader = new SegmentReader(getPrefix(segment));

        // Read the variable type.
        final VariableValType valType = VariableValType.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(
                keyReader.readByte());
        final Val val = switch (valType) {
            case DIRECT -> {
                // Read direct.
                yield ValSerdeUtil.read(keyReader);
            }
            case UID_LOOKUP -> {
                // Read via UID lookup.
                yield ValSerdeUtil.read(uidLookupDb.getValue(txn, keyReader.readRest()));
            }
            case HASH_LOOKUP -> {
                // Read via hash lookup.
                yield ValSerdeUtil.read(hashLookupDb.getValue(txn, keyReader.readRest()));
            }
        };

        return new Session(KeyPrefix.create(val), start, end);
    }

    private MemorySegment getPrefix(final MemorySegment segment) {
        // Slice off the key.
        return segment.asSlice(0, segment.byteSize() - timeLength);
    }

    @Override
    public void write(final Txn txn, final Session session, final Consumer<MemorySegment> consumer) {
        ValSerdeUtil.write(session.getPrefix().getVal(), value -> {
            if (value.byteSize() > USE_HASH_LOOKUP_THRESHOLD) {
                // We are going to store as a lookup so take off the variable type prefix.
                hashLookupDb.put(txn, getKey(value), id -> {
                    consumer.accept(prefixedId(VariableValType.HASH_LOOKUP, id, session));
                    return null;
                });
            } else if (value.byteSize() > uidLookupThreshold) {
                // We are going to store as a lookup so take off the variable type prefix.
                uidLookupDb.put(txn, getKey(value), id -> {
                    consumer.accept(prefixedId(VariableValType.UID_LOOKUP, id, session));
                    return null;
                });
            } else {
                // We have already added the direct variable prefix so just use the segment.
                consumer.accept(value);
            }
            return null;
        }, directPrefix(), timesSuffix(session));
    }

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final Session session,
                             final Function<Optional<MemorySegment>, R> function) {
        return ValSerdeUtil.write(session.getPrefix().getVal(), value -> {
            if (value.byteSize() > USE_HASH_LOOKUP_THRESHOLD) {
                // We are going to store as a lookup so take off the variable type prefix.
                return hashLookupDb.get(txn, getKey(value), optionalId ->
                        optionalId
                                .map(id -> function.apply(Optional.of(
                                        prefixedId(VariableValType.HASH_LOOKUP, id, session))))
                                .orElse(null));
            } else if (value.byteSize() > uidLookupThreshold) {
                // We are going to store as a lookup so take off the variable type prefix.
                return uidLookupDb.get(txn, getKey(value), optionalId ->
                        optionalId
                                .map(id -> function.apply(Optional.of(
                                        prefixedId(VariableValType.UID_LOOKUP, id, session))))
                                .orElse(null));
            } else {
                // We have already added the direct variable prefix so just use the segment.
                return function.apply(Optional.of(value));
            }
        }, directPrefix(), timesSuffix(session));
    }

    private static Addition directPrefix() {
        return new Addition(1, writer -> writer.writeByte(VariableValType.DIRECT.getPrimitiveValue()));
    }

    private Addition timesSuffix(final Session session) {
        return new Addition(timeLength, writer -> {
            timeSerde.write(writer, session.getStart());
            timeSerde.write(writer, session.getEnd());
        });
    }

    // The variable type, then the lookup id, then the start and end times.
    private MemorySegment prefixedId(final VariableValType valType,
                                     final MemorySegment id,
                                     final Session session) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, id.byteSize() + 1 + timeLength);
        writer.writeByte(valType.getPrimitiveValue());
        writer.writeBytes(id);
        timeSerde.write(writer, session.getStart());
        timeSerde.write(writer, session.getEnd());
        return writer.toSegment();
    }

    private MemorySegment getKey(final MemorySegment segment) {
        return segment.asSlice(1, segment.byteSize() - 1 - timeLength);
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
