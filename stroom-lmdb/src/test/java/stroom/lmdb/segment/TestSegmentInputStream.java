/*
 * Copyright 2026 Crown Copyright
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

package stroom.lmdb.segment;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.MemorySegment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSegmentInputStream {

    @Test
    void testReads() throws IOException {
        final byte[] bytes = {1, 2, (byte) 0xFF, 4, 5};
        try (final InputStream inputStream = new SegmentInputStream(MemorySegment.ofArray(bytes))) {
            assertThat(inputStream.available())
                    .isEqualTo(5);
            assertThat(inputStream.read())
                    .isEqualTo(1);

            final byte[] buffer = new byte[10];
            assertThat(inputStream.read(buffer, 2, 2))
                    .isEqualTo(2);
            assertThat(buffer[2])
                    .isEqualTo((byte) 2);
            assertThat(buffer[3])
                    .isEqualTo((byte) 0xFF);

            inputStream.mark(0);
            assertThat(inputStream.skip(100))
                    .isEqualTo(2);
            assertThat(inputStream.read())
                    .isEqualTo(-1);
            assertThat(inputStream.read(buffer, 0, 3))
                    .isEqualTo(-1);
            assertThat(inputStream.read(buffer, 0, 0))
                    .isZero();

            inputStream.reset();
            assertThat(inputStream.readAllBytes())
                    .containsExactly(4, 5);
        }
    }

    @Test
    void testUnsignedByte() throws IOException {
        try (final InputStream inputStream = new SegmentInputStream(MemorySegment.ofArray(new byte[]{-1}))) {
            assertThat(inputStream.read())
                    .isEqualTo(255);
        }
    }

    @Test
    void testBadRange() throws IOException {
        try (final InputStream inputStream = new SegmentInputStream(MemorySegment.ofArray(new byte[4]))) {
            assertThatThrownBy(() -> inputStream.read(new byte[2], 1, 2))
                    .isInstanceOf(IndexOutOfBoundsException.class);
        }
    }
}
