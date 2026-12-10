/*
 * Copyright 2026 Crown Copyright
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

package stroom.ai.impl.tools.processing;

import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.ProcessorFilterTracker;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

class TestProcessorFilterAccess {

    private static final long FROM_MS = Instant.parse("2026-11-20T14:00:00Z").toEpochMilli();
    private static final long POLLED_MS = Instant.parse("2026-11-21T00:30:00Z").toEpochMilli();
    private static final ToolTimeZone SYDNEY = new ToolTimeZone(ZoneId.of("Australia/Sydney"),
            ToolTimeZone.Source.PREFERENCE, null);

    @Test
    void aFiltersTimesAreShownInTheZone() {
        final ProcessorFilter filter = filter();

        assertThat(ProcessorFilterAccess.selection(filter, SYDNEY))
                .isEqualTo("all streams, created on or after 2026-11-21T01:00:00.000+11:00");
        assertThat(ProcessorFilterAccess.status(filter, SYDNEY))
                .endsWith("last polled 2026-11-21T11:30:00.000+11:00");
        assertThat(ProcessorFilterAccess.hasTimes(filter)).isTrue();
    }

    @Test
    void inUtcTheyAreAsStroomWritesThem() {
        assertThat(ProcessorFilterAccess.selection(filter(), ToolTimeZone.UTC))
                .isEqualTo("all streams, created on or after 2026-11-20T14:00:00.000Z");
    }

    @Test
    void aFilterWithoutTimesHasNone() {
        final ProcessorFilter filter = ProcessorFilter.builder().id(1).enabled(true).build();

        assertThat(ProcessorFilterAccess.hasTimes(filter)).isFalse();
        assertThat(ProcessorFilterAccess.selection(filter, SYDNEY)).isEqualTo("all streams");
    }

    private static ProcessorFilter filter() {
        return ProcessorFilter.builder()
                .id(1)
                .enabled(true)
                .minMetaCreateTimeMs(FROM_MS)
                .processorFilterTracker(ProcessorFilterTracker.builder().lastPollMs(POLLED_MS).build())
                .build();
    }
}
