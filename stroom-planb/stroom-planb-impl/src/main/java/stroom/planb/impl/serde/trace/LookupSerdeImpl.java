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
import stroom.lmdb.segment.Segments;
import stroom.lmdb.serde.UnsignedBytes;
import stroom.lmdb.serde.UnsignedBytesInstances;
import stroom.planb.impl.dao.Db;
import stroom.planb.impl.dao.HashClashCommitRunnable;
import stroom.planb.impl.dao.HashLookupDb;
import stroom.planb.impl.dao.HashLookupRecorder;
import stroom.planb.impl.dao.LmdbWriter;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UidLookupDb;
import stroom.planb.impl.dao.UidLookupDb.StaticUnsignedBytesFactory;
import stroom.planb.impl.dao.UidLookupRecorder;
import stroom.planb.impl.serde.hash.HashFactory;
import stroom.planb.impl.serde.hash.HashFactoryFactory;
import stroom.planb.impl.serde.val.VariableValType;
import stroom.planb.shared.HashLength;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;


public class LookupSerdeImpl implements LookupSerde {

    private static final int USE_HASH_LOOKUP_THRESHOLD = Db.MAX_KEY_LENGTH;

    private final int uidLookupThreshold;
    private final UidLookupDb uidLookupDb;
    private final HashLookupDb hashLookupDb;
    private final UnsignedBytes lengthWriter;

    public LookupSerdeImpl(final PlanBEnv env,
                           final HashClashCommitRunnable hashClashCommitRunnable) {
        final HashFactory valueHashFactory = HashFactoryFactory.create(HashLength.INTEGER);
        this.uidLookupDb = new UidLookupDb(
                env,
                "lookup",
                new StaticUnsignedBytesFactory(UnsignedBytesInstances.FOUR));
        this.hashLookupDb = new HashLookupDb(
                env,
                valueHashFactory,
                hashClashCommitRunnable,
                "lookup");

        uidLookupThreshold = 32;
        lengthWriter = UnsignedBytesInstances.forValue(uidLookupThreshold);
    }

    @Override
    public int getStorageLength(final byte[] key) {
        if (key.length > USE_HASH_LOOKUP_THRESHOLD) {
            return key.length + 1;
        } else if (key.length > uidLookupThreshold) {
            return key.length + 1;
        } else {
            return key.length + lengthWriter.length() + 1;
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
                // Read via UID lookup.
                yield Segments.toBytes(uidLookupDb.getValue(txn, reader.readSlice(Integer.BYTES)));
            }
            case HASH_LOOKUP -> {
                // Read via hash lookup.
                yield Segments.toBytes(hashLookupDb.getValue(txn, reader.readSlice(Integer.BYTES)));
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
            final MemorySegment value = MemorySegment.ofArray(key);
            if (key.length > USE_HASH_LOOKUP_THRESHOLD) {
                hashLookupDb.put(txn, value, id -> {
                    assert id.byteSize() == 4;
                    // Add the variable type prefix to the lookup id.
                    writer.writeByte(VariableValType.HASH_LOOKUP.getPrimitiveValue());
                    writer.writeBytes(id);
                    return null;
                });
            } else {
                uidLookupDb.put(txn, value, id -> {
                    assert id.byteSize() == 4;
                    // Add the variable type prefix to the lookup id.
                    writer.writeByte(VariableValType.UID_LOOKUP.getPrimitiveValue());
                    writer.writeBytes(id);
                    return null;
                });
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
            case UID_LOOKUP, HASH_LOOKUP -> {
                reader.skip(Integer.BYTES);
                yield true;
            }
        };
    }

    @Override
    public LookupsRecorder getLookupsRecorder(final PlanBEnv env) {
        return new LookupsRecorderImpl(env, uidLookupDb, hashLookupDb, lengthWriter);
    }

    private static class LookupsRecorderImpl implements LookupsRecorder {

        private final UidLookupRecorder uidLookupRecorder;
        private final HashLookupRecorder hashLookupRecorder;
        private final UnsignedBytes lengthWriter;

        public LookupsRecorderImpl(final PlanBEnv env,
                                   final UidLookupDb uidLookupDb,
                                   final HashLookupDb hashLookupDb,
                                   final UnsignedBytes lengthWriter) {
            uidLookupRecorder = new UidLookupRecorder(env, uidLookupDb);
            hashLookupRecorder = new HashLookupRecorder(env, hashLookupDb);
            this.lengthWriter = lengthWriter;
        }

        @Override
        public void recordUsed(final LmdbWriter writer, final SegmentReader reader) {
            // Read the variable type.
            final VariableValType valType =
                    VariableValType.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(reader.readByte());
            switch (valType) {
                case DIRECT -> {
                    // Read direct.
                    final int len = (int) reader.readUnsigned(lengthWriter.length());
                    reader.skip(len);
                }
                case UID_LOOKUP -> uidLookupRecorder.recordUsed(writer, reader.readSlice(Integer.BYTES));
                case HASH_LOOKUP -> hashLookupRecorder.recordUsed(writer, reader.readSlice(Integer.BYTES));
            }
        }

        @Override
        public void deleteUnused(final Txn readTxn, final LmdbWriter writer) {
            uidLookupRecorder.deleteUnused(readTxn, writer);
            hashLookupRecorder.deleteUnused(readTxn, writer);
        }
    }
}
