/*
 * Copyright 2020 Crown Copyright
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

package stroom.pipeline.refdata.store;

import stroom.lmdb.segment.SegmentHashing;

import net.openhft.hashing.LongHashFunction;

import java.lang.foreign.MemorySegment;
import java.util.Objects;

public class XxHashValueStoreHashAlgorithm implements ValueStoreHashAlgorithm {

    private static final long NULL_HASH = LongHashFunction.xx().hashVoid();

    // Hashes through the segment's checked accessors rather than by address, giving the same hashes
    // as LongHashFunction.xx() on the same bytes, which reference stores persist.
    @Override
    public long hash(final MemorySegment bytes) {
        Objects.requireNonNull(bytes);
        if (bytes.byteSize() == 0) {
            return NULL_HASH;
        } else {
            return SegmentHashing.xx(bytes);
        }
    }
}
