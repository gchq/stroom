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

package stroom.pipeline.refdata.store;

import stroom.lmdb.segment.Segments;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class TestStagingValueOutputStream {

    private ValueStoreHashAlgorithm valueStoreHashAlgorithm = new XxHashValueStoreHashAlgorithm();
    private StagingValueOutputStream stagingValueOutputStream = new StagingValueOutputStream(
            valueStoreHashAlgorithm);

    @Test
    void testGetFullBytes() throws IOException {
        final String value = "foo";
        final MemorySegment valueBuff = MemorySegment.ofArray(value.getBytes(StandardCharsets.UTF_8));
        stagingValueOutputStream.clear();
        stagingValueOutputStream.write(value);
        stagingValueOutputStream.setTypeId(StringValue.TYPE_ID);

        final MemorySegment fullByteBuffer = stagingValueOutputStream.getFullBytes();

        assertThat(fullByteBuffer.byteSize())
                .isEqualTo(StagingValueOutputStream.META_LENGTH + valueBuff.byteSize());
        assertThat(stagingValueOutputStream.getTypeId())
                .isEqualTo(StringValue.TYPE_ID);
        assertThat(stagingValueOutputStream.getValueHashCode())
                .isEqualTo(valueStoreHashAlgorithm.hash(valueBuff));
        assertThat(Segments.contentEquals(stagingValueOutputStream.getValueBytes(), valueBuff))
                .isTrue();
    }

    @Test
    void testClear() throws IOException {
        // populate the stagingValueOutputStream
        testGetFullBytes();

        stagingValueOutputStream.clear();

        final String msgPart = "typeId has not been set";

        Assertions.assertThatThrownBy(
                        () -> {
                            stagingValueOutputStream.getTypeId();
                        })
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining(msgPart);

        Assertions.assertThatThrownBy(
                        () -> {
                            stagingValueOutputStream.getFullBytes();
                        })
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining(msgPart);

        Assertions.assertThatThrownBy(
                        () -> {
                            stagingValueOutputStream.getValueBytes();
                        })
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining(msgPart);

        Assertions.assertThatThrownBy(
                        () -> {
                            stagingValueOutputStream.getValueHashCode();
                        })
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining(msgPart);
    }

    @Test
    void testIsNullValue_true() {
        stagingValueOutputStream.clear();
        stagingValueOutputStream.setTypeId(NullValue.TYPE_ID);
        assertThat(stagingValueOutputStream.isNullValue())
                .isTrue();

        assertThat(stagingValueOutputStream.getValueHashCode())
                .isEqualTo(valueStoreHashAlgorithm.hash(MemorySegment.ofArray(new byte[0])));
    }

    @Test
    void testIsNullValue_true_emptyString() {
        stagingValueOutputStream.clear();
        stagingValueOutputStream.setTypeId(StringValue.TYPE_ID);
        assertThat(stagingValueOutputStream.isNullValue())
                .isTrue();
    }

    @Test
    void testIsNullValue_false() throws IOException {
        stagingValueOutputStream.clear();
        stagingValueOutputStream.write("foo");
        stagingValueOutputStream.setTypeId(StringValue.TYPE_ID);
        assertThat(stagingValueOutputStream.isNullValue())
                .isFalse();
    }
}
