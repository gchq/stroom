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

package stroom.planb.impl.serde;

import stroom.pathways.shared.otel.trace.NanoTime;
import stroom.planb.impl.dao.trace.NanoTimeUtil;
import stroom.planb.impl.serde.trace.MockLookupSerde;
import stroom.planb.impl.serde.trace.SpanValue;
import stroom.planb.impl.serde.trace.SpanValueSerde;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

public class TestSpanValueSerde {

    @Test
    void test() {
        final SpanValueSerde serde = new SpanValueSerde(new MockLookupSerde());
        SpanDataLoaderTestUtil.load(span -> {

            final NanoTime insertTime = NanoTimeUtil.now();
            final SpanValue in = SpanValue
                    .builder()
                    .insertTime(insertTime)
                    .traceState(span.getTraceState() == null
                            ? ""
                            : span.getTraceState())
                    .flags(span.getFlags())
                    .name(span.getName())
                    .kind(span.getKind())
                    .startTimeUnixNano(span.getStartTimeUnixNano())
                    .endTimeUnixNano(span.getEndTimeUnixNano())
                    .attributes(span.getAttributes())
                    .droppedAttributesCount(span.getDroppedAttributesCount())
                    .events(span.getEvents())
                    .droppedEventsCount(span.getDroppedEventsCount())
                    .links(span.getLinks())
                    .droppedLinksCount(span.getDroppedLinksCount())
                    .status(span.getStatus().copy().message("").build())
                    .build();
//                                    final String js = JsonUtil.writeValueAsString(in);
//                                    final byte[] bytes = js.getBytes(StandardCharsets.UTF_8);
            serde.write(null, in, segment -> {
                assertThat(serde.usesLookup(segment)).isFalse();
                final SpanValue out = serde.read(null, segment);
                assertThat(out).isEqualTo(in);
            });
        });
    }
}
