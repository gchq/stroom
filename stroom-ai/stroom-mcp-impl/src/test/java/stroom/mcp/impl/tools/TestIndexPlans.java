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

import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.indexing.EcsSchema;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.FieldPlans;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.validation.XsltVersionHistory;
import stroom.docref.DocRef;
import stroom.mcp.impl.BundledKnowledge;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.security.api.SecurityContext;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class TestIndexPlans {

    private static final FieldPlan PLAN = FieldPlan.of("elasticsearch", "acme-v1", "@timestamp", List.of(
            PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
            PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
            PlannedField.of("source.ip", "ip",
                    "EventDetail/Network/*/Source/IPAddress | EventSource/Device/IPAddress")));

    @Test
    void aPlanAmendedSinceTheIndexingXsltWasSavedIsTheOneTakenAndTheXsltIsSaidToBeBehind() {
        // The namespace changed by draft_index_mapping changes= after the indexing XSLT was saved must reach
        // propose_index_template, not the plan kept with the XSLT with the amendment lost.
        final BuildWorld world = new BuildWorld();
        final FieldPlan saved = plan("acme.door.id");
        final FieldPlan amended = plan("acmedoor.door.id");
        final DocRef xslt = new DocRef(XsltDoc.TYPE, "ixx", "ACME-Indexing");
        PipelineLayers.given(world.pipelineService, "ix", PipelineLayers.of(PipelineLayers.layer("ix")
                .chain("xsltFilter", "XSLTFilter", "indexingFilter", "ElasticIndexingFilter")
                .property("xsltFilter", "xslt", xslt)));
        world.inBuild("acme-v1", PipelineDoc.TYPE, "ACME-Indexing", "ix");
        world.inBuild("acme-v1", XsltDoc.TYPE, xslt.getName(), xslt.getUuid());
        world.docs.put("ixx", XsltDoc.builder().uuid("ixx").name(xslt.getName()).version("v1")
                .description(KeptMapping.withMapping("", "index", saved.toJson())).build());
        final IndexPlans plans = new IndexPlans(new IndexingMemory(Mockito.mock(SecurityContext.class)),
                new KeptMappings(world.pipelineShapes, world.documentAccess), null, null);
        // Before the build's record is read (or with nothing in it), the plan kept with the XSLT.
        assertThat(plans.given(null, List.of(), "ix").toJson()).isEqualTo(saved.toJson());
        plans.setBuilds(world::records, world::guard);
        assertThat(plans.behind("ix")).isEmpty();

        plans.keepForBuild("acme-v1", amended);

        assertThat(plans.given(null, List.of(), "ix").toJson()).isEqualTo(amended.toJson());
        assertThat(plans.behind("ix")).hasValueSatisfying(said -> assertThat(said)
                .contains("'ACME-Indexing' was saved from an earlier plan than the build's latest for index "
                          + "'ecs-acme-v1'")
                .contains("save_xslt uuid=ixx with no code next"));
        // A plan given is taken as it is.
        assertThat(plans.given(saved, List.of(), "ix")).isSameAs(saved);
        // Saved again from it: the XSLT is the build's latest.
        world.docs.put("ixx", XsltDoc.builder().uuid("ixx").name(xslt.getName()).version("v2")
                .description(KeptMapping.withMapping("", "index", amended.toJson())).build());
        assertThat(plans.behind("ix")).isEmpty();
    }

    @Test
    void theLatestPlanIsTakenToDraftAgainFromOnlyOnceTheMappingChangedUnderIt() {
        final BuildWorld world = new BuildWorld();
        world.inBuild("acme-v1", XsltDoc.TYPE, "ACME-Translation", "x");
        translation(world, Map.of("events", List.of("login")));
        final IndexPlans plans = new IndexPlans(new IndexingMemory(Mockito.mock(SecurityContext.class)),
                new KeptMappings(world.pipelineShapes, world.documentAccess), null, null);
        plans.setBuilds(world::records, world::guard);
        // Without the inputs' digests, nothing is judged.
        assertThat(plans.latestBehindMapping("acme-v1", "ecs-acme-v1")).isEmpty();
        plans.setInputDigests(() -> new InputDigests(world::records, world::guard, world.documentAccess,
                () -> Mockito.mock(EventsFreshness.class)));
        final FieldPlan latest = plan("acme.door.id");
        plans.keepForBuild("acme-v1", latest);
        assertThat(plans.latestBehindMapping("acme-v1", "ecs-acme-v1")).isEmpty();

        translation(world, Map.of("events", List.of("login", "logout")));

        assertThat(plans.latestBehindMapping("acme-v1", "ecs-acme-v1")).map(FieldPlan::toJson)
                .contains(latest.toJson());
        assertThat(plans.latestBehindMapping("acme-v1", "another-index")).isEmpty();
    }

    @Test
    void theSourcesADraftProposedAreKeptByIndexInTheBuildsRecord() {
        final BuildWorld world = new BuildWorld();
        world.inBuild("acme-v1", XsltDoc.TYPE, "ACME-Translation", "x");
        final IndexPlans plans = new IndexPlans(new IndexingMemory(Mockito.mock(SecurityContext.class)),
                new KeptMappings(world.pipelineShapes, world.documentAccess), null, null);
        assertThat(plans.proposedBefore("acme-v1", "ecs-acme-v1")).isNull();
        plans.setBuilds(world::records, world::guard);
        assertThat(plans.proposedBefore("acme-v1", "ecs-acme-v1")).isNull();

        plans.keepProposal("acme-v1", plan("acme.door.id"));
        plans.keepProposal(null, plan("ignored"));

        assertThat(plans.proposedBefore("acme-v1", "ecs-acme-v1"))
                .containsExactly("EventTime/TimeCreated", "EventSource/Device/Id");
        assertThat(plans.proposedBefore("acme-v1", "acme-v2")).isNull();
        // A field the plan no longer has: its source was taken out.
        final FieldPlan without = FieldPlan.of("elasticsearch", "ecs-acme-v1", "@timestamp", List.of(
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated")));
        assertThat(plans.removedSources("acme-v1", without)).containsExactly("EventSource/Device/Id");
        assertThat(plans.removedSources("acme-v1", plan("acme.door.id"))).isEmpty();
        assertThat(plans.removedSources(null, without)).isEmpty();
        assertThat(plans.removedSources("acme-v1", without.withIndexName("acme-v2"))).isEmpty();
    }

    // The build's translation XSLT x, keeping this mapping.
    private static void translation(final BuildWorld world, final Map<String, Object> mapping) {
        world.docs.put("x", XsltDoc.builder().uuid("x").name("ACME-Translation").version("v0")
                .description(KeptMapping.withMapping("", KeptMapping.TRANSLATION, Map.of("mapping", mapping)))
                .build());
    }

    private static FieldPlan plan(final String field) {
        return FieldPlan.of("elasticsearch", "ecs-acme-v1", "@timestamp", List.of(
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of(field, "keyword", "EventSource/Device/Id")));
    }

    @Test
    void coreFieldsMostEventsLeaveEmptyAreNamedWithTheirPaths() {
        // event.action empty in most documents (e.g. 2,233 of 2,457) must be said.
        final FieldPlan plan = FieldPlan.of("elasticsearch", "acme", "@timestamp", List.of(
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("event.action", "keyword", "EventDetail/Send/Action"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
                PlannedField.of("acme.ticket", "keyword", "EventDetail/Send/Data"))).withConvention("ecs", List.of());
        final Map<String, Double> populated = Map.of("EventTime/TimeCreated", 100.0, "EventDetail/Send/Action", 9.1,
                "EventSource/User/Id", 80.0, "EventDetail/Send/Data", 2.0);
        final EcsSchema ecs = EcsSchema.from(new BundledKnowledge()).orElseThrow();

        assertThat(IndexPlans.mostlyEmptyCore(plan, populated, ecs))
                .containsExactly("event.action <- EventDetail/Send/Action: in 9.1% of events read");
        // Without a convention, only the time field is core.
        assertThat(IndexPlans.mostlyEmptyCore(plan.withConvention(null, List.of()), populated, ecs)).isEmpty();
    }

    @Test
    void aCoreFieldNoEventReadPopulatesIsNamedToo() {
        // event.action in the plan, written by no event, must be said, not left until a search on it fails
        // (Elasticsearch never mapped it).
        final FieldPlan plan = FieldPlan.of("elasticsearch", "acme", "@timestamp", List.of(
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("event.action", "keyword", "EventDetail/*/Action"),
                PlannedField.of("acme.ticket", "keyword", "EventDetail/Send/Data"))).withConvention("ecs", List.of());
        final Map<String, Double> populated = Map.of("EventTime/TimeCreated", 100.0, "EventDetail/TypeId", 100.0);
        final EcsSchema ecs = EcsSchema.from(new BundledKnowledge()).orElseThrow();

        assertThat(IndexPlans.mostlyEmptyCore(plan, populated, ecs))
                .containsExactly("event.action <- EventDetail/*/Action: in no event read");
        // Read from the TypeId where an event has no Action: every event has it.
        final FieldPlan fallback = FieldPlan.of("elasticsearch", "acme", "@timestamp", List.of(
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("event.action", "keyword", FieldPlans.orElse("EventDetail/*/Action",
                        "EventDetail/TypeId")))).withConvention("ecs", List.of());
        assertThat(IndexPlans.mostlyEmptyCore(fallback, populated, ecs)).isEmpty();
    }

    @Test
    void aDraftedPlansFieldsAreShownToTheUserAsATable() {
        // The agent must not ask the user to approve an index of fields it has never shown them.
        final Map<String, Object> drafted = drafted();

        final Map<String, Object> shown = IndexPlans.withShownPlan(drafted, true);

        assertThat(shown.keySet()).startsWith("status", "table");
        assertThat(shown).containsEntry("status", "needs_showing").containsEntry("plan", PLAN.toJson());
        assertThat(String.valueOf(shown.get("table")))
                .startsWith("## Index fields planned for 'acme-v1'\n\n| # | Field | Type | Source path |")
                .contains("| 2 | `user.name` | keyword | `EventSource/User/Id` |")
                // A union's pipes don't split the cell.
                .contains("| 3 | `source.ip` | ip | `EventDetail/Network/*/Source/IPAddress \\| "
                          + "EventSource/Device/IPAddress` |");
        assertThat(String.valueOf(shown.get("hint"))).startsWith("The chat shows the user the plan's fields")
                .endsWith("Review unmapped paths.");
    }

    @Test
    void anotherClientsAgentIsToldToShowTheTable() {
        final Map<String, Object> shown = IndexPlans.withShownPlan(drafted(), false);

        assertThat(shown).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(shown.get("hint"))).startsWith("Show the user the plan's fields (table) in your "
                                                                 + "reply");
    }

    @Test
    void aResultWithoutAPlanOrWithAStatusOfItsOwnIsLeftAsItIs() {
        final Map<String, Object> asking = new LinkedHashMap<>(Map.of("status", "needs_confirmation",
                "plan", PLAN.toJson()));
        assertThat(IndexPlans.withShownPlan(asking, true)).isSameAs(asking);
        final Map<String, Object> options = new LinkedHashMap<>(Map.of("drafted", false));
        assertThat(IndexPlans.withShownPlan(options, true)).isSameAs(options);
        final Map<String, Object> unreadable = new LinkedHashMap<>(Map.of("plan", Map.of("fields", "none")));
        assertThat(IndexPlans.withShownPlan(unreadable, true)).isSameAs(unreadable);
    }

    @Test
    void aPlanIsShownWholeOnceThenOnlyWhatAChangeDid() {
        // The whole table is not shown again for every draft and amendment.
        final AtomicLong now = new AtomicLong(1_000_000);
        final IndexPlans plans = new IndexPlans(new IndexingMemory(Mockito.mock(SecurityContext.class), now::get),
                null, null, null);

        final Map<String, Object> first = plans.shown(drafted(), true);
        assertThat(first).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(first.get("table"))).startsWith("## Index fields planned for 'acme-v1'");

        // Drafted again as it was: nothing shown.
        final Map<String, Object> again = plans.shown(drafted(), true);
        assertThat(again).doesNotContainKeys("status", "table");
        assertThat(String.valueOf(again.get("hint"))).startsWith("The plan's fields are as the user was shown them");

        // Amended: only the row it changed and the field it removed, numbered as in the whole table.
        final FieldPlan amended = PLAN.withFields(List.of(PLAN.fields().get(0),
                PlannedField.of("user.name", "keyword", "EventSource/User/Name")));
        final Map<String, Object> change = plans.shown(drafted(amended), true);
        assertThat(change).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(change.get("table")))
                .startsWith("## Changes to the index fields planned for 'acme-v1'")
                .contains("| 2 | `user.name` | keyword | `EventSource/User/Name` |")
                .doesNotContain("@timestamp")
                .contains("Removed: `source.ip`.")
                .endsWith("The other 1 field(s) are as shown before.");
        assertThat(String.valueOf(change.get("hint"))).startsWith("The chat shows the user what the change did");

        // In view for its form while shown lately; shown long ago, it is shown whole again first.
        assertThat(plans.inViewForForm(amended, "c1")).isTrue();
        assertThat(plans.inViewForForm(PLAN, "c1")).isFalse();
        now.addAndGet(IndexPlans.SHOWN_FRESH_MS + 1);
        assertThat(plans.inViewForForm(amended, "c1")).isFalse();
        // Said to be shown again for the time passed only as it was shown: a changed plan is a new table.
        assertThat(plans.shownAgo(amended)).contains(IndexPlans.SHOWN_FRESH_MS + 1);
        assertThat(plans.shownAgo(PLAN)).isEmpty();
        plans.formAskedBy(amended, "c1");
        // The call that asked its form, made again with the answer, however long the user took.
        assertThat(plans.inViewForForm(amended, "c1")).isTrue();
        assertThat(plans.inViewForForm(amended, "c2")).isFalse();
        assertThat(plans.showWhole(amended)).startsWith("## Index fields planned for 'acme-v1'");
        assertThat(plans.inViewForForm(amended, "c2")).isTrue();
    }

    @Test
    void aPlanIsConfirmedAsItIsNowOnly() {
        final BuildWorld world = new BuildWorld();
        world.folder("System/" + BuildWorld.WORKSPACE + "/acme-v1");
        final IndexPlans plans = new IndexPlans(new IndexingMemory(Mockito.mock(SecurityContext.class)), null,
                null, null);
        plans.setBuilds(world::records, world::guard);
        assertThat(plans.confirmed("acme-v1", PLAN)).isFalse();

        plans.confirm("acme-v1", PLAN);

        assertThat(plans.confirmed("acme-v1", PLAN)).isTrue();
        // Kept with the build: another node, or the user's memory gone, knows it too.
        final IndexPlans elsewhere = new IndexPlans(new IndexingMemory(Mockito.mock(SecurityContext.class)), null,
                null, null);
        elsewhere.setBuilds(world::records, world::guard);
        assertThat(elsewhere.confirmed("acme-v1", PLAN)).isTrue();
        // Changed since: not confirmed.
        final FieldPlan changed = PLAN.withFields(PLAN.fields().subList(0, 2));
        assertThat(plans.confirmed("acme-v1", changed)).isFalse();
        assertThat(elsewhere.confirmed(null, PLAN)).isFalse();
    }

    private static Map<String, Object> drafted() {
        return drafted(PLAN);
    }

    private static Map<String, Object> drafted(final FieldPlan plan) {
        final Map<String, Object> drafted = new LinkedHashMap<>();
        drafted.put("plan", plan.toJson());
        drafted.put("problems", List.of());
        drafted.put("hint", "Review unmapped paths.");
        return drafted;
    }

    @Test
    void anIndexingXsltEditedByHandSinceSavedFromItsPlanMakesThePlanStale() {
        // A hand edit saved in Stroom left the plan counting what the index must hold, though it no longer said what
        // the XSLT writes.
        final String code = PLAN.xslt();
        final String saved = XsltVersionHistory.withPending(KeptMapping.withMapping("", "index", PLAN.toJson()),
                null, "pk", "Created", "stroom-mcp", Instant.parse("2026-10-10T09:00:00Z"), code);
        assertThat(IndexPlans.handEdited(kept(code, saved))).isEmpty();

        final String edited = code.replace("</xsl:stylesheet>", "<!-- by hand --><xsl:template match=\"x\"/>"
                                                                + "</xsl:stylesheet>");
        assertThat(IndexPlans.handEdited(kept(edited, saved))).hasValue("its indexing XSLT 'ACME-Indexing' was "
                                                                        + "edited by hand since it was saved from "
                                                                        + "the plan kept with it, and differs from "
                                                                        + "what that plan generates");
        // With no record of how it was saved, it isn't known to be edited.
        assertThat(IndexPlans.handEdited(kept(edited, KeptMapping.withMapping("", "index", PLAN.toJson()))))
                .isEmpty();
    }

    private static KeptMappings.KeptXslt kept(final String code, final String description) {
        return new KeptMappings.KeptXslt(new KeptMapping.Kept("index", PLAN.toJson()), "xsltFilter",
                XsltDoc.builder().uuid("ixx").name("ACME-Indexing").data(code).description(description).build());
    }
}
