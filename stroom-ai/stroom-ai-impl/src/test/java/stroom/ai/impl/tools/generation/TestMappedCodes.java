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

import stroom.ai.impl.tools.fielddoc.EventFieldDocs;
import stroom.ai.impl.tools.fielddoc.FieldDocs;
import stroom.ai.impl.tools.validation.EventSchema;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The source's code kept as Data where a map sends values to its default (decided by the user 2026-12-02), beside
/// the element it was mapped to outside EventDetail (decided by the user 2026-12-03).
class TestMappedCodes extends XsltRuns {

    // A logon's type mapped with a default, as in eval case 137 (Windows' LogonType 5 written as Other).
    private static final List<Map<String, Object>> TYPED = plus(LOGON, json("""
            {"path": "EventDetail/Authenticate/LogonType", "field": "LogonType",
             "map": {"2": "Interactive", "10": "RemoteInteractive"}, "default": "Other"}"""));
    private static final String TYPED_RECORDS = """
            <records xmlns="records:2">
            <record><data name="time" value="2026-09-28T10:00:00.000Z"/><data name="action" value="login"/>\
            <data name="user" value="alice"/><data name="result" value="ok"/><data name="LogonType" value="5"/>\
            </record>
            <record><data name="time" value="2026-09-28T10:01:00.000Z"/><data name="action" value="login"/>\
            <data name="user" value="bob"/><data name="result" value="ok"/><data name="LogonType" value="2"/>\
            </record>
            </records>""";
    private static final String ENVIRONMENT_RECORDS = """
            <records xmlns="records:2">
            <record><data name="time" value="2026-09-28T10:00:00.000Z"/><data name="action" value="login"/>\
            <data name="user" value="alice"/><data name="result" value="ok"/><data name="env_code" value="prd"/>\
            </record>
            <record><data name="time" value="2026-09-28T10:01:00.000Z"/><data name="action" value="keepalive"/>\
            <data name="user" value="bob"/><data name="env_code" value="xyz"/>\
            </record>
            </records>""";

    @Test
    void aMapKeepingTheValuesItDoesNotHoldLosesNoneSoIsNotLossy() {
        final Map<String, Object> entry = new LinkedHashMap<>(Map.of("path", "EventSource/System/Organisation",
                "field", "org", "map", Map.of("Contoso Limited", "Contoso Ltd"), "default", "Unknown"));
        assertThat(MappedCodes.lossy(FieldMapping.fromJson(entry))).isTrue();

        entry.put("keep_unmapped", true);

        assertThat(MappedCodes.lossy(FieldMapping.fromJson(entry))).isFalse();
    }

    @Test
    void aMappedFieldWithADefaultIsKeptAsDataInEveryEvent() {
        final XsltGenerator.Generated result = XsltGenerator.generate(typed(TYPED), SCHEMA, "4.1.0");
        assertThat(result.problems()).isEmpty();

        final List<XmlElement> events = children(transform(result.xslt(), TYPED_RECORDS), "Event");

        assertThat(events).hasSize(2);
        final XmlElement fellBack = descendant(events.getFirst(), "Authenticate");
        assertThat(text(fellBack, "LogonType")).isEqualTo("Other");
        assertThat(dataOf(fellBack)).containsEntry("LogonType", "5");
        // Every event of the rule alike, the map's own values too.
        final XmlElement mapped = descendant(events.get(1), "Authenticate");
        assertThat(text(mapped, "LogonType")).isEqualTo("Interactive");
        assertThat(dataOf(mapped)).containsEntry("LogonType", "2");
        assertThat(invalid(transform(result.xslt(), TYPED_RECORDS), XSD)).isEmpty();
    }

    @Test
    void aMapWithoutADefaultOrAFieldWrittenAlreadyAddsNothing() {
        // Outcome/Success's map has no default: every value it doesn't hold is left out, not hidden as another.
        final TranslationMapping plain = typed(LOGON);
        assertThat(MappedCodes.kept(plain, SCHEMA)).isSameAs(plain);
        // The field kept as Data by the rule already.
        final TranslationMapping already = typed(plus(TYPED, json("""
                {"path": "EventDetail/Authenticate/Data", "data_name": "Logon type", "field": "LogonType"}""")));
        assertThat(MappedCodes.kept(already, SCHEMA)).isSameAs(already);
        // No schema, nothing added.
        assertThat(MappedCodes.kept(typed(TYPED), null).events().getFirst().fields()).hasSize(TYPED.size());
    }

    @Test
    void aCodeMappedInEventDetailIsDataOfTheRulesActionElementOnly() {
        final TranslationMapping mapping = MappedCodes.kept(typed(TYPED), SCHEMA);

        assertThat(mapping.events().getFirst().fields())
                .filteredOn(entry -> "LogonType".equals(entry.dataName()))
                .singleElement()
                .satisfies(entry -> {
                    assertThat(entry.path()).isEqualTo("EventDetail/Authenticate/Data");
                    assertThat(entry.field()).isEqualTo("LogonType");
                });
        // The rule for the rest writes no Authenticate: nothing is added there.
        assertThat(mapping.events().get(1).fields()).noneMatch(entry -> "LogonType".equals(entry.dataName()));
        assertThat(mapping.common()).noneMatch(entry -> "LogonType".equals(entry.dataName()));
    }

    @Test
    void theCodeOfACommonEventSourceElementIsKeptOnceBesideIt() {
        // Testing note 4 (2026-12-03): kept as EventDetail/Authenticate/Data, in the logon rule only.
        final MappedCodes.Kept kept = MappedCodes.keep(environmentMapped(), SCHEMA);

        assertThat(kept.mapping().common())
                .filteredOn(entry -> "env_code".equals(entry.dataName()))
                .singleElement()
                .satisfies(entry -> assertThat(entry.path()).isEqualTo("EventSource/System/Data"));
        // Once, in common, not per rule.
        kept.mapping().events().forEach(rule -> assertThat(rule.fields())
                .noneMatch(entry -> "env_code".equals(entry.dataName())));
        assertThat(kept.mappedAt().values()).containsExactly("EventSource/System/Environment");
    }

    @Test
    void theCodeGoesToTheNearestAncestorTheSchemaGivesAData() {
        // 3.5.2's System has no Data; its EventSource has.
        final TranslationMapping kept = MappedCodes.kept(environmentMapped(), SCHEMA_352);

        assertThat(kept.common())
                .filteredOn(entry -> "env_code".equals(entry.dataName()))
                .extracting(FieldMapping::path)
                .containsExactly("EventSource/Data");
    }

    @Test
    void aRulesOwnEventSourceCodeIsKeptBesideItInThatRule() {
        final TranslationMapping kept = MappedCodes.kept(typed(plus(LOGON, json("""
                {"path": "EventSource/Device/HostName", "field": "host_code",
                 "map": {"a": "alpha"}, "default": "other"}"""))), SCHEMA);

        assertThat(kept.events().getFirst().fields())
                .filteredOn(entry -> "host_code".equals(entry.dataName()))
                .extracting(FieldMapping::path)
                .containsExactly("EventSource/Device/Data");
        assertThat(kept.common()).noneMatch(entry -> "host_code".equals(entry.dataName()));
    }

    @Test
    void everyEventCarriesTheCommonCodeAndTheEventsAreValid() {
        for (final Version version : List.of(new Version("4.1.0", SCHEMA, XSD),
                new Version("3.5.2", SCHEMA_352, XSD_352))) {
            final XsltGenerator.Generated generated = XsltGenerator.generate(environmentMapped(), version.schema(),
                    version.name());
            assertThat(generated.problems()).isEmpty();
            final XmlElement output = transform(generated.xslt(), ENVIRONMENT_RECORDS);
            final List<XmlElement> events = children(output, "Event");

            assertThat(events).hasSize(2);
            final String parent = "4.1.0".equals(version.name())
                    ? "System"
                    : "EventSource";
            assertThat(events).allSatisfy(event -> assertThat(dataOf(descendant(event, parent)))
                    .containsKey("env_code"));
            assertThat(dataOf(descendant(events.get(1), parent))).containsEntry("env_code", "xyz");
            assertThat(invalid(output, version.xsd())).isEmpty();
        }
    }

    @Test
    void aCodeOutsideEventDetailWithNoAncestorTakingADataIsNotKept() {
        // Decided by the user (2026-12-03): no fall back to the rule's action element. 3.5.2's EventTime takes no
        // Data (Event's own Data is no ancestor's: the paths are below Event).
        assertThat(SCHEMA_352.hasPath("EventTime/Data")).isFalse();
        final TranslationMapping mapping = typed(plus(LOGON, json("""
                {"path": "EventTime/TimeSource", "field": "clock",
                 "map": {"n": "NTP"}, "default": "Other"}""")));

        assertThat(MappedCodes.kept(mapping, SCHEMA_352)).isSameAs(mapping);
        assertThat(EventFieldDocs.fieldMappingMarkdown(mapping, SCHEMA_352)).doesNotContain("as read (the code mapped");
        // Where the schema gives an ancestor a Data (4.1.0's EventTime), it is kept there.
        assertThat(MappedCodes.kept(mapping, SCHEMA).events().getFirst().fields())
                .filteredOn(entry -> "clock".equals(entry.dataName()))
                .extracting(FieldMapping::path)
                .containsExactly("EventTime/Data");
    }

    @Test
    void aRuleWritingTheCommonCodeItselfCarriesItOnce() {
        // A rule keeping env_code as Data of its own, and one writing the field as it is: neither event also gets
        // the kept code.
        final List<Map<String, Object>> asData = plus(LOGON, json("""
                {"path": "EventDetail/Authenticate/Data", "data_name": "env_code", "field": "env_code"}"""));
        final List<Map<String, Object>> asItIs = plus(LOGON, json("""
                {"path": "EventDetail/Authenticate/Outcome/Description", "field": "env_code"}"""));
        final TranslationMapping mapping = environmentMapped(List.of(
                rule("logon", List.of(equalsCondition("action", "login")), asData),
                rule("keepalive", List.of(equalsCondition("action", "keepalive")), asItIs),
                rule("other", List.of(), json("""
                        [{"path": "EventDetail/TypeId", "value": "Other"},
                         {"path": "EventDetail/Unknown/Data", "data_name": "action", "field": "action"}]"""))));
        final String records = ENVIRONMENT_RECORDS.replace("</records>", """
                <record><data name="time" value="2026-09-28T10:02:00.000Z"/><data name="action" value="other"/>\
                <data name="user" value="carol"/><data name="env_code" value="tst"/></record>
                </records>""");

        final XsltGenerator.Generated generated = XsltGenerator.generate(mapping, SCHEMA, "4.1.0");
        assertThat(generated.problems()).isEmpty();
        final XmlElement output = transform(generated.xslt(), records);
        final List<XmlElement> events = children(output, "Event");

        assertThat(events).hasSize(3);
        assertThat(dataNamed(events.get(0), "env_code")).containsExactly("prd");
        assertThat(dataOf(descendant(events.get(0), "System"))).doesNotContainKey("env_code");
        assertThat(dataNamed(events.get(1), "env_code")).isEmpty();
        assertThat(text(descendant(events.get(1), "Outcome"), "Description")).isEqualTo("xyz");
        // The rule that doesn't write it keeps the code beside System/Environment.
        assertThat(dataOf(descendant(events.get(2), "System"))).containsEntry("env_code", "tst");
        assertThat(invalid(output, XSD)).isEmpty();
    }

    @Test
    void theDocumentationSaysTheKeptCodeComesFromTheMapping() {
        // Testing note 4 (2026-12-03): the documentation read the mapping without the kept codes, so the Data's From
        // said "not in the mapping (added by hand, or by a later step)".
        final TranslationMapping mapping = environmentMapped();
        final XsltGenerator.Generated generated = XsltGenerator.generate(mapping, SCHEMA, "4.1.0", true);
        assertThat(generated.problems()).isEmpty();
        final List<XmlElement> events = children(transform(generated.xslt(), ENVIRONMENT_RECORDS), "Event");

        for (final List<XmlElement> observed : Arrays.asList(events, null)) {
            final String markdown = EventFieldDocs.fieldMappingMarkdown(mapping, SCHEMA, observed,
                    FieldDocs.BY_EVENT_TYPE, null);

            assertThat(markdown).doesNotContain("not in the mapping");
            assertThat(markdown).contains("`env_code` as read (the code mapped at `EventSource/System/Environment`)");
        }
    }

    private static TranslationMapping typed(final List<Map<String, Object>> fields) {
        return mapping(with("events", List.of(rule("logon", List.of(equalsCondition("action", "login")), fields),
                otherRule())));
    }

    // The base mapping with System/Environment read from env_code through a map with a default.
    private static TranslationMapping environmentMapped() {
        return environmentMapped(null);
    }

    // It with the rules given, or the base mapping's for null.
    private static TranslationMapping environmentMapped(final List<Map<String, Object>> rules) {
        final List<Map<String, Object>> common = new ArrayList<>();
        for (final Map<String, Object> entry : BASE) {
            if (!"EventSource/System/Environment".equals(entry.get("path"))) {
                common.add(entry);
            }
        }
        common.add(json("""
                {"path": "EventSource/System/Environment", "field": "env_code",
                 "map": {"prd": "Production", "tst": "Test"}, "default": "Unknown"}"""));
        return rules == null
                ? mapping(with("common", common))
                : mapping(with("common", common, "events", rules));
    }

    // The Values of every Data of that Name anywhere in an event.
    private static List<String> dataNamed(final XmlElement event, final String name) {
        return event.iterElements(EVT, "Data").stream()
                .filter(data -> name.equals(data.get("Name")))
                .map(data -> data.get("Value"))
                .toList();
    }

    private static Map<String, String> dataOf(final XmlElement element) {
        final Map<String, String> out = new LinkedHashMap<>();
        children(element, "Data").forEach(data -> out.put(data.get("Name"), data.get("Value")));
        return out;
    }

    private record Version(String name, EventSchema schema, String xsd) {
    }
}
