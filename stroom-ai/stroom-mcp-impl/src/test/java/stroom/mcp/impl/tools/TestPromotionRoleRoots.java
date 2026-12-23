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

package stroom.mcp.impl.tools;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/// The promotion folders form's option labels: the folder and a short, honest tag (a folder under the feed's is never
/// called the feed's folder; the proposal says it is proposed), the why said under the option.
class TestPromotionRoleRoots {

    private static final String FEED_ROOT = "System/Feeds/Azure/Messaging";

    @Test
    void theFeedsOwnFolderProposedForTheSiblingsIsTaggedShortWithTheWhyUnderIt() {
        final String why = "proposed: where the sibling feeds' Indexing pipelines are";

        assertThat(PromotionRoleRoots.optionLabel("System/Feeds/Azure/Messaging/Indexing/V1.0", FEED_ROOT, FEED_ROOT,
                why)).isEqualTo("System/Feeds/Azure/Messaging/Indexing/V1.0 (proposed, under the feed's folder)");
        assertThat(PromotionRoleRoots.optionWhy(FEED_ROOT, FEED_ROOT, why))
                .hasValue("The feed's own folder, where the sibling feeds' Indexing pipelines are.");
    }

    @Test
    void anotherFolderIsTaggedByWhereItComesFrom() {
        final String siblings = "proposed: where the sibling feeds' Indexing pipelines are";
        final String earlier = "proposed: where its earlier version is";

        assertThat(PromotionRoleRoots.optionLabel("System/Elastic Indices/Azure/V1.0", "System/Elastic Indices",
                FEED_ROOT, siblings))
                .isEqualTo("System/Elastic Indices/Azure/V1.0 (proposed, beside the sibling feeds')");
        assertThat(PromotionRoleRoots.optionWhy("System/Elastic Indices", FEED_ROOT, siblings))
                .hasValue("Where the sibling feeds' Indexing pipelines are.");
        assertThat(PromotionRoleRoots.optionLabel("System/Old/Azure/V2.0", "System/Old", FEED_ROOT, earlier))
                .isEqualTo("System/Old/Azure/V2.0 (proposed, beside its earlier version)");
        assertThat(PromotionRoleRoots.optionWhy("System/Old", FEED_ROOT, earlier))
                .hasValue("Where its earlier version is.");
    }

    @Test
    void theFeedsOwnFolderOfferedOrProposedForWantOfAnotherHasNoWhy() {
        assertThat(PromotionRoleRoots.optionLabel("System/Feeds/Azure/Messaging/Events/V1.0", FEED_ROOT, FEED_ROOT,
                null)).isEqualTo("System/Feeds/Azure/Messaging/Events/V1.0 (under the feed's folder)");
        assertThat(PromotionRoleRoots.optionWhy(FEED_ROOT, FEED_ROOT, null)).isEmpty();
        assertThat(PromotionRoleRoots.optionWhy(FEED_ROOT, FEED_ROOT, "proposed: the feed's own location")).isEmpty();
        // A folder with no known why is the folder alone.
        assertThat(PromotionRoleRoots.optionLabel("System/X/V1.0", "System/X", FEED_ROOT, "as given"))
                .isEqualTo("System/X/V1.0");
    }

    @Test
    void everyLabelStaysShort() {
        assertThat(PromotionRoleRoots.optionLabel("System/Feeds/Azure/Messaging/Indexing/V1.0", FEED_ROOT, FEED_ROOT,
                "proposed: where the sibling feeds' Indexing pipelines are")).hasSizeLessThanOrEqualTo(80);
    }
}
