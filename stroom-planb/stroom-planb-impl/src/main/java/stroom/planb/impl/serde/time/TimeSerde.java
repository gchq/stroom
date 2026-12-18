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

package stroom.planb.impl.serde.time;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.query.language.functions.Val;

import java.time.Instant;

/// Writes and reads times in a fixed number of bytes.
public interface TimeSerde {

    /// @param writer  Where to write the time, at its offset.
    /// @param instant The time.
    void write(SegmentWriter writer, Instant instant);

    /// @param reader Where to read the time from, at its offset.
    /// @return The time.
    Instant read(SegmentReader reader);

    /// @return How many bytes a time takes.
    int getSize();

    /// @return The resolution times are stored to.
    Val getTemporalResolution();
}
