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
import stroom.lmdb.serde.UnsignedBytes;
import stroom.lmdb.serde.UnsignedBytesInstances;
import stroom.query.language.functions.ValDuration;

import java.time.Duration;
import java.time.Instant;

public class SecondTimeSerde implements TimeSerde {

    // Four bytes gives us approx 140 years from epoch of 1970 so adding offset to 2000
    private static final UnsignedBytes UNSIGNED_BYTES = UnsignedBytesInstances.FOUR;
    // Always offset by year 2000 epoch seconds to give us an extra 30 years.
    private static final long YEAR_2000_EPOCH_SECONDS = 946684800;
    private static final ValDuration TEMPORAL_RESOLUTION = ValDuration.create(Duration.ofSeconds(1));

    @Override
    public void write(final SegmentWriter writer, final Instant instant) {
        writer.writeUnsigned(instant.getEpochSecond() - YEAR_2000_EPOCH_SECONDS, UNSIGNED_BYTES.length());
    }

    @Override
    public Instant read(final SegmentReader reader) {
        return Instant.ofEpochSecond(reader.readUnsigned(UNSIGNED_BYTES.length()) + YEAR_2000_EPOCH_SECONDS);
    }

    @Override
    public int getSize() {
        return UNSIGNED_BYTES.length();
    }

    @Override
    public ValDuration getTemporalResolution() {
        return TEMPORAL_RESOLUTION;
    }
}
