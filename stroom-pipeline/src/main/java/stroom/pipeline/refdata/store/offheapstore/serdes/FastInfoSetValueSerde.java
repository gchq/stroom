/*
 * Copyright 2018 Crown Copyright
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
import stroom.lmdb.segment.SegmentWriter;
import stroom.pipeline.refdata.store.FastInfosetValue;
import stroom.pipeline.refdata.store.RefDataValue;
import stroom.util.logging.LogUtil;

/// A [FastInfosetValue]'s bytes are the FastInfoset bytes, as they are.
public class FastInfoSetValueSerde implements RefDataValueSerde {

    /// Reads the rest of the reader, keeping the bytes rather than copying them.
    @Override
    public RefDataValue read(final SegmentReader reader) {
        return new FastInfosetValue(reader.readRest());
    }

    @Override
    public void write(final SegmentWriter writer, final RefDataValue refDataValue) {
        if (refDataValue instanceof final FastInfosetValue fastInfosetValue) {
            writer.writeBytes(fastInfosetValue.getBytes());
        } else {
            throw new RuntimeException(LogUtil.message("Unable to cast {} to {}",
                    refDataValue.getClass().getCanonicalName(),
                    FastInfosetValue.class.getCanonicalName()));
        }
    }
}
