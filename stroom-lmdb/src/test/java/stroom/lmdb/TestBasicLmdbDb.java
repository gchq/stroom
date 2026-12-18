/*
 * Copyright 2018 Crown Copyright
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

package stroom.lmdb;

import stroom.lmdb.UnSortedDupKey.UnsortedDupKeyFactory;
import stroom.lmdb.segment.Scratch;
import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.lmdb.segment.UnSortedDupKeySegmentSerde;
import stroom.lmdb.serde.IntegerSerde;
import stroom.lmdb.serde.StringSerde;
import stroom.lmdb.serde.UnsignedBytes;
import stroom.lmdb.serde.UnsignedBytesInstances;
import stroom.lmdb.serde.UnsignedLong;
import stroom.lmdb.serde.UnsignedLongSerde;
import stroom.test.common.PerformanceTest;
import stroom.test.common.TemporaryPathCreator;
import stroom.test.common.TestUtil;
import stroom.test.common.TestUtil.TimedCase;
import stroom.util.exception.ThrowingConsumer;
import stroom.util.functions.TriConsumer;
import stroom.util.io.ByteSize;
import stroom.util.logging.AsciiTable;
import stroom.util.logging.AsciiTable.Column;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.ModelStringUtil;

import com.google.common.base.Strings;
import io.vavr.Tuple;
import io.vavr.Tuple2;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.DbiFlagSet;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.EnvFlagSet;
import org.lmdbjava.EnvFlags;
import org.lmdbjava.KeyRange;
import org.lmdbjava.PutFlagSet;
import org.lmdbjava.PutFlags;
import org.lmdbjava.Txn;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.AbstractMap.SimpleEntry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

class TestBasicLmdbDb extends AbstractLmdbDbTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestBasicLmdbDb.class);
    private static final int UNSIGNED_LONG_LEN = 4;
    private static final UnsignedBytes UNSIGNED_BYTES = UnsignedBytesInstances.ofLength(UNSIGNED_LONG_LEN);

    private final UnsignedLongSerde unsignedLongSerde = new UnsignedLongSerde(UNSIGNED_LONG_LEN, UNSIGNED_BYTES);

    private BasicLmdbDb<String, String> basicLmdbDb;
    private BasicLmdbDb<String, String> basicLmdbDb2;
    private BasicLmdbDb<Integer, String> basicLmdbDb3;
    private BasicLmdbDb<Integer, String> basicLmdbDb4;
    private BasicLmdbDb<String, UnsignedLong> basicLmdbDb5;

    @BeforeEach
    void setup() {
        basicLmdbDb = new BasicLmdbDb<>(
                lmdbEnv,
                new StringSerde(),
                new StringSerde(),
                "MyBasicLmdb");

        basicLmdbDb2 = new BasicLmdbDb<>(
                lmdbEnv,
                new StringSerde(),
                new StringSerde(),
                "MyBasicLmdb2");

        basicLmdbDb3 = new BasicLmdbDb<>(
                lmdbEnv,
                new IntegerSerde(),
                new StringSerde(),
                "MyBasicLmdb3");

        basicLmdbDb4 = new BasicLmdbDb<>(
                lmdbEnv,
                new NativeOrderIntegerSerde(), // MDB_INTEGERKEY needs native byte order
                new StringSerde(),
                "MyBasicLmdb4",
                DbiFlagSet.of(DbiFlags.MDB_CREATE, DbiFlags.MDB_INTEGERKEY));

        basicLmdbDb5 = new BasicLmdbDb<>(
                lmdbEnv,
                new StringSerde(),
                unsignedLongSerde,
                "MyBasicLmdb5");
    }

    @Test
    void testPutDuplicate_noOverwrite() {
        {
            final MemorySegment keyBuffer = basicLmdbDb.getKeySerde().write(Segments.HEAP_ALLOCATOR, "MyKey");
            final MemorySegment valueBuffer = basicLmdbDb.getValueSerde().write(Segments.HEAP_ALLOCATOR, "MyValue");

            lmdbEnv.doWithWriteTxn(writeTxn -> {
                PutOutcome putOutcome = basicLmdbDb.put(
                        writeTxn,
                        keyBuffer,
                        valueBuffer,
                        false);

                assertThat(putOutcome.isSuccess())
                        .isTrue();
                assertThat(putOutcome.isDuplicate())
                        .hasValue(false);

                putOutcome = basicLmdbDb.put(
                        writeTxn,
                        keyBuffer,
                        valueBuffer,
                        false);

                assertThat(putOutcome.isSuccess())
                        .isFalse();
                assertThat(putOutcome.isDuplicate())
                        .hasValue(true);
            });
            assertThat(basicLmdbDb.getEntryCount())
                    .isEqualTo(1);
        }
    }

    @Test
    void testPutDuplicate_overwrite() {
        {
            final MemorySegment keyBuffer = basicLmdbDb.getKeySerde().write(Segments.HEAP_ALLOCATOR, "MyKey");
            final MemorySegment valueBuffer = basicLmdbDb.getValueSerde().write(Segments.HEAP_ALLOCATOR, "MyValue");

            lmdbEnv.doWithWriteTxn(writeTxn -> {
                PutOutcome putOutcome = basicLmdbDb.put(
                        writeTxn,
                        keyBuffer,
                        valueBuffer,
                        true);

                assertThat(putOutcome.isSuccess())
                        .isTrue();
                assertThat(putOutcome.isDuplicate())
                        .hasValue(false);

                putOutcome = basicLmdbDb.put(
                        writeTxn,
                        keyBuffer,
                        valueBuffer,
                        true);

                assertThat(putOutcome.isSuccess())
                        .isTrue();
                assertThat(putOutcome.isDuplicate())
                        .hasValue(true);

            });
            assertThat(basicLmdbDb.getEntryCount())
                    .isEqualTo(1);
        }
    }

    @Test
    void testBufferMutationAfterPut() {

        {
            final MemorySegment keyBuffer = basicLmdbDb.getKeySerde().write(Segments.HEAP_ALLOCATOR, "MyKey");
            final MemorySegment valueBuffer = basicLmdbDb.getValueSerde().write(Segments.HEAP_ALLOCATOR, "MyValue");

            lmdbEnv.doWithWriteTxn(writeTxn -> {
                basicLmdbDb.put(writeTxn, keyBuffer, valueBuffer, false);
            });
            assertThat(basicLmdbDb.getEntryCount()).isEqualTo(1);

            // it is ok to mutate the bytes used in the put outside of the txn
            keyBuffer.fill((byte) 'X');
            valueBuffer.fill((byte) 'Y');

            // now get the value again and it should be correct
            final String val = basicLmdbDb.get("MyKey").get();

            assertThat(val).isEqualTo("MyValue");
        }
    }

    /**
     * This test is an example of how to abuse LMDB. If run it will crash the JVM
     * as a direct bytebuffer returned from a get() was mutated outside the transaction.
     */
    @Disabled // see javadoc above
    @Test
    void testBufferMutationAfterGet() {

        basicLmdbDb.put("MyKey", "MyValue", false);

        assertThat(basicLmdbDb.getEntryCount()).isEqualTo(1);

        final MemorySegment keyBuffer = basicLmdbDb.getKeySerde().write(Segments.HEAP_ALLOCATOR, "MyKey");

        final AtomicReference<MemorySegment> valueBufRef = new AtomicReference<>();
        // now get the value again and it should be correct
        lmdbEnv.getWithReadTxn(txn -> {
            final MemorySegment valueBuffer = basicLmdbDb.getAsBytes(txn, keyBuffer).get();

            // hold on to the segment for later
            valueBufRef.set(valueBuffer);

            final String val = basicLmdbDb.getValueSerde().read(valueBuffer);

            assertThat(val).isEqualTo("MyValue");

            return val;
        });

        // This line may crash the JVM as we are writing to memory managed by LMDB outside of a txn.
        valueBufRef.get().fill((byte) 'X');

    }

    @Test
    void testDupSupport() {
        final BasicLmdbDb<String, String> db = new BasicLmdbDb<>(
                lmdbEnv,
                new StringSerde(),
                new StringSerde(),
                "dupDb",
                DbiFlagSet.of(DbiFlags.MDB_CREATE, DbiFlags.MDB_DUPSORT));

        lmdbEnv.doWithWriteTxn(writeTxn -> {
            // Two entries with the same key
            db.put(writeTxn, "key2", "val2c", true);
            db.put(writeTxn, "key2", "val2a", true);
            db.put(writeTxn, "key2", "val2b", true);
            db.put(writeTxn, "key1", "val1", true);
            db.put(writeTxn, "key3", "val3", true);
        });

        db.logDatabaseContents();

        final List<Entry<String, String>> entries = lmdbEnv.getWithReadTxn(readTxn ->
                db.streamEntries(readTxn, KeyRange.all(), stream -> stream
                        .collect(Collectors.toList())));

        LOGGER.info("Entries:\n{}", AsciiTable.builder(entries)
                .withColumn(Column.of("key", Entry::getKey))
                .withColumn(Column.of("value", Entry::getValue))
                .build());

        assertThat(entries)
                .satisfiesExactly(
                        entry1 -> assertThat(entry1)
                                .isEqualTo(Map.entry("key1", "val1")),
                        entry2 -> assertThat(entry2)
                                .isEqualTo(Map.entry("key2", "val2a")),
                        entry3 -> assertThat(entry3)
                                .isEqualTo(Map.entry("key2", "val2b")),
                        entry4 -> assertThat(entry4)
                                .isEqualTo(Map.entry("key2", "val2c")),
                        entry5 -> assertThat(entry5)
                                .isEqualTo(Map.entry("key3", "val3")));
    }

    @Test
    void testDupSupport_unsortedValues() {
        final BasicLmdbDb<UnSortedDupKey<String>, String> db = new BasicLmdbDb<>(
                lmdbEnv,
                new UnSortedDupKeySegmentSerde<>(new StringSerde()),
                new StringSerde(),
                "dupDb",
                DbiFlags.MDB_CREATE);

        final UnsortedDupKeyFactory<String> keyFactory = UnSortedDupKey.createFactory(String.class);
        lmdbEnv.doWithWriteTxn(writeTxn -> {
            // Three entries with the same key
            db.put(writeTxn, keyFactory.createUnsortedKey("key2"), "val2c", true);
            db.put(writeTxn, keyFactory.createUnsortedKey("key2"), "val2a", true);
            db.put(writeTxn, keyFactory.createUnsortedKey("key2"), "val2b", true);
            db.put(writeTxn, keyFactory.createUnsortedKey("key1"), "val1", true);
            // Two identical entries
            db.put(writeTxn, keyFactory.createUnsortedKey("key3"), "val3", true);
            db.put(writeTxn, keyFactory.createUnsortedKey("key3"), "val3", true);
        });

        db.logDatabaseContents();

        final List<Entry<UnSortedDupKey<String>, String>> entries = lmdbEnv.getWithReadTxn(readTxn ->
                db.streamEntries(readTxn, KeyRange.all(), stream -> stream
                        .collect(Collectors.toList())));

        LOGGER.info("Entries:\n{}", AsciiTable.builder(entries)
                .withColumn(Column.of("key", Entry::getKey))
                .withColumn(Column.of("value", Entry::getValue))
                .build());

        assertThat(entries)
                .extracting(entry -> entry.getKey().getKey())
                .containsExactly("key1",
                        "key2",
                        "key2",
                        "key2",
                        "key3",
                        "key3");

        assertThat(entries)
                .extracting(Entry::getValue)
                .containsExactly("val1",
                        "val2c",
                        "val2a",
                        "val2b",
                        "val3",
                        "val3");
    }

    @Test
    void testDupSupport_noDupData() {
        final BasicLmdbDb<String, String> db = new BasicLmdbDb<>(
                lmdbEnv,
                new StringSerde(),
                new StringSerde(),
                "dupDb",
                DbiFlagSet.of(DbiFlags.MDB_CREATE, DbiFlags.MDB_DUPSORT));

        lmdbEnv.doWithWriteTxn(writeTxn -> {
            // Two entries with the same key
            try (final Scratch.Frame frame = writeTxn.frame()) {
                boolean didPut = db.getLmdbDbi().put(writeTxn.txn(),
                        db.serializeKey(frame, "key1"),
                        db.serializeValue(frame, "val1"),
                        PutFlags.MDB_NODUPDATA);
                Assertions.assertThat(didPut)
                        .isTrue();

                didPut = db.getLmdbDbi().put(writeTxn.txn(),
                        db.serializeKey(frame, "key2"),
                        db.serializeValue(frame, "val2a"),
                        PutFlags.MDB_NODUPDATA);
                Assertions.assertThat(didPut)
                        .isTrue();

                didPut = db.getLmdbDbi().put(writeTxn.txn(),
                        db.serializeKey(frame, "key2"),
                        db.serializeValue(frame, "val2a"),
                        PutFlags.MDB_NODUPDATA);
                Assertions.assertThat(didPut)
                        .isFalse();
            }
        });

        db.logDatabaseContents();

        final List<Entry<String, String>> entries = lmdbEnv.getWithReadTxn(readTxn ->
                db.streamEntries(readTxn, KeyRange.all(), stream -> stream
                        .collect(Collectors.toList())));

        LOGGER.info("Entries:\n{}", AsciiTable.builder(entries)
                .withColumn(Column.of("key", Entry::getKey))
                .withColumn(Column.of("value", Entry::getValue))
                .build());

        assertThat(entries)
                .satisfiesExactly(
                        entry1 -> assertThat(entry1)
                                .isEqualTo(Map.entry("key1", "val1")),
                        entry2 -> assertThat(entry2)
                                .isEqualTo(Map.entry("key2", "val2a")));
    }

    @Test
    void testGetAsBytes() {

        basicLmdbDb.put("key1", "value1", false);
        basicLmdbDb.put("key2", "value2", false);
        basicLmdbDb.put("key3", "value3", false);

        lmdbEnv.doWithReadTxn(txn -> {
            final Optional<MemorySegment> optKeyBuffer = basicLmdbDb.getAsBytes(txn, "key2");

            assertThat(optKeyBuffer).isNotEmpty();
        });
    }

    @Test
    void testGetAsBytes2() {

        basicLmdbDb.put("key1", "value1", false);
        basicLmdbDb.put("key2", "value2", false);
        basicLmdbDb.put("key3", "value3", false);

        lmdbEnv.doWithReadTxn(txn -> {

            try (final Scratch.Frame frame = txn.frame()) {
                final MemorySegment keyBuffer = basicLmdbDb.serializeKey(frame, "key2");
                final Optional<MemorySegment> optValueBuffer = basicLmdbDb.getAsBytes(txn, keyBuffer);

                assertThat(optValueBuffer).isNotEmpty();
                final String val = basicLmdbDb.deserializeKey(optValueBuffer.get());
                assertThat(val).isEqualTo("value2");
            }
        });
    }

    @Test
    void testValueMutation() {
        final int cnt = 10;

        final BasicLmdbDb<String, MultiKey> lmdbDb = new BasicLmdbDb<>(
                lmdbEnv,
                new StringSerde(),
                new MultiKeySerde(),
                "testValueMutation");

        final List<Entry<String, MultiKey>> entries = new ArrayList<>(cnt);

        IntStream.rangeClosed(1, cnt)
                .boxed()
                .map(i -> new SimpleEntry<>(
                        "key-" + i,
                        new MultiKey(i, i, i, i, "value-" + i)))
                .forEach(entries::add);

        lmdbEnv.doWithWriteTxn(writeTxn -> {
            LOGGER.logDurationIfDebugEnabled(() -> {
                entries
                        .forEach(entry -> {
                            try (final Scratch.Frame frame = writeTxn.frame()) {
                                final MemorySegment keyBuff = lmdbDb.serializeKey(frame, entry.getKey());
                                final MemorySegment valBuff = lmdbDb.serializeValue(frame, entry.getValue());
                                lmdbDb.getLmdbDbi().put(
                                        writeTxn.txn(),
                                        keyBuff,
                                        valBuff,
                                        PutFlags.MDB_NOOVERWRITE);
                            }
                        });
            }, "initial load");
        });

        final TimedCase incrementLongInPlaceCase = TimedCase.of("Increment long in place", (round, iterations) -> {
            if (lmdbEnv.getEnvFlags().isSet(EnvFlags.MDB_WRITEMAP)) {
                lmdbEnv.doWithWriteTxn(writeTxn -> {
                    entries
                            .forEach(entry -> {
                                try (final Scratch.Frame frame = writeTxn.frame()) {
                                    final MemorySegment keyBuff = lmdbDb.serializeKey(frame, entry.getKey());
                                    final MemorySegment valBuff = lmdbDb.getLmdbDbi().get(writeTxn.txn(),
                                            keyBuff);

                                    // Mutating the value buffer without a copy only works if MDB_WRITEMAP is set
                                    MultiKeySerde.incrementLong2(valBuff);
                                }
                            });
                });
            } else {
                LOGGER.warn("{} not set on env so can't test increment in place", EnvFlags.MDB_WRITEMAP);
            }
        });

        final TimedCase incUnsignedInPlaceCase = TimedCase.of(
                "Increment unsigned long in place",
                (round, iterations) -> {
                    if (lmdbEnv.getEnvFlags().isSet(EnvFlags.MDB_WRITEMAP)) {
                        lmdbEnv.doWithWriteTxn(writeTxn -> {
                            entries.forEach(entry -> {
                                try (final Scratch.Frame frame = writeTxn.frame()) {
                                    final MemorySegment keyBuff = lmdbDb.serializeKey(frame, entry.getKey());
                                    final MemorySegment valBuff = lmdbDb.getLmdbDbi().get(writeTxn.txn(),
                                            keyBuff);

                                    // Mutating the value buffer without a copy only works if MDB_WRITEMAP is set
                                    MultiKeySerde.incrementUnsignedLong(valBuff);
                                }
                            });
                        });
                    } else {
                        LOGGER.warn("{} not set on env so can't test increment in place", EnvFlags.MDB_WRITEMAP);
                    }
                });

        final TimedCase getPutCase = TimedCase.of("Get/Put increment", (round, iterations) -> {
            lmdbEnv.doWithWriteTxn(writeTxn -> {
                entries.forEach(entry -> {
                    try (final Scratch.Frame frame = writeTxn.frame()) {
                        final MemorySegment keyBuff = lmdbDb.serializeKey(frame, entry.getKey());
                        // Mutate the value using get/put via a copy of the value. This is the only
                        // way if MDB_WRITEMAP is not set.
                        final MemorySegment dbValBuff = lmdbDb.getLmdbDbi().get(
                                writeTxn.txn(),
                                keyBuff);
                        final MemorySegment newValBuff = frame.allocate(dbValBuff.byteSize());
                        MemorySegment.copy(dbValBuff, 0, newValBuff, 0, dbValBuff.byteSize());

                        MultiKeySerde.incrementUnsignedLong(newValBuff);
                        MultiKeySerde.incrementLong2(newValBuff);
                        lmdbDb.put(writeTxn, keyBuff, newValBuff, false);
                    }
                });
            });
        });

        TestUtil.comparePerformance(
                2,
                cnt,
                LOGGER::info,
                incrementLongInPlaceCase,
                incUnsignedInPlaceCase,
                getPutCase);
    }

    @Test
    void testLoadingSortedKeys() {
        final List<Entry<String, String>> entries = IntStream.rangeClosed(1, 10)
                .boxed()
                .map(i -> new SimpleEntry<>("key-" + i, "value-" + i))
                .collect(Collectors.toList());

        // Random order for 1st load
        Collections.shuffle(entries);

        lmdbEnv.doWithWriteTxn(writeTxn -> {
            LOGGER.logDurationIfDebugEnabled(() -> {
                entries
                        .forEach(entry -> {
                            try (final Scratch.Frame frame = writeTxn.frame()) {
                                final MemorySegment keyBuff = basicLmdbDb.serializeKey(frame, entry.getKey());
                                final MemorySegment valBuff = basicLmdbDb.serializeValue(frame, entry.getValue());
                                basicLmdbDb.getLmdbDbi().put(
                                        writeTxn.txn(),
                                        keyBuff,
                                        valBuff,
                                        PutFlags.MDB_NOOVERWRITE);
                            }
                        });
            }, "un-sorted puts");
        });

        // Read all entries back out in lmdb sort order
        final List<Entry<String, String>> sortedEntries = lmdbEnv.getWithReadTxn(readTxn ->
                basicLmdbDb.streamEntries(readTxn, KeyRange.all(), stream ->
                        stream.collect(Collectors.toList())));

        // Now load them into the other db in order using MDB_APPEND to tell LMDB they are in order
        lmdbEnv.doWithWriteTxn(writeTxn -> {
            LOGGER.logDurationIfDebugEnabled(() -> {
                sortedEntries
                        .forEach(entry -> {
                            try (final Scratch.Frame frame = writeTxn.frame()) {
                                final MemorySegment keyBuff = basicLmdbDb2.serializeKey(frame, entry.getKey());
                                final MemorySegment valBuff = basicLmdbDb2.serializeValue(frame, entry.getValue());
                                basicLmdbDb2.getLmdbDbi().put(
                                        writeTxn.txn(),
                                        keyBuff,
                                        valBuff,
                                        PutFlagSet.of(PutFlags.MDB_NOOVERWRITE,
                                        PutFlags.MDB_APPEND));
                            }
                        });
            }, "sorted puts");
        });

        // Now do all the puts again overwriting values
        lmdbEnv.doWithWriteTxn(writeTxn -> {
            LOGGER.logDurationIfDebugEnabled(() -> {
                sortedEntries
                        .forEach(entry -> {
                            try (final Scratch.Frame frame = writeTxn.frame()) {
                                final MemorySegment keyBuff = basicLmdbDb2.serializeKey(frame, entry.getKey());
                                final MemorySegment valBuff = basicLmdbDb2.serializeValue(frame, entry.getValue());
                                basicLmdbDb2.getLmdbDbi().put(
                                        writeTxn.txn(),
                                        keyBuff,
                                        valBuff);
                                // Can't user MDB_APPEND now as it will barf when it finds an existing key
                            }
                        });
            }, "sorted puts 2");
        });
    }

    @Test
    void testAppending_success() {

        basicLmdbDb.put("key1", "val1", false, true);
        basicLmdbDb.put("key2", "val2", false, true);
        // Dup
        basicLmdbDb.put("key2", "val2", false, true);

        assertThat(basicLmdbDb.getEntryCount())
                .isEqualTo(2);
        lmdbEnv.doWithReadTxn(readTxn -> {
            final List<Entry<String, String>> entries = basicLmdbDb.streamEntries(
                    readTxn,
                    KeyRange.all(), Stream::toList);

            assertThat(entries)
                    .extracting(Entry::getKey)
                    .containsExactly("key1", "key2");
            assertThat(entries)
                    .extracting(Entry::getValue)
                    .containsExactly("val1", "val2");
        });
    }

    @Test
    void testAppending_outOfOrder_NoOverwrite() {

        assertThat(basicLmdbDb.put("key2", "val2", false, true))
                .isEqualTo(PutOutcome.newEntry());
        // dup
        assertThat(basicLmdbDb.put("key2", "val2b", false, true))
                .isEqualTo(PutOutcome.failed());
        // Out of order, so LMDB refuses MDB_APPEND, but the key is new so must still be put
        assertThat(basicLmdbDb.put("key1", "val1", false, true))
                .isEqualTo(PutOutcome.newEntry());

        assertThat(basicLmdbDb.getEntryCount())
                .isEqualTo(2);
        lmdbEnv.doWithReadTxn(readTxn -> {
            final List<Entry<String, String>> entries = basicLmdbDb.streamEntries(
                    readTxn,
                    KeyRange.all(), Stream::toList);

            assertThat(entries)
                    .extracting(Entry::getKey)
                    .containsExactly("key1", "key2");
            assertThat(entries)
                    .extracting(Entry::getValue)
                    .containsExactly("val1", "val2");
        });
    }

    @Test
    void testAppending_outOfOrder_Overwrite() {

        assertThat(basicLmdbDb.put("key2", "val2", true, true))
                .isEqualTo(PutOutcome.newEntry());
        // Out of order, so LMDB refuses MDB_APPEND, but the key is new so is not a replacement
        assertThat(basicLmdbDb.put("key1", "val1", true, true))
                .isEqualTo(PutOutcome.newEntry());
        assertThat(basicLmdbDb.put("key2", "val2b", true, true))
                .isEqualTo(PutOutcome.replacedEntry());

        assertThat(basicLmdbDb.getEntryCount())
                .isEqualTo(2);
        lmdbEnv.doWithReadTxn(readTxn -> {
            final List<Entry<String, String>> entries = basicLmdbDb.streamEntries(
                    readTxn,
                    KeyRange.all(), Stream::toList);

            assertThat(entries)
                    .extracting(Entry::getKey)
                    .containsExactly("key1", "key2");
            assertThat(entries)
                    .extracting(Entry::getValue)
                    .containsExactly("val1", "val2b");
        });
    }

    @Test
    void testAppending_outOfOrder_inOneTxn() {

        // Several out of order keys in one write txn, as the ref data loader does
        final List<PutOutcome> outcomes = lmdbEnv.getWithWriteTxn(writeTxn -> List.of(
                basicLmdbDb.put(writeTxn, "key3", "val3", false, true),
                basicLmdbDb.put(writeTxn, "key1", "val1", false, true),
                basicLmdbDb.put(writeTxn, "key4", "val4", false, true),
                basicLmdbDb.put(writeTxn, "key2", "val2", false, true),
                basicLmdbDb.put(writeTxn, "key1", "val1b", false, true)));

        assertThat(outcomes)
                .containsExactly(
                        PutOutcome.newEntry(),
                        PutOutcome.newEntry(),
                        PutOutcome.newEntry(),
                        PutOutcome.newEntry(),
                        PutOutcome.failed());

        lmdbEnv.doWithReadTxn(readTxn -> {
            final List<Entry<String, String>> entries = basicLmdbDb.streamEntries(
                    readTxn,
                    KeyRange.all(), Stream::toList);

            assertThat(entries)
                    .extracting(Entry::getKey)
                    .containsExactly("key1", "key2", "key3", "key4");
            assertThat(entries)
                    .extracting(Entry::getValue)
                    .containsExactly("val1", "val2", "val3", "val4");
        });
    }

    private TimedCase buildPutPerfTestCase(
            final String testName,
            final TriConsumer<LmdbTxn, MemorySegment, MemorySegment> putFunc) {

        return TimedCase.of(testName, (round, iterations) -> {
            final int roundIdx = round - 1;
            final long fromInc = iterations * roundIdx;
            final long toExc = iterations * (roundIdx + 1);
            lmdbEnv.doWithWriteTxn(writeTxn -> {
                LongStream.range(fromInc, toExc)
                        .forEach(i -> {
                            try (final Scratch.Frame frame = writeTxn.frame()) {
                                final MemorySegment keyBuff = basicLmdbDb.serializeKey(
                                        frame,
                                        "key-" + Strings.padStart(
                                                Long.toString(i), 10, '0'));
                                final MemorySegment valBuff = basicLmdbDb.serializeValue(
                                        frame,
                                        "val-" + Strings.padStart(
                                                Long.toString(i), 10, '0'));
                                // Do the put
                                putFunc.accept(writeTxn, keyBuff, valBuff);
                            }
                        });
            });
        });
    }

    @PerformanceTest
    @Disabled // manual perf test only
    @Test
    void testLoadingSortedKeys_perf() {
        final TimedCase case0 = buildPutPerfTestCase("DB warm up",
                (writeTxn, keyBuffer, valueBuffer) -> {
                    basicLmdbDb.getLmdbDbi().put(writeTxn.txn(), keyBuffer, valueBuffer);
                });
        final TimedCase case1 = buildPutPerfTestCase("Dbi no flags",
                (writeTxn, keyBuffer, valueBuffer) -> {
                    basicLmdbDb.getLmdbDbi().put(writeTxn.txn(), keyBuffer, valueBuffer);
                });
        final TimedCase case2 = buildPutPerfTestCase("Dbi NOOVERWRITE",
                (writeTxn, keyBuffer, valueBuffer) -> {
                    basicLmdbDb.getLmdbDbi().put(writeTxn.txn(), keyBuffer, valueBuffer, PutFlags.MDB_NOOVERWRITE);
                });
        final TimedCase case3 = buildPutPerfTestCase("Dbi NOOVERWRITE APPEND",
                (writeTxn, keyBuffer, valueBuffer) -> {
                    basicLmdbDb.getLmdbDbi().put(writeTxn.txn(),
                            keyBuffer,
                            valueBuffer,
                            PutFlagSet.of(PutFlags.MDB_NOOVERWRITE, PutFlags.MDB_APPEND));
                });
        final TimedCase case4 = buildPutPerfTestCase("AbstractLmdb noOverwrite noAppend",
                (writeTxn, keyBuffer, valueBuffer) -> {
                    basicLmdbDb.put(writeTxn,
                            keyBuffer,
                            valueBuffer,
                            false,
                            false);
                });
        final TimedCase case5 = buildPutPerfTestCase("AbstractLmdb noOverwrite append",
                (writeTxn, keyBuffer, valueBuffer) -> {
                    basicLmdbDb.put(writeTxn,
                            keyBuffer,
                            valueBuffer,
                            false,
                            true);
                });
        final TimedCase case6 = buildPutPerfTestCase("AbstractLmdb overwrite append",
                (writeTxn, keyBuffer, valueBuffer) -> {
                    basicLmdbDb.put(writeTxn,
                            keyBuffer,
                            valueBuffer,
                            true,
                            true);
                });
        TestUtil.comparePerformance(
                2,
                1_000_000,
                (rounds, iterations) -> basicLmdbDb.drop(),
                LOGGER::debug,
                case0,
                case1,
                case2,
                case3,
                case4,
                case5,
                case6);

        LOGGER.debug("basicLmdbDb count:  {}", ModelStringUtil.formatCsv(basicLmdbDb.getEntryCount()));
    }

    /**
     * Comparing overwriting the same key N times vs putting N entries each with a different key
     */
    @PerformanceTest
    @Disabled
    @Test
    void testPutVsAppend_perf() {
        final TimedCase dbWarmUp = TimedCase.of("DB warm up", (round, iterations) -> {
            final int roundIdx = round - 1;
            final long fromInc = iterations * roundIdx;
            final long toExc = iterations * (roundIdx + 1);
            lmdbEnv.doWithWriteTxn(writeTxn -> {
                LongStream.range(fromInc, toExc)
                        .forEach(i -> {
                            basicLmdbDb.put(writeTxn,
                                    "key-" + Strings.padStart(
                                            Long.toString(i), 10, '0'),
                                    "val-" + Strings.padStart(
                                            Long.toString(i), 10, '0'),
                                    false,
                                    false);
                        });
            });
        });

        final TimedCase putToSameKey = TimedCase.of("Put to same key", (round, iterations) -> {
            final int roundIdx = round - 1;
            final long fromInc = iterations * roundIdx;
            final long toExc = iterations * (roundIdx + 1);
            lmdbEnv.doWithWriteTxn(writeTxn -> {
                LongStream.range(fromInc, toExc)
                        .forEach(i -> {
                            // Same key every time, diff val
                            basicLmdbDb.put(writeTxn,
                                    "key-" + Strings.padStart(
                                            Long.toString(fromInc), 10, '0'),
                                    "val-" + Strings.padStart(
                                            Long.toString(i), 10, '0'),
                                    true,
                                    false);
                        });
            });
        });

        final TimedCase putNewKeys = TimedCase.of("Put new keys", (round, iterations) -> {
            final int roundIdx = round - 1;
            final long fromInc = iterations * roundIdx;
            final long toExc = iterations * (roundIdx + 1);
            lmdbEnv.doWithWriteTxn(writeTxn -> {
                LongStream.range(fromInc, toExc)
                        .forEach(i -> {
                            // Same key every time, diff val
                            basicLmdbDb.put(writeTxn,
                                    "key-" + Strings.padStart(
                                            Long.toString(i), 10, '0'),
                                    "val-" + Strings.padStart(
                                            Long.toString(i), 10, '0'),
                                    false,
                                    true);
                        });
            });
        });

        TestUtil.comparePerformance(
                3,
                1_000_000,
                LOGGER::info,
                dbWarmUp,
                putToSameKey,
                putNewKeys);
    }

    @Test
    void testKeyRange() {
        basicLmdbDb.put("key11", "value1", false);
        basicLmdbDb.put("key12", "value1", false);
        basicLmdbDb.put("key13", "value1", false);
        basicLmdbDb.put("key21", "value2", false);
        basicLmdbDb.put("key22", "value2", false);
        basicLmdbDb.put("key23", "value2", false);
        basicLmdbDb.put("key31", "value3", false);
        basicLmdbDb.put("key32", "value3", false);
        basicLmdbDb.put("key33", "value3", false);

        lmdbEnv.doWithReadTxn(txn -> {

            try (final Scratch.Frame frame = txn.frame()) {
                final String startKey = "key2";
                final String endKey = "key3";
                final MemorySegment startKeyBuffer = basicLmdbDb.serializeKey(frame, startKey);
                final MemorySegment endKeyBuffer = basicLmdbDb.serializeKey(frame, endKey);
                LOGGER.info("{} => {}",
                        Segments.info(startKeyBuffer),
                        Segments.info(endKeyBuffer));

                final KeyRange keyRange = KeyRange.builder()
                        .startInclusive(startKeyBuffer)
                        .stopExclusive(endKeyBuffer)
                        .build();

                final List<String> keysFoundAsBytes = new ArrayList<>();

                basicLmdbDb.forEachEntryAsBytes(txn, keyRange, (key, val) -> {
                    LOGGER.info("{} - {}",
                            Segments.info(key),
                            Segments.info(val));
                    keysFoundAsBytes.add(basicLmdbDb.deserializeKey(key));
                });

                assertThat(keysFoundAsBytes)
                        .containsExactly("key21", "key22", "key23");

                final List<String> keysFound = new ArrayList<>();

                basicLmdbDb.forEachEntry(txn, keyRange, kvTuple -> {
                    keysFound.add(kvTuple.getKey());
                });

                assertThat(keysFound)
                        .containsExactly("key21", "key22", "key23");
            }
        });
    }

    @Test
    void testDrop() {
        basicLmdbDb.put("key11", "value1", false);
        basicLmdbDb.put("key12", "value1", false);

        assertThat(basicLmdbDb.getEntryCount())
                .isEqualTo(2);

        lmdbEnv.doWithWriteTxn(basicLmdbDb::drop);

        assertThat(basicLmdbDb.getEntryCount())
                .isEqualTo(0);
    }

    @Test
    void testStreamEntries() {
        final int count = 5;
        populateDb(count);

        final List<Entry<String, String>> entries = lmdbEnv.getWithReadTxn(txn ->
                basicLmdbDb.streamEntries(txn, KeyRange.all(), stream ->
                        stream
                                .peek(entry -> LOGGER.info("key: '{}', value: '{}'",
                                        entry.getKey(), entry.getValue()))
                                .collect(Collectors.toList())));

        assertThat(entries)
                .hasSize(count);
        assertThat(entries)
                .extracting(Entry::getKey)
                .containsExactly(
                        "01",
                        "02",
                        "03",
                        "04",
                        "05");
    }

    @Test
    void testStreamEntriesWithFilter() {
        final int count = 10;
        populateDb(count);

        final List<Entry<String, String>> entries = lmdbEnv.getWithReadTxn(txn ->
                basicLmdbDb.streamEntries(txn, KeyRange.all(), stream ->
                        stream
                                .filter(entry -> {
                                    final int i = Integer.parseInt(entry.getKey());
                                    return i > 3 && i <= 7;
                                })
                                .peek(entry -> LOGGER.info("key: '{}', value: '{}'",
                                        entry.getKey(), entry.getValue()))
                                .collect(Collectors.toList())));

        assertThat(entries)
                .hasSize(4);
        assertThat(entries)
                .extracting(Entry::getKey)
                .containsExactly(
                        "04",
                        "05",
                        "06",
                        "07");
    }

    @Test
    void testStreamEntriesWithKeyRange() {
        final int count = 15;
        populateDb(count);

        final List<Entry<String, String>> entries;
        {
            final KeyRange keyRange = KeyRange.builder()
                    .startInclusive(basicLmdbDb.getKeySerde().write(Segments.HEAP_ALLOCATOR, "06"))
                    .stopInclusive(basicLmdbDb.getKeySerde().write(Segments.HEAP_ALLOCATOR, "10"))
                    .build();
            entries = lmdbEnv.getWithReadTxn(txn ->
                    basicLmdbDb.streamEntries(txn, keyRange, stream ->
                            stream
                                    .peek(entry -> LOGGER.info("key: '{}', value: '{}'",
                                            entry.getKey(), entry.getValue()))
                                    .collect(Collectors.toList())));
        }

        assertThat(entries)
                .hasSize(5);
        assertThat(entries)
                .extracting(Entry::getKey)
                .containsExactly(
                        "06",
                        "07",
                        "08",
                        "09",
                        "10");
    }

    @Test
    void testKeyReuse() {
        // key 1 => key2 => value2 & value 3
        basicLmdbDb.put("key1", "key2", false);
        basicLmdbDb.put("key2", "value2", false);

        // different DB with same key in it so we can test two lookups using same key
        basicLmdbDb2.put("key2", "value3", false);

        lmdbEnv.doWithReadTxn(txn -> {
            final MemorySegment keyBuffer = basicLmdbDb.getKeySerde().write(Segments.HEAP_ALLOCATOR, "key1");
            final MemorySegment keyBufferCopy = Segments.heapCopy(keyBuffer);

            final MemorySegment valueBuffer = basicLmdbDb.getAsBytes(txn, keyBuffer).get();
            final MemorySegment keyBuffer2 = Segments.heapCopy(valueBuffer);
            final String value = basicLmdbDb.deserializeValue(valueBuffer);
            final MemorySegment valueBufferCopy = Segments.heapCopy(valueBuffer);

            assertThat(value).isEqualTo("key2");
            assertThat(Segments.contentEquals(keyBuffer, keyBufferCopy)).isTrue();
            assertThat(Segments.contentEquals(valueBuffer, valueBufferCopy)).isTrue();
            assertThat(Segments.contentEquals(valueBuffer, keyBuffer2)).isTrue();

            // now use the value from the last get() as the key for a new get()
            final MemorySegment valueBuffer2 = basicLmdbDb.getAsBytes(txn, valueBuffer).get();

            final String value2 = basicLmdbDb.deserializeValue(valueBuffer2);
            final String valueBufferDeserialised = basicLmdbDb.deserializeKey(valueBuffer);

            assertThat(value2).isEqualTo("value2");

            // Each get() returns its own segment over LMDB's memory map, so the second get() leaves
            // the first one's segment as it was, and it can be used as a key again. (lmdbjava 0.x
            // reused one buffer per txn, so a second get() overwrote the first one's value.)
            assertThat(valueBufferDeserialised).isEqualTo("key2");
            assertThat(Segments.contentEquals(valueBuffer, valueBufferCopy)).isTrue();
            assertThat(Segments.contentEquals(valueBuffer, valueBuffer2)).isFalse();
            assertThat(Segments.contentEquals(keyBuffer2, valueBuffer)).isTrue();

            final MemorySegment valueBuffer3 = basicLmdbDb2.getAsBytes(txn, valueBuffer).get();

            final String value3 = basicLmdbDb2.deserializeValue(valueBuffer3);

            assertThat(value3).isEqualTo("value3");
            assertThat(Segments.contentEquals(keyBuffer, keyBufferCopy)).isTrue();
        });
    }

    @Test
    void testValueReuse() {
        basicLmdbDb.put("key1", "value1", false);
        basicLmdbDb.put("key2", "value2", false);

        lmdbEnv.doWithReadTxn(txn -> {

            final MemorySegment keyBuffer1 = basicLmdbDb.getKeySerde().write(Segments.HEAP_ALLOCATOR, "key1");

            final MemorySegment valueBuffer1 = basicLmdbDb.getAsBytes(txn, keyBuffer1).get();
            final MemorySegment valueBuffer1Copy = Segments.heapCopy(valueBuffer1);
            assertThat(Segments.contentEquals(valueBuffer1Copy, valueBuffer1)).isTrue();
            String value1 = basicLmdbDb.deserializeValue(valueBuffer1);

            assertThat(value1).isEqualTo("value1");

            // now do another get on a different key to get a different value
            final MemorySegment keyBuffer2 = basicLmdbDb.getKeySerde().write(Segments.HEAP_ALLOCATOR, "key2");
            final MemorySegment valueBuffer2 = basicLmdbDb.getAsBytes(txn, keyBuffer2).get();

            final String value2 = basicLmdbDb.deserializeValue(valueBuffer2);
            assertThat(value2).isEqualTo("value2");

            // Each get() returns its own segment, so valueBuffer1 still holds "value1". (lmdbjava 0.x
            // reused one buffer per txn, so it would now hold "value2".)
            value1 = basicLmdbDb.deserializeValue(valueBuffer1);
            assertThat(value1).isEqualTo("value1");
            assertThat(Segments.contentEquals(valueBuffer1Copy, valueBuffer1)).isTrue();
        });
    }

    @Test
    void testKeyUseOutsideCursor() {
        basicLmdbDb.put("key1", "value1", false);
        basicLmdbDb.put("key2", "value2", false);

        lmdbEnv.doWithReadTxn(txn -> {

            final MemorySegment startKeyBuf = basicLmdbDb.getKeySerde().write(Segments.HEAP_ALLOCATOR, "key1");

            // Same start/end key
            final KeyRange keyRange = KeyRange.builder()
                    .startInclusive(startKeyBuf)
                    .stopInclusive(startKeyBuf)
                    .build();

            MemorySegment foundKeyBuffer = null;
            try (final CursorIterable cursorIterable = basicLmdbDb.iterate(txn, keyRange)) {
                final Iterator<KeyVal> iterator = cursorIterable.iterator();
                if (iterator.hasNext()) {
                    foundKeyBuffer = iterator.next().key();
                }
            }

            // foundKeyBuffer is not out of scope of the cursor
            assertThat(foundKeyBuffer)
                    .isNotNull();

            assertThat(basicLmdbDb.deserializeKey(foundKeyBuffer))
                    .isEqualTo("key1");

            // now do another get on a different key to get a different value
            basicLmdbDb.getAsBytes(txn, "key2").get();

            // Now make sure the segment we got in the cursor is still the same
            // and has not been affected by the other get.
            assertThat(basicLmdbDb.deserializeKey(foundKeyBuffer))
                    .isEqualTo("key1");
        });
    }

    @Test
    void testVerifyNumericKeyOrder() {

        // Ensure entries come back in the right order
        final List<Entry<Integer, String>> data = new ArrayList<>(List.of(
                Map.entry(1, "val1"),
                Map.entry(2, "val2"),
                Map.entry(3, "val3"),
                Map.entry(4, "val4")));

        Collections.shuffle(data, new Random(12345L));

        lmdbEnv.doWithWriteTxn(writeTxn -> {
            data.forEach(entry -> {
                basicLmdbDb3.put(writeTxn, entry.getKey(), entry.getValue(), false);
            });
        });

        final KeyRange keyRangeAll = KeyRange.all();

        final List<Integer> output = lmdbEnv.getWithReadTxn(readTxn ->
                basicLmdbDb3.streamEntries(readTxn, keyRangeAll, stream ->
                        stream
                                .map(Entry::getKey)
                                .collect(Collectors.toList())));

        // Verify key order
        assertThat(output)
                .containsExactly(
                        1,
                        2,
                        3,
                        4);
    }

    /**
     * This is more of a manual performance test for comparing the difference between
     * puts in integer order vs in random order. Also compares the impact of the INTEGER_KEY
     * dbi flag, which seems to slow things down a fair bit.
     * <p>
     * The following test output was for 10_000_000 entries.
     * </p>
     * <pre>
     * Completed [Puts: Ascending] in PT3.056630567S
     * Completed [Puts: Random] in PT9.910205266S
     * Completed [Puts: Ascending (INTEGER_KEY)] in PT2.41477686S
     * Completed [Puts: Random (INTEGER_KEY)] in PT9.109282535S
     * Completed [Iteration] in PT3.5032606S
     * Completed [Iteration (INTEGER_KEY)] in PT3.531630825S
     * </pre>
     */
    @Test
    void testLoadOrderAndIntKeyPerformance() {

//        final int iterations = 1_000_000;
//        final int iterations = 10_000_000;
        final int iterations = 10;

        LOGGER.info("info {}", basicLmdbDb3.getDbInfo());

        // Ensure entries come back in the right order
        final List<Tuple2<Integer, String>> ascendingData = IntStream
                .range(0, iterations)
                .boxed()
                .map(i -> Tuple.of(i, String.format("Val %010d", i)))
                .collect(Collectors.toList());

        assertThat(ascendingData)
                .hasSize(iterations);

        final List<Tuple2<Integer, String>> randomData = IntStream
                .range(Integer.MAX_VALUE - iterations, Integer.MAX_VALUE)
                .boxed()
                .map(i -> Tuple.of(i, String.format("Val %010d", i)))
                .collect(Collectors.toCollection(ArrayList::new));
        Collections.shuffle(randomData);

        assertThat(ascendingData)
                .hasSize(iterations);

        LOGGER.logDurationIfInfoEnabled(() -> {
            lmdbEnv.doWithWriteTxn(writeTxn -> {
                ascendingData.forEach(tuple -> {
                    basicLmdbDb3.put(writeTxn, tuple._1(), tuple._2(), false);
                });
            });
        }, "Puts: Ascending");

        LOGGER.logDurationIfInfoEnabled(() -> {
            lmdbEnv.doWithWriteTxn(writeTxn -> {
                randomData.forEach(tuple -> {
                    basicLmdbDb3.put(writeTxn, tuple._1(), tuple._2(), false);
                });
            });
        }, "Puts: Random");


        // If you want to use MDB_INTEGERKEY then you MUST write the key in native order before
        // writing/reading. See https://github.com/lmdbjava/lmdbjava/issues/51
        LOGGER.logDurationIfInfoEnabled(() -> {
            lmdbEnv.doWithWriteTxn(writeTxn -> {
                ascendingData.forEach(tuple -> {
                    basicLmdbDb4.put(writeTxn, tuple._1(), tuple._2(), false);
                });
            });
        }, "Puts: Ascending (INTEGER_KEY)");

        LOGGER.logDurationIfInfoEnabled(() -> {
            lmdbEnv.doWithWriteTxn(writeTxn -> {
                randomData.forEach(tuple -> {
                    basicLmdbDb4.put(writeTxn, tuple._1(), tuple._2(), false);
                });
            });
        }, "Puts: Random (INTEGER_KEY)");

        final int iterationRounds = 5;

        LOGGER.logDurationIfInfoEnabled(() -> {
            lmdbEnv.doWithReadTxn(readTxn -> {
                for (int i = 0; i < iterationRounds; i++) {
                    try (final CursorIterable cursorIterable = basicLmdbDb3.iterate(readTxn)) {
                        final Iterator<KeyVal> iterator = cursorIterable.iterator();
                        long sum = 0;
                        while (iterator.hasNext()) {
                            final KeyVal keyVal = iterator.next();
                            final int key = basicLmdbDb3.deserializeKey(keyVal.key());
                            sum += key;
                        }
                    }
                }
            });
        }, "Iteration");

        LOGGER.logDurationIfInfoEnabled(() -> {
            lmdbEnv.doWithReadTxn(readTxn -> {
                for (int i = 0; i < iterationRounds; i++) {
                    try (final CursorIterable cursorIterable = basicLmdbDb4.iterate(readTxn)) {
                        final Iterator<KeyVal> iterator = cursorIterable.iterator();
                        long sum = 0;
                        while (iterator.hasNext()) {
                            final KeyVal keyVal = iterator.next();
                            final int key = basicLmdbDb4.deserializeKey(keyVal.key());
                            sum += key;
                        }
                    }
                }
            });
        }, "Iteration (INTEGER_KEY)");

        if (iterations < 50) {
            basicLmdbDb3.logDatabaseContents(LOGGER::info);
            basicLmdbDb3.logRawDatabaseContents(LOGGER::info);
            basicLmdbDb4.logDatabaseContents(LOGGER::info);
            basicLmdbDb4.logRawDatabaseContents(LOGGER::info);
        }
        LOGGER.info("entry count: " + basicLmdbDb3.getEntryCount());
        LOGGER.info("entry count: " + basicLmdbDb4.getEntryCount());
    }

    @Test
    void testMaxReaders() {
        assertThat(lmdbEnv.info().numReaders())
                .isEqualTo(0);
        IntStream.rangeClosed(1, 20).forEach(i -> {
            basicLmdbDb.put(buildKey(i), buildValue(i), false);

        });
        // Show that writes to the db do not effect the num readers high water mark
        assertThat(lmdbEnv.info().numReaders())
                .isEqualTo(0);

        basicLmdbDb.get(buildKey(1));

        assertThat(lmdbEnv.info().numReaders())
                .isEqualTo(1);
    }

    /**
     * Intended for manual running at high iteration count to test lookup difference
     */
    @Test
    void testGetVsCursorPerformance() {

//        final int iterations = 100_000;
//        final int iterations = 1_000_000;
//        final int iterations = 10_000_000;
        final int iterations = 10;

        LOGGER.info("info {}", basicLmdbDb3.getDbInfo());

        // Ensure entries come back in the right order
        final List<Tuple2<Integer, String>> ascendingData = IntStream
                .range(0, iterations)
                .boxed()
                .map(i -> Tuple.of(i, String.format("Val %010d", i)))
                .collect(Collectors.toList());

        assertThat(ascendingData)
                .hasSize(iterations);

        LOGGER.logDurationIfInfoEnabled(() -> {
            lmdbEnv.doWithWriteTxn(writeTxn -> {
                ascendingData.forEach(tuple -> {
                    basicLmdbDb3.put(writeTxn, tuple._1(), tuple._2(), false);
                });
            });
        }, "Ascending puts");

        if (iterations < 50) {
            basicLmdbDb3.logDatabaseContents(LOGGER::info);
            basicLmdbDb3.logRawDatabaseContents(LOGGER::info);
        }

        LOGGER.info("entry count: " + basicLmdbDb3.getEntryCount());

        final int runCount = 3;
        // Do it a few times so the jvm can warm up
        for (int i = 0; i < runCount; i++) {
            LOGGER.logDurationIfInfoEnabled(() -> {
                lmdbEnv.doWithReadTxn(writeTxn -> {
                    ascendingData.forEach(tuple -> {
                        final Integer key = tuple._1();
                        final String val = basicLmdbDb3.get(writeTxn, key)
                                .orElseThrow(() ->
                                        new RuntimeException("No value for key " + key));
                        assertThat(val)
                                .isEqualTo(tuple._2());
                    });
                });
            }, "Gets");
        }

        for (int i = 0; i < runCount; i++) {
            LOGGER.logDurationIfInfoEnabled(() -> {
                lmdbEnv.doWithReadTxn(readTxn -> {
                    ascendingData.forEach(tuple -> {
                        final Integer key = tuple._1();

                        try (final Scratch.Frame frame = readTxn.frame()) {
                            final MemorySegment keyBuf = basicLmdbDb3.serializeKey(frame, key);

                            final KeyRange keyRange = KeyRange.builder()
                                    .startInclusive(keyBuf)
                                    .stopInclusive(keyBuf)
                                    .build();

                            try (final CursorIterable cursorIterable = basicLmdbDb3.iterate(
                                    readTxn, keyRange)) {

                                final Iterator<KeyVal> iterator = cursorIterable.iterator();
                                String val = null;
                                if (iterator.hasNext()) {
                                    val = basicLmdbDb3.deserializeValue(iterator.next().val());
                                } else {
                                    fail(LogUtil.message("Key {} not found", key));
                                }

                                assertThat(val)
                                        .isEqualTo(tuple._2());
                            }
                        }
                    });
                });
            }, "Cursor gets");
        }
    }

    /**
     * Ensure two envs can operate independently of each other, i.e. both hold a write txn open
     * in different threads.
     */
    @Test
    void testConcurrentEnvs() throws IOException, ExecutionException, InterruptedException {

        try (final TemporaryPathCreator temporaryPathCreator = new TemporaryPathCreator()) {
            final EnvFlagSet envFlags = EnvFlagSet.of(EnvFlags.MDB_NOTLS);
            LOGGER.info("baseDir: {}", temporaryPathCreator.getBaseTempDir().toAbsolutePath().normalize());

            // Dedicated two thread executor: on the common pool a small box (parallelism 1)
            // would run the workers sequentially and the exchange latch could never complete.
            final ExecutorService executorService = Executors.newFixedThreadPool(2);
            final List<CompletableFuture<Void>> futures = new ArrayList<>();
            BasicLmdbDb<String, String> basicLmdb1 = null;
            BasicLmdbDb<String, String> basicLmdb2 = null;
            try {
                basicLmdb1 = createEnvAndDb(temporaryPathCreator, envFlags, "1");
                basicLmdb2 = createEnvAndDb(temporaryPathCreator, envFlags, "2");
                final BasicLmdbDb<String, String> db1 = basicLmdb1;
                final BasicLmdbDb<String, String> db2 = basicLmdb2;
                final CountDownLatch countDownLatch = new CountDownLatch(2);

                futures.add(CompletableFuture.runAsync(() -> {
                    LOGGER.info("Opening writeTxn1");
                    db1.getLmdbEnvironment().doWithWriteTxn(writeTxn1 -> {
                        LOGGER.info("writeTxn1 open");
                        db1.put(writeTxn1, "1", "one", true);
                        LOGGER.info("put 1");
                        countDownLatch.countDown();
                        // Timed so that if the other thread fails before counting down we fail
                        // rather than sitting in this write txn forever.
                        awaitWithTimeout(countDownLatch, 10);
                        LOGGER.info("Closing writeTxn1");
                    });
                }, executorService));

                futures.add(CompletableFuture.runAsync(() -> {
                    LOGGER.info("Opening writeTxn2");
                    db2.getLmdbEnvironment().doWithWriteTxn(writeTxn2 -> {
                        LOGGER.info("writeTxn2 open");
                        db2.put(writeTxn2, "2", "two", true);
                        LOGGER.info("put 2");
                        countDownLatch.countDown();
                        awaitWithTimeout(countDownLatch, 10);
                        LOGGER.info("Closing writeTxn2");
                    });
                }, executorService));

                // allOf waits for BOTH to finish (normally or not) before throwing, so neither
                // thread can still be inside a write txn when we close the envs below.
                CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).get();

                assertThat(basicLmdb1.get("1"))
                        .hasValue("one");
                assertThat(basicLmdb2.get("2"))
                        .hasValue("two");
            } finally {
                // Envs must be closed before the TemporaryPathCreator deletes their dirs, and
                // only once the workers are confirmed out of their txns.
                closeEnvsAfterWorkers(futures, Arrays.asList(basicLmdb1, basicLmdb2));
                executorService.shutdownNow();
            }
        }
    }

    /**
     * Verify that you can do a lookup on one db while in a cursor loop on another
     */
    @Test
    void testGetInsideCursorLoop() {
        putValues(basicLmdbDb3, false, Map.of(
                1, "Jan",
                2, "Feb",
                3, "Mar",
                4, "Apr",
                5, "May",
                6, "Jun"));

        putValues(basicLmdbDb2, false, Map.of(
                "Jan", "January",
                "Feb", "February",
                "Mar", "March",
                "Apr", "April",
                "May", "May",
                "Jun", "June"));

        lmdbEnv.doWithReadTxn(readTxn -> {
            basicLmdbDb3.forEachEntry(readTxn, entry -> {
                final Integer monthNum = entry.getKey();
                final String shortForm = entry.getValue();

                final String longForm = basicLmdbDb2.get(readTxn, shortForm)
                        .orElseThrow();

                LOGGER.info("monthNum: {}, shortForm: {}, longForm: {}", monthNum, shortForm, longForm);
            });
        });
    }

    /**
     * Verify that you can iterate over a cursor on one db while inside a cursor loop on another db
     */
    @Test
    void testCursorInsideCursorLoop() {
        putValues(basicLmdbDb3, false, Map.of(
                1, "Jan",
                2, "Feb",
                3, "Mar",
                4, "Apr",
                5, "May",
                6, "Jun"));

        putValues(basicLmdbDb2, false, Map.of(
                "Jan", "January",
                "Feb", "February",
                "Mar", "March",
                "Apr", "April",
                "May", "May",
                "Jun", "June"));

        lmdbEnv.doWithReadTxn(readTxn -> {
            basicLmdbDb3.forEachEntry(readTxn, entry -> {
                final Integer monthNum = entry.getKey();
                final String shortForm = entry.getValue();

                LOGGER.info("monthNum: {}, shortForm: {}", monthNum, shortForm);

                try (final Scratch.Frame frame = readTxn.frame()) {
                    final KeyRange keyRange = KeyRange.builder()
                            .startInclusive(basicLmdbDb2.serializeKey(frame, shortForm))
                            .build();
                    basicLmdbDb2.forEachEntry(readTxn, keyRange, entry2 -> {
                        final String shortForm2 = entry2.getKey();
                        final String longForm = entry2.getValue();
                        LOGGER.info("  shortForm2: {}, longForm: {}", shortForm2, longForm);
                    });
                }
            });
        });
    }

    /**
     * See the impact on disk space of doing writes with an open read txn
     */
    @Test
    void testPutsWithConcurrentReadTxn() throws ExecutionException, InterruptedException {
        try (final TemporaryPathCreator temporaryPathCreator = new TemporaryPathCreator()) {
            final BasicLmdbDb<String, String> basicLmdb1 = createEnvAndDb(
                    temporaryPathCreator,
                    EnvFlags.MDB_NOTLS,
                    false,
                    "1");
            final LmdbEnv lmdbEnv = basicLmdb1.getLmdbEnvironment();
            final List<CompletableFuture<Void>> futures = new ArrayList<>();
            try {
                final AtomicInteger runNo = new AtomicInteger(1);

                final Consumer<LmdbTxn> putConsumer = writeTxn -> {
                    final int run = runNo.getAndIncrement();
//                LOGGER.info("Putting for run: {}", run);
                    for (int i = 1; i <= 1_000; i++) {
                        basicLmdb1.put(
                                writeTxn,
                                Strings.padStart(Integer.toString(i), 6, '0'),
                                "val-"
                                + Strings.padStart(Integer.toString(i), 6, '0')
                                + "_run-"
                                + Strings.padStart(Integer.toString(run), 3, '0'),
                                true);

                    }
                    final Optional<String> optVal1 = basicLmdb1.get(writeTxn, "000001");
                    assertThat(optVal1)
                            .isNotEmpty();
//                LOGGER.info("Val for key 1: {}", optVal1.orElse("[empty]"));
                };

                // Initial rounds of putting the same set of keys but with different values
                // each round.
                for (int i = 0; i < 5; i++) {
                    lmdbEnv.doWithWriteTxn(putConsumer);
                    LOGGER.info("Run: {}, DB size on disk: {}, entry count: {}",
                            runNo.get() - 1,  // already incremented
                            ByteSize.ofBytes(lmdbEnv.getSizeOnDisk()),
                            basicLmdb1.getEntryCount());
                }

                final CountDownLatch readStartLatch = new CountDownLatch(1);
                final CountDownLatch writeFinishLatch = new CountDownLatch(1);

                final CompletableFuture<Void> readFuture = CompletableFuture.runAsync(() -> {
                    LOGGER.info("Read thread started");
                    lmdbEnv.doWithReadTxn(ThrowingConsumer.unchecked(readTxn -> {
                        LOGGER.info("Read txn started");
                        readStartLatch.countDown();
                        LOGGER.info("readStartLatch counted down");

                        // Just hold the readTxn open while all the writes happen

                        awaitWithTimeout(writeFinishLatch, 10);
                    }));
                    LOGGER.info("Finished read thread");
                });
                futures.add(readFuture);

                // Wait for the read txn to be active
                awaitWithTimeout(readStartLatch, 10);

                final CompletableFuture<Void> writeFuture = CompletableFuture.runAsync(() -> {
                    LOGGER.info("Write thread started");
                    lmdbEnv.doWithWriteTxn(ThrowingConsumer.unchecked(writeTxn -> {
                        LOGGER.info("Write txn started");

                        for (int i = 0; i < 5; i++) {
                            // Initial puts with no read txn
                            putConsumer.accept(writeTxn);
                            LOGGER.info("Run: {}, DB size on disk: {}, entry count: {}",
                                    runNo.get() - 1,  // already incremented
                                    ByteSize.ofBytes(lmdbEnv.getSizeOnDisk()),
                                    basicLmdb1.getEntryCount());
                        }

                        writeFinishLatch.countDown();
                    }));
                    LOGGER.info("Finished write thread");
                });
                futures.add(writeFuture);

                // allOf waits for BOTH to finish (normally or not) before throwing, so a failure
                // on the read side (e.g. a latch timeout) cannot leave the writer mid write txn
                // when the env is closed below.
                CompletableFuture.allOf(readFuture, writeFuture).get();
            } finally {
                // Env must be closed before the TemporaryPathCreator deletes its dir, and only
                // once the workers are confirmed out of their txns.
                closeEnvsAfterWorkers(futures, Collections.singletonList(basicLmdb1));
            }
        }
    }

    private BasicLmdbDb<String, String> createEnvAndDb(final TemporaryPathCreator temporaryPathCreator,
                                                       final EnvFlagSet envFlags,
                                                       final String id) {
        return createEnvAndDb(temporaryPathCreator, envFlags, true, id);

    }

    private BasicLmdbDb<String, String> createEnvAndDb(final TemporaryPathCreator temporaryPathCreator,
                                                       final EnvFlagSet envFlags,
                                                       final boolean isReadBlockedByWrite,
                                                       final String id) {
        final LmdbEnv lmdbEnv = new LmdbEnvFactory(
                temporaryPathCreator,
                new LmdbLibrary(temporaryPathCreator,
                        temporaryPathCreator.getTempDirProvider(),
                        LmdbLibraryConfig::new))
                .builder(temporaryPathCreator.getBaseTempDir())
                .withSubDirectory("env" + id)
                .withMapSize(getMaxSizeBytes())
                .withMaxDbCount(10)
                .withEnvFlags(envFlags)
                .setIsReaderBlockedByWriter(isReadBlockedByWrite)
                .build();

        return new BasicLmdbDb<>(
                lmdbEnv,
                new StringSerde(),
                new StringSerde(),
                "db" + id);
    }

    private void populateDb(final int count) {
        final Random random = new Random(123);
        final List<Entry<String, String>> entryList = IntStream.rangeClosed(1, count)
                .boxed()
                .map(i ->
                        Map.entry(buildKey(i), buildValue(i)))
                .collect(Collectors.toList());
        // Consistent seeded shuffle
        Collections.shuffle(entryList, random);
        // pad the keys to a fixed length, so they are stored in number order
        entryList.forEach(entry -> {
            basicLmdbDb.put(entry.getKey(), entry.getValue(), false);
        });

        basicLmdbDb.logDatabaseContents(LOGGER::info);
    }

    private String buildKey(final int i) {
        return String.format("%02d", i);
    }

    private String buildValue(final int i) {
        return "value" + i;
    }

    private void awaitWithTimeout(final CountDownLatch latch,
                                  final int timeoutSecs) {
        try {
            final boolean success = latch.await(timeoutSecs, TimeUnit.SECONDS);
            if (!success) {
                throw new RuntimeException("Timed out");
            }
        } catch (final InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Closes the envs of the supplied dbs, but only after a bounded wait confirms every worker
     * future has finished, so no worker can still be inside a txn when its env is closed. If the
     * workers can't be confirmed finished (timeout/interrupt) the envs are deliberately LEAKED
     * rather than closed: closing an env under a live txn is undefined behaviour in LMDB, and a
     * leak until JVM exit is the lesser evil. All failures here are logged, never thrown, so the
     * test's own failure propagating through the enclosing finally is never masked. Null dbs
     * (env creation failed part way through setup) are skipped.
     */
    private void closeEnvsAfterWorkers(final List<CompletableFuture<Void>> futures,
                                       final List<BasicLmdbDb<String, String>> dbs) {
        boolean workersDone = false;
        try {
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                    .get(30, TimeUnit.SECONDS);
            workersDone = true;
        } catch (final ExecutionException e) {
            // allOf only completes once ALL futures have completed, so the workers are done,
            // just not all successfully. The original failure is already propagating from the
            // test body.
            workersDone = true;
            LOGGER.error("A worker failed: {}", e.getMessage(), e);
        } catch (final TimeoutException e) {
            LOGGER.error("Timed out waiting for workers to finish", e);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            // The interrupt may have been pending before we were even called (e.g. a runner
            // timeout landing at the end of the test body), in which case the workers may all
            // have finished already and it is still safe to close.
            workersDone = futures.stream().allMatch(CompletableFuture::isDone);
            LOGGER.error("Interrupted waiting for workers to finish (workersDone: {})", workersDone, e);
        }
        if (workersDone) {
            for (final BasicLmdbDb<String, String> db : dbs) {
                if (db != null) {
                    try {
                        db.getLmdbEnvironment().close();
                    } catch (final Exception e) {
                        LOGGER.error("Error closing env {}: {}", db.getDbName(), e.getMessage(), e);
                    }
                }
            }
        } else {
            LOGGER.error("Leaking LMDB env(s) rather than closing them under possibly live txns");
        }
    }


    // --------------------------------------------------------------------------------


    private record MultiKey(
            int int1,
            long long1,
            long long2,
            long unsignedLong,
            String str) {


    }


    // --------------------------------------------------------------------------------


    private static class MultiKeySerde implements SegmentSerde<MultiKey> {

        // int1 (4 bytes) then long1 (8 bytes) come before long2
        private static final long LONG2_OFFSET = Integer.BYTES + Long.BYTES;
        private static final long UNSIGNED_LONG_OFFSET = LONG2_OFFSET + Long.BYTES;

        @Override
        public MultiKey read(final SegmentReader reader) {
            return new MultiKey(
                    reader.readInt(),
                    reader.readLong(),
                    reader.readLong(),
                    reader.readUnsigned(UNSIGNED_LONG_LEN),
                    reader.readUtf8Rest());
        }

        @Override
        public void write(final SegmentWriter writer, final MultiKey multiKey) {
            writer.writeInt(multiKey.int1);
            writer.writeLong(multiKey.long1);
            writer.writeLong(multiKey.long2);
            writer.writeUnsigned(multiKey.unsignedLong, UNSIGNED_LONG_LEN);
            writer.writeUtf8(multiKey.str);
        }

        public static void incrementLong2(final MemorySegment segment) {
            segment.set(Segments.BE_LONG, LONG2_OFFSET, segment.get(Segments.BE_LONG, LONG2_OFFSET) + 1);
        }

        public static void incrementUnsignedLong(final MemorySegment segment) {
            final long val = Segments.getUnsigned(segment, UNSIGNED_LONG_OFFSET, UNSIGNED_LONG_LEN);
            Segments.putUnsigned(segment, UNSIGNED_LONG_OFFSET, UNSIGNED_LONG_LEN, val + 1);
        }
    }
}
