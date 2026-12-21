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

package stroom.pipeline.refdata.store.offheapstore.serdes;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.pipeline.refdata.store.NullValue;
import stroom.pipeline.refdata.store.RefDataValue;
import stroom.util.logging.LogUtil;

/// A [NullValue] has no bytes.
public class NullValueSerde implements RefDataValueSerde {

    NullValueSerde() {
    }

    @Override
    public RefDataValue read(final SegmentReader reader) {
        if (reader.hasRemaining()) {
            throw new RuntimeException(LogUtil.message("Expecting no bytes for a null value, found {}",
                    reader.remaining()));
        }
        return NullValue.getInstance();
    }

    @Override
    public void write(final SegmentWriter writer, final RefDataValue refDataValue) {
        // Nothing to write
    }
}
