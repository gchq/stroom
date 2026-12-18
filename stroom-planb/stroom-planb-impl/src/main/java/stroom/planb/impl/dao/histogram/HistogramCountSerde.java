/*
 * Copyright 2025 Crown Copyright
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

package stroom.planb.impl.dao.histogram;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.lmdb.serde.UnsignedBytes;
import stroom.planb.impl.serde.count.CountSerde;

import java.lang.foreign.MemorySegment;


public class HistogramCountSerde implements CountSerde<Long> {

    private final UnsignedBytes unsignedBytes;

    public HistogramCountSerde(final UnsignedBytes unsignedBytes) {
        this.unsignedBytes = unsignedBytes;
    }

    private long cap(final long value) {
        return Math.min(unsignedBytes.maxValue(), value);
    }

    @Override
    public void put(final MemorySegment segment, final long offset, final long value) {
        Segments.putUnsigned(segment, offset, unsignedBytes.length(), cap(value));
    }

    @Override
    public void add(final MemorySegment segment, final long offset, final long value) {
        final long currentValue = Segments.getUnsigned(segment, offset, unsignedBytes.length());
        put(segment, offset, currentValue + value);
    }

    @Override
    public long getVal(final SegmentReader reader) {
        return get(reader);
    }

    @Override
    public Long get(final SegmentReader reader) {
        return reader.readUnsigned(unsignedBytes.length());
    }

    @Override
    public void merge(final SegmentReader reader1,
                      final SegmentReader reader2,
                      final SegmentWriter output) {
        final long value1 = reader1.readUnsigned(unsignedBytes.length());
        final long value2 = reader2.readUnsigned(unsignedBytes.length());
        output.writeUnsigned(cap(value1 + value2), unsignedBytes.length());
    }

    @Override
    public int length() {
        return unsignedBytes.length();
    }
}
