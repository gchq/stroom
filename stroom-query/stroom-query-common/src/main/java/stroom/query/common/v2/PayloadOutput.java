/*
 * Copyright 2021 Crown Copyright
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

import com.esotericsoftware.kryo.KryoException;
import com.esotericsoftware.kryo.io.Output;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/// A Kryo output to a growable heap array, which can also copy in the bytes of a [MemorySegment].
public class PayloadOutput extends Output {

    public PayloadOutput(final int bufferSize) {
        super(bufferSize, -1);
    }

    /// Writes all the bytes of a segment.
    ///
    /// @param segment The bytes to write, on the heap or in native memory.
    /// @throws KryoException If the output cannot grow to hold them.
    public void writeSegment(final MemorySegment segment) throws KryoException {
        final int count = Math.toIntExact(segment.byteSize());
        require(count);
        MemorySegment.copy(segment, ValueLayout.JAVA_BYTE, 0, buffer, position, count);
        position += count;
    }

    /// Gets the bytes written so far, without copying them.
    ///
    /// @return A heap segment over the output's buffer, as long as what has been written. Writing more
    /// may move or overwrite the buffer, so take this only once writing is done.
    public MemorySegment toSegment() {
        return MemorySegment.ofArray(buffer).asSlice(0, position);
    }
}
