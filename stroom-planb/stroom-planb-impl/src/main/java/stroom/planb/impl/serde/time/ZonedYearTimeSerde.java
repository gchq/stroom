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
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

public class ZonedYearTimeSerde implements TimeSerde {

    // Two bytes gives us approx 184 years from epoch of 1970
    private static final UnsignedBytes UNSIGNED_BYTES = UnsignedBytesInstances.ONE;
    private static final Val TEMPORAL_RESOLUTION = ValString.create("PT1Y");

    private final ZoneId zone;

    public ZonedYearTimeSerde(final ZoneId zone) {
        this.zone = zone;
    }

    @Override
    public void write(final SegmentWriter writer, final Instant instant) {
        final LocalDate localDate = LocalDate.ofInstant(instant, zone);
        writeLocalDate(writer, localDate);
    }

    public void writeLocalDate(final SegmentWriter writer, final LocalDate localDate) {
        writer.writeUnsigned(localDate.getYear() - 2000, UNSIGNED_BYTES.length());
    }

    @Override
    public Instant read(final SegmentReader reader) {
        final LocalDate localDate = readLocalDate(reader);
        return localDate.atStartOfDay(zone).toInstant();
    }

    public LocalDate readLocalDate(final SegmentReader reader) {
        return LocalDate.of((int) (reader.readUnsigned(UNSIGNED_BYTES.length()) + 2000), 1, 1);
    }

    @Override
    public int getSize() {
        return UNSIGNED_BYTES.length();
    }

    @Override
    public Val getTemporalResolution() {
        return TEMPORAL_RESOLUTION;
    }
}
