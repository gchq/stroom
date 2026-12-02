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

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The source's code kept as Data where a map sends values to its default (decided by the user 2026-12-02).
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
    void theCodeIsDataOfTheRulesActionElementOnly() {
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
    }

    private static TranslationMapping typed(final List<Map<String, Object>> fields) {
        return mapping(with("events", List.of(rule("logon", List.of(equalsCondition("action", "login")), fields),
                otherRule())));
    }

    private static Map<String, String> dataOf(final XmlElement element) {
        final Map<String, String> out = new LinkedHashMap<>();
        children(element, "Data").forEach(data -> out.put(data.get("Name"), data.get("Value")));
        return out;
    }
}
