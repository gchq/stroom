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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.draft.LocalCheck;
import stroom.ai.impl.tools.draft.SplitterXml;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.SplitterSpec;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Audit of 2026-12-13: the catalogue's check of ways whose conditions name fields holding white space, read as
/// processing reads the records.
class TestSpacedNameCatalogue {

    @Test
    void jsonKeysHoldingSpacesNestedOrPaddedRecogniseTheirRecords() {
        final TranslationMapping reading = CatalogueSample.reading("json", null, null, null, null, null, null);
        final String text = "{\"Event Type\":\"login\",\"device info\":{\"event type\":\"a\"},\" user \":\"x\"}\n"
                            + "{\"Event Type\":\"logout\",\"device info\":{\"event type\":\"b\"},\" user \":\"y\"}\n"
                            + "{\"Event Type\":\"login\",\"device info\":{\"event type\":\"b\"},\" user \":\"z\"}\n";
        final Catalogue catalogue = new Catalogue(List.of(
                type("A-Logon", equalsTo("Event Type", "login")),
                type("B-Nested", equalsTo("device info.event type", "a")),
                type("C-Padded", equalsTo(" user ", "y"))), null, Catalogue.Scope.NONE);

        final CatalogueCheckResult check = CatalogueCheck.check(catalogue, CatalogueSample.read(reading, text, null,
                LocalCheck.JSON_PARSER_CUT, null), null);

        assertThat(check.counts().get("A-Logon").records()).isEqualTo(2);
        assertThat(check.counts().get("B-Nested").records()).isEqualTo(1);
        assertThat(check.counts().get("C-Padded").records()).isEqualTo(1);
        assertThat(check.problems()).isEmpty();
    }

    @Test
    void aCsvHeadingIsNamedAsStroomTrimsItAndAConditionsPaddedSpellingNamesItToo() {
        final SplitterSpec spec = SplitterSpec.builder("delimited").delimiter(",").header(true).quote("\"").build();
        final String csv = "Event Type, Host Name ,user\nlogin,gw1,a\nlogout,gw2,b\n";
        final TranslationMapping reading = CatalogueSample.reading("data_splitter", null, null, null, null, null,
                null);
        final Catalogue catalogue = new Catalogue(List.of(
                type("A-Logon", equalsTo("Event Type", "login")),
                type("B-Padded", equalsTo(" Host Name ", "gw2")),
                type("C-Trimmed", equalsTo("Host Name", "gw2"))), null, Catalogue.Scope.NONE);

        for (final SplitterSpec read : List.of(spec, SplitterSpec.ofConverter(SplitterXml.converter(spec)))) {
            final CatalogueCheckResult check = CatalogueCheck.check(catalogue, CatalogueSample.read(reading, csv,
                    read, 0, null), null);

            assertThat(check.counts().get("A-Logon").records()).isEqualTo(1);
            assertThat(check.counts().get("C-Trimmed").records()).isEqualTo(1);
            // A condition's field is normalised as the records' names are (decided by the user 2026-12-13): the
            // padded spelling names the trimmed heading.
            assertThat(check.counts().get("B-Padded").records()).isEqualTo(1);
            assertThat(check.problems()).isEmpty();
        }
    }

    private static EventType type(final String typeId, final Condition condition) {
        return EventType.builder().typeId(typeId).title(typeId).eventDetail("Process")
                .recognisedBy(List.of(new Way(List.of(condition), List.of()))).basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high").status(EventType.PROPOSED).build();
    }

    private static Condition equalsTo(final String field, final String value) {
        return Condition.fromJson(Map.of("field", field, "equals", value));
    }
}
