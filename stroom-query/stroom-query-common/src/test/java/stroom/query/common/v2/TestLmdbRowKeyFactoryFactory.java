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

import stroom.query.api.Column;
import stroom.query.api.TimeFilter;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ref.StoredValues;
import stroom.util.io.ByteSize;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.Dbi;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.Env;
import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class TestLmdbRowKeyFactoryFactory {

    private static final HexFormat HEX = HexFormat.of();

//    @Test
//    void testFlatGroupedLmdbRowKeyFactory() {
//        final FlatGroupedLmdbRowKeyFactory keyFactory =
//                new FlatGroupedLmdbRowKeyFactory(getByteBufferFactory(), getStoredValueKeyFactory());
//        testUnique(keyFactory);
//        testNonTimeGroupedChildKeyRange(keyFactory);
//    }
//
//    @Test
//    void testFlatUngroupedLmdbRowKeyFactory() {
//        final FlatUngroupedLmdbRowKeyFactory keyFactory =
//                new FlatUngroupedLmdbRowKeyFactory(getByteBufferFactory(), getUniqueIdProvider());
//        testUnique(keyFactory);
//        testNonTimeGroupedChildKeyRange(keyFactory);
//    }

//    @Test
//    void testFlatTimeGroupedLmdbRowKeyFactory() {
//        final FlatTimeGroupedLmdbRowKeyFactory keyFactory =
//                new FlatTimeGroupedLmdbRowKeyFactory(getByteBufferFactory(), getStoredValueKeyFactory());
//        testUnique(keyFactory);
//        testTimeGroupedChildKeyRange(keyFactory);
//    }
//
//    @Test
//    void testFlatTimeUngroupedLmdbRowKeyFactory() {
//        final FlatTimeUngroupedLmdbRowKeyFactory keyFactory =
//                new FlatTimeUngroupedLmdbRowKeyFactory(
//                        getByteBufferFactory(), getUniqueIdProvider(), getStoredValueKeyFactory());
//        testUnique(keyFactory);
//        testTimeGroupedChildKeyRange(keyFactory);
//    }

//    @Test
//    void testNestedGroupedLmdbRowKeyFactory() {
//        final LmdbRowKeyFactory keyFactory = new LmdbRowKeyFactoryFactory.NestedGroupedLmdbRowKeyFactory(
//                getByteBufferFactory(),
//                getUniqueIdProvider(),
//                getCompiledDepths(),
//                getStoredValueKeyFactory());
//        testUnique(keyFactory);
//        testNonTimeGroupedChildKeyRange(keyFactory);
//
//        final StoredValues storedValues = new StoredValues(new Object[]{ValLong.create(100L), ValLong.create(100L)});
//        final ByteBuffer parentKey = keyFactory.create(0, null, storedValues);
//        final ByteBuffer key = keyFactory.create(1, parentKey, storedValues);
//        final LmdbKV lmdbKV = new LmdbKV(null, key, ByteBuffer.allocateDirect(0));
//        System.out.println(ByteBufferUtils.byteBufferToString(lmdbKV.key()));
//        keyFactory.makeUnique(lmdbKV);
//        System.out.println(ByteBufferUtils.byteBufferToString(lmdbKV.key()));
//    }
//
//    @Test
//    void testNestedTimeGroupedLmdbRowKeyFactory() {
//        final LmdbRowKeyFactory keyFactory = new NestedTimeGroupedLmdbRowKeyFactory(
//                getByteBufferFactory(),
//                getUniqueIdProvider(),
//                getCompiledDepths(),
//                getStoredValueKeyFactory());
//        testUnique(keyFactory);
//        testTimeGroupedChildKeyRange(keyFactory);
//
//        final StoredValues storedValues = new StoredValues(new Object[]{ValLong.create(100L), ValLong.create(100L)});
//        final ByteBuffer parentKey = keyFactory.create(0, null, storedValues);
//        final ByteBuffer key = keyFactory.create(1, parentKey, storedValues);
//        final LmdbKV lmdbKV = new LmdbKV(null, key, ByteBuffer.allocateDirect(0));
//        System.out.println(ByteBufferUtils.byteBufferToString(lmdbKV.key()));
//        keyFactory.makeUnique(lmdbKV);
//        System.out.println(ByteBufferUtils.byteBufferToString(lmdbKV.key()));
//    }
//
//
//    private void testUnique(final LmdbRowKeyFactory keyFactory) {
//        final StoredValues storedValues = new StoredValues(new Object[]{ValLong.create(100L), ValLong.create(100L)});
//        final ByteBuffer key = keyFactory.create(0, null, storedValues);
//        final LmdbKV lmdbKV = new LmdbKV(null, key, ByteBuffer.allocateDirect(0));
//        System.out.println(ByteBufferUtils.byteBufferToString(lmdbKV.key()));
//        keyFactory.makeUnique(lmdbKV);
//        System.out.println(ByteBufferUtils.byteBufferToString(lmdbKV.key()));
//    }

    /// The child range of a group is every key that starts with the group's depth and hashes. It
    /// was built as up to the last hash plus one, which wrapped round for a hash of -1 and gave a
    /// backwards range.
    @ParameterizedTest
    @ValueSource(longs = {5L, -1L, Long.MAX_VALUE, Long.MIN_VALUE})
    void testNestedGroupedChildKeyRange(final long groupHash, @TempDir final Path tempDir) {
        final LmdbRowKeyFactory keyFactory = new LmdbRowKeyFactoryFactory.NestedGroupedLmdbRowKeyFactory(
                getUniqueIdProvider(),
                getCompiledDepths(),
                getStoredValueKeyFactory(groupHash));
        final Key parent = new Key(0, List.of(new GroupKeyPart(Val.of("one"))));
        // Children are one deeper than the parent.
        final byte childDepth = (byte) 1;
        final List<String> children = List.of(
                childKey(childDepth, groupHash),
                childKey(childDepth, groupHash, 0L),
                childKey(childDepth, groupHash, -1L));
        final List<String> others = List.of(
                childKey((byte) 0, groupHash, 7L),
                childKey((byte) 2, groupHash, 7L),
                childKey(childDepth, groupHash - 1, 7L),
                childKey(childDepth, groupHash + 1, 7L));

        try (final Env env = Env.builder()
                .mapSize(ByteSize.ofMebibytes(1).getBytes())
                .open(tempDir)) {
            final Dbi dbi = env.dbiBuilder()
                    .name("test")
                    .defaultComparator()
                    .flags(DbiFlags.MDB_CREATE)
                    .open();
            try (final Txn txn = env.txnWrite()) {
                for (final String key : concat(children, others)) {
                    dbi.put(txn, MemorySegment.ofArray(HEX.parseHex(key)), MemorySegment.ofArray(new byte[0]));
                }
                txn.commit();
            }

            final List<String> found = new ArrayList<>();
            keyFactory.createChildKeyRange(parent, keyRange -> {
                try (final Txn txn = env.txnRead();
                        final CursorIterable iterable = dbi.iterate(txn, keyRange)) {
                    for (final KeyVal keyVal : iterable) {
                        found.add(HEX.formatHex(keyVal.key().toArray(ValueLayout.JAVA_BYTE)));
                    }
                }
            });
            assertThat(found).containsExactlyInAnyOrderElementsOf(children);
        }
    }

    /// Row keys are heap segments holding the same bytes as the pooled buffers they replace: the depth,
    /// then big-endian longs. A detail row's unique id is read back as Kryo reads a long, little-endian.
    @Test
    void testNestedGroupedKeyLayout() {
        final LmdbRowKeyFactory keyFactory = new LmdbRowKeyFactoryFactory.NestedGroupedLmdbRowKeyFactory(
                getUniqueIdProvider(),
                getCompiledDepths(),
                getStoredValueKeyFactory(0));

        final MemorySegment parent = keyFactory.create(0, null, null);
        assertThat(parent.isNative()).isFalse();
        assertThat(HEX.formatHex(parent.toArray(ValueLayout.JAVA_BYTE))).isEqualTo(childKey((byte) 0, 0L));

        final MemorySegment child = keyFactory.create(1, parent, null);
        assertThat(HEX.formatHex(child.toArray(ValueLayout.JAVA_BYTE))).isEqualTo(childKey((byte) 1, 0L, 0L));

        final MemorySegment detailKey = MemorySegment.ofArray(HEX.parseHex(childKey((byte) 1, 0L, 0x0102L)));
        final Key key = new LmdbRowKeyFactoryFactory.NestedGroupedLmdbRowKeyFactory(
                getUniqueIdProvider(),
                getDetailCompiledDepths(),
                getStoredValueKeyFactory(0))
                .createKey(new Key(0, List.of(new GroupKeyPart(Val.of("one")))), null, detailKey);
        assertThat(key.getKeyParts().getLast()).isEqualTo(new UngroupedKeyPart(0x0201_0000_0000_0000L));
    }

    @Test
    void testFlatUngroupedMakeUnique() {
        final LmdbRowKeyFactory keyFactory = new LmdbRowKeyFactoryFactory.FlatUngroupedLmdbRowKeyFactory(
                getUniqueIdProvider());
        final MemorySegment rowKey = keyFactory.create(0, null, null);
        assertThat(HEX.formatHex(rowKey.toArray(ValueLayout.JAVA_BYTE))).isEqualTo("0000000000000001");

        // A row from another node is given a new id in place.
        final LmdbKV lmdbKV = keyFactory.makeUnique(new LmdbKV(null, rowKey, MemorySegment.ofArray(new byte[0])));
        assertThat(HEX.formatHex(lmdbKV.key().toArray(ValueLayout.JAVA_BYTE))).isEqualTo("0000000000000002");
    }

    private static String childKey(final byte depth, final long... longs) {
        final ByteBuffer buffer = ByteBuffer.allocate(Byte.BYTES + longs.length * Long.BYTES);
        buffer.put(depth);
        for (final long value : longs) {
            buffer.putLong(value);
        }
        return HEX.formatHex(buffer.array());
    }

    private static List<String> concat(final List<String> first, final List<String> second) {
        final List<String> all = new ArrayList<>(first);
        all.addAll(second);
        return all;
    }

    private void testNonTimeGroupedChildKeyRange(final LmdbRowKeyFactory keyFactory) {
        keyFactory.createChildKeyRange(Key.ROOT_KEY, keyRange -> {
        });
        assertThatThrownBy(() ->
                keyFactory.createChildKeyRange(Key.ROOT_KEY, new TimeFilter(0L, 10L), keyRange -> {
                }))
                .isInstanceOf(RuntimeException.class);

        final Key key = new Key(10, List.of(new GroupKeyPart(Val.of("one", "two"))));
        keyFactory.createChildKeyRange(key, keyRange -> {
        });
        assertThatThrownBy(() ->
                keyFactory.createChildKeyRange(key, new TimeFilter(0L, 10L), keyRange -> {
                }))
                .isInstanceOf(RuntimeException.class);
    }

    private void testTimeGroupedChildKeyRange(final LmdbRowKeyFactory keyFactory) {
        keyFactory.createChildKeyRange(Key.ROOT_KEY, keyRange -> {
        });
        keyFactory.createChildKeyRange(Key.ROOT_KEY, new TimeFilter(0L, 10L), keyRange -> {
        });

        final Key key = new Key(10, List.of(new GroupKeyPart(Val.of("one", "two"))));
        keyFactory.createChildKeyRange(key, keyRange -> {
        });
        keyFactory.createChildKeyRange(key, new TimeFilter(0L, 10L), keyRange -> {
        });
    }

    private UniqueIdProvider getUniqueIdProvider() {
        final AtomicLong uniqueId = new AtomicLong();
        return uniqueId::incrementAndGet;
    }

    private CompiledDepths getCompiledDepths() {
        return getCompiledDepths(false);
    }

    // With detail rows below the one grouped depth.
    private CompiledDepths getDetailCompiledDepths() {
        return getCompiledDepths(true);
    }

    private CompiledDepths getCompiledDepths(final boolean showDetail) {
        final Column column = Column
                .builder()
                .id("test")
                .name("test")
                .expression("${Number}")
                .group(0)
                .build();
        final List<Column> columns = List.of(column);
        final FieldIndex fieldIndex = new FieldIndex();
        final CompiledColumns compiledColumns = CompiledColumns.create(new ExpressionContext(),
                columns, fieldIndex, Collections.emptyMap());
        final CompiledColumn[] compiledColumnArray = compiledColumns.getCompiledColumns();
        return new CompiledDepths(compiledColumnArray, showDetail);
    }

    private StoredValueKeyFactory getStoredValueKeyFactory() {
        return getStoredValueKeyFactory(0);
    }

    private StoredValueKeyFactory getStoredValueKeyFactory(final long groupHash) {
        return new StoredValueKeyFactory() {
            @Override
            public Val[] getGroupValues(final int depth, final StoredValues storedValues) {
                return Val.EMPTY_VALUES;
            }

            @Override
            public long getGroupHash(final int depth, final StoredValues storedValues) {
                return 0;
            }

            @Override
            public long hash(final Val[] groupValues) {
                return groupHash;
            }

            @Override
            public long getTimeMs(final StoredValues storedValues) {
                return 0;
            }
        };
    }
}
