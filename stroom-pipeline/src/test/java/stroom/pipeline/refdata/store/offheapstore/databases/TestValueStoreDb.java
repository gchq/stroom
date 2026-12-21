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

package stroom.pipeline.refdata.store.offheapstore.databases;


import stroom.lmdb.EntryConsumer;
import stroom.lmdb.LmdbTxn;
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.BasicValueStoreHashAlgorithmImpl;
import stroom.pipeline.refdata.store.FastInfosetValue;
import stroom.pipeline.refdata.store.RefDataValue;
import stroom.pipeline.refdata.store.StagingValue;
import stroom.pipeline.refdata.store.StringValue;
import stroom.pipeline.refdata.store.ValueStoreHashAlgorithm;
import stroom.pipeline.refdata.store.XxHashValueStoreHashAlgorithm;
import stroom.pipeline.refdata.store.offheapstore.ValueStoreKey;
import stroom.pipeline.refdata.store.offheapstore.serdes.GenericRefDataValueSerde;
import stroom.pipeline.refdata.store.offheapstore.serdes.RefDataValueSerdeFactory;
import stroom.pipeline.refdata.store.offheapstore.serdes.StagingValueSerde;
import stroom.pipeline.refdata.store.offheapstore.serdes.ValueStoreKeySerde;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lmdbjava.KeyRange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class TestValueStoreDb extends AbstractStoreDbTest {

    private static final Logger LOGGER = LoggerFactory.getLogger(TestValueStoreDb.class);

    private final RefDataValueSerdeFactory refDataValueSerdeFactory = new RefDataValueSerdeFactory();
    private final ValueStoreHashAlgorithm xxHashAlgorithm = new XxHashValueStoreHashAlgorithm();
    private final ValueStoreHashAlgorithm basicHashAlgorithm = new BasicValueStoreHashAlgorithmImpl();
    private ValueStoreDb valueStoreDb = null;
    private ValueStoreHashAlgorithm currValueStoreHashAlgorithm;


    @BeforeEach
    void setup() {
        // the default
        valueStoreDb = new ValueStoreDb(
                refDataLmdbEnv,
                new ValueStoreKeySerde(),
                new GenericRefDataValueSerde(refDataValueSerdeFactory),
                xxHashAlgorithm);
        currValueStoreHashAlgorithm = xxHashAlgorithm;
    }

    private void setupValueStoreDb(final ValueStoreHashAlgorithm valueStoreHashAlgorithm) {
        valueStoreDb = new ValueStoreDb(
                refDataLmdbEnv,
                new ValueStoreKeySerde(),
                new GenericRefDataValueSerde(refDataValueSerdeFactory),
                valueStoreHashAlgorithm);
        currValueStoreHashAlgorithm = valueStoreHashAlgorithm;
    }

    ValueStoreHashAlgorithm getCurrValueStoreHashAlgorithm() {
        return currValueStoreHashAlgorithm;
    }

    private ValueStoreKey getOrCreate(final LmdbTxn writeTxn,
                                      final RefDataValue refDataValue) {
        final StagingValue stagingValue = StagingValueSerde.convert(
                getCurrValueStoreHashAlgorithm(),
                refDataValue);
        final MemorySegment valueStoreKeyBuffer = valueStoreDb.getOrCreateKey(
                writeTxn,
                stagingValue,
                Segments.HEAP_ALLOCATOR,
                EntryConsumer.doNothingConsumer(),
                EntryConsumer.doNothingConsumer());

        return valueStoreDb.deserializeKey(valueStoreKeyBuffer);
    }

    @Test
    void testGetOrCreateSparseIds() {
        // We have to set up the DB with the basic hash func so we can be assured of hash clashes
        setupValueStoreDb(basicHashAlgorithm);

        final List<String> stringsWithSameHash = generateHashClashes(
                10, valueStoreDb.getValueStoreHashAlgorithm());

        final List<RefDataValue> refDataValues = stringsWithSameHash.stream()
                .map(StringValue::of)
                .collect(Collectors.toList());

        final Map<Integer, ValueStoreKey> valueStoreKeysMap = new HashMap<>();

        lmdbEnv.doWithWriteTxn(writeTxn -> {
            ValueStoreKey valueStoreKey;

            // insert the first five values, all have same hash so should get increasing
            // id values.
            for (int i = 0; i < 5; i++) {
                valueStoreKey = getOrCreate(writeTxn, refDataValues.get(i));
                LOGGER.debug("i: {}, valueStoreKey: {}", i, valueStoreKey);
                valueStoreKeysMap.put(i, valueStoreKey);
                assertThat(valueStoreKey.getUniqueId()).isEqualTo((short) i);
            }
        });
        assertThat(valueStoreDb.getEntryCount()).isEqualTo(5);
        valueStoreDb.logDatabaseContents();

        // delete values 1,2,3, leaving ids 0 and 5
        for (int i = 1; i < 4; i++) {
            valueStoreDb.delete(valueStoreKeysMap.get(i));
        }
        assertThat(valueStoreDb.getEntryCount()).isEqualTo(2);
        valueStoreDb.logDatabaseContents();

        // now put the remaining 5 values
        // they should fill up the gaps in the ID sequence
        lmdbEnv.doWithWriteTxn(writeTxn -> {
            ValueStoreKey valueStoreKey;
            for (int i = 5; i < 10; i++) {
                valueStoreKey = getOrCreate(writeTxn, refDataValues.get(i));
                valueStoreKeysMap.put(i, valueStoreKey);
            }
        });
        assertThat(valueStoreDb.getEntryCount()).isEqualTo(5 - 3 + 5);
        valueStoreDb.logDatabaseContents();

        // check the ID value for each of our original values in insertion order
        assertThat(valueStoreKeysMap.get(0).getUniqueId()).isEqualTo((short) 0);
        assertThat(valueStoreKeysMap.get(1).getUniqueId()).isEqualTo((short) 1); //since deleted
        assertThat(valueStoreKeysMap.get(2).getUniqueId()).isEqualTo((short) 2); //since deleted
        assertThat(valueStoreKeysMap.get(3).getUniqueId()).isEqualTo((short) 3); //since deleted
        assertThat(valueStoreKeysMap.get(4).getUniqueId()).isEqualTo((short) 4);
        assertThat(valueStoreKeysMap.get(5).getUniqueId()).isEqualTo((short) 1); //used empty space after delete
        assertThat(valueStoreKeysMap.get(6).getUniqueId()).isEqualTo((short) 2); //used empty space after delete
        assertThat(valueStoreKeysMap.get(7).getUniqueId()).isEqualTo((short) 3); //used empty space after delete
        assertThat(valueStoreKeysMap.get(8).getUniqueId()).isEqualTo((short) 5);
        assertThat(valueStoreKeysMap.get(9).getUniqueId()).isEqualTo((short) 6);
    }

    @Test
    void testGetOrCreateSparseIds2() {
        // We have to set up the DB with the basic hash func so we can be assured of hash clashes
        setupValueStoreDb(basicHashAlgorithm);

        final List<String> stringsWithSameHash = generateHashClashes(
                10, valueStoreDb.getValueStoreHashAlgorithm());

        final List<RefDataValue> refDataValues = stringsWithSameHash.stream()
                .map(StringValue::of)
                .collect(Collectors.toList());

        final Map<Integer, ValueStoreKey> valueStoreKeysMap = new HashMap<>();

        lmdbEnv.doWithWriteTxn(writeTxn -> {
            ValueStoreKey valueStoreKey;

            // insert the first five values, all have same hash so should get increasing
            // id values.
            for (int i = 0; i < 5; i++) {
                valueStoreKey = getOrCreate(writeTxn, refDataValues.get(i));
                valueStoreKeysMap.put(i, valueStoreKey);
                LOGGER.info("Assigned id: {}", valueStoreKey.getUniqueId());
                assertThat(valueStoreKey.getUniqueId()).isEqualTo((short) i);
            }
        });
        assertThat(valueStoreDb.getEntryCount()).isEqualTo(5);
        valueStoreDb.logDatabaseContents();

        // delete values 0,1,2 leaving ids 3,4
        for (int i = 0; i < 3; i++) {
            valueStoreDb.delete(valueStoreKeysMap.get(i));
        }
        assertThat(valueStoreDb.getEntryCount()).isEqualTo(2);
        valueStoreDb.logDatabaseContents();

        // now put the remaining 5 values
        // they should fill up the gaps in the ID sequence
        lmdbEnv.doWithWriteTxn(writeTxn -> {
            ValueStoreKey valueStoreKey;
            for (int i = 5; i < 10; i++) {
                valueStoreKey = getOrCreate(writeTxn, refDataValues.get(i));
                valueStoreKeysMap.put(i, valueStoreKey);
                LOGGER.info("Assigned id: {}", valueStoreKey.getUniqueId());
            }
        });
        assertThat(valueStoreDb.getEntryCount()).isEqualTo(5 - 3 + 5);
        valueStoreDb.logDatabaseContents();

        // check the ID value for each of our original values in insertion order
        assertThat(valueStoreKeysMap.get(0).getUniqueId()).isEqualTo((short) 0); //since deleted
        assertThat(valueStoreKeysMap.get(1).getUniqueId()).isEqualTo((short) 1); //since deleted
        assertThat(valueStoreKeysMap.get(2).getUniqueId()).isEqualTo((short) 2); //since deleted
        assertThat(valueStoreKeysMap.get(3).getUniqueId()).isEqualTo((short) 3);
        assertThat(valueStoreKeysMap.get(4).getUniqueId()).isEqualTo((short) 4);
        assertThat(valueStoreKeysMap.get(5).getUniqueId()).isEqualTo((short) 0); //used empty space after delete
        assertThat(valueStoreKeysMap.get(6).getUniqueId()).isEqualTo((short) 1); //used empty space after delete
        assertThat(valueStoreKeysMap.get(7).getUniqueId()).isEqualTo((short) 2); //used empty space after delete
        assertThat(valueStoreKeysMap.get(8).getUniqueId()).isEqualTo((short) 5);
        assertThat(valueStoreKeysMap.get(9).getUniqueId()).isEqualTo((short) 6);
    }

    /**
     * Generate a list (of size desiredRecords) of strings that all share the same hashcode
     * Adapted from https://gist.github.com/vaskoz/5703423
     */
    public List<String> generateHashClashes(final int desiredRecords,
                                            final ValueStoreHashAlgorithm valueStoreHashAlgorithm) {

        List<String> strings = new ArrayList<>(Arrays.asList("Aa", "BB"));
        List<String> temp = new ArrayList<>();

        complete:
        for (int i = 0; i < 5; i++) {
            final int size = strings.size();
            temp = new ArrayList<>(size * size);
            int count = 0;
            for (final String s : strings) {
                for (final String t : strings) {
                    if (count == desiredRecords) {
                        break complete;
                    }
                    temp.add(s + t);
                    count++;
                }
            }
            strings = temp;
        }
        strings = temp;

        //dbl check all have same hash
        assertThat(strings.stream()
                .peek(str -> {
                    LOGGER.info("{} {} {}", str, str.hashCode(), valueStoreHashAlgorithm.hash(str));
                })
                .map(valueStoreHashAlgorithm::hash)
                .distinct()
                .count()).isEqualTo(1);

        return strings;
    }


    @Test
    void testGet_simple() {
        assertThat(valueStoreDb.getEntryCount()).isEqualTo(0);

        final String val1str = "value one";
        final String val2str = "value two";
        final String val3str = "value three";

        final Map<String, ValueStoreKey> valueToKeyMap = new HashMap<>();

        // load three entries
        lmdbEnv.doWithWriteTxn(writeTxn -> {
            valueToKeyMap.put(val1str, getOrCreate(writeTxn, StringValue.of(val1str)));
            valueToKeyMap.put(val2str, getOrCreate(writeTxn, StringValue.of(val2str)));
            valueToKeyMap.put(val3str, getOrCreate(writeTxn, StringValue.of(val3str)));
        });

        assertThat(valueStoreDb.getEntryCount()).isEqualTo(3);

        final ValueStoreKeySerde keySerde = new ValueStoreKeySerde();

        lmdbEnv.doWithReadTxn(txn -> {
            // lookup our three entries
            valueToKeyMap.forEach((valueStr, valueStoreKey) -> {
                final MemorySegment keyBuffer = keySerde.write(Segments.HEAP_ALLOCATOR, valueStoreKey);
                final MemorySegment valueBuffer = valueStoreDb.getAsBytes(txn, keyBuffer).get();
                final RefDataValue val = refDataValueSerdeFactory.deserialize(valueBuffer, StringValue.TYPE_ID);
                assertThat(val).isInstanceOf(StringValue.class);
                assertThat(((StringValue) val).getValue()).isEqualTo(valueStr);
            });

            // now try and get a value that doesn't exist
            final MemorySegment keyBuffer = keySerde.write(
                    Segments.HEAP_ALLOCATOR, new ValueStoreKey(123456, (short) 99));
            final Optional<RefDataValue> optRefDataValue = valueStoreDb.get(
                    txn,
                    keyBuffer,
                    StringValue.TYPE_ID);
            assertThat(optRefDataValue).isEmpty();

        });
    }

    @Test
    void testGet_sameHashCodes() {
        // We have to set up the DB with the basic hash func so we can be assured of hash clashes
        setupValueStoreDb(basicHashAlgorithm);

        assertThat(valueStoreDb.getEntryCount()).isEqualTo(0);

        final String val1str = "AaAa";
        final String val2str = "BBBB";
        final String val3str = "AaBB";
        final String val4str = "BBAa";

        assertThat(val1str.hashCode()).isEqualTo(val2str.hashCode());
        assertThat(val1str.hashCode()).isEqualTo(val3str.hashCode());
        assertThat(val1str.hashCode()).isEqualTo(val4str.hashCode());

        final Map<String, ValueStoreKey> valueToKeyMap = new HashMap<>();

        // load entries
        lmdbEnv.doWithWriteTxn(writeTxn -> {
            valueToKeyMap.put(val1str, getOrCreate(writeTxn, StringValue.of(val1str)));
            valueToKeyMap.put(val2str, getOrCreate(writeTxn, StringValue.of(val2str)));
            valueToKeyMap.put(val3str, getOrCreate(writeTxn, StringValue.of(val3str)));
            valueToKeyMap.put(val4str, getOrCreate(writeTxn, StringValue.of(val4str)));
        });

        // should have four different id values as all have the same hashcode
        assertThat(
                valueToKeyMap.values().stream()
                        .map(ValueStoreKey::getUniqueId)
                        .collect(Collectors.toList()))
                .contains((short) 0, (short) 1, (short) 2, (short) 3);

        assertThat(valueStoreDb.getEntryCount()).isEqualTo(valueToKeyMap.size());

        final ValueStoreKeySerde keySerde = new ValueStoreKeySerde();

        lmdbEnv.doWithReadTxn(txn -> {
            // lookup our entries
            final List<Integer> ids = new ArrayList<>();
            valueToKeyMap.forEach((valueStr, valueStoreKey) -> {
                final MemorySegment keyBuffer = keySerde.write(Segments.HEAP_ALLOCATOR, valueStoreKey);
                final MemorySegment valueBuffer = valueStoreDb.getAsBytes(txn, keyBuffer).get();
                final RefDataValue val = refDataValueSerdeFactory.deserialize(valueBuffer, StringValue.TYPE_ID);
                assertThat(val).isInstanceOf(StringValue.class);
                assertThat(((StringValue) val).getValue()).isEqualTo(valueStr);
            });
        });
    }

    @Test
    void testAreValueEqual_twoEqualStringValues() {
        doAreValuesEqualAssert(StringValue.of("value1"), StringValue.of("value1"), true);
    }

    @Test
    void testAreValueEqual_twoEqualFastInfosetValues_1() {
        final MemorySegment valBuff1 = nativeBytes("value");
        final MemorySegment valBuff2 = nativeBytes("value");
        final FastInfosetValue val1 = FastInfosetValue.wrap(valBuff1);
        final FastInfosetValue val2 = FastInfosetValue.wrap(valBuff2);
        doAreValuesEqualAssert(
                val1,
                val2,
                true);
    }

    @Test
    void testAreValueEqual_twoEqualFastInfosetValues_2() {
        // Same value in both segments but one is a slice that starts part way into its memory
        final MemorySegment valBuff1 = Arena.ofAuto().allocate(30).asSlice(5, "value".length());
        valBuff1.copyFrom(MemorySegment.ofArray("value".getBytes(StandardCharsets.UTF_8)));
        LOGGER.info("valBuff1: {}", Segments.info(valBuff1));

        final MemorySegment valBuff2 = nativeBytes("value");
        LOGGER.info("valBuff2: {}", Segments.info(valBuff2));

        final FastInfosetValue val1 = FastInfosetValue.wrap(valBuff1);
        final FastInfosetValue val2 = FastInfosetValue.wrap(valBuff2);
        doAreValuesEqualAssert(
                val1,
                val2,
                true);
    }

    @Test
    void testAreValueEqual_twoDifferentStringValuesWithHashCollision() {
        setupValueStoreDb(new ConstantHashHashAlgorithm());
        doAreValuesEqualAssert(
                StringValue.of("value1"),
                StringValue.of("value2"),
                false);
    }

    @Test
    void testAreValueEqual_twoDifferentFastInfosetValues() {
        final MemorySegment valBuff1 = nativeBytes("value1");
        final MemorySegment valBuff2 = nativeBytes("value2");
        final FastInfosetValue val1 = FastInfosetValue.wrap(valBuff1);
        final FastInfosetValue val2 = FastInfosetValue.wrap(valBuff2);
        doAreValuesEqualAssert(
                val1,
                val2,
                false);
    }

    @Test
    void testAreValueEqual_twoDifferentFastInfosetValuesWithHashCollision() {
        setupValueStoreDb(new ConstantHashHashAlgorithm());

        // Hash collision so has to do equality on value
        final MemorySegment valBuff1 = nativeBytes("value1");
        final MemorySegment valBuff2 = nativeBytes("value2");
        final FastInfosetValue val1 = FastInfosetValue.wrap(valBuff1);
        final FastInfosetValue val2 = FastInfosetValue.wrap(valBuff2);
        doAreValuesEqualAssert(
                val1,
                val2,
                false);
    }

    @Test
    void testAreValueEqual_notFound() {
        final StringValue value2 = StringValue.of("value2");
        final ValueStoreKey unknownValueStoreKey = new ValueStoreKey(123, (short) 0);
        final MemorySegment unknownValueStoreKeyBuffer = valueStoreDb.getKeySerde().write(
                Segments.HEAP_ALLOCATOR, unknownValueStoreKey);

        final StagingValue stagingValue = convert(value2);
        lmdbEnv.doWithWriteTxn(writeTxn -> {
            final boolean areValuesEqual = valueStoreDb.areValuesEqual(
                    writeTxn, unknownValueStoreKeyBuffer, stagingValue);
            assertThat(areValuesEqual).isFalse();
        });
    }

    @Test
    void testKeyOrder() {

        // Ensure entries come back in the right order
        final long hash = 123456789;
        final List<Entry<ValueStoreKey, RefDataValue>> data = IntStream.rangeClosed(0, 1001)
                .boxed()
                .map(i -> {
                    return Map.entry(
                            new ValueStoreKey(hash, Short.parseShort(Integer.toString(i))),
                            (RefDataValue) new StringValue("val" + i));

                })
                .toList();

        lmdbEnv.doWithWriteTxn(writeTxn -> {
            data.forEach(entry -> {
                valueStoreDb.put(writeTxn, entry.getKey(), entry.getValue(), false);
            });
        });

        final KeyRange keyRangeAll = KeyRange.all();

        final List<ValueStoreKey> output = lmdbEnv.getWithReadTxn(readTxn ->
                valueStoreDb.streamEntries(readTxn, keyRangeAll, stream ->
                        stream
                                .map(Entry::getKey)
                                .collect(Collectors.toList())));

        Assertions.assertThat(output)
                .containsExactlyElementsOf(data.stream()
                        .map(Entry::getKey)
                        .collect(Collectors.toList()));
    }

    private void doAreValuesEqualAssert(final RefDataValue value1,
                                        final RefDataValue value2,
                                        final boolean expectedResult) {
        lmdbEnv.doWithWriteTxn(writeTxn -> {
            final ValueStoreKey valueStoreKey1 = getOrCreate(writeTxn, value1);

            final MemorySegment valueStoreKeyBuffer = valueStoreDb.getKeySerde().write(
                    Segments.HEAP_ALLOCATOR, valueStoreKey1);

            final StagingValue stagingValue = convert(value2);

            final boolean areValuesEqual = valueStoreDb.areValuesEqual(writeTxn, valueStoreKeyBuffer, stagingValue);
            assertThat(areValuesEqual).isEqualTo(expectedResult);
        });
    }

    private StagingValue convert(final RefDataValue refDataValue) {
        return StagingValueSerde.convert(xxHashAlgorithm, refDataValue);
    }

    private static MemorySegment nativeBytes(final String value) {
        final byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        final MemorySegment segment = Arena.ofAuto().allocate(bytes.length);
        segment.copyFrom(MemorySegment.ofArray(bytes));
        return segment;
    }


    // --------------------------------------------------------------------------------


    private static class ConstantHashHashAlgorithm implements ValueStoreHashAlgorithm {

        @Override
        public long hash(final MemorySegment bytes) {
            // Always return same hash
            return 0;
        }

        @Override
        public long hash(final String value) {
            // Always return same hash
            return 0;
        }
    }
}
