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
        final Map<String, Object> mapping = DraftFixtures.mappingOf(draft(ODATA_ITEMS));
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
