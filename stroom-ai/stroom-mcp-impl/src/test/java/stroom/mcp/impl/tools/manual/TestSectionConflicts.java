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

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestSectionConflicts {

    @Test
    void aValueTwoSectionsDescribeDifferentlyIsOneConflictWithBothTexts() {
        final DocumentedManual manual = manual(
                entry("s2", "AU1", "Logon successful", "A user logged on.", List.of()),
                entry("s9", "AU 1", "Logon successful", "A dialog user logged on with a password.", List.of()),
                entry("s9", "AU2", "Logon failed", "", List.of()));

        final List<SectionConflicts.Conflict> conflicts = SectionConflicts.of(manual);

        assertThat(conflicts).singleElement().satisfies(conflict -> {
            assertThat(conflict.value()).isEqualTo("AU1");
            assertThat(conflict.entries()).extracting(ExtractionEntry::section).containsExactly("s2", "s9");
        });
    }

    @Test
    void labelsThatDifferAreAConflictTooButNotTheirOrderOrCase() {
        assertThat(SectionConflicts.of(manual(
                entry("s2", "AU1", "Logon", "", List.of("Terminal", "User")),
                entry("s9", "AU1", "Logon", "", List.of("Terminal"))))).hasSize(1);
        assertThat(SectionConflicts.of(manual(
                entry("s2", "AU1", "Logon", "", List.of("Terminal", "User")),
                entry("s9", "AU1", "Logon", "", List.of("user", "terminal"))))).isEmpty();
    }

    @Test
    void theSameTextButForCaseSpacingOrPunctuationIsNoConflict() {
        assertThat(SectionConflicts.of(manual(
                entry("s2", "AU1", "Logon successful", "A user logged on.", List.of()),
                entry("s9", "AU1", "logon  successful", "A user logged on", List.of())))).isEmpty();
    }

    @Test
    void aSharedValueOrOneToldApartByItsConditionsIsSeveralTypesNotAConflict() {
        final ExtractionEntry mail = new ExtractionEntry("s3", "FileAccessed", "Accessed file", "In mail.",
                List.of(Map.of("when", List.of(Map.of("field", "Workload", "equals", "Mail")))), null, null, false,
                null);
        final ExtractionEntry sites = new ExtractionEntry("s7", "FileAccessed", "Accessed file", "On a site.",
                List.of(Map.of("when", List.of(Map.of("field", "Workload", "equals", "Sites")))), null, null, false,
                null);
        final ExtractionEntry shared = new ExtractionEntry("s8", "FileAccessed", "Accessed file", "Anywhere.", null,
                null, null, true, null);

        assertThat(SectionConflicts.of(manual(mail, sites))).isEmpty();
        assertThat(SectionConflicts.of(manual(entry("s3", "FileAccessed", "Accessed file", "In mail.", List.of()),
                shared))).isEmpty();
    }

    @Test
    void oneSectionGivingAValueTwiceIsNoConflictAndNoManualHasNone() {
        assertThat(SectionConflicts.of(manual(
                entry("s2", "AU1", "Logon", "First.", List.of()),
                entry("s2", "AU1", "Logon", "Second.", List.of())))).isEmpty();
        assertThat(SectionConflicts.of(DocumentedManual.NONE)).isEmpty();
        assertThat(SectionConflicts.of(null)).isEmpty();
    }

    private static DocumentedManual manual(final ExtractionEntry... entries) {
        return new DocumentedManual(List.of(TestManualPages.section("s2", "Logon events"),
                TestManualPages.section("s9", "Messages")), List.of(entries));
    }

    private static ExtractionEntry entry(final String section,
                                         final String value,
                                         final String title,
                                         final String description,
                                         final List<String> labels) {
        return new ExtractionEntry(section, value, title, description, null, labels, null, false, null);
    }
}
