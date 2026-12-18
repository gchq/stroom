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


import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Objects;

public class BasicValueStoreHashAlgorithmImpl implements ValueStoreHashAlgorithm {

    // The hash of no bytes, as the loop below gives it.
    private static final long NULL_HASH = 1;

    @Override
    public long hash(final MemorySegment bytes) {
        Objects.requireNonNull(bytes);
        if (bytes.byteSize() == 0) {
            return NULL_HASH;
        } else {
            // The same as Arrays.hashCode(byte[]), so the same as ByteBufferUtils.basicHashCode
            int hash = 1;
            final long size = bytes.byteSize();
            for (long i = 0; i < size; i++) {
                hash = 31 * hash + bytes.get(ValueLayout.JAVA_BYTE, i);
            }
            return hash;
        }
    }
}
