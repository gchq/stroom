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

package stroom.planb.impl.serde.keyprefix;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.query.language.functions.Val;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public abstract class SimpleKeyPrefixSerde implements KeyPrefixSerde {

    private final int length;

    public SimpleKeyPrefixSerde(final int prefixLength) {
        length = prefixLength;
    }

    abstract Val readPrefix(final SegmentReader reader);

    abstract void writePrefix(final Val val, final SegmentWriter writer);

    @Override
    public KeyPrefix read(final Txn txn, final MemorySegment segment) {
        final Val prefix = readPrefix(new SegmentReader(segment));
        return KeyPrefix.create(prefix);
    }

    @Override
    public void write(final Txn txn, final KeyPrefix key, final Consumer<MemorySegment> consumer) {
        consumer.accept(toSegment(key));
    }

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final KeyPrefix key,
                             final Function<Optional<MemorySegment>, R> function) {
        return function.apply(Optional.of(toSegment(key)));
    }

    private MemorySegment toSegment(final KeyPrefix key) {
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, length);
        writePrefix(key.getVal(), writer);
        return writer.toSegment();
    }
}
