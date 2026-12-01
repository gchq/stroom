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

package stroom.ai.impl.tools;

import stroom.ai.impl.tools.generation.HelpersXslt;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.tools.sample.SurveyDoc;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/// A feed's shared documents are named `<feed> - <What>` (external test note 2, 2026-12-01: they were named
/// `<feed> helpers`, `<feed> source types`, `<source> source notes` beside `<feed> - Survey`).
class TestFeedDocNames {

    private static final String FEED = "ACME-DOOR";

    @Test
    void eachSharedDocIsNamedFeedDashWhatInTheFeedsCase() {
        assertThat(HelpersXslt.docName(FEED)).isEqualTo("ACME-DOOR - Helpers");
        assertThat(SourceTypeRegistry.docName(FEED)).isEqualTo("ACME-DOOR - Source types");
        assertThat(SurveyDoc.docName(FEED)).isEqualTo("ACME-DOOR - Survey");
        assertThat(FeedDocNames.name(FEED, FeedDocNames.SOURCE_NOTES)).isEqualTo("ACME-DOOR - Source notes");
        assertThat(FeedDocNames.name(FEED, FeedDocNames.EXAMPLE_INDEX_TEMPLATE))
                .isEqualTo("ACME-DOOR - Example index template");
        assertThat(FeedDocNames.reference(FEED, " Audit codes ")).isEqualTo("ACME-DOOR - Reference - Audit codes");
    }

    @Test
    void aBlankFeedGivesTheBareWhatNeverALeadingSpaceOrDash() {
        assertThat(FeedDocNames.name("", FeedDocNames.SOURCE_NOTES)).isEqualTo("Source notes");
        assertThat(FeedDocNames.name("   ", FeedDocNames.SOURCE_NOTES)).isEqualTo("Source notes");
        assertThat(FeedDocNames.name(null, FeedDocNames.SURVEY)).isEqualTo("Survey");
        assertThat(FeedDocNames.reference(null, "Audit codes")).isEqualTo("Reference - Audit codes");
        assertThat(SurveyDoc.docName("")).isEqualTo("Survey");
        // A feed with spaces round it is named without them.
        assertThat(FeedDocNames.name(" ACME ", FeedDocNames.COMMON)).isEqualTo("ACME - Common");
    }

    @Test
    void theFeedIsReadBackFromANameOfThatKindOnly() {
        assertThat(FeedDocNames.feedOf("ACME-DOOR - Source types", FeedDocNames.SOURCE_TYPES)).contains(FEED);
        assertThat(FeedDocNames.feedOf("Source types", FeedDocNames.SOURCE_TYPES)).contains("");
        // A feed whose own name holds the separator.
        assertThat(FeedDocNames.feedOf("A - B - Source notes", FeedDocNames.SOURCE_NOTES)).contains("A - B");
        assertThat(FeedDocNames.feedOf("ACME-DOOR - Source notes", FeedDocNames.SOURCE_TYPES)).isEmpty();
        assertThat(FeedDocNames.feedOf("ACME-DOOR source types", FeedDocNames.SOURCE_TYPES)).isEmpty();
        assertThat(FeedDocNames.feedOf(" - Source types", FeedDocNames.SOURCE_TYPES)).isEmpty();
        assertThat(FeedDocNames.feedOf(null, FeedDocNames.SOURCE_TYPES)).isEmpty();
    }

    @Test
    void aReferenceDocWhoseTitleEndsAsAnotherKindIsNotThatKind() {
        // Probe 2026-12-01: a reference's title is free text, so its name can end as the notes' or registry's does.
        final String notesLike = FeedDocNames.reference(FEED, "Vendor - Source notes");
        final String registryLike = FeedDocNames.reference(FEED, FeedDocNames.SOURCE_TYPES);

        assertThat(FeedDocNames.isReference(notesLike)).isTrue();
        assertThat(FeedDocNames.isNamed(notesLike, FeedDocNames.SOURCE_NOTES)).isFalse();
        assertThat(FeedDocNames.isNamed(registryLike, FeedDocNames.SOURCE_TYPES)).isFalse();
        assertThat(FeedDocNames.isReference(FeedDocNames.reference("", "Codes"))).isTrue();
        assertThat(FeedDocNames.isReference("ACME-DOOR - Source notes")).isFalse();
    }

    @Test
    void theSharedModulesNamesAreReservedForGroupsInAnyCase() {
        assertThat(FeedDocNames.isReservedGroup("common")).isTrue();
        assertThat(FeedDocNames.isReservedGroup(" Helpers ")).isTrue();
        assertThat(FeedDocNames.isReservedGroup("COMMON")).isTrue();
        assertThat(FeedDocNames.isReservedGroup("common events")).isFalse();
        assertThat(FeedDocNames.isReservedGroup("door")).isFalse();
        assertThat(FeedDocNames.isReservedGroup(null)).isFalse();
    }
}
