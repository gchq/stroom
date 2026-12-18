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
import stroom.query.language.functions.ValDuration;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

public class ZonedHourTimeSerde implements TimeSerde {

    private static final UnsignedBytes UNSIGNED_BYTES = UnsignedBytesInstances.ONE;
    private static final Val TEMPORAL_RESOLUTION = ValDuration.create(Duration.ofHours(1));

    private final ZonedDayTimeSerde zonedDayTimeSerde;
    private final ZoneId zone;

    public ZonedHourTimeSerde(final ZoneId zone) {
        this.zone = zone;
        zonedDayTimeSerde = new ZonedDayTimeSerde(zone);
    }

    @Override
    public void write(final SegmentWriter writer, final Instant instant) {
        final ZonedDateTime zonedDateTime = ZonedDateTime.ofInstant(instant, zone);
        // Write date
        zonedDayTimeSerde.writeLocalDate(writer, zonedDateTime.toLocalDate());
        // Write hour
        writer.writeUnsigned(zonedDateTime.getHour(), UNSIGNED_BYTES.length());
    }

    @Override
    public Instant read(final SegmentReader reader) {
        // Read date
        final LocalDate localDate = zonedDayTimeSerde.readLocalDate(reader);
        // Read hour
        final long hour = reader.readUnsigned(UNSIGNED_BYTES.length());
        return localDate.atStartOfDay(zone).plusHours(hour).toInstant();
    }

    @Override
    public int getSize() {
        return zonedDayTimeSerde.getSize() + 1;
    }

    @Override
    public Val getTemporalResolution() {
        return TEMPORAL_RESOLUTION;
    }
}
