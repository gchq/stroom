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

package stroom.planb.impl.serde.valtime;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.time.Instant;
import java.util.function.Consumer;

public class StringValTimeSerde implements ValTimeSerde {

    private final TimeSerde timeSerde;

    public StringValTimeSerde(final TimeSerde timeSerde) {
        this.timeSerde = timeSerde;
    }

    @Override
    public ValTime read(final Txn txn, final MemorySegment segment) {
        final long valLength = segment.byteSize() - timeSerde.getSize();
        final Val val = ValString.create(new SegmentReader(segment.asSlice(0, valLength)).readUtf8Rest());
        final Instant insertTime = timeSerde.read(new SegmentReader(segment.asSlice(valLength,
                timeSerde.getSize())));
        return new ValTime(val, insertTime);
    }

    @Override
    public void write(final Txn txn, final ValTime value, final Consumer<MemorySegment> consumer) {
        final byte[] bytes = ValSerdeUtil.getBytes(value.val());
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, bytes.length + timeSerde.getSize());
        writer.writeBytes(bytes);
        timeSerde.write(writer, value.insertTime());
        consumer.accept(writer.toSegment());
    }
}
