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

package stroom.ai.impl.tools.indexing;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A source type group's index plan beside the feed's other groups' indexes: notes worth a look, and the other
/// group's name for the same Events path offered first where the plan is drafted.
class TestIndexConsistency {

    private static final String USER_PATH = "EventDetail/Authenticate/User/Id";

    @Test
    void aPathAnotherGroupsIndexNamesOtherwiseIsOfferedUnderThatNameWhenDrafted() {
        final FieldPlan plan = plan("pega-integration", PlannedField.of("user_name", "keyword", USER_PATH),
                PlannedField.of("StreamId", "long", "StreamId"));

        final IndexConsistency.Compared drafted = IndexConsistency.compare(plan, registry(), "Integration", true);

        assertThat(drafted.plan().fields()).extracting(PlannedField::name).containsExactly("user_id", "StreamId");
        assertThat(drafted.notes()).singleElement().asString().contains("Field user_id (was user_name)",
                "index pega-security (group 'Security')", USER_PATH, "changes=");
    }

    @Test
    void anAmendedPlanKeepsItsNamesTheDifferenceSaid() {
        final FieldPlan plan = plan("pega-integration", PlannedField.of("user_name", "keyword", USER_PATH));

        final IndexConsistency.Compared amended = IndexConsistency.compare(plan, registry(), "Integration", false);

        assertThat(amended.plan()).isSameAs(plan);
        assertThat(amended.notes()).singleElement().asString().contains("Field user_name reads Events path "
                                                                        + USER_PATH, "names user_id");
    }

    @Test
    void aNameTakenInThePlanOrAnotherTypeIsSaidNotOffered() {
        final FieldPlan taken = plan("pega-integration", PlannedField.of("user_name", "keyword", USER_PATH),
                PlannedField.of("user_id", "keyword", "EventDetail/Send/Source/User/Id"));
        final FieldPlan typed = plan("pega-integration", PlannedField.of("user_name", "text", USER_PATH));

        final IndexConsistency.Compared first = IndexConsistency.compare(taken, registry(), "Integration", true);
        final IndexConsistency.Compared second = IndexConsistency.compare(typed, registry(), "Integration", true);

        assertThat(first.plan()).isSameAs(taken);
        assertThat(first.notes()).anySatisfy(note -> assertThat(note).contains("Field user_name reads Events path"))
                .anySatisfy(note -> assertThat(note).contains("Field user_id reads EventDetail/Send/Source/User/Id "
                                                              + "here, " + USER_PATH, "two things"));
        assertThat(second.plan()).isSameAs(typed);
        assertThat(second.notes()).singleElement().asString().contains("(type keyword, here text)");
    }

    @Test
    void theSameNameOfAnotherTypeIsSaid() {
        final FieldPlan plan = plan("pega-integration", PlannedField.of("bytes", "keyword",
                "EventDetail/Send/Data"));

        final IndexConsistency.Compared compared = IndexConsistency.compare(plan, registry(), "Integration", true);

        assertThat(compared.notes()).singleElement().asString().contains("Field bytes is keyword here, long in "
                                                                         + "index pega-security");
    }

    @Test
    void theGroupsOwnIndexAndAFeedOfOneGroupHaveNothingToCompare() {
        final FieldPlan own = plan("pega-security", PlannedField.of("user_name", "keyword", USER_PATH));
        final FieldPlan shared = plan("pega-integration", PlannedField.of("user_name", "keyword", USER_PATH));

        assertThat(IndexConsistency.compare(own, registry(), "Integration", true).notes()).isEmpty();
        assertThat(IndexConsistency.compare(shared, registry(), "Security", true).notes()).isEmpty();
        assertThat(IndexConsistency.compare(shared, Map.of(), "Integration", true).plan()).isSameAs(shared);
        // The fields always named alike, and the time field, are never compared.
        final FieldPlan always = plan("pega-integration", PlannedField.of("StreamId", "keyword", "Other"));
        assertThat(IndexConsistency.compare(always, registry(), "Integration", true).notes()).isEmpty();
    }

    private static FieldPlan plan(final String index, final PlannedField... fields) {
        return FieldPlan.of(FieldPlan.ELASTICSEARCH, index, "@timestamp", List.of(fields));
    }

    // A feed whose Security group's index is recorded.
    private static Map<String, Object> registry() {
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("index", "pega-security");
        entry.put("backend", FieldPlan.ELASTICSEARCH);
        entry.put("groups", List.of("Security"));
        entry.put("fields", List.of(PlannedField.of("user_id", "keyword", USER_PATH).toJson(),
                PlannedField.of("bytes", "long", "EventDetail/Authenticate/Data").toJson(),
                PlannedField.of("StreamId", "long", "StreamId").toJson()));
        final Map<String, Object> registry = new LinkedHashMap<>();
        registry.put(FeedIndexes.INDEXES, Map.of("pega-security", entry));
        return registry;
    }
}
