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

package stroom.planb.impl.serde.keyprefix;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.planb.impl.dao.Db;
import stroom.planb.impl.dao.HashLookupDb;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UidLookupDb;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.planb.impl.dao.VariableUsedLookupsRecorder;
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.planb.impl.serde.val.ValSerdeUtil.Addition;
import stroom.planb.impl.serde.val.VariableValType;
import stroom.query.language.functions.Val;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class VariableKeySerde implements KeyPrefixSerde {

    private static final int USE_HASH_LOOKUP_THRESHOLD = Db.MAX_KEY_LENGTH;

    private final int uidLookupThreshold;
    private final UidLookupDb uidLookupDb;
    private final HashLookupDb hashLookupDb;

    public VariableKeySerde(final UidLookupDb uidLookupDb,
                            final HashLookupDb hashLookupDb) {
        this.uidLookupDb = uidLookupDb;
        this.hashLookupDb = hashLookupDb;
        uidLookupThreshold = 32;
    }

    @Override
    public KeyPrefix read(final Txn txn, final MemorySegment segment) {
        // Read the variable type.
        final SegmentReader reader = new SegmentReader(segment);
        final VariableValType valType = VariableValType.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(
                reader.readByte());
        final Val val = switch (valType) {
            case DIRECT -> {
                // Read direct.
                yield ValSerdeUtil.read(reader);
            }
            case UID_LOOKUP -> {
                // Read via UID lookup.
                final MemorySegment value = uidLookupDb.getValue(txn, reader.readRest());
                yield ValSerdeUtil.read(value);
            }
            case HASH_LOOKUP -> {
                // Read via hash lookup.
                final MemorySegment value = hashLookupDb.getValue(txn, reader.readRest());
                yield ValSerdeUtil.read(value);
            }
        };

        return KeyPrefix.create(val);
    }

    @Override
    public void write(final Txn txn, final KeyPrefix key, final Consumer<MemorySegment> consumer) {
        final Addition prefix = new Addition(1, writer -> writer.writeByte(VariableValType.DIRECT.getPrimitiveValue()));
        final Addition suffix = Addition.NONE;

        ValSerdeUtil.write(key.getVal(), value -> {
            if (value.byteSize() > USE_HASH_LOOKUP_THRESHOLD) {
                // We are going to store as a lookup so take off the variable type prefix.
                hashLookupDb.put(txn, getValueSlice(value), id -> {
                    // Add the variable type prefix to the lookup id.
                    consumer.accept(prefixedId(VariableValType.HASH_LOOKUP, id));
                    return null;
                });
            } else if (value.byteSize() > uidLookupThreshold) {
                // We are going to store as a lookup so take off the variable type prefix.
                uidLookupDb.put(txn, getValueSlice(value), id -> {
                    // Add the variable type prefix to the lookup id.
                    consumer.accept(prefixedId(VariableValType.UID_LOOKUP, id));
                    return null;
                });
            } else {
                // We have already added the direct variable prefix so just use the value.
                consumer.accept(value);
            }
            return null;
        }, prefix, suffix);
    }

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final KeyPrefix key,
                             final Function<Optional<MemorySegment>, R> function) {
        final Addition prefix = new Addition(1, writer -> writer.writeByte(VariableValType.DIRECT.getPrimitiveValue()));
        final Addition suffix = Addition.NONE;

        return ValSerdeUtil.write(key.getVal(), value -> {
            if (value.byteSize() > USE_HASH_LOOKUP_THRESHOLD) {
                // We are going to store as a lookup so take off the variable type prefix.
                // A value that is not stored gives null, without calling the function.
                return hashLookupDb.get(txn, getValueSlice(value), optionalId ->
                        optionalId
                                .map(id -> function.apply(Optional.of(
                                        prefixedId(VariableValType.HASH_LOOKUP, id))))
                                .orElse(null));
            } else if (value.byteSize() > uidLookupThreshold) {
                // We are going to store as a lookup so take off the variable type prefix.
                // A value with no UID gives null, without calling the function.
                return uidLookupDb.get(txn, getValueSlice(value), optionalId ->
                        optionalId
                                .map(id -> function.apply(Optional.of(
                                        prefixedId(VariableValType.UID_LOOKUP, id))))
                                .orElse(null));
            } else {
                // We have already added the direct variable prefix so just use the value.
                return function.apply(Optional.of(value));
            }
        }, prefix, suffix);
    }

    /// @param valType The kind of lookup.
    /// @param id      The lookup id.
    /// @return The variable type followed by the lookup id, in a heap segment.
    private static MemorySegment prefixedId(final VariableValType valType, final MemorySegment id) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, id.byteSize() + 1);
        writer.writeByte(valType.getPrimitiveValue());
        writer.writeBytes(id);
        return writer.toSegment();
    }

    private MemorySegment getValueSlice(final MemorySegment segment) {
        // Take off the variable type prefix.
        return segment.asSlice(1);
    }

    @Override
    public boolean usesLookup(final MemorySegment segment) {
        // Read the variable type.
        final VariableValType valType = VariableValType.PRIMITIVE_VALUE_CONVERTER
                .fromPrimitiveValue(segment.get(ValueLayout.JAVA_BYTE, 0));
        return !VariableValType.DIRECT.equals(valType);
    }

    @Override
    public UsedLookupsRecorder getUsedLookupsRecorder(final PlanBEnv env) {
        return new VariableUsedLookupsRecorder(env, uidLookupDb, hashLookupDb);
    }
}
