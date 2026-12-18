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

import com.esotericsoftware.kryo.io.ByteBufferInput;
import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;

import java.lang.foreign.MemorySegment;

/// Kryo input and output over [MemorySegment]s. Neither takes a raw address, which a segment LMDB
/// returns with lmdbjava's checks on does not allow: use these in place of Kryo's
/// `UnsafeByteBufferInput` and `UnsafeByteBufferOutput` for LMDB data.
public final class SegmentKryo {

    private static final int OUTPUT_BUFFER_BYTES = 256;

    private SegmentKryo() {
        // Static methods only.
    }

    /// @param segment The bytes to read.
    /// @return A Kryo input reading the segment in place, through a `ByteBuffer` view and its
    /// checked accessors.
    public static Input input(final MemorySegment segment) {
        return new ByteBufferInput(segment.asByteBuffer());
    }

    /// @param writer Where the bytes go. Flush or close the output before taking the writer's segment.
    /// @return A Kryo output writing to the writer.
    public static Output output(final SegmentWriter writer) {
        return new Output(writer.asOutputStream(), OUTPUT_BUFFER_BYTES);
    }
}
