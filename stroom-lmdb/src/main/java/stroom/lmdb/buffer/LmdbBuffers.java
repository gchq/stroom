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

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;

/// Converts between the [ByteBuffer]s Stroom's LMDB code uses and the [MemorySegment]s lmdbjava
/// takes and returns. Neither direction copies: each shares the other's memory.
public final class LmdbBuffers {

    private LmdbBuffers() {
        // Static methods only.
    }

    /// A segment over the buffer's remaining bytes, from its position to its limit, sharing its
    /// memory. The segment's size is fixed now: later changes to the buffer's position or limit do
    /// not change it. A direct buffer gives a native segment, which lmdbjava passes to LMDB as is;
    /// a heap buffer gives a heap segment, which lmdbjava copies first.
    ///
    /// @param buffer The buffer, not null.
    /// @return A segment of the buffer's remaining bytes.
    public static MemorySegment segment(final ByteBuffer buffer) {
        return MemorySegment.ofBuffer(buffer);
    }

    /// A direct, big-endian buffer over the whole segment, sharing its memory. A segment lmdbjava
    /// returns points into LMDB's memory map and is read-only, so the buffer is too. The buffer is
    /// only valid while the segment is: for a value LMDB returns, until its transaction ends.
    ///
    /// @param segment The segment, or null.
    /// @return A buffer over the segment, or null if the segment is null.
    public static ByteBuffer buffer(final MemorySegment segment) {
        return segment == null
                ? null
                : segment.asByteBuffer();
    }
}
