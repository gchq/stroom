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

package stroom.planb.impl.dao;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.planb.impl.serde.valtime.InsertTimeSerde;
import stroom.util.date.DateUtil;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

public class TestInsertTimeSerde {

    @Test
    void test() {
        final InsertTimeSerde serde = new InsertTimeSerde();
        Instant in = DateUtil.parseNormalDateTimeStringToInstant("2025-01-01T00:00:00.000Z");
        SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, serde.getSize());
        serde.write(writer, in);
        assertThat(writer.toSegment().byteSize()).isEqualTo(serde.getSize());
        Instant out = serde.read(new SegmentReader(writer.toSegment()));
        assertThat(out).isEqualTo(in);

        in = DateUtil.parseNormalDateTimeStringToInstant("2026-01-01T00:00:00.000Z");
        writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, serde.getSize());
        serde.write(writer, in);
        out = serde.read(new SegmentReader(writer.toSegment()));
        assertThat(out).isEqualTo(in);
    }
}
