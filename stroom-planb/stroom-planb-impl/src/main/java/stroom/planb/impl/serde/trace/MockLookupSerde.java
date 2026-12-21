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

package stroom.planb.impl.serde.trace;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.serde.UnsignedBytes;
import stroom.lmdb.serde.UnsignedBytesInstances;
import stroom.planb.impl.dao.Db;
import stroom.planb.impl.dao.LmdbWriter;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.serde.val.VariableValType;

import org.lmdbjava.Txn;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public class MockLookupSerde implements LookupSerde {

    private static final int USE_HASH_LOOKUP_THRESHOLD = Db.MAX_KEY_LENGTH;

    private final int uidLookupThreshold;
    private final Map<Integer, byte[]> intToBytesMap = new HashMap<>();
    private final Map<byte[], Integer> bytesToIntMap = new HashMap<>();
    private final AtomicInteger counter = new AtomicInteger();
    private final UnsignedBytes lengthWriter;

    public MockLookupSerde() {
        uidLookupThreshold = 32;
        lengthWriter = UnsignedBytesInstances.forValue(uidLookupThreshold);
    }

    @Override
    public int getStorageLength(final byte[] key) {
        if (key.length > USE_HASH_LOOKUP_THRESHOLD) {
            return Integer.BYTES + 1;
        } else if (key.length > uidLookupThreshold) {
            return Integer.BYTES + 1;
        } else {
            return 1 + lengthWriter.length() + key.length;
        }
    }

    @Override
    public byte[] read(final Txn txn,
                       final SegmentReader reader) {
        // Read the variable type.
        final VariableValType valType = VariableValType.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(reader.readByte());
        return switch (valType) {
            case DIRECT -> {
                // Read direct.
                final int len = (int) reader.readUnsigned(lengthWriter.length());
                yield reader.readBytes(len);
            }
            case UID_LOOKUP -> {
                // Read via UID lookup. Never reached: write() tags both lookup sizes HASH_LOOKUP.
                yield intToBytesMap.get(reader.readInt());
            }
            case HASH_LOOKUP -> {
                // Read via hash lookup.
                yield intToBytesMap.get(reader.readInt());
            }
        };
    }

    @Override
    public void write(final Txn txn, final byte[] key, final SegmentWriter writer) {
        final int len = getStorageLength(key);

        if (len <= uidLookupThreshold) {
            // Add the variable type prefix to the lookup id.
            writer.writeByte(VariableValType.DIRECT.getPrimitiveValue());
            writer.writeUnsigned(key.length, lengthWriter.length());
            writer.writeBytes(key);

        } else {
            if (key.length > USE_HASH_LOOKUP_THRESHOLD) {
                final int i = bytesToIntMap.computeIfAbsent(key, k -> {
                    final int id = counter.incrementAndGet();
                    intToBytesMap.put(id, k);
                    return id;
                });

                // Add the variable type prefix to the lookup id.
                writer.writeByte(VariableValType.HASH_LOOKUP.getPrimitiveValue());
                writer.writeInt(i);
            } else {
                final int i = bytesToIntMap.computeIfAbsent(key, k -> {
                    final int id = counter.incrementAndGet();
                    intToBytesMap.put(id, k);
                    return id;
                });

                // Add the variable type prefix to the lookup id.
                writer.writeByte(VariableValType.HASH_LOOKUP.getPrimitiveValue());
                writer.writeInt(i);
            }
        }
    }

    @Override
    public boolean usesLookup(final SegmentReader reader) {
        // Read the variable type.
        final VariableValType valType = VariableValType.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(reader.readByte());
        return switch (valType) {
            case DIRECT -> {
                // Read direct.
                final int len = (int) reader.readUnsigned(lengthWriter.length());
                reader.skip(len);
                yield false;
            }
            case UID_LOOKUP -> {
                // Read via UID lookup. Never reached: write() tags both lookup sizes HASH_LOOKUP.
                reader.skip(Integer.BYTES);
                yield true;
            }
            case HASH_LOOKUP -> {
                // Read via hash lookup.
                reader.skip(Integer.BYTES);
                yield true;
            }
        };
    }

    @Override
    public LookupsRecorder getLookupsRecorder(final PlanBEnv env) {
        return new LookupsRecorder() {
            @Override
            public void recordUsed(final LmdbWriter writer, final SegmentReader reader) {
                usesLookup(reader);
            }

            @Override
            public void deleteUnused(final Txn readTxn, final LmdbWriter writer) {
            }
        };
    }
}
