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

import stroom.ai.impl.tools.ToolRefusal;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// A source type field as the user names it, spelt as the records read it.
class TestSourceTypeReadings {

    // Splunk HEC records whose event is a JSON string (seen in user testing, 2026-12-04).
    private static final List<Map<String, Object>> RECORDS = List.of(
            Map.of("sourcetype", "pega", "event", "{\"appender_ref\": \"SECURITY\", \"logger_name\": \"com.x.A\"}"),
            Map.of("sourcetype", "pega", "event", "{\"appender_ref\": \"PEGA\", \"logger_name\": \"com.x.B\"}"));

    @Test
    void aBareOrDottedNameTheRecordsDontHaveIsTheHeldReadingTheyDo() {
        assertThat(SourceTypeReadings.spelt("appender_ref", RECORDS, "arg")).hasValue("event>appender_ref");
        assertThat(SourceTypeReadings.spelt("event.appender_ref", RECORDS, "arg")).hasValue("event>appender_ref");
        assertThat(SourceTypeReadings.spelt("Event.Appender_Ref", RECORDS, "arg")).hasValue("event>appender_ref");
        // The records' own fields as before.
        assertThat(SourceTypeReadings.spelt("SourceType", RECORDS, "arg")).hasValue("sourcetype");
        assertThat(SourceTypeReadings.spelt("nothing", RECORDS, "arg")).isEmpty();
        assertThat(SourceTypeReadings.spelt("other.appender_ref", RECORDS, "arg")).isEmpty();
    }

    @Test
    void aBareNameOfSeveralHeldReadingsIsRefusedNamingThem() {
        // In this order, whatever order the records hold their fields in: named in a stable order (seen in the
        // census lane, 2026-12-04: a record of Map.of named them in its own, random order, and the test failed
        // now and then).
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("event", "{\"name\": \"a\"}");
        record.put("detail", "{\"name\": \"b\"}");
        final List<Map<String, Object>> records = List.of(record);

        assertThatThrownBy(() -> SourceTypeReadings.spelt("name", records, "source_type_field"))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("[detail>name, event>name]");
        assertThat(SourceTypeReadings.spelt("detail.name", records, "arg")).hasValue("detail>name");
    }
}
