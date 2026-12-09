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

package stroom.ai.impl.tools.draft;

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.generation.XsltGenerator;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;

/// Repro (tester's report: an Azure Log Analytics feed, JSON with OData keys): a JSON key holding a character a
/// Data's Name may not hold (`@odata.id`) is drafted as a data_name the mapping's own validation refuses, and the
/// refusal offers a name holding the very characters it refuses, so the chat loops.
class TestDraftSelectorKeys {

    // Records whose objects in a list carry OData annotation keys (`value` as Log Analytics / Graph return them).
    private static final String ODATA_ITEMS = """
            {"TimeGenerated":"2026-10-01T09:00:12Z","OperationName":"Add member","value":[{"@odata.id":"rows(1)",\
            "@odata.type":"#Row","@odata.etag":"W/1","Target@odata.type":"#User","Target":"alice"}]}
            {"TimeGenerated":"2026-10-01T09:01:12Z","OperationName":"Remove member","value":[{"@odata.id":"rows(2)",\
            "@odata.type":"#Row","@odata.etag":"W/2","Target@odata.type":"#User","Target":"bob"}]}
            """;

    // Keys of objects in a list holding each character a Data's Name may not hold.
    private static final String ODD_ITEMS = """
            {"TimeGenerated":"2026-10-01T09:00:12Z","Op":"Add","targets":[{"a.b":"x","a/b":"x","c[0]":"y",\
            "d(e)":"z","f*":"w","@x":"1","plain":"p"}]}
            {"TimeGenerated":"2026-10-01T09:01:12Z","Op":"Del","targets":[{"a.b":"x","a/b":"x","c[0]":"y",\
            "d(e)":"z","f*":"w","@x":"2","plain":"p"}]}
            """;

    // A record's own keys, and an object's, holding each character a Data's Name may not hold.
    private static final String ODD_RECORDS = """
            {"TimeGenerated":"2026-10-01T09:00:12Z","Op":"Add","@odata.id":"r1","a/b":"x","d(e)":"z","f*":"w",\
            "@x":"1","Target@odata.type":"#User","meta":{"@odata.etag":"W/1","g(h)":"q"}}
            {"TimeGenerated":"2026-10-01T09:01:12Z","Op":"Del","@odata.id":"r2","a/b":"x","d(e)":"z","f*":"w",\
            "@x":"2","Target@odata.type":"#User","meta":{"@odata.etag":"W/2","g(h)":"q"}}
            """;

    // Keys of objects in a list named alike once their refused characters are underscores.
    private static final String CLASHING_ITEMS = """
            {"TimeGenerated":"2026-10-01T09:00:12Z","Op":"Add","targets":[{"a/b":"1","a_b":"2","@x":"3","x":"4"}]}
            {"TimeGenerated":"2026-10-01T09:01:12Z","Op":"Del","targets":[{"a/b":"5","a_b":"6","@x":"7","x":"8"}]}
            """;

    // A record's own key spelt like an XSLT variable's reading.
    private static final String DOLLAR_KEY = """
            {"TimeGenerated":"2026-10-01T09:00:12Z","$id":"1","g#h":"v","@x":"1"}
            {"TimeGenerated":"2026-10-01T09:01:12Z","$id":"2","g#h":"v","@x":"2"}
            """;

    private static final Pattern OFFERED = Pattern.compile("e\\.g\\. data_name '([^']*)'");
    private static final Pattern REFUSED_CHARACTERS = Pattern.compile("[/@\\[(*]");

    @Test
    void odataKeysOfListItemsAreDraftedAsNamesTheMappingAccepts() {
        // Before: each item's key was its Data's Name as the field spells it ("['@odata.id']"), refused.
        final Map<String, Object> mapping = DraftFixtures.mappingOf(draft(ODATA_ITEMS));

        assertThat(dataNames(mapping)).doesNotContain("['@odata.id']", "['@odata.type']", "['@odata.etag']",
                "['Target@odata.type']");
        assertThatCode(() -> DraftFixtures.mapping(mapping)).doesNotThrowAnyException();
    }

    @Test
    void listItemKeysHoldingAnyRefusedCharacterAreDraftedAsNamesTheMappingAccepts() {
        // Before: 'a.b' and 'a/b' (bracketed), 'c[0]', 'd(e)', 'f*' and '@x' were each a refused data_name.
        final Map<String, Object> mapping = DraftFixtures.mappingOf(draft(ODD_ITEMS));

        assertThatCode(() -> DraftFixtures.mapping(mapping)).doesNotThrowAnyException();
    }

    @Test
    void theRefusalOffersANameHoldingNoneOfTheCharactersItRefuses() {
        // Before: data_name "['@odata.id']" was refused for holding '@' or '[', with '@odata.id' offered instead.
        // A mapping naming each item's Data by its field as spelt (as the draft did before), as a model might.
        final Map<String, Object> mapping = DraftFixtures.mappingOf(draft(ODATA_ITEMS));
        namedAsSpelt(mapping);
        final Throwable refusal = catchThrowable(() -> DraftFixtures.mapping(mapping));
        assertThat(refusal).isNotNull();

        final List<String> offered = new ArrayList<>();
        final Matcher matcher = OFFERED.matcher(refusal.getMessage());
        while (matcher.find()) {
            offered.add(matcher.group(1));
        }
        assertThat(offered).isNotEmpty()
                .allSatisfy(name -> assertThat(REFUSED_CHARACTERS.matcher(name).find()).as(name).isFalse());
    }

    @Test
    void namesHeldByNoItemAreDraftedThroughTheSameRoute() {
        // A record's own keys, and keys of an object it holds, each holding a character a Name may not hold. The
        // object's keys joined with dots, the records' own key style (dotted keys, decided by the user 2026-12-07).
        final Map<String, Object> mapping = DraftFixtures.mappingOf(draft(ODD_RECORDS));

        assertThat(mapping).containsEntry("data_name_join", "dot");
        assertThat(dataNames(mapping)).contains("odata.id", "a_b", "d_e", "f", "x", "Target_odata.type",
                        "meta.odata.etag", "meta.g_h")
                .allSatisfy(name -> assertThat(REFUSED_CHARACTERS.matcher(name).find()).as(name).isFalse());
        assertThatCode(() -> DraftFixtures.mapping(mapping)).doesNotThrowAnyException();
    }

    @Test
    void listItemKeysAreNamedWithTheirRefusedCharactersUnderscored() {
        final Map<String, Object> mapping = DraftFixtures.mappingOf(draft(ODD_ITEMS));

        assertThat(dataNames(mapping)).contains("a.b", "a_b", "c_0", "d_e", "f", "x", "plain");
        assertThat(dataNames(mapping)).doesNotContain("['a.b']", "['a/b']", "c[0]", "d(e)", "f*", "@x");
    }

    @Test
    void listItemKeysNamedAlikeAreNumbered() {
        // 'a/b' named as 'a_b' is: the key spelt so keeps it, the other numbered; '@x' and 'x' the same.
        final Map<String, Object> mapping = DraftFixtures.mappingOf(draft(CLASHING_ITEMS));

        assertThat(dataNames(mapping)).contains("a_b", "a_b_2", "x", "x_2");
        assertThatCode(() -> DraftFixtures.mapping(mapping)).doesNotThrowAnyException();
    }

    @Test
    @Disabled("Out of scope here: the data-runs lane is rewriting XsltGenerator's tidyVariables")
    void aDataNameSpeltLikeAVariableIsWrittenAsItIs() {
        // Before: the '$id' Data's Name literal had the variable $id's selector put into it, mcp:data('*[@key='$id']',
        // ...), an XPath syntax error.
        final Map<String, Object> mapping = DraftFixtures.mappingOf(draft(DOLLAR_KEY));
        JsonValues.maps(mapping.get("events")).forEach(rule -> rule.put("allow_unknown", "test"));
        final List<Object> common = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        common.add(Map.of("path", "EventSource/Device/HostName", "value", "host"));
        mapping.put("common", common);

        final XsltGenerator.Generated generated = TestDraftMapping.generate(mapping, DraftFixtures.SCHEMA, "4.1.0");

        assertThat(generated.ok()).as(String.valueOf(generated.problems())).isTrue();
        assertThat(generated.xslt()).doesNotContain("'*[@key='");
    }

    // Each list item's Data named by its field as spelt, as the draft named them before.
    private static void namedAsSpelt(final Object json) {
        if (json instanceof final Map<?, ?> map) {
            if (map.get("for_each") instanceof Map<?, ?> && map.get("fields") instanceof final List<?> fields) {
                JsonValues.maps(fields).stream()
                        .filter(data -> data.get("data_name") != null && data.get("field") instanceof String)
                        .forEach(data -> data.put("data_name", data.get("field")));
            }
            map.values().forEach(TestDraftSelectorKeys::namedAsSpelt);
        } else if (json instanceof final List<?> list) {
            list.forEach(TestDraftSelectorKeys::namedAsSpelt);
        }
    }

    private static Map<String, Object> draft(final String records) {
        return DraftMapping.draft(Map.of("law.jsonl", records), "LAW", "System", "Prod", null, null, null);
    }

    // Every data_name in a mapping, at any depth.
    private static List<String> dataNames(final Object json) {
        final List<String> out = new ArrayList<>();
        if (json instanceof final Map<?, ?> map) {
            if (map.get("data_name") instanceof final String name) {
                out.add(name);
            }
            map.values().forEach(value -> out.addAll(dataNames(value)));
        } else if (json instanceof final List<?> list) {
            list.forEach(value -> out.addAll(dataNames(value)));
        }
        return out;
    }
}
