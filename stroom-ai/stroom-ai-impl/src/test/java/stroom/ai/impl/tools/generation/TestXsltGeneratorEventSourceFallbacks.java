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

package stroom.ai.impl.tools.generation;

import stroom.ai.impl.tools.sample.SourceTypeRows;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// An EventSource answer read in the order the user gave it: a record field, else a stream meta header, else a plain
/// value (`field:host|meta:Hostname|unknown`, written as `field`, `meta_fallback` and `default`), in a feed's own
/// mapping, in its common module, and in a group's own mapping.
class TestXsltGeneratorEventSourceFallbacks extends XsltRuns {

    private static final String HOST_NAME = "EventSource/Device/HostName";
    private static final String HEADER = "Hostname";
    private static final String HEADER_VALUE = "from-header";
    private static final String FALLBACK = "unknown";
    private static final String COMMON_HREF = "uuid='c0000000-0000-0000-0000-000000000001', name='APP common'";
    private static final String HELPERS_HREF = "uuid='c0000000-0000-0000-0000-000000000002', name='APP helpers'";
    // The entry EventSourceForm.Answer writes for field:host|meta:Hostname|unknown.
    private static final Map<String, Object> FIELD_HEADER_VALUE = Map.of("path", HOST_NAME, "field", "host",
            "meta_fallback", List.of(HEADER), "default", FALLBACK);
    // The entry it writes for meta:Hostname|unknown.
    private static final Map<String, Object> HEADER_VALUE_ONLY = Map.of("path", HOST_NAME, "meta", HEADER,
            "default", FALLBACK);

    @Test
    void aFieldElseAHeaderElseAValueTriesTheHeaderBeforeTheValue() {
        final XsltGenerator.Generated generated = generate(FIELD_HEADER_VALUE);

        // The field where it is filled; the header where the field is empty and the part carries it; the value
        // where neither gives one.
        assertThat(hostNames(generated.xslt(), Map.of(), Map.of(HEADER, HEADER_VALUE)))
                .as(generated.xslt())
                .containsExactly("app01", HEADER_VALUE);
        assertThat(hostNames(generated.xslt(), Map.of(), Map.of()))
                .as(generated.xslt())
                .containsExactly("app01", FALLBACK);
    }

    @Test
    void aHeaderElseAValueTakesTheValueWhereThePartCarriesNoHeader() {
        final XsltGenerator.Generated generated = generate(HEADER_VALUE_ONLY);

        assertThat(hostNames(generated.xslt(), Map.of(), Map.of(HEADER, HEADER_VALUE)))
                .containsExactly(HEADER_VALUE, HEADER_VALUE);
        assertThat(hostNames(generated.xslt(), Map.of(), Map.of())).containsExactly(FALLBACK, FALLBACK);
    }

    @Test
    void aFieldElseAHeaderAloneAndAFieldElseAValueAloneAreAsBefore() {
        final XsltGenerator.Generated header = generate(Map.of("path", HOST_NAME, "field", "host",
                "meta_fallback", List.of(HEADER)));
        final XsltGenerator.Generated value = generate(Map.of("path", HOST_NAME, "field", "host", "default",
                FALLBACK));

        assertThat(hostNames(header.xslt(), Map.of(), Map.of(HEADER, HEADER_VALUE)))
                .containsExactly("app01", HEADER_VALUE);
        assertThat(hostNames(value.xslt(), Map.of(), Map.of(HEADER, HEADER_VALUE)))
                .containsExactly("app01", FALLBACK);
        assertThat(value.xslt()).doesNotContain("stroom:meta('" + HEADER + "')");
    }

    @Test
    void theCommonModulesAnswerTriesTheHeaderBeforeTheValue() {
        for (final Map<String, Object> entry : List.of(FIELD_HEADER_VALUE, HEADER_VALUE_ONLY)) {
            assertGroupsHostNames(entry, true);
        }
    }

    @Test
    void aGroupsOwnAnswerTriesTheHeaderBeforeTheValue() {
        for (final Map<String, Object> entry : List.of(FIELD_HEADER_VALUE, HEADER_VALUE_ONLY)) {
            assertGroupsHostNames(entry, false);
        }
    }

    // A group importing the feed's common module, Device/HostName's entry in the module or in the group's own
    // mapping, run on a part carrying the header and on one carrying none.
    private static void assertGroupsHostNames(final Map<String, Object> entry, final boolean inModule) {
        final List<Object> moduleCommon = new ArrayList<>(List.of(
                Map.of("path", "EventSource/System/Name", "value", "APP"),
                Map.of("path", "EventSource/System/Environment", "value", "Prod")));
        final List<Object> groupCommon = new ArrayList<>(List.of(
                Map.of("path", "EventTime/TimeCreated", "field", "time"),
                Map.of("path", "EventSource/Generator", "value", "app")));
        if (inModule) {
            moduleCommon.add(entry);
        } else {
            groupCommon.add(entry);
        }
        final Map<String, Object> common = new LinkedHashMap<>();
        common.put("input", "data_splitter");
        common.put("common", moduleCommon);
        common.put("events", List.of(Map.of("name", "common")));
        common.put("module", Map.of("kind", "common", "name", "APP", "mode", "app_common", "helpers",
                HELPERS_HREF));
        final TranslationMapping module = TranslationMapping.fromJson(common);
        final XsltGenerator.Generated commonXslt = XsltGenerator.generate(module, GenerationFixtures.SCHEMA,
                "4.1.0");
        assertThat(commonXslt.problems()).isEmpty();
        final Map<String, Object> own = new LinkedHashMap<>();
        own.put("input", "data_splitter");
        own.put("common", groupCommon);
        final Map<String, Object> line = GenerationFixtures.json("""
                {"name": "line", "allow_unknown": "a test",
                 "fields": [{"path": "EventDetail/TypeId", "field": "action"},
                            {"path": "EventDetail/Unknown/Data", "data_name": "user", "field": "user"}]}""");
        own.put("events", List.of(line));
        final TranslationMapping group = TranslationMapping.fromJson(own)
                .withModule(new SourceTypeModule(SourceTypeModule.GROUP, "App", "app", List.of("app"),
                        COMMON_HREF, null, SourceTypeModule.commonParts(module), null, "sourcetype",
                        List.of(new SourceTypeModule.Row("app", SourceTypeRows.VALUE, "app"))));
        final XsltGenerator.Generated generated = XsltGenerator.generate(group, GenerationFixtures.SCHEMA, "4.1.0");
        assertThat(generated.problems()).isEmpty();
        final Map<String, String> imports = new LinkedHashMap<>();
        imports.put(COMMON_HREF, commonXslt.xslt());
        imports.put(HELPERS_HREF, HelpersXslt.generate());
        final boolean readsField = entry.containsKey("field");
        final String written = inModule
                ? commonXslt.xslt()
                : generated.xslt();

        assertThat(hostNames(generated.xslt(), imports, Map.of(HEADER, HEADER_VALUE)))
                .as(written)
                .containsExactly(readsField
                        ? "app01"
                        : HEADER_VALUE, HEADER_VALUE);
        assertThat(hostNames(generated.xslt(), imports, Map.of()))
                .as(written)
                .containsExactly(readsField
                        ? "app01"
                        : FALLBACK, FALLBACK);
    }

    // The base mapping with Device/HostName's entry replaced by the one given.
    private static XsltGenerator.Generated generate(final Map<String, Object> hostName) {
        final List<Object> common = new ArrayList<>(GenerationFixtures.BASE);
        common.set(4, hostName);
        final XsltGenerator.Generated generated = XsltGenerator.generate(GenerationFixtures.mapping(
                GenerationFixtures.with("common", common)), GenerationFixtures.SCHEMA, "4.1.0");
        assertThat(generated.problems()).isEmpty();
        return generated;
    }

    // Each Event's Device/HostName from two records, the first with host filled, the second with it empty, in a part
    // carrying the meta given.
    private static List<String> hostNames(final String xslt,
                                          final Map<String, String> imports,
                                          final Map<String, String> partMeta) {
        final XmlElement events = transform(xslt, "<records xmlns=\"records:2\">" + record("app01")
                                                  + record("") + "</records>", imports, null, partMeta);
        assertThat(invalid(events, GenerationFixtures.XSD)).as(xslt).isEmpty();
        return children(events, "Event").stream().map(event -> text(event, HOST_NAME)).toList();
    }

    private static String record(final String host) {
        return "<record><data name=\"sourcetype\" value=\"app\"/>"
               + "<data name=\"time\" value=\"2026-12-13T10:00:00.000Z\"/>"
               + "<data name=\"host\" value=\"" + host + "\"/><data name=\"action\" value=\"login\"/>"
               + "<data name=\"user\" value=\"dave\"/><data name=\"result\" value=\"ok\"/></record>";
    }
}
