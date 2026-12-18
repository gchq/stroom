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

import java.io.InputStream;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Objects;

/// An [InputStream] of a [MemorySegment]'s bytes, for parsers and decoders that read streams, such as
/// FastInfoset or Kryo's `Input`. Reads use the segment's checked accessors, so a segment LMDB
/// returned may only be read while its transaction is open.
public final class SegmentInputStream extends InputStream {

    private final MemorySegment segment;
    private long offset;
    private long mark;

    /// @param segment The bytes to read.
    public SegmentInputStream(final MemorySegment segment) {
        this.segment = Objects.requireNonNull(segment);
    }

    @Override
    public int read() {
        if (offset >= segment.byteSize()) {
            return -1;
        }
        return segment.get(ValueLayout.JAVA_BYTE, offset++) & 0xFF;
    }

    @Override
    public int read(final byte[] bytes, final int from, final int length) {
        Objects.checkFromIndexSize(from, length, bytes.length);
        if (length == 0) {
            return 0;
        }
        final long left = segment.byteSize() - offset;
        if (left <= 0) {
            return -1;
        }
        final int count = (int) Math.min(length, left);
        MemorySegment.copy(segment, ValueLayout.JAVA_BYTE, offset, bytes, from, count);
        offset += count;
        return count;
    }

    @Override
    public long skip(final long count) {
        final long skipped = Math.max(0, Math.min(count, segment.byteSize() - offset));
        offset += skipped;
        return skipped;
    }

    @Override
    public int available() {
        return (int) Math.min(Integer.MAX_VALUE, segment.byteSize() - offset);
    }

    @Override
    public boolean markSupported() {
        return true;
    }

    @Override
    public void mark(final int readLimit) {
        mark = offset;
    }

    @Override
    public void reset() {
        offset = mark;
    }
}
