/*
 * Copyright 2016 Crown Copyright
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

package stroom.pipeline.refdata.store.offheapstore;

import stroom.lmdb.segment.Segments;

import java.lang.foreign.MemorySegment;
import java.util.Objects;

/// A value's bytes together with its type id.
public class TypedSegment {

    private final byte typeId;
    private final MemorySegment segment;

    /// @param typeId  The value's type.
    /// @param segment The value's bytes.
    public TypedSegment(final byte typeId, final MemorySegment segment) {
        this.typeId = typeId;
        this.segment = Objects.requireNonNull(segment);
    }

    /// @return The value's type.
    public byte getTypeId() {
        return typeId;
    }

    /// @return The value's bytes.
    public MemorySegment getSegment() {
        return segment;
    }

    @Override
    public String toString() {
        return "TypedSegment{" +
                "typeId=" + typeId +
                ", segment=" + Segments.info(segment) +
                '}';
    }
}
