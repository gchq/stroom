/*
 * Copyright 2016-2026 Crown Copyright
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

package stroom.planb.impl.dao.trace;

import stroom.lmdb.segment.SegmentKryo;
import stroom.pathways.shared.otel.trace.NanoTime;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;

import java.lang.foreign.MemorySegment;
import java.util.function.Consumer;

/**
 * Serde for the fixed-shape {@link TraceStats} value, mirroring {@link TraceRootValueSerde}.
 */
public class TraceStatsSerde {

    private int bufferSize = 64;

    public void write(final TraceStats stats, final Consumer<MemorySegment> consumer) {
        try (final Output output = new Output(bufferSize, -1)) {
            output.writeLong(stats.spanCount());
            output.writeInt(stats.serviceCount());
            writeNanoTime(output, stats.maxEnd());
            output.writeLong(stats.lastActivityMs());
            output.writeInt(stats.depth());
            output.writeLong(stats.spanCountAtLastDepth());
            output.writeBoolean(stats.hasError());
            output.writeBoolean(stats.truncated());
            // Kryo writes the same bytes to a heap Output as it did to a ByteBufferOutput.
            consumer.accept(MemorySegment.ofArray(output.getBuffer()).asSlice(0, output.position()));
            bufferSize = Math.max(bufferSize, output.position());
        }
    }

    public TraceStats read(final MemorySegment segment) {
        try (final Input input = SegmentKryo.input(segment)) {
            final long spanCount = input.readLong();
            final int serviceCount = input.readInt();
            final NanoTime maxEnd = readNanoTime(input);
            final long lastActivityMs = input.readLong();
            final int depth = input.readInt();
            final long spanCountAtLastDepth = input.readLong();
            // The layout carries no version, so these two trailing flags are read only if the value is
            // long enough to hold them; a shorter value yields false for both rather than throwing.
            final boolean hasError = (input.limit() - input.position()) >= 1 && input.readBoolean();
            final boolean truncated = (input.limit() - input.position()) >= 1 && input.readBoolean();
            return new TraceStats(spanCount, serviceCount, maxEnd, lastActivityMs, depth,
                    spanCountAtLastDepth, hasError, truncated);
        }
    }

    private NanoTime readNanoTime(final Input input) {
        return new NanoTime(input.readLong(), input.readInt());
    }

    private void writeNanoTime(final Output output, final NanoTime nanoTime) {
        final NanoTime value = nanoTime == null ? NanoTime.ZERO : nanoTime;
        output.writeLong(value.getSeconds());
        output.writeInt(value.getNanos());
    }
}
