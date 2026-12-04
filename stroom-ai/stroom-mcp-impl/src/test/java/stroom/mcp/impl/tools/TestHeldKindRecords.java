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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.sample.ToolJson;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestHeldKindRecords {

    @Test
    void keysOfJsonAnExtractionReadsOutAreFields() {
        // 2026-12-04: words then JSON in a message, read out through extract as event.message.json and its keys
        // through json_fields; the held fields were read before the extractions, so the keys never reached the
        // catalogue's evidence.
        final List<Object> lines = new ArrayList<>();
        for (int n = 0; n < 20; n++) {
            final Map<String, Object> event = new LinkedHashMap<>();
            event.put("logger_name", "web.security.SecurityEventLogger");
            event.put("message", "AUDIT " + ToolJson.dumps(Map.of("actionName", "View case", "userId", "u" + n)));
            lines.add(Map.of("time", "2026-12-04T10:00:00.000Z", "event", event));
        }
        final String text = ToolJson.dumps(lines);
        @SuppressWarnings("unchecked") final Map<String, Object> mapping = (Map<String, Object>) DraftMapping
                .draft(text, "App", null, null, null, null, null).get("mapping");

        final List<Map<String, Object>> unpacked = HeldKindRecords.unpacked(DraftMapping.records(Map.of("s1",
                text), null).records(), mapping);

        assertThat(unpacked).allSatisfy(record -> assertThat(record)
                .containsEntry("event.message.json.actionName", "View case")
                .containsKey("event.message.json"));
    }

    @Test
    void recordsWithNothingHeldAreLeftAsTheyAre() {
        final List<Map<String, Object>> records = new ArrayList<>();
        records.add(new LinkedHashMap<>(Map.of("a", "1", "b", "x")));

        final List<Map<String, Object>> unpacked = HeldKindRecords.unpacked(records, Map.of("input", "json"));

        assertThat(unpacked).containsExactly(Map.of("a", "1", "b", "x"));
    }
}
