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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.indexing.FeedIndexes.Clash;
import stroom.ai.impl.tools.indexing.FeedIndexes.Decided;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// An aggregated feed's indexes as its registry keeps them: one per source type group (even where groups' Events go
/// into the same feed), shared only where the user asked, its fields then the union of theirs; a field of another
/// type or meaning a clash, and a promoted build's fields added.
class TestFeedIndexes {

    private static final String FEED = "PEGA";
    private static final String OWN_FEED = "PEGA-INTEGRATION-EVENTS";
    private static final String INDEX = "pega-events";
    private static final String SECURITY = "PEGA security";
    private static final String MAIL = "PEGA mail";
    private static final Decided FIRST = new Decided("user", "2026-11-13T10:00:00.000Z", "pega-1");
    private static final Decided LATER = new Decided("user", "2026-11-13T11:00:00.000Z", "pega-2");

    @Test
    void theOutputFeedsAreTheFeedsOwnAndEachGroupsOwn() {
        final Map<String, Object> registry = registry();

        assertThat(FeedIndexes.outputFeeds(registry)).containsExactly(FEED, OWN_FEED);
        assertThat(FeedIndexes.outputFeedOfGroup(registry, SECURITY)).isEqualTo(FEED);
        assertThat(FeedIndexes.outputFeedOfGroup(registry, MAIL)).isEqualTo(FEED);
        assertThat(FeedIndexes.outputFeedOfGroup(registry, "PEGA integration")).isEqualTo(OWN_FEED);
    }

    @Test
    void theSharedDecisionsAreRecordedOnceAndANewBackendClearsTheNaming() {
        final Map<String, Object> registry = registry();

        FeedIndexes.settleIndexing(registry, FieldPlan.LUCENE, null, FIRST);
        FeedIndexes.settleIndexing(registry, null, Map.of("convention", "stroom-flat"), FIRST);

        assertThat(FeedIndexes.indexing(registry)).containsEntry("backend", FieldPlan.LUCENE)
                .containsEntry("naming", Map.of("convention", "stroom-flat"));
        assertThat(JsonValues.mapOrEmpty(FeedIndexes.indexing(registry).get("decided")))
                .containsEntry("build", "pega-1");

        FeedIndexes.settleIndexing(registry, FieldPlan.ELASTICSEARCH, null, LATER);

        assertThat(FeedIndexes.indexing(registry)).containsEntry("backend", FieldPlan.ELASTICSEARCH)
                .doesNotContainKey("naming");
    }

    @Test
    void aPromotedPlanIsRecordedAsItsGroupsIndexWithTheSharedDecisions() {
        final Map<String, Object> registry = registry();

        final List<String> added = FeedIndexes.record(registry, SECURITY, FEED, firstPlan(),
                Map.of("type", "Index", "uuid", "u-1", "name", INDEX), FIRST);

        assertThat(added).containsExactly("StreamId", "EventId", "EventTime", "UserId", "TypeId");
        final Map<String, Object> entry = FeedIndexes.indexOfGroup(registry, SECURITY);
        assertThat(entry).containsEntry("index", INDEX).containsEntry("backend", FieldPlan.LUCENE);
        // The group's alone, though another group's Events go into the same feed.
        assertThat(FeedIndexes.groupsOf(entry)).containsExactly(SECURITY);
        assertThat(JsonValues.strings(entry.get("output_feeds"))).containsExactly(FEED);
        assertThat(JsonValues.mapOrEmpty(entry.get("added_by"))).containsEntry("UserId", "pega-1");
        assertThat(FeedIndexes.indexOfGroup(registry, MAIL)).isEmpty();
        assertThat(JsonValues.mapOrEmpty(registry.get(FeedIndexes.INDEXES))).containsOnlyKeys(INDEX);
        // The feed's shared decisions, from the plan where none were made in a form.
        assertThat(FeedIndexes.indexing(registry)).containsEntry("backend", FieldPlan.LUCENE)
                .containsEntry("naming", Map.of("convention", "stroom-flat"));
        assertThat(FeedIndexes.indexNamed(registry, INDEX)).isEqualTo(entry);
        assertThat(FeedIndexes.indexNamed(registry, "other")).isEmpty();
    }

    @Test
    void twoGroupsIntoTheSameFeedHaveAnIndexEach() {
        final Map<String, Object> registry = recorded();

        final List<String> added = FeedIndexes.record(registry, MAIL, FEED, plan("pega-mail-events",
                field("StreamId", "id", "@StreamId"), field("Direction", "keyword", "EventDetail/TypeId")), null,
                LATER);

        assertThat(added).containsExactly("StreamId", "Direction");
        assertThat(FeedIndexes.indexes(registry)).extracting(entry -> entry.get("index"))
                .containsExactly(INDEX, "pega-mail-events");
        assertThat(FeedIndexes.groupsOf(FeedIndexes.indexOfGroup(registry, SECURITY))).containsExactly(SECURITY);
        assertThat(FeedIndexes.groupsOf(FeedIndexes.indexOfGroup(registry, MAIL))).containsExactly(MAIL);
        assertThat(FeedIndexes.indexOfGroup(registry, MAIL)).doesNotContainKey("replaces");
        // The first group's index keeps its own fields: nothing of the second's.
        assertThat(FeedIndexes.recordedFields(FeedIndexes.indexOfGroup(registry, SECURITY)))
                .extracting(PlannedField::name).doesNotContain("Direction");
    }

    @Test
    void anIndexSharedAtTheUsersWordHoldsBothGroupsAndTheUnionOfTheirFields() {
        final Map<String, Object> registry = recorded();
        final FieldPlan shared = FeedIndexes.withInherited(plan(INDEX, field("Direction", "keyword",
                "EventDetail/TypeId")), FeedIndexes.indexOfGroup(registry, SECURITY));

        final List<String> added = FeedIndexes.record(registry, MAIL, FEED, shared, null, LATER);

        assertThat(added).containsExactly("Direction");
        assertThat(FeedIndexes.indexes(registry)).singleElement().satisfies(entry -> {
            assertThat(FeedIndexes.groupsOf(entry)).containsExactly(SECURITY, MAIL);
            assertThat(FeedIndexes.recordedFields(entry)).extracting(PlannedField::name)
                    .contains("UserId", "Direction");
            assertThat(JsonValues.mapOrEmpty(entry.get("index_doc"))).containsEntry("uuid", "u-1");
        });
        assertThat(FeedIndexes.indexOfGroup(registry, MAIL)).isEqualTo(FeedIndexes.indexOfGroup(registry, SECURITY));

        // A new version for one of them: the other stays where it is.
        FeedIndexes.record(registry, MAIL, FEED, plan("pega-events-v2", field("TypeId", "long",
                "EventDetail/TypeId")), null, LATER);

        assertThat(FeedIndexes.indexOfGroup(registry, MAIL)).containsEntry("index", "pega-events-v2")
                .containsEntry("replaces", INDEX);
        assertThat(FeedIndexes.groupsOf(FeedIndexes.indexNamed(registry, INDEX))).containsExactly(SECURITY);
    }

    @Test
    void aRegistryKeyedByOutputFeedIsReadAndRecordedByIndexName() {
        // As kept in the older form: one index per output feed, under the feed's name.
        final Map<String, Object> registry = registry();
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("index", INDEX);
        entry.put("backend", FieldPlan.LUCENE);
        entry.put("fields", firstPlan().fields().stream().map(PlannedField::toJson).toList());
        entry.put("groups", List.of(SECURITY, MAIL));
        registry.put(FeedIndexes.INDEXES, new LinkedHashMap<>(Map.of(FEED, entry)));

        assertThat(FeedIndexes.indexOfGroup(registry, MAIL)).containsEntry("index", INDEX);
        assertThat(FeedIndexes.indexNamed(registry, INDEX)).containsEntry("index", INDEX);

        FeedIndexes.record(registry, MAIL, FEED, plan(INDEX, field("Direction", "keyword", "EventDetail/TypeId")),
                null, LATER);

        assertThat(JsonValues.mapOrEmpty(registry.get(FeedIndexes.INDEXES))).containsOnlyKeys(INDEX);
        assertThat(FeedIndexes.groupsOf(FeedIndexes.indexNamed(registry, INDEX))).containsExactly(SECURITY, MAIL);
    }

    @Test
    void aGroupsIndexIsNamedLikeTheFeedsOthersWithTheGroupInIt() {
        assertThat(FeedIndexes.groupIndexName("stroom-pega-security-v1", List.of(SECURITY), "PEGA mail"))
                .isEqualTo("stroom-pega-mail-v1");
        assertThat(FeedIndexes.groupIndexName("pega-events-v1", List.of(SECURITY), "PEGA mail"))
                .isEqualTo("pega-events-pega-mail-v1");
        assertThat(FeedIndexes.groupIndexName("pega-events", List.of(SECURITY), "Mail / Audit"))
                .isEqualTo("pega-events-mail-audit");
        assertThat(FeedIndexes.groupIndexName("", List.of(), "PEGA mail")).isEqualTo("pega-mail");
    }

    @Test
    void aLaterPlanInheritsTheFieldsOfTheIndexItLacks() {
        final Map<String, Object> registry = recorded();
        final FieldPlan later = plan(INDEX, field("StreamId", "id", "@StreamId"), field("EventId", "id", "@EventId"),
                field("Direction", "keyword", "EventDetail/TypeId"));

        final FieldPlan union = FeedIndexes.withInherited(later, FeedIndexes.indexOfGroup(registry, SECURITY));

        assertThat(union.fields()).extracting(PlannedField::name)
                .containsExactly("StreamId", "EventId", "Direction", "EventTime", "UserId", "TypeId");
        assertThat(FeedIndexes.clashes(union, FeedIndexes.indexOfGroup(registry, SECURITY))).isEmpty();
        assertThat(FeedIndexes.newFields(union, FeedIndexes.indexOfGroup(registry, SECURITY)))
                .extracting(PlannedField::name)
                .containsExactly("Direction");
    }

    @Test
    void theFieldsAnIndexGainsAreThePartsOfItsFieldsOfObjects() {
        final Map<String, Object> registry = registry();
        FeedIndexes.record(registry, SECURITY, FEED, plan(FieldPlan.ELASTICSEARCH, INDEX,
                field("EventTime", "date", "EventTime/TimeCreated"), objects("users", "EventSource/User",
                        field("login", "keyword", "Id"))), null, FIRST);
        final Map<String, Object> entry = FeedIndexes.indexOfGroup(registry, SECURITY);
        final FieldPlan later = plan(FieldPlan.ELASTICSEARCH, INDEX,
                field("EventTime", "date", "EventTime/TimeCreated"),
                objects("users", "EventSource/User", field("login", "keyword", "Id"),
                        field("email", "keyword", "EmailAddress")),
                objects("hosts", "EventSource/Device", field("name", "keyword", "HostName"),
                        field("ip", "keyword", "IPAddress")));

        // A part new to a field of objects the index has is a field it gains, and a new field of objects is its parts.
        assertThat(FeedIndexes.newFields(later, entry)).extracting(PlannedField::name)
                .containsExactly("users.email", "hosts.name", "hosts.ip");
        // An index not recorded yet gains every part.
        assertThat(FeedIndexes.newFields(later.withIndexName("pega-events-v2"), entry)).extracting(PlannedField::name)
                .containsExactly("EventTime", "users.login", "users.email", "hosts.name", "hosts.ip");
    }

    @Test
    void aFieldOfAnotherTypeIsATypeClashSaidForTheBackend() {
        final Map<String, Object> entry = FeedIndexes.indexOfGroup(recorded(), SECURITY);
        final FieldPlan later = FeedIndexes.withInherited(plan(INDEX, field("TypeId", "long", "EventDetail/TypeId")),
                entry);

        final List<Clash> clashes = FeedIndexes.clashes(later, entry);

        assertThat(clashes).singleElement().satisfies(clash -> {
            assertThat(clash.kind()).isEqualTo(FeedIndexes.TYPE_CLASH);
            assertThat(clash.choices()).containsExactly(FeedIndexes.RENAME, FeedIndexes.NEW_VERSION);
            assertThat(clash.question()).isEqualTo("Field TypeId is long here but keyword in index pega-events. "
                                                   + "Which?");
            assertThat(clash.said()).contains("added by build pega-1", "Documents already indexed keep the old type");
            assertThat(clash.options("pega_integration")).containsValues(FeedIndexes.RENAME, FeedIndexes.NEW_VERSION)
                    .containsKey("Rename: rename it TypeId_pega_integration")
                    .containsKey("New index version pega-events-v2");
        });
    }

    @Test
    void anElasticsearchTypeClashSaysItCantChangeInPlace() {
        final Map<String, Object> registry = registry();
        FeedIndexes.record(registry, SECURITY, FEED, firstPlan().withFields(List.of(field("TypeId", "keyword",
                "EventDetail/TypeId"))), null, FIRST);
        final Map<String, Object> entry = new LinkedHashMap<>(FeedIndexes.indexOfGroup(registry, SECURITY));
        entry.put("backend", FieldPlan.ELASTICSEARCH);

        final List<Clash> clashes = FeedIndexes.clashes(plan(INDEX, field("TypeId", "long", "EventDetail/TypeId")),
                entry);

        assertThat(clashes).singleElement().satisfies(clash -> assertThat(clash.said())
                .contains("Elasticsearch can't change a field's type in an index that has it"));
    }

    @Test
    void aFieldReadFromAnotherPathOrDescribedOtherwiseIsAMeaningClash() {
        final Map<String, Object> entry = FeedIndexes.indexOfGroup(recorded(), SECURITY);

        final List<Clash> byPath = FeedIndexes.clashes(plan(INDEX, field("UserId", "keyword",
                "EventDetail/Send/Source/User/Id")), entry);
        final List<Clash> byDescription = FeedIndexes.clashes(plan(INDEX, PlannedField.builder()
                .name("UserId")
                .type("keyword")
                .source("EventSource/User/Id")
                .description("The operator acting.")
                .build()), FeedIndexes.indexOfGroup(described(),
                SECURITY));

        assertThat(byPath).singleElement().satisfies(clash -> {
            assertThat(clash.kind()).isEqualTo(FeedIndexes.MEANING_CLASH);
            assertThat(clash.choices()).containsExactly(FeedIndexes.SAME_MEANING, FeedIndexes.RENAME);
            assertThat(clash.question()).isEqualTo("Does field " + clash.ours().name() + " mean the same here as in "
                                                   + "index " + clash.where().index() + "?");
            assertThat(clash.detail()).contains("reads EventDetail/Send/Source/User/Id", "reads EventSource/User/Id");
        });
        assertThat(byDescription).singleElement().satisfies(clash -> assertThat(clash.detail())
                .contains("described as 'The operator acting.'", "described as 'The user logging on.'"));
    }

    @Test
    void theSameMeaningIsNoClashWhateverTheCaseOrAFullStop() {
        final Map<String, Object> entry = FeedIndexes.indexOfGroup(described(), SECURITY);

        assertThat(FeedIndexes.clashes(plan(INDEX, PlannedField.builder()
                .name("UserId")
                .type("keyword")
                .source("EventSource/User/Id")
                .description("the user  logging on")
                .build()), entry)).isEmpty();
        // Reading more than the index's field (both groups' paths) is no clash.
        assertThat(FeedIndexes.clashes(plan(INDEX, field("UserId", "keyword",
                "EventSource/User/Id | EventDetail/Send/Source/User/Id")), FeedIndexes.indexOfGroup(recorded(),
                SECURITY))).isEmpty();
        // The ids and the time mean the same in every group.
        assertThat(FeedIndexes.clashes(plan(INDEX, field("EventTime", "date", "EventDetail/Time")),
                FeedIndexes.indexOfGroup(recorded(), SECURITY))).isEmpty();
    }

    @Test
    void anotherIndexHasNoClashes() {
        final Map<String, Object> entry = FeedIndexes.indexOfGroup(recorded(), SECURITY);

        assertThat(FeedIndexes.clashes(plan("pega-events-v2", field("TypeId", "long", "EventDetail/TypeId")),
                entry)).isEmpty();
        assertThat(FeedIndexes.clashes(plan(INDEX, field("TypeId", "long", "EventDetail/TypeId")), Map.of()))
                .isEmpty();
    }

    @Test
    void aConstantOfTheSameValueIsNoClashWhateverItsDescription() {
        // A later build re-wording a constant's description must not be a meaning clash, or the field the recommended
        // answer (same meaning) makes has no value.
        for (final String backend : List.of(FieldPlan.LUCENE, FieldPlan.ELASTICSEARCH)) {
            final Map<String, Object> entry = recordedWithConstant(backend, "ACME", "The organisation.");
            final FieldPlan later = plan(backend, INDEX, field("EventTime", "date", "EventTime/TimeCreated"),
                    PlannedField.constant("Org", "ACME", "Organisation name."));

            assertThat(FeedIndexes.clashes(later, entry)).as(backend).isEmpty();
        }
    }

    @Test
    void aConstantsNewValueIsTakenOnLuceneForTheDocumentsFromNowOn() {
        final Map<String, Object> registry = registry();
        FeedIndexes.record(registry, SECURITY, FEED, plan(FieldPlan.LUCENE, INDEX, field("EventTime", "date",
                "EventTime/TimeCreated"), PlannedField.constant("Org", "ACME", "The organisation.")), null, FIRST);
        final FieldPlan later = plan(FieldPlan.LUCENE, INDEX, field("EventTime", "date", "EventTime/TimeCreated"),
                PlannedField.constant("Org", "ACME Pty Ltd", "The organisation."));

        assertThat(FeedIndexes.clashes(later, FeedIndexes.indexOfGroup(registry, SECURITY))).isEmpty();
        assertThat(FeedIndexes.constantChanges(later, FeedIndexes.indexOfGroup(registry, SECURITY)))
                .singleElement().asString().contains("Org", "'ACME'", "'ACME Pty Ltd'", "keep");

        FeedIndexes.record(registry, SECURITY, FEED, later, null, LATER);
        assertThat(FeedIndexes.recordedFields(FeedIndexes.indexOfGroup(registry, SECURITY)))
                .filteredOn(field -> "Org".equals(field.name()))
                .singleElement()
                .satisfies(field -> assertThat(field.constant()).isEqualTo("ACME Pty Ltd"));
    }

    @Test
    void aConstantsNewValueOnElasticsearchIsANewIndexVersionOrTheOldValue() {
        // Elasticsearch refuses a constant_keyword's new value in an index that has one (as of 9.5: "Cannot update
        // parameter [value]"), and documents carrying another value.
        final Map<String, Object> entry = recordedWithConstant(FieldPlan.ELASTICSEARCH, "ACME", "The organisation.");
        final FieldPlan later = plan(FieldPlan.ELASTICSEARCH, INDEX, field("EventTime", "date",
                "EventTime/TimeCreated"), PlannedField.constant("Org", "ACME Pty Ltd", "The organisation."));

        final List<Clash> clashes = FeedIndexes.clashes(later, entry);

        assertThat(clashes).singleElement().satisfies(clash -> {
            assertThat(clash.kind()).isEqualTo(FeedIndexes.VALUE_CLASH);
            assertThat(clash.choices()).containsExactly(FeedIndexes.NEW_VERSION, FeedIndexes.KEEP_VALUE);
            assertThat(clash.options("sec").values()).containsExactly(FeedIndexes.NEW_VERSION,
                    FeedIndexes.KEEP_VALUE);
            assertThat(clash.question()).contains("Org", "'ACME Pty Ltd'", "'ACME'", INDEX);
            assertThat(clash.said()).contains("constant_keyword", "can't change");
        });
        final Clash clash = clashes.getFirst();
        final FieldPlan versioned = FeedIndexes.resolved(later, entry, clash, FeedIndexes.NEW_VERSION, null);
        assertThat(versioned.indexName()).isEqualTo("pega-events-v2");
        assertThat(constantOf(versioned)).isEqualTo("ACME Pty Ltd");
        final FieldPlan kept = FeedIndexes.resolved(later, entry, clash, FeedIndexes.KEEP_VALUE, null);
        assertThat(kept.indexName()).isEqualTo(INDEX);
        assertThat(constantOf(kept)).isEqualTo("ACME");
        assertThat(FeedIndexes.clashes(kept, entry)).isEmpty();
        assertThatThrownBy(() -> FeedIndexes.resolved(later, entry, clash, FeedIndexes.SAME_MEANING, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void eachAnswerResolvesItsClash() {
        final Map<String, Object> entry = FeedIndexes.indexOfGroup(recorded(), SECURITY);
        final FieldPlan typed = FeedIndexes.withInherited(plan(INDEX, field("TypeId", "long", "EventDetail/TypeId")),
                entry);
        final Clash typeClash = FeedIndexes.clashes(typed, entry).getFirst();
        final FieldPlan meant = FeedIndexes.withInherited(plan(INDEX, field("UserId", "keyword",
                "EventDetail/Send/Source/User/Id")), entry);
        final Clash meaningClash = FeedIndexes.clashes(meant, entry).getFirst();

        final FieldPlan renamed = FeedIndexes.resolved(typed, entry, typeClash, FeedIndexes.RENAME, "pega_mail");
        final FieldPlan versioned = FeedIndexes.resolved(typed, entry, typeClash, FeedIndexes.NEW_VERSION, null);
        final FieldPlan same = FeedIndexes.resolved(meant, entry, meaningClash, FeedIndexes.SAME_MEANING, null);

        // Renamed: the build's field of its own, the index's own inherited again.
        assertThat(renamed.fields()).extracting(PlannedField::name).contains("TypeId_pega_mail", "TypeId");
        assertThat(renamed.fields()).filteredOn(field -> "TypeId".equals(field.name()))
                .singleElement()
                .satisfies(field -> assertThat(field.type()).isEqualTo("keyword"));
        assertThat(FeedIndexes.clashes(renamed, entry)).isEmpty();
        // A new version: every group's fields, the build's type, nothing clashing.
        assertThat(versioned.indexName()).isEqualTo("pega-events-v2");
        assertThat(versioned.fields()).extracting(PlannedField::name).contains("TypeId", "UserId", "EventTime");
        assertThat(versioned.fields()).filteredOn(field -> "TypeId".equals(field.name()))
                .singleElement()
                .satisfies(field -> assertThat(field.type()).isEqualTo("long"));
        assertThat(FeedIndexes.clashes(versioned, entry)).isEmpty();
        // The same meaning: one field, read from both.
        assertThat(same.fields()).filteredOn(field -> "UserId".equals(field.name()))
                .singleElement()
                .satisfies(field -> assertThat(field.source())
                        .isEqualTo("EventSource/User/Id | EventDetail/Send/Source/User/Id"));
        assertThat(FeedIndexes.clashes(same, entry)).isEmpty();
        assertThatThrownBy(() -> FeedIndexes.resolved(meant, entry, meaningClash, FeedIndexes.NEW_VERSION, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aPromotedLaterBuildAddsItsFieldsForwardOnly() {
        final Map<String, Object> registry = recorded();
        final Map<String, Object> entry = FeedIndexes.indexOfGroup(registry, SECURITY);
        final FieldPlan later = FeedIndexes.resolved(FeedIndexes.withInherited(plan(INDEX, field("UserId", "keyword",
                        "EventDetail/Send/Source/User/Id"), field("Direction", "keyword", "EventDetail/TypeId")),
                entry), entry, FeedIndexes.clashes(FeedIndexes.withInherited(plan(INDEX, field("UserId", "keyword",
                "EventDetail/Send/Source/User/Id")), entry), entry).getFirst(), FeedIndexes.SAME_MEANING, null);

        final List<String> added = FeedIndexes.record(registry, SECURITY, FEED, later, null, LATER);

        assertThat(added).containsExactly("Direction");
        final Map<String, Object> after = FeedIndexes.indexOfGroup(registry, SECURITY);
        assertThat(JsonValues.mapOrEmpty(after.get("index_doc"))).containsEntry("uuid", "u-1");
        assertThat(JsonValues.mapOrEmpty(after.get("added_by"))).containsEntry("UserId", "pega-1")
                .containsEntry("Direction", "pega-2");
        assertThat(FeedIndexes.recordedFields(after)).filteredOn(field -> "UserId".equals(field.name()))
                .singleElement()
                .satisfies(field -> assertThat(field.source()).contains("EventDetail/Send/Source/User/Id"));
    }

    @Test
    void aNewVersionReplacesTheIndexRecorded() {
        final Map<String, Object> registry = recorded();

        final List<String> added = FeedIndexes.record(registry, SECURITY, FEED, plan("pega-events-v2",
                field("TypeId", "long", "EventDetail/TypeId")), null, LATER);

        assertThat(added).containsExactly("TypeId");
        assertThat(FeedIndexes.indexOfGroup(registry, SECURITY)).containsEntry("index", "pega-events-v2")
                .containsEntry("replaces", INDEX)
                .doesNotContainKey("index_doc");
        // No group's Events left in the old one: it is no longer recorded.
        assertThat(FeedIndexes.indexNamed(registry, INDEX)).isEmpty();
    }

    @Test
    void theNextVersionCountsOn() {
        assertThat(FeedIndexes.nextVersion("acme")).isEqualTo("acme-v2");
        assertThat(FeedIndexes.nextVersion("acme-v2")).isEqualTo("acme-v3");
        assertThat(FeedIndexes.nextVersion("acme_V9")).isEqualTo("acme_V10");
        assertThat(FeedIndexes.renamed("TypeId", "")).isEqualTo("TypeId_2");
    }

    @Test
    void theRegistrySaysItsIndexes() {
        final Map<String, Object> registry = recorded();

        final String text = SourceTypeRegistry.render(registry);

        assertThat(text).contains("## Indexes", "Shared by every build of the feed: backend lucene, fields named by "
                                                + "the stroom-flat convention",
                "Each source type group has an index of its own, unless the user chose to share one.",
                "* Index `pega-events` (lucene), 5 field(s), for group(s) PEGA security; it indexes the Events in "
                + "feed(s) PEGA.");
        assertThat(SourceTypeRegistry.read(text)).containsKey(FeedIndexes.INDEXES);
    }

    @Test
    void theRegistryCountsAnIndexsFieldsAsItsTemplateMapsThem() {
        // A field of objects is a field of the index per item (users.login, users.domain), as the promotion's
        // approval counts them: the registry said fewer fields than the index has.
        final Map<String, Object> registry = registry();
        FeedIndexes.record(registry, SECURITY, FEED, plan(INDEX, field("EventTime", "date", "EventTime/TimeCreated"),
                objects("users", "EventDetail//User", field("login", "keyword", "Id"),
                        field("domain", "keyword", "Domain"))), null, FIRST);

        final String text = SourceTypeRegistry.render(registry);

        assertThat(text).contains("* Index `pega-events` (lucene), 3 field(s), for group(s) PEGA security; it indexes "
                                  + "the Events in feed(s) PEGA.");
        // No group named for the Events' feed.
        assertThat(text).doesNotContain("for group(s) PEGA security, Events");
    }

    // --- fixtures ---

    private static Map<String, Object> registry() {
        final List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(row("PegaSecurityEvent", "PEGA security", null));
        rows.add(row("PegaMail", "PEGA mail", null));
        rows.add(row("PegaIntegration", "PEGA integration", OWN_FEED));
        final Map<String, Object> parked = new LinkedHashMap<>();
        parked.put("name", "PegaDB");
        parked.put("status", "parked");
        rows.add(parked);
        final Map<String, Object> registry = new LinkedHashMap<>();
        registry.put("feed", FEED);
        registry.put("field", "sourcetype");
        registry.put("rows", rows);
        return registry;
    }

    private static Map<String, Object> row(final String name, final String group, final String outputFeed) {
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", name);
        row.put("match", "value");
        row.put("value", name);
        row.put("status", "translated");
        row.put("group", group);
        if (outputFeed != null) {
            row.put("output_feed", outputFeed);
        }
        return row;
    }

    // The registry once the first build's plan is promoted.
    private static Map<String, Object> recorded() {
        final Map<String, Object> registry = registry();
        FeedIndexes.record(registry, SECURITY, FEED, firstPlan(), Map.of("type", "Index", "uuid", "u-1", "name",
                INDEX), FIRST);
        return registry;
    }

    // As recorded(), its user field described.
    private static Map<String, Object> described() {
        final Map<String, Object> registry = registry();
        final List<PlannedField> fields = new ArrayList<>(firstPlan().fields());
        fields.replaceAll(field -> "UserId".equals(field.name())
                ? PlannedField.builder()
                        .name("UserId")
                        .type("keyword")
                        .source("EventSource/User/Id")
                        .description("The user logging on.")
                        .build()
                : field);
        FeedIndexes.record(registry, SECURITY, FEED, firstPlan().withFields(fields), null, FIRST);
        return registry;
    }

    private static FieldPlan firstPlan() {
        return plan(INDEX, field("StreamId", "id", "@StreamId"), field("EventId", "id", "@EventId"),
                field("EventTime", "date", "EventTime/TimeCreated"), field("UserId", "keyword", "EventSource/User/Id"),
                field("TypeId", "keyword", "EventDetail/TypeId"));
    }

    // The index as recorded for the first build, with a constant Org field.
    private static Map<String, Object> recordedWithConstant(final String backend,
                                                            final String value,
                                                            final String description) {
        final Map<String, Object> registry = registry();
        FeedIndexes.record(registry, SECURITY, FEED, plan(backend, INDEX, field("EventTime", "date",
                "EventTime/TimeCreated"), PlannedField.constant("Org", value, description)), null, FIRST);
        return FeedIndexes.indexOfGroup(registry, SECURITY);
    }

    private static String constantOf(final FieldPlan plan) {
        return plan.fields().stream()
                .filter(field -> "Org".equals(field.name()))
                .findFirst()
                .orElseThrow()
                .constant();
    }

    private static FieldPlan plan(final String index, final PlannedField... fields) {
        return plan(FieldPlan.LUCENE, index, fields);
    }

    private static FieldPlan plan(final String backend, final String index, final PlannedField... fields) {
        return new FieldPlan(backend, index, "EventTime", List.of(fields), List.of(), null, List.of(),
                List.of(), true, "stroom-flat", List.of(), null, Map.of(), null);
    }

    private static PlannedField field(final String name, final String type, final String source) {
        return PlannedField.of(name, type, source);
    }

    private static PlannedField objects(final String name, final String source, final PlannedField... items) {
        return PlannedField.builder()
                .name(name)
                .type(PlannedField.OBJECT)
                .source(source)
                .items(List.of(items))
                .build();
    }
}
