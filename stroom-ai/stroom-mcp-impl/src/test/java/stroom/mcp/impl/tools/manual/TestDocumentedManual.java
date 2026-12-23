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

package stroom.mcp.impl.tools.manual;

import stroom.ai.impl.tools.catalogue.EventType;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestDocumentedManual {

    @Test
    void aTypesSectionIsTheFirstWhoseExtractedValueItsConditionsTestForAnySpelling() {
        final List<ManualSection> sections = List.of(TestManualPages.section("s2", "Logon"),
                TestManualPages.section("s9", "Messages"));
        final DocumentedManual manual = new DocumentedManual(sections, List.of(
                new ExtractionEntry("s2", "AU 1", "Logon successful", "", null, null, null, false, null),
                new ExtractionEntry("s9", "AU1", "Logon successful", "", null, null, null, false, null)));

        assertThat(manual.sectionOf(TestManualPages.type("Authenticate-Logon", "au1"))).contains("s2");
        assertThat(manual.hasOutline()).isTrue();
        assertThat(DocumentedManual.testsFor(TestManualPages.type("Authenticate-Logon", "AU1"), "au 1")).isTrue();
        assertThat(DocumentedManual.testsFor(TestManualPages.type("Authenticate-Logon", "AU1"), "AU2")).isFalse();
    }

    @Test
    void aTypeWhoseValueIsNotExtractedIsFoundByItsTitleElseHasNoSection() {
        final DocumentedManual manual = new DocumentedManual(List.of(TestManualPages.section("s2", "Logon")),
                List.of(new ExtractionEntry("s2", "AU1", "Type-X", "", null, null, null, false, null),
                        new ExtractionEntry("s7", "AU7", "", "", null, null, null, false, null)));
        final EventType titled = TestManualPages.type("Type-X", "other");

        assertThat(manual.sectionOf(titled)).contains("s2");
        assertThat(manual.sectionOf(TestManualPages.type("Type-Y", "nothing"))).isEmpty();
        // An entry of a section the outline hasn't is no section.
        assertThat(manual.sectionOf(TestManualPages.type("Type-Z", "AU7"))).isEmpty();
        assertThat(DocumentedManual.NONE.sectionOf(titled)).isEmpty();
        assertThat(DocumentedManual.NONE.hasOutline()).isFalse();
    }
}
