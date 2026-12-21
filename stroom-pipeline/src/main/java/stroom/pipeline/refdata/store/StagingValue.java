/*
 * Copyright 2023 Crown Copyright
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

/**
 * <pre>{@code
 * <type ID byte><hash code long><value bytes................>
 * }</pre>
 */
public interface StagingValue extends RefDataValue {

    int TYPE_ID_OFFSET = 0;
    int VALUE_HASH_OFFSET = TYPE_ID_OFFSET + Byte.BYTES;
    int VALUE_OFFSET = VALUE_HASH_OFFSET + Long.BYTES;
    int META_LENGTH = Byte.BYTES + Long.BYTES;

    /**
     * @return The hash of the value part, as held in the staging value.
     */
    long getValueHashCode();

    /**
     * @return The type of the value.
     */
    byte getTypeId();

    /**
     * @return The size of the whole staging value, in bytes.
     */
    int size();

    /// @return The value part, without the type and hash, sharing this staging value's memory.
    MemorySegment getValueBytes();

    /// @return The whole staging value: type, hash and value.
    MemorySegment getFullBytes();

    /// @return A copy on the heap, independent of this value's memory and lifetime.
    StagingValue copy();
}
