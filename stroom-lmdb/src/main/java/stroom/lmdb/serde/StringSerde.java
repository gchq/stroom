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

package stroom.lmdb.serde;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.SegmentWriter;


public class StringSerde implements SegmentSerde<String> {

    /// Writes the string as UTF-8, with no length or terminator, so it must be the last thing written.
    @Override
    public void write(final SegmentWriter writer, final String str) {
        writer.writeUtf8(str);
    }

    /// Reads the rest of the reader as UTF-8.
    @Override
    public String read(final SegmentReader reader) {
        return reader.readUtf8Rest();
    }
}
