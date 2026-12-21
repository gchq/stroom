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

package stroom.lmdb;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.serde.StringSerde;
import stroom.lmdb.serde.UnsignedBytes;
import stroom.lmdb.serde.UnsignedBytesInstances;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.ModelStringUtil;

import com.google.common.base.Strings;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lmdbjava.KeyRange;

import java.util.List;
import java.util.Map.Entry;
import java.util.stream.Collectors;

public class TestLmdbOrdering extends AbstractLmdbDbTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestLmdbOrdering.class);

    private static final UnsignedBytes TWO_BYTE_UNSIGNED = UnsignedBytesInstances.TWO;
    private static final UnsignedBytes THREE_BYTE_UNSIGNED = UnsignedBytesInstances.THREE;

    @BeforeEach
    void setup() {
    }

    @Test
    void testOrder_customKey() {
        final BasicLmdbDb<TestKey, String> db = new BasicLmdbDb<>(
                lmdbEnv,
                new TestKeySerde(),
                new StringSerde(),
                "customKeyLmdbDb");

        final long part1Max = TWO_BYTE_UNSIGNED.getMaxVal();
        LOGGER.info("part1MaxVal: {}", ModelStringUtil.formatCsv(part1Max));
        final long part2Max = THREE_BYTE_UNSIGNED.getMaxVal();
        LOGGER.info("part2MaxVal: {}", ModelStringUtil.formatCsv(part2Max));
        int i = 1;

        for (final Long part1 : List.of(0L, 1L, part1Max)) {
            for (final Long part2 : List.of(0L, 1L, part2Max)) {
                for (final String str : List.of("a", "z")) {
                    final TestKey testKey = TestKey.of(part1, part2, str);
                    final String val = "val-" + i++;
                    LOGGER.info("Putting {} : {}", testKey, val);
                    db.put(testKey, val, false);
                }
            }
        }

        db.logDatabaseContents(LOGGER::info);
        db.logRawDatabaseContents(LOGGER::info);

        lmdbEnv.doWithReadTxn(txn -> {
            final List<Long> part1Values = db.streamEntries(txn, KeyRange.all(), stream ->
                    stream.map(entry -> entry.getKey().part1)
                            .distinct()
                            .collect(Collectors.toList()));

            Assertions.assertThat(part1Values)
                    .containsExactly(
                            0L,
                            1L,
                            part1Max);

            final List<Long> part2Values = db.streamEntries(txn, KeyRange.all(), stream ->
                    stream.map(entry -> entry.getKey().part2)
                            .distinct()
                            .collect(Collectors.toList()));

            Assertions.assertThat(part2Values)
                    .containsExactly(
                            0L,
                            1L,
                            part2Max);
        });
    }

    @Test
    void testOrder_signedLongs() {
        final BasicLmdbDb<Long, String> db = new BasicLmdbDb<>(
                lmdbEnv,
                new SignedLongSerde(),
                new StringSerde(),
                "customKeyLmdbDb");

        int i = 1;
        db.put(Long.MIN_VALUE, "val-" + i++, false);
        db.put(-2L, "val-" + i++, false);
        db.put(-1L, "val-" + i++, false);
        db.put(0L, "val-" + i++, false);
        db.put(1L, "val-" + i++, false);
        db.put(2L, "val-" + i++, false);
        db.put(Long.MAX_VALUE, "val-" + i++, false);

        db.logDatabaseContents(LOGGER::info);
        db.logRawDatabaseContents(LOGGER::info);

        lmdbEnv.doWithReadTxn(txn -> {
            final List<Long> keys = db.streamEntries(txn, KeyRange.all(), stream ->
                    stream.map(Entry::getKey)
                            .collect(Collectors.toList()));
            Assertions.assertThat(keys)
                    .containsExactly(
                            0L,
                            1L,
                            2L,
                            Long.MAX_VALUE,
                            Long.MIN_VALUE,
                            -2L,
                            -1L);
        });
    }

    private static class SignedLongSerde implements SegmentSerde<Long> {

        @Override
        public Long read(final SegmentReader reader) {
            return reader.readLong();
        }

        @Override
        public void write(final SegmentWriter writer, final Long val) {
            writer.writeLong(val);
        }
    }
    // --------------------------------------------------------------------------------

    private static class TestKey {

        // 2 bytes
        private final long part1;
        // 3 bytes
        private final long part2;
        private final String str;

        private TestKey(final long part1, final long part2, final String str) {
            this.part1 = part1;
            this.part2 = part2;
            this.str = str;
        }

        private static TestKey of(final long part1, final long part2, final String str) {
            return new TestKey(part1, part2, str);
        }

        @Override
        public String toString() {
            return Strings.padStart(
                    String.valueOf(part1),
                    String.valueOf(TWO_BYTE_UNSIGNED.maxValue()).length(),
                    '0')
                    + "_"
                    + Strings.padStart(
                    String.valueOf(part2),
                    String.valueOf(THREE_BYTE_UNSIGNED.maxValue()).length(),
                    '0')
                    + "_"
                    + str;
        }
    }

    // --------------------------------------------------------------------------------

    private static class TestKeySerde implements SegmentSerde<TestKey> {

        @Override
        public TestKey read(final SegmentReader reader) {
            final long part1 = reader.readUnsigned(TWO_BYTE_UNSIGNED.length());
            final long part2 = reader.readUnsigned(THREE_BYTE_UNSIGNED.length());
            final String str = reader.readUtf8Rest();
            return TestKey.of(part1, part2, str);
        }

        @Override
        public void write(final SegmentWriter writer, final TestKey testKey) {
            writer.writeUnsigned(testKey.part1, TWO_BYTE_UNSIGNED.length());
            writer.writeUnsigned(testKey.part2, THREE_BYTE_UNSIGNED.length());
            writer.writeUtf8(testKey.str);
        }
    }
}
