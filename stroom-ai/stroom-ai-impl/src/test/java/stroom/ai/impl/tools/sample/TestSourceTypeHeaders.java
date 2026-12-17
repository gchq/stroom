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

class TestSourceTypeHeaders {

    private static final List<String> KINDS = List.of("firewall", "dns", "proxy");
    private static final List<String> FORMATS = List.of("cef", "key=value", "json lines");

    @Test
    void aHeaderEachOfWhoseValuesPartsShareOneFormatIsOfferedWithWhatTheyHold() {
        final List<SourceTypeHeaders.Header> offered = SourceTypeHeaders.formatBacked(parts(true));

        assertThat(offered).singleElement().satisfies(header -> {
            assertThat(header.field()).isEqualTo("meta:LogType");
            assertThat(header.values()).containsExactlyInAnyOrderElementsOf(KINDS);
            assertThat(header.evidence()).isEqualTo("Parts with LogType = firewall: all cef; = dns: all key=value; "
                                                    + "= proxy: all json lines");
            assertThat(header.valuesSaid()).isEqualTo("firewall 2 parts, dns 2 parts, proxy 2 parts");
            assertThat(header.candidate().field()).isEqualTo("meta:LogType");
            assertThat(header.candidate().counts()).containsEntry("dns", 2);
        });
    }

    @Test
    void aCollectorsHeaderConstantHeaderOrEachPartsOwnIsNeverOffered() {
        // The collector sends every kind (the same mix of formats under each value); the feed is constant; the
        // receipt time is each part's own.
        final List<SourceTypeHeaders.Part> parts = parts(true);

        assertThat(SourceTypeHeaders.formatBacked(parts)).extracting(SourceTypeHeaders.Header::attribute)
                .containsExactly("LogType");
        assertThat(SourceTypeHeaders.described(parts, "collector")).hasValueSatisfying(header -> {
            assertThat(header.formatBacked()).isFalse();
            assertThat(header.evidence()).isEqualTo("Parts with Collector = col-a: cef, key=value, json lines; "
                                                    + "= col-b: cef, key=value, json lines");
        });
        assertThat(SourceTypeHeaders.described(parts, "Feed").orElseThrow().values()).containsExactly("ACME");
        assertThat(SourceTypeHeaders.described(parts, "Missing")).isEmpty();
    }

    @Test
    void aHeaderOverPartsOfOneFormatIsNeverOffered() {
        assertThat(SourceTypeHeaders.formatBacked(parts(false))).isEmpty();
    }

    @Test
    void theFormatsAreWorthReadingOnlyWhereAHeaderOfAFewRepeatedNamesVaries() {
        final List<Map<String, String>> attributes = parts(true).stream().map(SourceTypeHeaders.Part::attributes)
                .toList();

        assertThat(SourceTypeHeaders.worthReading(attributes)).containsExactlyInAnyOrder("LogType", "Collector");
        // Constant, each part's own, or addresses: nothing to read.
        final List<Map<String, String>> none = new ArrayList<>();
        for (int part = 0; part < 6; part++) {
            none.add(Map.of("Feed", "ACME", "GUID", "guid-" + part, "RemoteAddress", "10.0.0." + (part % 2)));
        }
        assertThat(SourceTypeHeaders.worthReading(none)).isEmpty();
        assertThat(SourceTypeHeaders.worthReading(List.of())).isEmpty();
    }

    @Test
    void aHeaderSomePartsLackOrWhosePartsWereNotReadIsJudgedOnThePartsRead() {
        final List<SourceTypeHeaders.Part> parts = new ArrayList<>(parts(true));
        // An unread part aside; a header many parts lack is never offered.
        parts.add(new SourceTypeHeaders.Part(Map.of("LogType", "dns"), null));
        assertThat(SourceTypeHeaders.formatBacked(parts)).extracting(SourceTypeHeaders.Header::attribute)
                .containsExactly("LogType");
        final List<SourceTypeHeaders.Part> lacking = new ArrayList<>(parts(true));
        for (int part = 0; part < 6; part++) {
            lacking.add(new SourceTypeHeaders.Part(Map.of("Feed", "ACME"), "cef"));
        }
        assertThat(SourceTypeHeaders.formatBacked(lacking)).isEmpty();
    }

    // Six parts, a kind of log from a collector each: each kind in its own format, each collector sending every
    // kind; or (formatsDiffer false) every part JSON lines.
    private static List<SourceTypeHeaders.Part> parts(final boolean formatsDiffer) {
        final List<SourceTypeHeaders.Part> parts = new ArrayList<>();
        for (int part = 0; part < 6; part++) {
            final Map<String, String> attributes = new LinkedHashMap<>();
            attributes.put("Feed", "ACME");
            attributes.put("LogType", KINDS.get(part % 3));
            attributes.put("Collector", part < 3
                    ? "col-a"
                    : "col-b");
            attributes.put("ReceivedTime", "2026-12-18T10:0" + part + ":00.000Z");
            parts.add(new SourceTypeHeaders.Part(attributes, formatsDiffer
                    ? FORMATS.get(part % 3)
                    : "json lines"));
        }
        return parts;
    }
}
