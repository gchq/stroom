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
import stroom.lmdb.segment.Segments;
import stroom.lmdb.serde.StringSerde;
import stroom.pipeline.refdata.store.RefDataValue;
import stroom.pipeline.refdata.store.StringValue;
import stroom.util.logging.LogUtil;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/// A [StringValue]'s bytes are its text as UTF-8.
public class StringValueSerde implements RefDataValueSerde {

    private final StringSerde stringSerde;

    StringValueSerde() {
        this.stringSerde = new StringSerde();
    }

    @Override
    public RefDataValue read(final SegmentReader reader) {
        return new StringValue(stringSerde.read(reader));
    }

    @Override
    public void write(final SegmentWriter writer, final RefDataValue refDataValue) {
        if (refDataValue instanceof final StringValue stringValue) {
            stringSerde.write(writer, stringValue.getValue());
        } else {
            throw new RuntimeException(LogUtil.message("Unable to cast {} to {}",
                    refDataValue.getClass().getCanonicalName(), StringValue.class.getCanonicalName()));
        }
    }

    /// @param bytes A string value's bytes.
    /// @return The text.
    public static String extractValue(final MemorySegment bytes) {
        return new String(Segments.toBytes(bytes), StandardCharsets.UTF_8);
    }

    /// @param stringValue A string value.
    /// @return Its bytes.
    public static byte[] toBytes(final StringValue stringValue) {
        Objects.requireNonNull(stringValue);
        return stringValue.getValue().getBytes(StandardCharsets.UTF_8);
    }
}
