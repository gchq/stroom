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

/// One entry of an iteration, as [ByteBuffer]s over LMDB's memory map. Unlike lmdbjava's reused
/// `KeyVal` holder, each entry is its own object, so it still names the same entry after the
/// iteration moves on. Its buffers are valid until the transaction ends and are read-only.
public final class BufferKeyVal {

    private final MemorySegment keySegment;
    private final MemorySegment valSegment;
    private ByteBuffer key;
    private ByteBuffer val;

    /// @param keySegment The entry's key, not null.
    /// @param valSegment The entry's value, not null.
    public BufferKeyVal(final MemorySegment keySegment, final MemorySegment valSegment) {
        this.keySegment = keySegment;
        this.valSegment = valSegment;
    }

    /// @return The key, a read-only buffer, the same instance on each call.
    public ByteBuffer key() {
        if (key == null) {
            key = keySegment.asByteBuffer();
        }
        return key;
    }

    /// @return The value, a read-only buffer, the same instance on each call.
    public ByteBuffer val() {
        if (val == null) {
            val = valSegment.asByteBuffer();
        }
        return val;
    }

    /// @return The key as lmdbjava returned it.
    public MemorySegment keySegment() {
        return keySegment;
    }

    /// @return The value as lmdbjava returned it.
    public MemorySegment valSegment() {
        return valSegment;
    }

    @Override
    public String toString() {
        return "BufferKeyVal{key=" + keySegment.byteSize() + " bytes, val=" + valSegment.byteSize() + " bytes}";
    }
}
