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

package stroom.lmdb.buffer;

import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;

import static org.assertj.core.api.Assertions.assertThat;

class TestBufferKeyVal {

    @Test
    void buffersAreViewsOfTheSegmentsMadeOnce() {
        final MemorySegment key = MemorySegment.ofArray(new byte[]{1, 2});
        final MemorySegment val = MemorySegment.ofArray(new byte[]{3, 4, 5});
        final BufferKeyVal keyVal = new BufferKeyVal(key, val);

        final ByteBuffer keyBuffer = keyVal.key();
        assertThat(keyBuffer.remaining()).isEqualTo(2);
        assertThat(keyBuffer.get(1)).isEqualTo((byte) 2);
        assertThat(keyVal.key()).isSameAs(keyBuffer);

        final ByteBuffer valBuffer = keyVal.val();
        assertThat(valBuffer.remaining()).isEqualTo(3);
        assertThat(keyVal.val()).isSameAs(valBuffer);

        assertThat(keyVal.keySegment()).isSameAs(key);
        assertThat(keyVal.valSegment()).isSameAs(val);
        assertThat(keyVal.toString()).contains("2 bytes").contains("3 bytes");
    }
}
