/*
 * Copyright 2023 Crown Copyright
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

package stroom.query.common.v2;

import stroom.lmdb.segment.Segments;
import stroom.query.api.TimeFilter;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ref.StoredValues;

import org.lmdbjava.KeyRange;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.List;
import java.util.function.Consumer;

public class LmdbRowKeyFactoryFactory {

    /// The key of the store's state, which sorts after every row key.
    public static final MemorySegment DB_STATE_KEY = MemorySegment.ofArray(new byte[]{(byte) -1}).asReadOnly();

    // Row keys are written big-endian, so they sort as LMDB compares bytes, but unique ids have always
    // been read back from them as Kryo reads a long, little-endian. The id only identifies the row, so
    // the same reading is kept.
    private static final ValueLayout.OfLong UNIQUE_ID_READ_LAYOUT =
            ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    private LmdbRowKeyFactoryFactory() {
        // Non instantiable.
    }

    public static LmdbRowKeyFactory create(final UniqueIdProvider uniqueIdProvider,
                                           final KeyFactoryConfig keyFactoryConfig,
                                           final CompiledDepths compiledDepths,
                                           final StoredValueKeyFactory storedValueKeyFactory) {
        final boolean flat = compiledDepths.getMaxDepth() == 0 &&
                             compiledDepths.getMaxGroupDepth() <= compiledDepths.getMaxDepth();
        if (flat) {
            if (keyFactoryConfig.addTimeToKey()) {
                if (compiledDepths.hasGroup()) {
                    return new FlatTimeGroupedLmdbRowKeyFactory(
                            storedValueKeyFactory);
                } else {
                    return new FlatTimeUngroupedLmdbRowKeyFactory(
                            uniqueIdProvider, storedValueKeyFactory);
                }
            } else {
                if (compiledDepths.hasGroup()) {
                    return new FlatGroupedLmdbRowKeyFactory(
                            storedValueKeyFactory);
                } else {
                    return new FlatUngroupedLmdbRowKeyFactory(
                            uniqueIdProvider);
                }
            }
        } else {
            if (keyFactoryConfig.addTimeToKey()) {
                return new NestedTimeGroupedLmdbRowKeyFactory(
                        uniqueIdProvider, compiledDepths, storedValueKeyFactory);

            } else {
                return new NestedGroupedLmdbRowKeyFactory(
                        uniqueIdProvider, compiledDepths, storedValueKeyFactory);
            }
        }
    }

    public static KeyRange all() {
        return KeyRange.all();
    }

    private static MemorySegment allocate(final long byteSize) {
        return Segments.HEAP_ALLOCATOR.allocate(byteSize);
    }

    private static MemorySegment longKey(final long value) {
        final MemorySegment key = allocate(Long.BYTES);
        key.set(Segments.BE_LONG, 0, value);
        return key;
    }

    private static MemorySegment twoLongKey(final long first, final long second) {
        final MemorySegment key = allocate(Long.BYTES + Long.BYTES);
        key.set(Segments.BE_LONG, 0, first);
        key.set(Segments.BE_LONG, Long.BYTES, second);
        return key;
    }

    // Keys from the first to just before the time after the last time of the filter.
    private static KeyRange timeRange(final TimeFilter timeFilter) {
        return KeyRange.builder()
                .startInclusive(longKey(timeFilter.getFrom()))
                .stopExclusive(longKey(timeFilter.getTo() + 1))
                .build();
    }

    // A one byte prefix that every key of a depth starts with.
    private static KeyRange depthPrefixRange(final int depth) {
        return KeyRange.prefix(MemorySegment.ofArray(new byte[]{(byte) depth}).asReadOnly());
    }

    private static long readUniqueId(final MemorySegment key, final long offset) {
        return key.get(UNIQUE_ID_READ_LAYOUT, offset);
    }

    private static void putLongs(final MemorySegment segment, final long offset, final long[] values) {
        for (int i = 0; i < values.length; i++) {
            segment.set(Segments.BE_LONG, offset + ((long) i * Long.BYTES), values[i]);
        }
    }

    /**
     * Creates a flat group key. <GROUP_HASH>
     */
    static class FlatGroupedLmdbRowKeyFactory implements LmdbRowKeyFactory {

        private final StoredValueKeyFactory storedValueKeyFactory;

        public FlatGroupedLmdbRowKeyFactory(final StoredValueKeyFactory storedValueKeyFactory) {
            this.storedValueKeyFactory = storedValueKeyFactory;
        }

        @Override
        public MemorySegment create(final int depth,
                                    final MemorySegment parentRowKey,
                                    final StoredValues storedValues) {
            final long groupHash = storedValueKeyFactory.getGroupHash(depth, storedValues);
            return longKey(groupHash);
        }

        @Override
        public LmdbKV makeUnique(final LmdbKV lmdbKV) {
            return lmdbKV;
        }

        @Override
        public boolean isGroup(final int depth) {
            return true;
        }

        @Override
        public int getDepth(final LmdbKV lmdbKV) {
            return 0;
        }

        @Override
        public void createChildKeyRange(final Key parentKey, final Consumer<KeyRange> consumer) {
            consumer.accept(all());
        }

        @Override
        public void createChildKeyRange(final Key parentKey,
                                        final TimeFilter timeFilter,
                                        final Consumer<KeyRange> consumer) {
            if (timeFilter != null) {
                throw new RuntimeException("Time filtering is not supported by this key factory");
            }
            consumer.accept(all());
        }

        @Override
        public Key createKey(final Key parentKey,
                             final StoredValues storedValues,
                             final MemorySegment rowKey) {
            final int parentDepth = parentKey.getDepth();
            if (parentDepth >= 0) {
                throw new RuntimeException("Unexpected parent key");
            }

            final Val[] groupValues = storedValueKeyFactory.getGroupValues(parentDepth + 1, storedValues);
            return parentKey.resolve(0, groupValues);
        }
    }

    /**
     * Creates a flat unique key. <UNIQUE_ID>
     */
    static class FlatUngroupedLmdbRowKeyFactory implements LmdbRowKeyFactory {

        private final UniqueIdProvider uniqueIdProvider;

        public FlatUngroupedLmdbRowKeyFactory(final UniqueIdProvider uniqueIdProvider) {
            this.uniqueIdProvider = uniqueIdProvider;
        }

        @Override
        public MemorySegment create(final int depth,
                                    final MemorySegment parentRowKey,
                                    final StoredValues storedValues) {
            return longKey(uniqueIdProvider.getUniqueId());
        }

        @Override
        public LmdbKV makeUnique(final LmdbKV lmdbKV) {
            lmdbKV.key().set(Segments.BE_LONG, 0, uniqueIdProvider.getUniqueId());
            return lmdbKV;
        }

        @Override
        public boolean isGroup(final int depth) {
            return false;
        }

        @Override
        public int getDepth(final LmdbKV lmdbKV) {
            return 0;
        }

        @Override
        public void createChildKeyRange(final Key parentKey, final Consumer<KeyRange> consumer) {
            consumer.accept(all());
        }

        @Override
        public void createChildKeyRange(final Key parentKey,
                                        final TimeFilter timeFilter,
                                        final Consumer<KeyRange> consumer) {
            if (timeFilter != null) {
                throw new RuntimeException("Time filtering is not supported by this key factory");
            }
            consumer.accept(all());
        }

        @Override
        public Key createKey(final Key parentKey,
                             final StoredValues storedValues,
                             final MemorySegment rowKey) {
            if (parentKey.getDepth() > 0) {
                throw new RuntimeException("Unexpected parent key");
            }
            final long uniqueId = readUniqueId(rowKey, 0);
            return new Key(0, List.of(new UngroupedKeyPart(uniqueId)));
        }
    }

    /**
     * Creates a flat time based group key. <TIME_MS><GROUP_HASH>
     */
    static class FlatTimeGroupedLmdbRowKeyFactory implements LmdbRowKeyFactory {

        private final StoredValueKeyFactory storedValueKeyFactory;

        public FlatTimeGroupedLmdbRowKeyFactory(final StoredValueKeyFactory storedValueKeyFactory) {
            this.storedValueKeyFactory = storedValueKeyFactory;
        }

        @Override
        public MemorySegment create(final int depth,
                                    final MemorySegment parentRowKey,
                                    final StoredValues storedValues) {
            final long timeMs = storedValueKeyFactory.getTimeMs(storedValues);
            final long groupHash = storedValueKeyFactory.getGroupHash(depth, storedValues);

            return twoLongKey(timeMs, groupHash);
        }

        @Override
        public LmdbKV makeUnique(final LmdbKV lmdbKV) {
            return lmdbKV;
        }

        @Override
        public boolean isGroup(final int depth) {
            return true;
        }

        @Override
        public int getDepth(final LmdbKV lmdbKV) {
            return 0;
        }

        @Override
        public void createChildKeyRange(final Key parentKey, final Consumer<KeyRange> consumer) {
            consumer.accept(all());
        }

        @Override
        public void createChildKeyRange(final Key parentKey,
                                        final TimeFilter timeFilter,
                                        final Consumer<KeyRange> consumer) {
            if (timeFilter == null) {
                consumer.accept(all());
            } else {
                consumer.accept(timeRange(timeFilter));
            }
        }

        @Override
        public Key createKey(final Key parentKey,
                             final StoredValues storedValues,
                             final MemorySegment rowKey) {
            final int parentDepth = parentKey.getDepth();
            if (parentDepth >= 0) {
                throw new RuntimeException("Unexpected parent key");
            }
            final long timeMs = storedValueKeyFactory.getTimeMs(storedValues);
            final Val[] groupValues = storedValueKeyFactory.getGroupValues(parentDepth + 1, storedValues);
            return parentKey.resolve(timeMs, groupValues);
        }
    }

    /**
     * Creates flat time based unique key. <TIME_MS><UNIQUE_ID>
     */
    static class FlatTimeUngroupedLmdbRowKeyFactory implements LmdbRowKeyFactory {

        private final UniqueIdProvider uniqueIdProvider;
        private final StoredValueKeyFactory storedValueKeyFactory;

        public FlatTimeUngroupedLmdbRowKeyFactory(final UniqueIdProvider uniqueIdProvider,
                                                  final StoredValueKeyFactory storedValueKeyFactory) {
            this.uniqueIdProvider = uniqueIdProvider;
            this.storedValueKeyFactory = storedValueKeyFactory;
        }

        @Override
        public MemorySegment create(final int depth,
                                    final MemorySegment parentRowKey,
                                    final StoredValues storedValues) {
            final long timeMs = storedValueKeyFactory.getTimeMs(storedValues);
            return twoLongKey(timeMs, uniqueIdProvider.getUniqueId());
        }

        @Override
        public LmdbKV makeUnique(final LmdbKV lmdbKV) {
            lmdbKV.key().set(Segments.BE_LONG, Long.BYTES, uniqueIdProvider.getUniqueId());
            return lmdbKV;
        }

        @Override
        public boolean isGroup(final int depth) {
            return false;
        }

        @Override
        public int getDepth(final LmdbKV lmdbKV) {
            return 0;
        }

        @Override
        public void createChildKeyRange(final Key parentKey, final Consumer<KeyRange> consumer) {
            consumer.accept(all());
        }

        @Override
        public void createChildKeyRange(final Key parentKey,
                                        final TimeFilter timeFilter,
                                        final Consumer<KeyRange> consumer) {
            if (timeFilter == null) {
                consumer.accept(all());
            } else {
                consumer.accept(timeRange(timeFilter));
            }
        }

        @Override
        public Key createKey(final Key parentKey,
                             final StoredValues storedValues,
                             final MemorySegment rowKey) {
            if (parentKey.getDepth() > 0) {
                throw new RuntimeException("Unexpected parent key");
            }
            final long timeMs = storedValueKeyFactory.getTimeMs(storedValues);
            final long uniqueId = readUniqueId(rowKey, 0);
            return new Key(timeMs, List.of(new UngroupedKeyPart(uniqueId)));
        }
    }

    /**
     * Creates a nested group key. <DEPTH><PARENT_GROUP_HASH><GROUP_HASH>
     */
    static class NestedGroupedLmdbRowKeyFactory implements LmdbRowKeyFactory {

        // Every key at depth zero.
        private static final KeyRange ZERO_DEPTH_KEY_RANGE = depthPrefixRange(0);

        private final UniqueIdProvider uniqueIdProvider;
        private final CompiledDepths compiledDepths;
        private final StoredValueKeyFactory storedValueKeyFactory;

        public NestedGroupedLmdbRowKeyFactory(final UniqueIdProvider uniqueIdProvider,
                                              final CompiledDepths compiledDepths,
                                              final StoredValueKeyFactory storedValueKeyFactory) {
            this.uniqueIdProvider = uniqueIdProvider;
            this.compiledDepths = compiledDepths;
            this.storedValueKeyFactory = storedValueKeyFactory;
        }

        @Override
        public MemorySegment create(final int depth,
                                    final MemorySegment parentRowKey,
                                    final StoredValues storedValues) {
            final long groupHash = storedValueKeyFactory.getGroupHash(depth, storedValues);

            final MemorySegment key;

            // If this is a grouping key then we need to add the depth first.
            if (depth == 0) {
                // Create a top level group key. <DEPTH><GROUP_HASH>
                key = allocate(Byte.BYTES + Long.BYTES);
                key.set(ValueLayout.JAVA_BYTE, 0, (byte) depth);
                key.set(Segments.BE_LONG, Byte.BYTES, groupHash);
            } else {
                // Create a child key. <DEPTH><PARENT_GROUP_HASHES...><UNIQUE_ID or GROUP_HASH>
                final long parentLength = parentRowKey.byteSize();
                key = allocate(parentLength + Long.BYTES);
                key.set(ValueLayout.JAVA_BYTE, 0, (byte) depth);
                // Add parent group hashes.
                MemorySegment.copy(parentRowKey, Byte.BYTES, key, Byte.BYTES, parentLength - Byte.BYTES);
                // A detail level, non-grouped, row is made unique.
                key.set(Segments.BE_LONG, parentLength, isDetailLevel(depth)
                        ? uniqueIdProvider.getUniqueId()
                        : groupHash);
            }

            return key;
        }

        @Override
        public LmdbKV makeUnique(final LmdbKV lmdbKV) {
            if (isDetailLevel(getDepth(lmdbKV))) {
                // Create a child unique key. <DEPTH><PARENT_GROUP_HASHES...><UNIQUE_ID>
                lmdbKV.key().set(Segments.BE_LONG,
                        lmdbKV.key().byteSize() - Long.BYTES,
                        uniqueIdProvider.getUniqueId());
            }
            return lmdbKV;
        }

        @Override
        public boolean isGroup(final int depth) {
            return !isDetailLevel(depth);
        }

        @Override
        public int getDepth(final LmdbKV lmdbKV) {
            return Byte.toUnsignedInt(lmdbKV.key().get(ValueLayout.JAVA_BYTE, 0));
        }

        @Override
        public void createChildKeyRange(final Key parentKey, final Consumer<KeyRange> consumer) {
            KeyRange keyRange = ZERO_DEPTH_KEY_RANGE;

            // If this is a grouping key then we need to add the depth first.
            final int depth = parentKey.getDepth();
            final byte childDepth = (byte) parentKey.getChildDepth();
            if (isDetailLevel(depth)) {
                // This is a detail level - non-grouped row.
                // Not valid for a parent key stem.
                throw new RuntimeException("Invalid parent as detail key");

            } else if (depth >= 0) {
                // Calculate all group hashes.
                final long[] groupHashes = new long[parentKey.getKeyParts().size()];
                int i = 0;
                for (final KeyPart keyPart : parentKey.getKeyParts()) {
                    final GroupKeyPart groupKeyPart = (GroupKeyPart) keyPart;
                    final long groupHash = storedValueKeyFactory.hash(groupKeyPart.getGroupValues());
                    groupHashes[i++] = groupHash;
                }

                // Create a child group key. <DEPTH><GROUP_HASHES...>
                final MemorySegment prefix = allocate(Byte.BYTES + ((long) groupHashes.length * Long.BYTES));
                prefix.set(ValueLayout.JAVA_BYTE, 0, childDepth);
                putLongs(prefix, Byte.BYTES, groupHashes);
                // Every child key starts with the depth and the parent's group hashes.
                keyRange = KeyRange.prefix(prefix);
            }

            consumer.accept(keyRange);
        }

        @Override
        public void createChildKeyRange(final Key parentKey,
                                        final TimeFilter timeFilter,
                                        final Consumer<KeyRange> consumer) {
            if (timeFilter != null) {
                throw new RuntimeException("Time filtering is not supported by this key factory");
            }
            createChildKeyRange(parentKey, consumer);
        }

        private boolean isDetailLevel(final int depth) {
            return depth == compiledDepths.getMaxDepth() &&
                   compiledDepths.getMaxGroupDepth() < compiledDepths.getMaxDepth();
        }

        @Override
        public Key createKey(final Key parentKey,
                             final StoredValues storedValues,
                             final MemorySegment rowKey) {
            final int depth = parentKey.getDepth() + 1;
            final boolean grouped = depth <= compiledDepths.getMaxGroupDepth();
            if (grouped) {
                final Val[] groupValues = storedValueKeyFactory.getGroupValues(parentKey.getDepth() + 1, storedValues);
                return parentKey.resolve(0, groupValues);

            } else {
                final long uniqueId = readUniqueId(rowKey, rowKey.byteSize() - Long.BYTES);
                return parentKey.resolve(0, uniqueId);
            }
        }
    }

    /**
     * Creates a nested time based group key. <DEPTH><TIME_MS><PARENT_GROUP_HASH><GROUP_HASH>
     */
    static class NestedTimeGroupedLmdbRowKeyFactory implements LmdbRowKeyFactory {

        // Every key at depth zero.
        private static final KeyRange ZERO_DEPTH_KEY_RANGE = depthPrefixRange(0);

        private final UniqueIdProvider uniqueIdProvider;
        private final CompiledDepths compiledDepths;
        private final StoredValueKeyFactory storedValueKeyFactory;

        public NestedTimeGroupedLmdbRowKeyFactory(final UniqueIdProvider uniqueIdProvider,
                                                  final CompiledDepths compiledDepths,
                                                  final StoredValueKeyFactory storedValueKeyFactory) {
            this.uniqueIdProvider = uniqueIdProvider;
            this.compiledDepths = compiledDepths;
            this.storedValueKeyFactory = storedValueKeyFactory;
        }

        @Override
        public MemorySegment create(final int depth,
                                    final MemorySegment parentRowKey,
                                    final StoredValues storedValues) {
            final long timeMs = storedValueKeyFactory.getTimeMs(storedValues);
            final long groupHash = storedValueKeyFactory.getGroupHash(depth, storedValues);

            final MemorySegment key;

            // If this is a grouping key then we need to add the depth first.
            if (depth == 0) {
                // Create a time based top level group key. <DEPTH><TIME_MS><GROUP_HASH>
                key = allocate(Byte.BYTES + Long.BYTES + Long.BYTES);
                key.set(ValueLayout.JAVA_BYTE, 0, (byte) depth);
                key.set(Segments.BE_LONG, Byte.BYTES, timeMs);
                key.set(Segments.BE_LONG, Byte.BYTES + Long.BYTES, groupHash);
            } else {
                // Create a time based child key.
                // <DEPTH><TIME_MS><PARENT_GROUP_HASHES...><UNIQUE_ID or GROUP_HASH>
                final long hashesStart = Byte.BYTES + Long.BYTES;
                final long parentLength = parentRowKey.byteSize();
                key = allocate(parentLength + Long.BYTES);
                key.set(ValueLayout.JAVA_BYTE, 0, (byte) depth);
                key.set(Segments.BE_LONG, Byte.BYTES, timeMs);
                // Add parent group hashes.
                MemorySegment.copy(parentRowKey, hashesStart, key, hashesStart, parentLength - hashesStart);
                // A detail level, non-grouped, row is made unique.
                key.set(Segments.BE_LONG, parentLength, isDetailLevel(depth)
                        ? uniqueIdProvider.getUniqueId()
                        : groupHash);
            }

            return key;
        }

        @Override
        public LmdbKV makeUnique(final LmdbKV lmdbKV) {
            // If this isn't a group key then make it unique.
            if (isDetailLevel(getDepth(lmdbKV))) {
                lmdbKV.key().set(Segments.BE_LONG,
                        lmdbKV.key().byteSize() - Long.BYTES,
                        uniqueIdProvider.getUniqueId());
            }
            return lmdbKV;
        }

        @Override
        public boolean isGroup(final int depth) {
            return !isDetailLevel(depth);
        }

        @Override
        public int getDepth(final LmdbKV lmdbKV) {
            return Byte.toUnsignedInt(lmdbKV.key().get(ValueLayout.JAVA_BYTE, 0));
        }

        @Override
        public void createChildKeyRange(final Key parentKey, final Consumer<KeyRange> consumer) {
            // Create a first level child group key. <DEPTH = 0>
            KeyRange keyRange = ZERO_DEPTH_KEY_RANGE;

            // If this is a grouping key then we need to add the depth first.
            final int depth = parentKey.getDepth();
            final byte childDepth = (byte) parentKey.getChildDepth();
            if (isDetailLevel(depth)) {
                // This is a detail level - non-grouped row.
                // Not valid for a parent key stem.
                throw new RuntimeException("Invalid parent as detail key");

            } else if (depth >= 0) {
                // Calculate all group hashes.
                final long[] groupHashes = new long[parentKey.getKeyParts().size()];
                int i = 0;
                for (final KeyPart keyPart : parentKey.getKeyParts()) {
                    final GroupKeyPart groupKeyPart = (GroupKeyPart) keyPart;
                    final long groupHash = storedValueKeyFactory.hash(groupKeyPart.getGroupValues());
                    groupHashes[i++] = groupHash;
                }

                // Create a time based child group key. <DEPTH><TIME_MS><GROUP_HASHES...>
                final MemorySegment prefix = allocate(
                        Byte.BYTES + Long.BYTES + ((long) groupHashes.length * Long.BYTES));
                prefix.set(ValueLayout.JAVA_BYTE, 0, childDepth);
                prefix.set(Segments.BE_LONG, Byte.BYTES, parentKey.getTimeMs());
                putLongs(prefix, Byte.BYTES + Long.BYTES, groupHashes);
                // Every child key starts with the depth, the time and the parent's group hashes.
                keyRange = KeyRange.prefix(prefix);
            }

            consumer.accept(keyRange);
        }

        @Override
        public void createChildKeyRange(final Key parentKey,
                                        final TimeFilter timeFilter,
                                        final Consumer<KeyRange> consumer) {
            if (timeFilter == null) {
                createChildKeyRange(parentKey, consumer);

            } else {
                final KeyRange keyRange;

                // If this is a grouping key then we need to add the depth first.
                final int depth = parentKey.getDepth();
                final byte childDepth = (byte) parentKey.getChildDepth();
                if (isDetailLevel(depth)) {
                    // This is a detail level - non-grouped row.
                    // Not valid for a parent key stem.
                    throw new RuntimeException("Invalid parent as detail key");

                } else if (depth == -1) {
                    final MemorySegment start = allocate(Byte.BYTES + Long.BYTES);
                    start.set(ValueLayout.JAVA_BYTE, 0, childDepth);
                    start.set(Segments.BE_LONG, Byte.BYTES, timeFilter.getFrom());
                    final MemorySegment stop = allocate(start.byteSize());
                    stop.set(ValueLayout.JAVA_BYTE, 0, childDepth);
                    stop.set(Segments.BE_LONG, Byte.BYTES, timeFilter.getTo() + 1);
                    keyRange = KeyRange.builder().startInclusive(start).stopExclusive(stop).build();
                } else {
                    // Calculate all group hashes.
                    final long[] groupHashes = new long[parentKey.getKeyParts().size()];
                    int i = 0;
                    for (final KeyPart keyPart : parentKey.getKeyParts()) {
                        final GroupKeyPart groupKeyPart = (GroupKeyPart) keyPart;
                        final long groupHash = storedValueKeyFactory.hash(groupKeyPart.getGroupValues());
                        groupHashes[i++] = groupHash;
                    }

                    // Create a time based child group key. <DEPTH><TIME_MS><GROUP_HASHES...>
                    final MemorySegment start = allocate(
                            Byte.BYTES + Long.BYTES + ((long) groupHashes.length * Long.BYTES));
                    start.set(ValueLayout.JAVA_BYTE, 0, childDepth);
                    start.set(Segments.BE_LONG, Byte.BYTES, timeFilter.getFrom());
                    putLongs(start, Byte.BYTES + Long.BYTES, groupHashes);
                    final MemorySegment stop = allocate(start.byteSize());
                    stop.set(ValueLayout.JAVA_BYTE, 0, childDepth);
                    stop.set(Segments.BE_LONG, Byte.BYTES, timeFilter.getTo());
                    if (groupHashes.length > 0) {
                        putLongs(stop, Byte.BYTES + Long.BYTES, groupHashes);
                        // Make the final long one greater than the value we are looking to match.
                        final long lastOffset = stop.byteSize() - Long.BYTES;
                        stop.set(Segments.BE_LONG, lastOffset, groupHashes[groupHashes.length - 1] + 1);
                    }
                    keyRange = KeyRange.builder().startInclusive(start).stopExclusive(stop).build();
                }

                consumer.accept(keyRange);
            }
        }

        private boolean isDetailLevel(final int depth) {
            return depth == compiledDepths.getMaxDepth() &&
                   compiledDepths.getMaxGroupDepth() < compiledDepths.getMaxDepth();
        }

        @Override
        public Key createKey(final Key parentKey,
                             final StoredValues storedValues,
                             final MemorySegment rowKey) {
            final int depth = parentKey.getDepth() + 1;
            final boolean grouped = depth <= compiledDepths.getMaxGroupDepth();
            final long timeMs = storedValueKeyFactory.getTimeMs(storedValues);
            if (grouped) {
                final Val[] groupValues = storedValueKeyFactory.getGroupValues(parentKey.getDepth() + 1, storedValues);
                return parentKey.resolve(0, groupValues);

            } else {
                final long uniqueId = readUniqueId(rowKey, rowKey.byteSize() - Long.BYTES);
                return parentKey.resolve(timeMs, uniqueId);
            }
        }
    }
}
