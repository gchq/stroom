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

package stroom.pipeline.refdata.store.offheapstore.serdes;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.SegmentWriter;
import stroom.pipeline.refdata.store.offheapstore.UID;

/// A [UID]'s bytes are its [UID#UID_ARRAY_LENGTH] unsigned big-endian bytes.
public class UIDSerde implements SegmentSerde<UID> {

    @Override
    public UID read(final SegmentReader reader) {
        return UID.read(reader);
    }

    @Override
    public void write(final SegmentWriter writer, final UID uid) {
        uid.write(writer);
    }

    @Override
    public long initialCapacity() {
        return UID.UID_ARRAY_LENGTH;
    }
}
