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
import stroom.planb.impl.dao.HashLookupDb;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UidLookupDb;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.planb.impl.dao.UsedLookupsRecorderProxy;
import stroom.planb.impl.dao.VariableUsedLookupsRecorder;
import stroom.planb.impl.serde.keyprefix.KeyPrefix;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.planb.impl.serde.val.ValSerdeUtil.Addition;
import stroom.planb.impl.serde.val.VariableValType;
import stroom.planb.shared.PlanBDocument;
import stroom.query.language.functions.Val;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class VariableKeySerde implements TemporalKeySerde {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(VariableKeySerde.class);

    private static final int USE_HASH_LOOKUP_THRESHOLD = Db.MAX_KEY_LENGTH;

    private final PlanBDocument doc;
    private final int uidLookupThreshold;
    private final UidLookupDb uidLookupDb;
    private final HashLookupDb hashLookupDb;
    private final TimeSerde timeSerde;

    public VariableKeySerde(final PlanBDocument doc,
                            final UidLookupDb uidLookupDb,
                            final HashLookupDb hashLookupDb,
                            final TimeSerde timeSerde) {
        this.doc = doc;
        this.uidLookupDb = uidLookupDb;
        this.hashLookupDb = hashLookupDb;
        this.timeSerde = timeSerde;
        uidLookupThreshold = 32 + timeSerde.getSize();
    }

    @Override
    public TemporalKey read(final Txn txn, final MemorySegment segment) {
        try {
            // Make sure the segment we are reading contains what we expect it to.
            // TODO : We can remove this code when we have diagnosed the issue.
            checkSegment(segment);

            // The time is at the end.
            final Instant time = timeSerde.read(new SegmentReader(segment)
                    .offset(segment.byteSize() - timeSerde.getSize()));

            // Slice off the name.
            final SegmentReader nameReader = new SegmentReader(getPrefixSlice(segment));

            // Read the variable type.
            final VariableValType valType =
                    VariableValType.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(nameReader.readByte());
            final Val val = switch (valType) {
                case DIRECT -> {
                    // Read direct.
                    yield ValSerdeUtil.read(nameReader);
                }
                case UID_LOOKUP -> {
                    // Read via UID lookup.
                    final MemorySegment value = uidLookupDb.getValue(txn, nameReader.readRest());
                    yield ValSerdeUtil.read(value);
                }
                case HASH_LOOKUP -> {
                    // Read via hash lookup.
                    final MemorySegment value = hashLookupDb.getValue(txn, nameReader.readRest());
                    yield ValSerdeUtil.read(value);
                }
            };

            return new TemporalKey(KeyPrefix.create(val), time);
        } catch (final RuntimeException e) {
            throw new RuntimeException("Unexpected " + e.getMessage() + " reading " +
                                       Arrays.toString(Segments.toBytes(segment)), e);
        }
    }

    private MemorySegment getPrefixSlice(final MemorySegment segment) {
        // Slice off the name.
        return segment.asSlice(0, segment.byteSize() - timeSerde.getSize());
    }

    @Override
    public void write(final Txn txn, final TemporalKey key, final Consumer<MemorySegment> consumer) {
        final Addition prefix = new Addition(1, writer -> writer.writeByte(VariableValType.DIRECT.getPrimitiveValue()));
        final Addition suffix = new Addition(timeSerde.getSize(), writer -> timeSerde.write(writer, key.getTime()));

        ValSerdeUtil.write(key.getPrefix().getVal(), value -> {
            if (value.byteSize() > USE_HASH_LOOKUP_THRESHOLD) {
                // We are going to store as a lookup so take off the variable type prefix.
                hashLookupDb.put(txn, getValueSlice(value), id -> {
                    consumer.accept(checkSegment(prefixedId(VariableValType.HASH_LOOKUP, id, key)));
                    return null;
                });
            } else if (value.byteSize() > uidLookupThreshold) {
                // We are going to store as a lookup so take off the variable type prefix.
                uidLookupDb.put(txn, getValueSlice(value), id -> {
                    consumer.accept(checkSegment(prefixedId(VariableValType.UID_LOOKUP, id, key)));
                    return null;
                });
            } else {
                // We have already added the direct variable prefix so just use the segment.
                consumer.accept(checkSegment(value));
            }
            return null;
        }, prefix, suffix);
    }

    // The variable type, then the lookup id, then the time.
    private MemorySegment prefixedId(final VariableValType valType,
                                     final MemorySegment id,
                                     final TemporalKey key) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR,
                1 + id.byteSize() + timeSerde.getSize());
        writer.writeByte(valType.getPrimitiveValue());
        writer.writeBytes(id);
        timeSerde.write(writer, key.getTime());
        return writer.toSegment();
    }

    private MemorySegment checkSegment(final MemorySegment segment) {
        // TODO : We can remove this code when we have diagnosed the issue.
        if (segment.byteSize() > 0) {
            if (segment.get(ValueLayout.JAVA_BYTE, 0) == VariableValType.UID_LOOKUP.getPrimitiveValue()) {
                if (segment.byteSize() - 1 - timeSerde.getSize() > 8) {
                    try {
                        throw new IllegalStateException("Unexpected lookup value for '" +
                                                        doc.asDocRef() +
                                                        "' : " +
                                                        Arrays.toString(Segments.toBytes(segment)));
                    } catch (final RuntimeException e) {
                        LOGGER.error(e::getMessage, e);
                        throw e;
                    }
                }
            }
        }
        return segment;
    }

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final TemporalKey key,
                             final Function<Optional<MemorySegment>, R> function) {
        final Addition prefix = new Addition(1, writer -> writer.writeByte(VariableValType.DIRECT.getPrimitiveValue()));
        final Addition suffix = new Addition(timeSerde.getSize(), writer -> timeSerde.write(writer, key.getTime()));

        return ValSerdeUtil.write(key.getPrefix().getVal(), value -> {
            if (value.byteSize() > USE_HASH_LOOKUP_THRESHOLD) {
                // We are going to store as a lookup so take off the variable type prefix.
                return hashLookupDb.get(txn, getValueSlice(value), optionalId ->
                        optionalId
                                .map(id -> function.apply(Optional.of(
                                        prefixedId(VariableValType.HASH_LOOKUP, id, key))))
                                .orElse(null));
            } else if (value.byteSize() > uidLookupThreshold) {
                // We are going to store as a lookup so take off the variable type prefix.
                return uidLookupDb.get(txn, getValueSlice(value), optionalId ->
                        optionalId
                                .map(id -> function.apply(Optional.of(
                                        prefixedId(VariableValType.UID_LOOKUP, id, key))))
                                .orElse(null));
            } else {
                // We have already added the direct variable prefix so just use the segment.
                return function.apply(Optional.of(value));
            }
        }, prefix, suffix);
    }

    private MemorySegment getValueSlice(final MemorySegment segment) {
        return segment.asSlice(1, segment.byteSize() - 1 - timeSerde.getSize());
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
                this::getPrefixSlice);
    }
}
