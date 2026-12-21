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

package stroom.planb.impl.dao.metric;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.lmdb.serde.UnsignedBytes;
import stroom.planb.impl.serde.count.CountSerde;

import java.lang.foreign.MemorySegment;


public class MetricCountSerde implements CountSerde<Metric> {

    private final UnsignedBytes unsignedBytes;
    private final boolean storeLatestValue;
    private final boolean storeMin;
    private final boolean storeMax;
    private final boolean storeCount;
    private final boolean storeSum;
    private final int length;

    public MetricCountSerde(final UnsignedBytes unsignedBytes,
                            final boolean storeLatestValue,
                            final boolean storeMin,
                            final boolean storeMax,
                            final boolean storeCount,
                            final boolean storeSum) {
        this.unsignedBytes = unsignedBytes;
        this.storeLatestValue = storeLatestValue;
        this.storeMin = storeMin;
        this.storeMax = storeMax;
        this.storeCount = storeCount;
        this.storeSum = storeSum;

        int length = 0;
        if (storeLatestValue) {
            length += unsignedBytes.length();
        }
        if (storeMin) {
            length += unsignedBytes.length();
        }
        if (storeMax) {
            length += unsignedBytes.length();
        }
        if (storeCount) {
            length += unsignedBytes.length();
        }
        if (storeSum) {
            length += unsignedBytes.length();
        }
        this.length = length;
    }

    private void put(final SegmentWriter writer, final long value) {
        writer.writeUnsigned(Math.min(unsignedBytes.maxValue(), value), unsignedBytes.length());
    }

    @Override
    public void put(final MemorySegment segment, final long offset, final long value) {
        final Metric metric = new Metric(
                value,
                value,
                value,
                1,
                value);
        writeMetric(segment, offset, metric);
    }

    @Override
    public void add(final MemorySegment segment, final long offset, final long value) {
        final Metric metric = readMetric(new SegmentReader(segment).offset(offset));
        final Metric combined = new Metric(
                value,
                Math.min(value, metric.min()),
                Math.max(value, metric.max()),
                metric.count() + 1,
                metric.sum() + value);
        writeMetric(segment, offset, combined);
    }

    // Writes a metric over the entry at an offset of a segment.
    private void writeMetric(final MemorySegment segment, final long offset, final Metric metric) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, length);
        writeMetric(writer, metric);
        MemorySegment.copy(writer.toSegment(), 0, segment, offset, writer.offset());
    }

    private Metric readMetric(final SegmentReader reader) {
        final long value = storeLatestValue
                ? reader.readUnsigned(unsignedBytes.length())
                : 0;
        final long min = storeMin
                ? reader.readUnsigned(unsignedBytes.length())
                : Long.MAX_VALUE;
        final long max = storeMax
                ? reader.readUnsigned(unsignedBytes.length())
                : 0;
        final long count = storeCount
                ? reader.readUnsigned(unsignedBytes.length())
                : 0;
        final long sum = storeSum
                ? reader.readUnsigned(unsignedBytes.length())
                : 0;
        return new Metric(value, min, max, count, sum);
    }

    private void writeMetric(final SegmentWriter writer, final Metric metric) {
        if (storeLatestValue) {
            put(writer, metric.value());
        }
        if (storeMin) {
            put(writer, metric.min());
        }
        if (storeMax) {
            put(writer, metric.max());
        }
        if (storeCount) {
            put(writer, metric.count());
        }
        if (storeSum) {
            put(writer, metric.sum());
        }
    }

    @Override
    public long getVal(final SegmentReader reader) {
        return get(reader).value();
    }

    @Override
    public Metric get(final SegmentReader reader) {
        return readMetric(reader);
    }

    @Override
    public void merge(final SegmentReader reader1,
                      final SegmentReader reader2,
                      final SegmentWriter output) {
        final Metric value1 = readMetric(reader1);
        final Metric value2 = readMetric(reader2);
        final Metric combined = new Metric(
                value2.value(),
                Math.min(value1.min(), value2.min()),
                Math.max(value1.max(), value2.max()),
                value1.count() + value2.count(),
                value1.sum() + value2.sum());
        writeMetric(output, combined);
    }

    @Override
    public int length() {
        return length;
    }
}
