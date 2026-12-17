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

package stroom.ai.impl.tools.sample;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// What tells a source type field candidate's values apart: the fields and message formats only some of its values'
/// records have.
class TestSourceTypeEvidence {

    @Test
    @SuppressWarnings("unchecked")
    void fieldsAndMessageFormatsOnlySomeValuesHaveAreGroupedByThoseValues() {
        final List<Map<String, Object>> records = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            final String source = List.of("SharePoint", "OneDrive", "Exchange").get(i % 3);
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("Workload", source);
            record.put("UserId", "u" + i);
            if (!"Exchange".equals(source)) {
                record.put("ObjectId", "/sites/x/" + i);
                record.put("SiteUrl", "https://x/" + i);
            } else {
                record.put("message", "<Mail><Subject>s" + i + "</Subject></Mail>");
            }
            records.add(record);
        }

        final SourceTypeEvidence evidence = SourceTypeEvidence.of(records, "Workload");

        assertThat(evidence.found()).isTrue();
        assertThat(evidence.fields()).hasSize(2);
        assertThat(evidence.fields().getFirst().values()).containsExactlyInAnyOrder("SharePoint", "OneDrive");
        assertThat(evidence.fields().getFirst().names()).containsExactly("ObjectId", "SiteUrl");
        assertThat(evidence.fields().get(1).values()).containsExactly("Exchange");
        assertThat(evidence.fields().get(1).names()).containsExactly("message");
        // A record with no message has no format: only Exchange's XML is said.
        assertThat(evidence.formats()).singleElement().satisfies(group -> {
            assertThat(group.values()).containsExactly("Exchange");
            assertThat(group.names()).containsExactly("xml Mail");
        });
        assertThat(evidence.said()).startsWith("Told apart by: ObjectId, SiteUrl only in ")
                .contains("message only in Exchange", "xml Mail messages only in Exchange").endsWith(".");
        final Map<String, Object> json = (Map<String, Object>) evidence.json();
        assertThat(json).containsOnlyKeys("fields_only_in", "message_formats_only_in");
    }

    @Test
    void aFieldUnderHalfOfAValuesRecordsHaveSaysNothing() {
        final List<Map<String, Object>> records = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            final Map<String, Object> record = new LinkedHashMap<>();
            final boolean security = i % 2 == 0;
            record.put("source", security
                    ? "Security"
                    : "Database");
            // A field in a fifth of Security's records and none of Database's: neither Security's nor not.
            if (security && i % 10 == 0) {
                record.put("rare", "x");
            }
            records.add(record);
        }

        final SourceTypeEvidence evidence = SourceTypeEvidence.of(records, "source");

        assertThat(evidence.found()).isFalse();
        assertThat(evidence.said()).isEmpty();
        assertThat(evidence.json()).asString().startsWith("none:");
    }

    @Test
    void oneValueHasNothingToTellApart() {
        final List<Map<String, Object>> records = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("source", "Security");
            record.put("field" + (i % 2), "x");
            records.add(record);
        }
        records.add(null);

        assertThat(SourceTypeEvidence.of(records, "source").found()).isFalse();
    }

    @Test
    void manyFieldsAreCutInTheFormLineAndGivenTheAgentUpToItsLimit() {
        final List<Map<String, Object>> records = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            final Map<String, Object> record = new LinkedHashMap<>();
            final boolean wide = i % 2 == 0;
            record.put("source", wide
                    ? "Wide"
                    : "Narrow");
            if (wide) {
                for (int f = 0; f < 10; f++) {
                    record.put("f" + f, "v");
                }
            }
            records.add(record);
        }

        final SourceTypeEvidence evidence = SourceTypeEvidence.of(records, "source");

        assertThat(evidence.said()).isEqualTo("Told apart by: f0, f1, f2, +7 more only in Wide.");
        // As a table's cell shows it.
        assertThat(evidence.listed()).isEqualTo("f0, f1, f2, +7 more only in Wide");
        assertThat(String.valueOf(evidence.json())).contains("more=2");
    }
}
