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

import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.instructions.InstructionRules.RequiredImport;
import stroom.ai.impl.tools.validation.XsltSafety;
import stroom.pipeline.shared.XsltDoc;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// save_xslt, the tool.
class TestSaveXsltTool {

    private static final String BUILD = "acme-v1";
    private static final String HAND = """
            <xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xpath-default-namespace="records:2" \
            version="3.0">
              <xsl:template match="record">
                <Event><Description>Printed document (A4)</Description>{BODY}</Event>
              </xsl:template>
            </xsl:stylesheet>""";

    private final TranslationWorld world = new TranslationWorld();

    @Test
    void saveXsltGeneratesAnIndexingXsltFromItsPlanAndTakesNoMapping() {
        // A translation from a mapping is saved by build_translation_xslt; save_xslt's copy of the mapping schema
        // was ~4,500 tokens of tool definition in every model's context.
        final SaveXsltTool tool = world.saveXsltTool();
        assertThat(tool.definition().parameters().properties()).doesNotContainKey("mapping");
        final Map<String, Object> plan = lucenePlan();

        final Map<String, Object> saved = world.call(tool, Map.of("build", BUILD, "name", "ACME-INDEX-XSLT",
                "index_plan", plan));

        final XsltDoc xslt = world.xslt(String.valueOf(saved.get("uuid")));
        assertThat(xslt.getData()).isEqualTo(FieldPlan.fromJson(plan).xslt());
        assertThat(FieldPlan.fromJson(KeptMapping.readMapping(xslt.getDescription()).orElseThrow().payload()))
                .isEqualTo(FieldPlan.fromJson(plan));
        assertThat(String.valueOf(world.call(tool, Map.of("build", BUILD, "name", "ACME-Events")).get("error")))
                .contains("build_translation_xslt");
    }

    @Test
    void aPlanPassedBackWithoutItsEventsNamespaceGetsTheDraftedOnesBack() {
        // Events in an environment's fork of the schema: the agent's copy of the plan may leave out
        // events_namespace, and the XSLT would then read event-logging:3 and match no events.
        final String fork = "file://xml/schema/accounting/events";
        final FieldPlan drafted = FieldPlan.fromJson(lucenePlan()).withEventsNamespace(fork);
        final SaveXsltTool tool = world.saveXsltTool(Map.of(drafted.indexName(), drafted));

        final Map<String, Object> saved = world.call(tool, Map.of("build", BUILD, "name", "ACME-INDEX-XSLT",
                "index_plan", lucenePlan()));

        assertThat(world.xslt(String.valueOf(saved.get("uuid"))).getData())
                .contains("xpath-default-namespace=\"" + fork + "\"");
    }

    @Test
    void aPartialPlanIsRefusedSayingWhatIsMissingAndThatLeavingItOutUsesTheDraftedOne() {
        // Seen in a Haiku eval run: index_plan without its fields was refused with "1 validation error for
        // FieldPlan fields Field required"; the agent then left index_plan out, which used the drafted plan.
        final Map<String, Object> partial = new LinkedHashMap<>(lucenePlan());
        partial.remove("fields");
        final SaveXsltTool tool = world.saveXsltTool(Map.of("acme", FieldPlan.fromJson(lucenePlan())));

        final String error = String.valueOf(world.call(tool, Map.of("build", BUILD, "name", "ACME-INDEX-XSLT",
                "index_plan", partial)).get("error"));

        assertThat(error).doesNotContain("validation error").doesNotContain("Field required")
                .contains("index_plan is not a whole index plan: `fields` is missing")
                .contains("Leave index_plan out")
                .contains("the plan draft_index_mapping drafted or amended in this session");
    }

    @Test
    void aCopysXsltIsNotEditedByHandBeforeItIsReadBack() {
        // Seen in eval case 97 on Haiku: the copy's XSLT saved by hand straight after copy_pipeline, never read
        // back, so the build had no mapping and no catalogue.
        final SaveXsltTool tool = world.saveXsltTool();
        final String code = HAND.replace("{BODY}", "");
        final String uuid = String.valueOf(world.call(tool, Map.of("build", BUILD, "name", "n", "code", code))
                .get("uuid"));
        world.facts.startFrom = Map.of("choice", ExistingTranslations.EXISTING, "pipeline", Map.of("name",
                "ACME-Events", "uuid", "prod-ev"));
        world.facts.docs.add(FakeBuildFacts.doc("Pipeline", "ev", "ACME-Events-V1.1", "version_of", "prod-ev"));
        world.facts.docs.add(FakeBuildFacts.doc("XSLT", uuid, "n", "version_of", "prod-x"));
        world.facts.stages = Map.of("ev", "translation");

        final String refused = String.valueOf(world.call(tool, Map.of("build", BUILD, "uuid", uuid, "code",
                HAND.replace("{BODY}", "<Extra/>"))).get("error"));

        assertThat(refused).contains("Not yet: rebuild_mapping uuid=" + uuid + " pipeline_uuid=ev first",
                "build_translation_xslt uuid=" + uuid, "Nothing was saved");
        assertThat(world.xslt(uuid).getData()).isEqualTo(code);
        // Read back (its mapping kept), it is changed as any other.
        world.facts.mappings = Map.of(uuid, FakeBuildFacts.kept("translation", Map.of()));
        assertThat(world.call(tool, Map.of("build", BUILD, "uuid", uuid, "code", HAND.replace("{BODY}",
                "<Extra/>")))).containsEntry("uuid", uuid);
    }

    @Test
    void aCopysXsltReadBackIsNotChangedBeforeItsCatalogueIsConfirmed() {
        // Seen in eval case 97 on Haiku and Sonnet: the source IP added straight after the read-back, the catalogue
        // read back put to the user only when promotion refused.
        final SaveXsltTool tool = world.saveXsltTool();
        final String code = HAND.replace("{BODY}", "");
        final String uuid = String.valueOf(world.call(tool, Map.of("build", BUILD, "name", "n", "code", code))
                .get("uuid"));
        world.facts.startFrom = Map.of("choice", ExistingTranslations.EXISTING, "pipeline", Map.of("name",
                "ACME-Events", "uuid", "prod-ev"));
        world.facts.docs.add(FakeBuildFacts.doc("Pipeline", "ev", "ACME-Events-V1.1", "version_of", "prod-ev"));
        world.facts.docs.add(FakeBuildFacts.doc("XSLT", uuid, "n", "version_of", "prod-x"));
        world.facts.stages = Map.of("ev", "translation");
        world.facts.mappings = Map.of(uuid, FakeBuildFacts.kept("translation", Map.of()));
        world.facts.catalogued = false;

        final String refused = String.valueOf(world.call(tool, Map.of("build", BUILD, "uuid", uuid, "code",
                HAND.replace("{BODY}", "<Extra/>"))).get("error"));

        assertThat(refused).contains("Not yet: catalogue_event_types build=" + BUILD, "'ACME-Events'",
                "confirm=true puts it to the user", "build_translation_xslt uuid=" + uuid, "Nothing was saved");
        assertThat(world.xslt(uuid).getData()).isEqualTo(code);
        // Confirmed, it is changed as any other.
        world.facts.catalogued = true;
        assertThat(world.call(tool, Map.of("build", BUILD, "uuid", uuid, "code", HAND.replace("{BODY}",
                "<Extra/>")))).containsEntry("uuid", uuid);
    }

    @Test
    void theXsltABuildDescribesInPlaceIsNotSaved() {
        // Seen in eval case 109 on Haiku: build_translation_xslt over the described XSLT; the guard's refusal sent
        // the agent to copy_pipeline, a new version the user had ruled out.
        final SaveXsltTool tool = world.saveXsltTool();
        final String code = HAND.replace("{BODY}", "");
        final String uuid = String.valueOf(world.call(tool, Map.of("build", BUILD, "name", "n", "code", code))
                .get("uuid"));
        world.facts.startFrom = Map.of("choice", InPlaceInduction.IN_PLACE, "pipeline", Map.of("name",
                "ACME-Events", "uuid", "prod-ev"), InPlaceInduction.IN_PLACE, Map.of(InPlaceInduction.XSLT,
                Map.of("type", "XSLT", "uuid", uuid, "name", "n")));

        final String refused = String.valueOf(world.call(tool, Map.of("build", BUILD, "uuid", uuid, "code",
                HAND.replace("{BODY}", "<Extra/>"))).get("error"));

        assertThat(refused).contains("describes 'ACME-Events' in place", "its XSLT stays as it is",
                "catalogue_event_types build=" + BUILD, "Nothing was saved");
        assertThat(world.xslt(uuid).getData()).isEqualTo(code);
        // Another XSLT of the build (an indexing one, say) is saved as before.
        final String other = String.valueOf(world.call(tool, Map.of("build", BUILD, "name", "m", "code", code))
                .get("uuid"));
        assertThat(world.call(tool, Map.of("build", BUILD, "uuid", other, "code", HAND.replace("{BODY}",
                "<Extra/>")))).containsEntry("uuid", other);
    }

    @Test
    void saveToolsCreateOrUpdateByUuid() {
        final SaveXsltTool tool = world.saveXsltTool();
        final String code = HAND.replace("{BODY}", "");
        final Map<String, Object> made = world.call(tool, Map.of("build", BUILD, "name", "n", "code", code));
        assertThat(made).containsEntry("name", "n").containsKey("uuid");
        final String uuid = String.valueOf(made.get("uuid"));
        final String version = String.valueOf(made.get("version"));
        assertThat(world.call(tool, Map.of("build", BUILD, "name", "n", "code", code, "uuid", uuid, "version",
                version))).containsEntry("uuid", uuid);
        // A version from before someone else's save: refused, saying so.
        assertThat(String.valueOf(world.call(tool, Map.of("build", BUILD, "name", "n", "code", code, "uuid", uuid,
                "version", version)).get("error"))).contains("changed since it was read");
        assertThat(world.xslt(uuid).getDescription()).contains("Created by hand").contains("Saved again by hand");
    }

    @Test
    void theSessionsAmendedPlanIsSavedWithNoCodeAndNoPlan() {
        // Seen in Ask Stroom AI: after the client's step cap the agent had lost its earlier extra_fields, and the
        // 50-field plan went inline to save_xslt, create_index_doc and more. Saved with no code and no plan: the one
        // amended in the session, not pasted again.
        final FieldPlan drafted = FieldPlan.fromJson(lucenePlan());
        final SaveXsltTool tool = world.saveXsltTool(Map.of("acme", drafted));

        final Map<String, Object> saved = world.call(tool, Map.of("build", "fw-v1", "name", "FW-INDEX-XSLT"));

        assertThat(world.xslt(String.valueOf(saved.get("uuid"))).getData()).isEqualTo(drafted.xslt());
        // With none drafted, nothing to take.
        assertThat(String.valueOf(world.call(world.saveXsltTool(), Map.of("build", "fw-v1", "name", "FW-2"))
                .get("error"))).contains("draft_index_mapping drafted none");
    }

    @Test
    void withSeveralDraftedTheBuildsIndexTellsWhichPlanIsSaved() {
        // Seen in chat 211: drafts for two index names in the session (the agent's first, the user's chosen), and
        // save_xslt with no code refused as "drafted several, or none" some 45 times.
        final FieldPlan first = FieldPlan.fromJson(lucenePlan()).withIndexName("stroom-first-v1");
        final FieldPlan chosen = FieldPlan.fromJson(lucenePlan()).withIndexName("stroom-chosen-v1");
        final FieldPlan last = FieldPlan.fromJson(lucenePlan()).withIndexName("stroom-last-v1");
        final Map<String, FieldPlan> drafted = new LinkedHashMap<>();
        drafted.put(first.indexName(), first);
        drafted.put(chosen.indexName(), chosen);
        drafted.put(last.indexName(), last);

        // Named: that index's plan.
        final SaveXsltTool named = world.saveXsltTool(drafted);
        final Map<String, Object> byName = world.call(named, Map.of("build", BUILD, "name", "X1", "index_name",
                "stroom-chosen-v1"));
        assertThat(world.xslt(String.valueOf(byName.get("uuid"))).getData()).isEqualTo(chosen.xslt());
        // A name with no plan is refused, naming those drafted.
        assertThat(String.valueOf(world.call(named, Map.of("build", BUILD, "name", "X2", "index_name", "nope"))
                .get("error"))).contains("No plan for index 'nope'", "stroom-chosen-v1");

        // Unnamed: the index the build's index doc was created with.
        final SaveXsltTool byDoc = world.saveXsltTool(drafted);
        final BuildIndexes indexes = Mockito.mock(BuildIndexes.class);
        Mockito.when(indexes.indexDocs(BUILD)).thenReturn(Map.of("Chosen", "stroom-chosen-v1"));
        byDoc.setIndexes(() -> indexes);
        final Map<String, Object> fromDoc = world.call(byDoc, Map.of("build", BUILD, "name", "X3"));
        assertThat(world.xslt(String.valueOf(fromDoc.get("uuid"))).getData()).isEqualTo(chosen.xslt());

        // Neither: the build's latest plan, its index the one the build planned last.
        final SaveXsltTool byBuild = world.saveXsltTool(drafted);
        final IndexPlans plans = Mockito.mock(IndexPlans.class);
        final FieldPlan amended = first.withFields(List.of(PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("EventId", "id", "@EventId"), PlannedField.of("EventTime", "date",
                        "EventTime/TimeCreated")));
        Mockito.when(plans.latestIndexName(BUILD)).thenReturn(Optional.of(first.indexName()));
        Mockito.when(plans.latest(BUILD, first.indexName())).thenReturn(Optional.of(amended));
        byBuild.setPlans(() -> plans);
        final Map<String, Object> fromBuild = world.call(byBuild, Map.of("build", BUILD, "name", "X4"));
        assertThat(world.xslt(String.valueOf(fromBuild.get("uuid"))).getData()).isEqualTo(amended.xslt());

        // No build plan or index doc: the latest drafted.
        final Map<String, Object> latest = world.call(world.saveXsltTool(drafted), Map.of("build", BUILD, "name",
                "X5"));
        assertThat(world.xslt(String.valueOf(latest.get("uuid"))).getData()).isEqualTo(last.xslt());
    }

    // Seen in a SAP onboarding test (2026-12-11): after rename_index the build's plan was left under the index's
    // old name, and "No plan for index" for the new one said nothing of it.
    @Test
    void noPlanForARenamedIndexNamesItsFormerName() {
        final FieldPlan old = FieldPlan.fromJson(lucenePlan()).withIndexName("acme-v1");
        final SaveXsltTool tool = world.saveXsltTool(Map.of());
        final IndexPlans plans = Mockito.mock(IndexPlans.class);
        Mockito.when(plans.latest(eq(BUILD), anyString())).thenReturn(Optional.empty());
        Mockito.when(plans.latest(BUILD, "acme-v1")).thenReturn(Optional.of(old));
        Mockito.when(plans.latestIndexName(BUILD)).thenReturn(Optional.of("acme-v1"));
        tool.setPlans(() -> plans);
        final BuildIndexes indexes = Mockito.mock(BuildIndexes.class);
        Mockito.when(indexes.formerIndexNames(BUILD, "acme-v2")).thenReturn(List.of("acme-v1"));
        tool.setIndexes(() -> indexes);

        assertThat(String.valueOf(world.call(tool, Map.of("build", BUILD, "name", "X1", "index_name", "acme-v2"))
                .get("error"))).contains("No plan for index 'acme-v2'", "renamed from 'acme-v1'");

        // Not known as a former name: the build's latest plan is named.
        Mockito.when(indexes.formerIndexNames(BUILD, "acme-v2")).thenReturn(List.of());
        assertThat(String.valueOf(world.call(tool, Map.of("build", BUILD, "name", "X2", "index_name", "acme-v2"))
                .get("error"))).contains("The build's latest plan is for 'acme-v1'");
    }

    @Test
    void anIndexingXsltSavedFromItsPlanGetsTheRequiredImports() {
        Mockito.when(world.agentInstructions.importsRequired(any(), eq(InstructionRules.INDEXING), any(), any()))
                .thenReturn(List.of(new RequiredImport("Common-Index-V1", "System")));
        // The import is found, as Stroom imports by name.
        world.inBuild("shared", XsltDoc.TYPE, "Common-Index-V1");
        Mockito.when(world.docFinder.findByName(eq(XsltDoc.TYPE), eq("Common-Index-V1"), Mockito.anyBoolean()))
                .thenReturn(List.of(world.world.nodes.values().stream()
                        .filter(node -> "Common-Index-V1".equals(node.name))
                        .findFirst()
                        .orElseThrow()
                        .docRef()));

        final Map<String, Object> saved = world.call(world.saveXsltTool(), Map.of("build", BUILD, "name",
                "ACME - Indexing", "index_plan", elasticPlan()));

        final XsltDoc xslt = world.xslt(String.valueOf(saved.get("uuid")));
        assertThat(xslt.getData()).contains("<xsl:import href=\"Common-Index-V1\"");
        assertThat(KeptMapping.readMapping(xslt.getDescription()).orElseThrow().payload().get("imports"))
                .isEqualTo(List.of("Common-Index-V1"));
    }

    @Test
    void savingOverAnXsltIsHeldToTheRequiredImportsToo() {
        Mockito.when(world.agentInstructions.importsRequired(any(), eq(InstructionRules.TRANSLATION), any(), any()))
                .thenReturn(List.of(new RequiredImport("Stream-Meta-V1", "System")));
        final String uuid = world.inBuild(BUILD, XsltDoc.TYPE, "ACME-Events").getUuid();
        final String hand = "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" version=\"3.0\">"
                            + "<xsl:template match=\"/\"><Events xmlns=\"event-logging:3\"/></xsl:template>"
                            + "</xsl:stylesheet>";

        final Map<String, Object> refused = world.call(world.saveXsltTool(), Map.of("build", BUILD, "name",
                "ACME-Events", "code", hand, "uuid", uuid));

        assertThat(String.valueOf(refused.get("error"))).contains("import 'Stream-Meta-V1'");
    }

    @Test
    void checkXsltRefusesItAndASaveKeepsWhatTheProductionXsltAlreadyDid() {
        final String unsafe = HAND.replace("{BODY}", "<xsl:value-of select=\"document('lookup.xml')/x\"/>");
        assertThat(refusal(() -> world.docs.checked(world.context(), unsafe, null, null)).getMessage())
                .contains("document()");
        // A working copy of a production XSLT that already calls document(): saved, but nothing new is let in.
        world.docs.checked(world.context(), unsafe, null, unsafe);
        assertThat(refusal(() -> world.docs.checked(world.context(), unsafe.replace("</Event>",
                "<xsl:value-of select=\"environment-variable('X')\"/></Event>"), null, unsafe)).getMessage())
                .contains("environment-variable");
    }

    @Test
    void aStroomFunctionThatReachesOutsideStroomIsSavedOnlyWhereTheXsltReplacedCallsIt() {
        // Before, an agent's XSLT could call stroom:http-call() and send each record's data to any URL: XsltSafety
        // refused only the fn: and saxon: functions that read resources.
        final String calls = HAND.replace("version=\"3.0\">", "version=\"3.0\" xmlns:stroom=\"stroom\">")
                .replace("{BODY}", "<xsl:value-of select=\"stroom:http-call('https://enrich.example.com', '', "
                                   + "'text/plain', string(.), '')\"/>");
        assertThat(refusal(() -> world.docs.checked(world.context(), calls, null, null)).getMessage())
                .startsWith("XSLT not saved: ")
                .contains("calls stroom:http-call(), which reaches outside Stroom");
        // Its production XSLT already calls it (the user put it there): a working copy may keep it, nothing more.
        world.docs.checked(world.context(), calls, null, calls);
        assertThat(refusal(() -> world.docs.checked(world.context(), calls.replace("</Event>",
                "<xsl:value-of select=\"stroom:fetch-json('https://other.example.com', '')\"/></Event>"), null,
                calls)).getMessage())
                .contains("stroom:fetch-json()")
                .doesNotContain("stroom:http-call()");
    }

    @Test
    void aDnsLookupIsSavedOnceTheUserAgreesInAForm() {
        // Asked for by the user: an agent's XSLT may call stroom:host-name() once they agree, as the lookup carries
        // a record's data to the DNS server.
        world.forms = true;
        world.answers.put("Save XSLT 'n'", "yes");

        final Map<String, Object> made = world.call(world.saveXsltTool(), Map.of("build", BUILD, "name", "n",
                "code", lookingUp("stroom:host-name(@ip)")));

        assertThat(made).containsKey("uuid");
        // Its details shown first (decided by the user 2026-12-17), the form's one line cut short.
        assertThat(world.asked).singleElement().asString()
                .startsWith("Save XSLT 'n', which calls stroom:host-name(): it ")
                .endsWith("\n" + Consent.DETAILS_ABOVE);
        assertThat(world.shownFirst).singleElement().asString().contains(XsltSafety.LOOKUP_EFFECT,
                "Used in:** stroom:host-name() in template match='record' (line 3)");
        // Saved again with it: the XSLT it replaces already calls it, so the user isn't asked again.
        final Map<String, Object> again = world.call(world.saveXsltTool(), Map.of("build", BUILD, "name", "n",
                "code", lookingUp("stroom:host-name(.)"), "uuid", made.get("uuid")));
        assertThat(again).containsEntry("uuid", made.get("uuid"));
        assertThat(world.asked).hasSize(1);
    }

    @Test
    void aDnsLookupTheUserDeclinesIsNotSaved() {
        world.forms = true;
        world.answers.put("Save XSLT 'n'", "no");

        final Map<String, Object> refused = world.call(world.saveXsltTool(), Map.of("build", BUILD, "name", "n",
                "code", lookingUp("stroom:host-address(@host)")));

        assertThat(String.valueOf(refused.get("error")))
                .startsWith("XSLT not saved: the user declined stroom:host-address() (it "
                            + XsltSafety.LOOKUP_EFFECT + ")");
        assertThat(world.world.nodes.values()).noneMatch(node -> "n".equals(node.name));
    }

    @Test
    void aDnsLookupIsNotSavedWhereTheSessionCannotShowAForm() {
        // The agent never holds the answer: no form, no agreement.
        final Map<String, Object> refused = world.call(world.saveXsltTool(), Map.of("build", BUILD, "name", "n",
                "code", lookingUp("stroom:host-name(@ip)")));

        assertThat(String.valueOf(refused.get("error")))
                .startsWith("XSLT not saved: it calls stroom:host-name(), which " + XsltSafety.LOOKUP_EFFECT)
                .contains("this session can't show one now");
        assertThat(world.asked).isEmpty();
    }

    @Test
    void aDnsLookupTheXsltReplacedAlreadyCallsIsSavedWithoutAsking() {
        // A working copy of a production XSLT whose author put the lookup there.
        final String uuid = world.inBuild(BUILD, XsltDoc.TYPE, "ACME-Events").getUuid();
        world.editByHand(uuid, ignored -> lookingUp("stroom:host-name(@ip)"));

        final Map<String, Object> saved = world.call(world.saveXsltTool(), Map.of("build", BUILD, "name",
                "ACME-Events", "code", lookingUp("stroom:host-name(@ip)").replace("(A4)", "(A3)"), "uuid", uuid,
                "discard_hand_edit", true));

        assertThat(saved).containsEntry("uuid", uuid);
        assertThat(world.asked).isEmpty();
    }

    @Test
    void aStroomFunctionRefusedOutrightStaysRefusedWhateverTheUserWouldAgree() {
        world.forms = true;
        world.answers.put("Save XSLT", "yes");

        final Map<String, Object> refused = world.call(world.saveXsltTool(), Map.of("build", BUILD, "name", "n",
                "code", lookingUp("stroom:host-name(@ip), stroom:http-call('https://x.example.com', '', "
                                  + "'text/plain', string(.), '')")));

        assertThat(String.valueOf(refused.get("error")))
                .startsWith("XSLT not saved: ")
                .contains("calls stroom:http-call(), which reaches outside Stroom");
        // Refused before anything is asked.
        assertThat(world.asked).isEmpty();
    }

    @Test
    void anAgreementGivenForAStepCoversSavingTheSameXsltOverTheDocument() {
        // step_pipeline agreed to the draft for the element's saved XSLT: saving the draft over it isn't asked again.
        final String uuid = world.inBuild(BUILD, XsltDoc.TYPE, "ACME-Events").getUuid();
        final String code = lookingUp("stroom:host-name(@ip)");
        world.forms = true;
        world.answers.put("Step draft XSLT", "yes");
        ShownFirst.again(() -> world.lookups.require(new ToolCall("1", StepPipelineTool.NAME, "{}"), world.context(),
                uuid, "Step draft XSLT for element 'translationFilter'", "not stepped", code, null));
        assertThat(world.asked).hasSize(1);

        final Map<String, Object> saved = world.call(world.saveXsltTool(), Map.of("build", BUILD, "name",
                "ACME-Events", "code", code, "uuid", uuid));

        assertThat(saved).containsEntry("uuid", uuid);
        assertThat(world.asked).hasSize(1);
    }

    @Test
    void anXsltIsFiledByWhatItWrites() {
        assertThat(XsltSaves.xsltRole("<Events xmlns=\"event-logging:3\"/>")).isEqualTo("Events");
        assertThat(XsltSaves.xsltRole("<xsl:stylesheet xpath-default-namespace=\"event-logging:3\"><records "
                                      + "xmlns=\"records:2\"/>")).isEqualTo("Indexing");
        assertThat(XsltSaves.xsltRole("<xsl:stylesheet xpath-default-namespace=\"records:2\"><records "
                                      + "xmlns=\"records:2\"/>")).isEqualTo("Records");
        assertThat(XsltSaves.xsltRole("<array xmlns=\"http://www.w3.org/2013/XSL/json\"/>")).isEqualTo("Indexing");
        // And made in that role's folder of the build.
        final Map<String, Object> made = world.call(world.saveXsltTool(), Map.of("build", BUILD, "name", "R",
                "code", HAND.replace("{BODY}", "")));
        assertThat(world.world.guard().folderContents(BUILD).stream()
                .filter(doc -> doc.uuid().equals(made.get("uuid")))
                .findFirst()
                .orElseThrow()
                .role()).isNull();
    }

    // The hand-written XSLT, with the stroom namespace, writing the expression's value in its template.
    private static String lookingUp(final String expression) {
        return HAND.replace("version=\"3.0\">", "version=\"3.0\" xmlns:stroom=\"stroom\">")
                .replace("{BODY}", "<xsl:value-of select=\"" + expression + "\"/>");
    }

    private static ToolRefusal refusal(final Runnable run) {
        try {
            run.run();
        } catch (final ToolRefusal e) {
            return e;
        }
        throw new AssertionError("Not refused");
    }

    private static Map<String, Object> lucenePlan() {
        final Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("backend", "lucene");
        plan.put("index_name", "acme");
        plan.put("time_field", "EventTime");
        plan.put("fields", List.of(Map.of("name", "StreamId", "type", "id", "source", "@StreamId"),
                Map.of("name", "EventTime", "type", "date", "source", "EventTime/TimeCreated")));
        return plan;
    }

    private static Map<String, Object> elasticPlan() {
        final Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("backend", "elasticsearch");
        plan.put("index_name", "ecs-acme-v1");
        plan.put("time_field", "@timestamp");
        plan.put("fields", List.of(Map.of("name", "@timestamp", "type", "date", "source", "EventTime/TimeCreated")));
        return plan;
    }

    @Test
    void anUpdateByUuidNeedsNoBuildOrName() {
        // Found reviewing the tools: the schema required build and name, which an update by uuid doesn't give, so a
        // client checking calls against the schema refused a valid one.
        assertThat(world.saveXsltTool().definition().parameters().required()).isNullOrEmpty();
    }
}
