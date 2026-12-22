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

import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.fielddoc.Descriptions;
import stroom.ai.impl.tools.processing.AcceptedErrors;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// write_documentation: a pipeline's documentation, an index's, and an evaluation's.
class TestWriteDocumentationTool {

    private static final String BUILD = "bb";
    // The sections write_documentation can't save a pipeline's documentation without, as Java text and inside JSON.
    private static final String SECTIONS = "## Conformance\n\nOk.\n\n## Open items\n\nNone.\n\n";
    private static final String SECTIONS_JSON = "## Conformance\\n\\nOk.\\n\\n## Open items\\n\\nNone.\\n\\n";
    private static final String MARKDOWN = SECTIONS + "## Purpose and data\n\nx\n";

    private final DocumentationWorld world = new DocumentationWorld();
    private final WriteDocumentationTool tool = world.documentationTool();
    private final ToolCallContext context = BuildToolCalls.context();

    @Test
    void aKeptMappingNeedsStreamsAndAnXsltWithoutOneASection() {
        world.pipeline(BUILD, "Acme", "p");
        final KeptMappings.KeptXslt kept = kept("translation", Map.of("mapping", Map.of()));
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept));

        assertThat(world.refusal(tool, context, arguments("p", "Created"))).startsWith("Give stream_ids");

        // Left out, they are the streams the pipeline last stepped clean on, from the build's record.
        world.world.records().update(BUILD, new DocRef(PipelineDoc.TYPE, "p", "Acme"),
                entry -> entry.put("stepped_streams", List.of(41, 42)));
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenThrow(new ToolRefusal("generated"));

        assertThat(world.refusal(tool, context, arguments("p", "Created"))).isEqualTo("generated");
        Mockito.verify(world.sections).fieldMappingSection(any(), eq(BUILD), any(), eq(kept), eq(List.of(41L, 42L)),
                anyString(), any());

    }

    @Test
    void anEventsPipelineWhoseLatestXsltHasntSteppedCleanIsNotDocumented() {
        // Documentation written after a clean step, then the XSLT rebuilt and stepped again, must not describe the
        // XSLT the save replaced.
        final DocRef pipeline = world.pipeline(BUILD, "Acme", "p");
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept("translation",
                Map.of("mapping", Map.of()))));
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenReturn("The generated section.");
        // The XSLT saved since its clean step: the record's clean step is of other code.
        world.world.records().update(BUILD, pipeline, entry -> entry.put(BuildRecords.STEPPED,
                List.of("0000000000000000")));
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("build", BUILD, "pipeline_uuid", "p",
                "markdown", SECTIONS
                        + "## Purpose and data\n\nDoors.\n", "stream_ids", List.of(5), "change", "Created"));

        assertThat(world.refusal(tool, context, DocumentationWorld.args(args)))
                .startsWith("Not written: the pipeline's XSLT was saved after its last clean step")
                .contains("step_sample pipeline_uuid='p'");
        assertThat(world.world.created).noneMatch(made -> made.startsWith(DocumentationDoc.TYPE + ":")
                                                          && !made.endsWith(BuildRecords.NAME));

        // Stepped clean again: written.
        world.world.records().recordPassed(pipeline, BuildRecords.STEPPED, null, null);
        assertThat(world.call(tool, context, DocumentationWorld.args(args))).containsEntry("written", "created");
    }

    @Test
    void aTranslationXsltWrittenByHandIsDocumentedFromTheEventsItWrites() {
        // The agent's own section for an XSLT written by hand could have the common fields and no event type's own;
        // the section is generated, replacing any the markdown has.
        world.pipeline(BUILD, "Acme", "p");
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.empty());
        Mockito.when(world.drift.lostMappings("p")).thenReturn(List.of("Its mapping was lost to save_xslt."));

        assertThat(world.refusal(tool, context, arguments("p", "Created"))).startsWith("Give stream_ids")
                .contains("generated from the Events its XSLT writes");

        world.world.records().update(BUILD, new DocRef(PipelineDoc.TYPE, "p", "Acme"),
                entry -> entry.put("stepped_streams", List.of(41)));
        Mockito.when(world.sections.writtenEventsSection(any(), anyString(), anyString(), any(), anyString(), any()))
                .thenReturn("#### login\n\n| `EventDetail/Authenticate/Action` | Logon |");
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("build", BUILD, "pipeline_uuid", "p",
                "markdown", SECTIONS + "## Purpose and data\n\nLogins.\n\n## Field mapping\n\n| XPath | From |\n"
                            + "| --- | --- |\n| `EventTime/TimeCreated` | time |\n", "change", "Created"));
        final Map<String, Object> made = world.call(tool, context, DocumentationWorld.args(args));

        Mockito.verify(world.sections).writtenEventsSection(any(), eq(BUILD), eq("p"), eq(List.of(41L)),
                anyString(), any());
        assertThat(world.world.body(String.valueOf(made.get("uuid")))).contains("#### login")
                .doesNotContain("| `EventTime/TimeCreated` | time |");
        assertThat(String.valueOf(made)).contains("Its mapping was lost to save_xslt.");
    }

    @Test
    void documentationNamingTheBuildsTestFeedIsRefusedBeforeAnythingIsWritten() {
        // The test feed is never promoted and is tidied up after promotion: documentation naming it, promoted, would
        // name a feed production doesn't have.
        final BuildTestFeeds testFeeds = Mockito.mock(BuildTestFeeds.class);
        Mockito.when(testFeeds.names(BUILD)).thenReturn(List.of("ACME-MCP-TEST"));
        Mockito.when(testFeeds.productionFeeds(BUILD)).thenReturn(List.of("ACME"));
        tool.setTestFeeds(() -> testFeeds);
        world.pipeline(BUILD, "Acme", "p");
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept("translation",
                Map.of("mapping", Map.of()))));
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenReturn("The generated section.");
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("build", BUILD, "pipeline_uuid", "p",
                "markdown", "# Acme\n\n" + SECTIONS + "## Purpose and data\n\nThe Events of Acme-MCP-Test.\n",
                "stream_ids", List.of(5)));

        assertThat(world.refusal(tool, context, DocumentationWorld.args(args)))
                .startsWith("The documentation names the build's test feed 'ACME-MCP-TEST', which is never promoted")
                .contains("Name the production feed the pipeline reads ('ACME') instead", "Nothing was written.");
        assertThat(world.world.created).noneMatch(made -> made.startsWith(DocumentationDoc.TYPE + ":"));

        // Naming the production feed, or a longer name starting with the test feed's, is written.
        args.put("markdown", "# Acme\n\n" + SECTIONS + "## Purpose and data\n\nThe Events of ACME, not of "
                             + "ACME-MCP-TESTING.\n");
        assertThat(world.call(tool, context, DocumentationWorld.args(args))).containsEntry("written", "created");
    }

    @Test
    void aLinkToADocumentThatDoesNotExistIsRefusedBeforeAnythingIsWritten() {
        // A feed's UUID typed by hand with a digit doubled would leave its link broken in documentation bound for
        // production.
        world.pipeline(BUILD, "Acme", "p");
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept("translation",
                Map.of("mapping", Map.of()))));
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenReturn("The generated section.");
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("build", BUILD, "pipeline_uuid", "p",
                "markdown", "# Acme\n\n" + SECTIONS
                        + "## Purpose and data\n\nFrom [the feed](?action=open-doc&docType=Feed"
                            + "&docUuid=e23530257-7884) through [Acme](?action=open-doc&docType=Pipeline&docUuid=p)"
                            + ".\n",
                "stream_ids", List.of(5)));

        assertThat(world.refusal(tool, context, DocumentationWorld.args(args)))
                .startsWith("These links name no document of that type the user can open: Feed e23530257-7884.")
                .contains("Copy each UUID from a tool's result");
        assertThat(world.world.created).noneMatch(made -> made.startsWith(DocumentationDoc.TYPE + ":"));

        // A link naming a document as another type is broken too; a link to the pipeline itself is fine.
        args.put("markdown", "# Acme\n\n" + SECTIONS
                + "## Purpose and data\n\n[Acme](?action=open-doc&docType=XSLT&docUuid=p)"
                             + ".\n");
        assertThat(world.refusal(tool, context, DocumentationWorld.args(args))).contains("XSLT p");
        args.put("markdown", "# Acme\n\n" + SECTIONS + "## Purpose and data\n\n[Acme](?action=open-doc&docType=Pipeline"
                             + "&docUuid=p).\n");
        assertThat(world.call(tool, context, DocumentationWorld.args(args))).containsEntry("written", "created");
    }

    @Test
    void recordsTheCallsTimeDidntReachAreSaidInTheResult() {
        // Records the call's time didn't reach are said in the result, not silently missing from the documentation.
        world.pipeline(BUILD, "Acme", "p");
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept("translation",
                Map.of("mapping", Map.of()))));
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenReturn("The generated section.");
        final List<Map<String, Object>> notReached = List.of(Map.of("stream", 7, "part", 29, "record", 4));
        Mockito.when(world.sections.takeCuts(any())).thenReturn(List.of(), List.of(new SteppedSamples.Sample(
                new PipelineStepping.Outputs(Map.of("7:1", "<Events/>"), Map.of(), true), "Stepped ...", notReached,
                5, true, true, 7, false)), List.of());
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("build", BUILD, "pipeline_uuid", "p",
                "markdown", "# Acme\n\n" + SECTIONS + "## Purpose and data\n\nx\n", "stream_ids", List.of(7)));

        final Map<String, Object> result = world.call(tool, context, DocumentationWorld.args(args));

        assertThat(result).containsEntry("written", "created")
                .containsEntry("records_not_reached", notReached)
                .containsEntry("records_not_tried", 5);
        assertThat(String.valueOf(result.get("stepping_stopped"))).contains("6 of the 7 records chosen")
                .contains("Call write_documentation again with the same arguments to carry on");
    }

    @Test
    void whereNoFormCanBeShownTheResultAsksHowFarTheSampleGoesAndTheArgumentKeepsTheAnswer() {
        // Asked once for the build where the sample stops short; a client without forms is asked in the result, and its
        // answer comes back as sampling.
        final List<DocumentationSampling.Extent> settled = stopsShort();
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("build", BUILD, "pipeline_uuid", "p",
                "markdown", "# Acme\n\n" + SECTIONS + "## Purpose and data\n\nx\n", "stream_ids", List.of(7)));

        final Map<String, Object> asked = world.call(tool, context, DocumentationWorld.args(args));

        assertThat(asked).containsEntry("written", "created");
        assertThat(String.valueOf(asked.get(DocumentationSampling.QUESTION_KEY)))
                .startsWith("Ask the user in the chat: \"The documentation's sample is 1,000 records: every")
                .contains("sampling=stop|all|<records>");
        assertThat(settled).containsExactly(DocumentationSampling.Extent.STOP_HERE);
        assertThat(world.world.records().documentationSampling(BUILD)).isEmpty();

        // A later round (the build's other pipeline here).
        args.put("sampling", "all");
        args.put("pipeline_uuid", "q");
        final Map<String, Object> answered = world.call(tool, context, DocumentationWorld.args(args));

        assertThat(answered).doesNotContainKey(DocumentationSampling.QUESTION_KEY);
        assertThat(settled).last().isEqualTo(DocumentationSampling.Extent.EVERY_ONE);
        assertThat(world.world.records().documentationSampling(BUILD)).hasValueSatisfying(kept ->
                assertThat(kept).containsEntry("choice", "all").containsEntry("how", "given"));
    }

    @Test
    void theSampleFormIsAskedOnceForTheBuild() {
        final List<DocumentationSampling.Extent> settled = stopsShort();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("a1", "4,000"));
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("build", BUILD, "pipeline_uuid", "p",
                "markdown", "# Acme\n\n" + SECTIONS + "## Purpose and data\n\nx\n", "stream_ids", List.of(7)));

        assertThat(world.call(tool, user.context(), DocumentationWorld.args(args))).containsEntry("written",
                "created").doesNotContainKey(DocumentationSampling.QUESTION_KEY);
        args.put("pipeline_uuid", "q");
        world.call(tool, user.context(), DocumentationWorld.args(args));

        assertThat(user.shown()).filteredOn(message -> message.contains("The documentation's sample is")).hasSize(1);
        assertThat(settled).containsExactly(DocumentationSampling.Extent.upTo(4_000),
                DocumentationSampling.Extent.upTo(4_000));
    }

    // A translation pipeline whose Field mapping section's sample stops short of every kind having three records:
    // what each call settled, in order.
    private List<DocumentationSampling.Extent> stopsShort() {
        world.pipeline(BUILD, "Acme", "p");
        world.pipeline(BUILD, "Acme Other", "q");
        Mockito.when(world.keptMappings.keptXslt(anyString())).thenReturn(Optional.of(kept("translation",
                Map.of("mapping", Map.of()))));
        tool.setSampling(new DocumentationSampling(world.translation.consent, world.world::records));
        final List<DocumentationSampling.Asker> askers = new ArrayList<>();
        Mockito.doAnswer(invocation -> {
            if (invocation.getArgument(1) != null) {
                askers.add(invocation.getArgument(1));
            }
            return null;
        }).when(world.sections).askWith(any(), any());
        final List<DocumentationSampling.Extent> settled = new ArrayList<>();
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenAnswer(invocation -> {
                    settled.add(askers.getLast().extent(new SurveySteps.Shortfall(1_000, 4, 2_000, 1, 300, 0, List.of(),
                            900, 30, 45_000_000L, true, true, 1_900)));
                    return "The generated section.";
                });
        return settled;
    }

    @Test
    void descriptionsSentWithoutThePipelineAreRefusedPlainly() {
        // field_descriptions sent alone (no pipeline_uuid, no markdown) must not fail with a NullPointerException.
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("build", BUILD,
                "field_descriptions", Map.of("EventDetail/Description", "What happened."),
                "stream_ids", List.of(5)));

        assertThat(world.refusal(tool, context, DocumentationWorld.args(args)))
                .startsWith("Give pipeline_uuid (or index_uuid)")
                .contains("Nothing was written.");
    }

    @Test
    void aLinkByUuidAloneIsWrittenWithItsDocumentsTypeAndAnUnknownOneIsRefused() {
        // The template's and the XSLT's links in a pipeline's documentation, written by UUID alone as the chat allows,
        // would otherwise open nothing.
        world.pipeline(BUILD, "Acme", "p");
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept("translation",
                Map.of("mapping", Map.of()))));
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenReturn("The generated section.");
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("build", BUILD, "pipeline_uuid", "p",
                "markdown", "# Acme\n\n" + SECTIONS
                        + "## Purpose and data\n\nRun by [Acme](?action=open-doc&docUuid=p).\n",
                "stream_ids", List.of(5)));

        final Map<String, Object> made = world.call(tool, context, DocumentationWorld.args(args));

        assertThat(world.world.body(String.valueOf(made.get("uuid"))))
                .contains("[Acme](?action=open-doc&docType=Pipeline&docUuid=p)")
                .doesNotContain("?action=open-doc&docUuid=");

        args.put("markdown", "# Acme\n\n" + SECTIONS
                + "## Purpose and data\n\n[Gone](?action=open-doc&docUuid=no-such-doc).\n");
        assertThat(world.refusal(tool, context, DocumentationWorld.args(args)))
                .startsWith("These links name no document the user can open: no-such-doc.");
    }

    @Test
    void theDocIsWrittenBesideThePipelineTitledWithItsErrorsAndItsChangePending() {
        world.pipeline(BUILD, "Acme", "p");
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept("translation",
                Map.of("mapping", Map.of()))));
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenReturn("The generated section.");
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("build", BUILD, "pipeline_uuid", "p",
                "markdown", "# ACME-V9 title\n\n## Purpose and data\n\nDoors.\n\n## Field mapping\n\nMine.\n\n"
                            + "## Conformance\n\nOk.\n\n## Open items\n\nNone.\n",
                "stream_ids", List.of(5)));

        final Map<String, Object> made = world.call(tool, context, DocumentationWorld.args(args));

        assertThat(made).containsEntry("written", "created").containsEntry("field_mapping", "The generated section.")
                .containsKeys("link", "user_actions", "next");
        final String text = world.world.body(String.valueOf(made.get("uuid")));
        // Its title is its name; the Field mapping section is generated; the errors measured on the sample streams.
        assertThat(text).startsWith("# Acme\n\n## Purpose and data\n\nDoors.")
                .contains("## Field mapping\n\nThe generated section.")
                .doesNotContain("Mine.")
                .contains("## Errors\n\nProcessing the sample streams produced no errors.")
                .contains("| Unreleased | ")
                .contains("| jane (agent: Stroom 7.13.0, A test client) | Created |");
        assertThat(world.world.guard().buildOf(new DocRef(DocumentationDoc.TYPE, String.valueOf(made.get("uuid")))))
                .contains(BUILD);

        // An update says what changed, for its version control.
        world.facts.docs.add(FakeBuildFacts.doc(DocumentationDoc.TYPE, String.valueOf(made.get("uuid")), "Acme"));
        assertThat(world.refusal(tool, context, DocumentationWorld.args(args)))
                .startsWith("This updates the pipeline's documentation: give change");
        args.put("change", "Mapped CODE_TO_TOKEN");
        final Map<String, Object> updated = world.call(tool, context, DocumentationWorld.args(args));

        assertThat(updated).containsEntry("written", "updated").containsEntry("uuid", made.get("uuid"));
        assertThat(DocumentationVersions.pendingOf(world.world.body(String.valueOf(made.get("uuid")))))
                .extracting(entry -> entry.get("change")).containsExactly("Created", "Mapped CODE_TO_TOKEN");
    }

    @Test
    void aReferenceDataPipelineGetsAGeneratedReferenceMapsSection() {
        world.pipeline(BUILD, "Ref", "r");
        world.facts.stages.put("r", "reference");

        assertThat(world.refusal(tool, context, arguments("r", "Created")))
                .startsWith("Give stream_ids (the Raw Reference streams the pipeline reads)");
        Mockito.verifyNoInteractions(world.sections);

        Mockito.when(world.sections.referenceMapsSection(any(), eq("r"), eq(List.of(5L)))).thenReturn("The maps.");
        final Map<String, Object> made = world.call(tool, context, DocumentationWorld.args(Map.of("build", BUILD,
                "pipeline_uuid", "r", "markdown", SECTIONS
                        + "## Purpose and data\n\nUsers.\n\n## Reference maps\n\nMine.\n",
                "stream_ids", List.of(5))));

        assertThat(made).containsEntry("reference_maps", "The maps.").doesNotContainKey("field_mapping");
        assertThat(world.world.body(String.valueOf(made.get("uuid"))))
                .contains("## Reference maps\n\nThe maps.")
                .doesNotContain("Mine.");
    }

    @Test
    void aHandWrittenDiscoveryPipelineIsDocumentedFromTheDocumentsItWritesFromRawStreams() {
        world.pipeline(BUILD, "Disc", "d");
        world.facts.stages.put("d", "discovery");

        assertThat(world.refusal(tool, context, arguments("d", "Created")))
                .startsWith("Give stream_ids (the raw streams the discovery pipeline indexes)");
        world.facts.stages.put("d", "indexing");
        assertThat(world.refusal(tool, context, arguments("d", "Created")))
                .startsWith("Give stream_ids (the Events streams the pipeline indexes)");
        world.facts.stages.put("d", "discovery");

        Mockito.when(world.sections.writtenFieldsSection(any(), eq("d"), eq(List.of(3L)))).thenReturn("Written.");
        final Map<String, Object> made = world.call(tool, context, DocumentationWorld.args(Map.of("build", BUILD,
                "pipeline_uuid", "d", "markdown", MARKDOWN, "stream_ids", List.of(3))));

        assertThat(made).containsEntry("field_mapping", "Written.");
        assertThat(world.world.body(String.valueOf(made.get("uuid")))).contains("## Field mapping\n\nWritten.")
                .doesNotContain("_json", "_original", "dynamic");
    }

    @Test
    void unknownIsNotAcceptedAsABenignError() {
        // The user must not be asked to agree to "3 of 50 records" as Unknown with nothing to say which events they
        // were.
        assertThat(world.refusal(tool, context, "{\"build\": \"bb\", \"pipeline_uuid\": \"p\", \"markdown\": "
                                                + "\"" + SECTIONS_JSON
                                                + "## Purpose\\n\", \"accept_errors\": [{\"element\": "
                                                + "\"translationFilter\", \"reason\": \"odd actions\", \"example\": "
                                                + "\"3 of 50 records come out as EventDetail/Unknown\"}]}"))
                .contains("aren't an error to accept");
    }

    @Test
    void anErrorTheUserAcceptsIsRecordedOnceTheyConfirmIt() {
        world.pipeline(BUILD, "Acme", "p");
        world.facts.stages.put("p", "other");
        final String arguments = "{\"build\": \"bb\", \"pipeline_uuid\": \"p\", \"markdown\": \"" + SECTIONS_JSON
                + "## Purpose and data\\n"
                                 + "\\nx\\n\\n## Field mapping\\n\\nHand written.\\n\", \"accept_errors\": "
                                 + "[{\"element\": \"decorationFilter\", \"example\": \"No HR record for user "
                                 + "svc-backup\", \"reason\": \"service accounts have none\", \"matches\": \"No HR "
                                 + "record for user svc-*\"}]}";

        // Without a form the user can't confirm it: nothing is written.
        assertThat(world.refusal(tool, context, arguments)).startsWith("Not done: Record 1 kind(s) of error as "
                                                                      + "benign for pipeline 'Acme'");
        assertThat(world.world.created).noneMatch(made -> made.startsWith(DocumentationDoc.TYPE));

        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> made = world.call(tool, user.context(), arguments);

        assertThat(user.seen()).singleElement().asString().contains("decorationFilter: No HR record for user "
                                                                     + "svc-* -- service accounts have none");

        final String text = world.world.body(String.valueOf(made.get("uuid")));
        assertThat(text).contains("Accepted as benign by the user, so not raised again:")
                .contains("- `decorationFilter`: No HR record for user svc-backup (2026-10-22): service accounts "
                          + "have none")
                .contains("<!-- stroom-mcp accepted errors");
    }

    @Test
    void longValuesTheUserChoseToCutAreRecordedAsAcceptedAndWrittenInOpenItemsByTheTool() {
        // The user's choice holds after promotion, where the build's record no longer reaches the pipeline.
        world.pipeline(BUILD, "Acme", "p");
        world.facts.stages.put("p", "other");
        world.world.records().rememberLongValues(BUILD, Map.of("choice", "cut", "longest", 25_486, "fields",
                List.of("body"), "recorded", "2026-11-22"));

        final Map<String, Object> made = world.call(tool, context, "{\"build\": \"bb\", \"pipeline_uuid\": \"p\", "
                                                                   + "\"markdown\": \"" + SECTIONS_JSON
                                                                   + "## Purpose and data\\n\\nx\\n"
                                                                   + "\\n## Field mapping\\n\\nHand written.\\n\"}");

        final String text = world.world.body(String.valueOf(made.get("uuid")));
        assertThat(text).contains("- `any element`: String value truncated to length 10000, original length: 25486 "
                                  + "(2026-11-22): the user chose to cut string values")
                .contains("<!-- stroom-mcp accepted errors");
        assertThat(AcceptedErrors.match(AcceptedErrors.readAccepted(text), "jsonParser",
                "String value truncated to length 10000, original length: 31000")).isNotNull();
        assertThat(String.valueOf(made.get("note"))).contains("are cut at 10000 characters, by the user's choice",
                "The tool writes it in Open items");
        // Written by the tool in Open items, as the last of its items (the agent, asked to, dropped it when it rewrote
        // the markdown in one call).
        assertThat(text).contains("## Open items\n\n- String values longer than the JSON parser keeps "
                                  + "(body) are cut at 10,000 characters, by the user's choice (recorded "
                                  + "2026-11-22).\n\n## Purpose and data");

        // Rewritten without it, it is written again, once.
        world.facts.docs.add(FakeBuildFacts.doc(DocumentationDoc.TYPE, String.valueOf(made.get("uuid")), "Acme"));
        final Map<String, Object> rewritten = world.call(tool, context, "{\"build\": \"bb\", \"pipeline_uuid\": "
                + "\"p\", \"change\": \"Reworded\", \"markdown\": \"## Purpose and data\\n\\nReworded.\\n\\n"
                + "## Conformance\\n\\nOk.\\n\\n## Open items\\n\\n- Parked source types.\\n\"}");
        final String again = world.world.body(String.valueOf(rewritten.get("uuid")));
        assertThat(again).contains(
                "- Parked source types.\n\n- String values longer than the JSON parser keeps (body)");
        assertThat(again.split("are cut at 10,000 characters", -1)).hasSize(2);
    }

    @Test
    void aLineAddedToOpenItemsThatSaidThereWereNoneReplacesThatSaying() {
        final String markdown = "## Conformance\n\nClean.\n\n## Open items\n\nNone recorded.\n\n"
                                + "## Version control\n\nx\n";

        final String added = WriteDocumentationTool.withOpenItem(markdown, "Long values are cut.");

        assertThat(added).isEqualTo("## Conformance\n\nClean.\n\n## Open items\n\n- Long values are cut.\n\n"
                                    + "## Version control\n\nx\n");
        assertThat(WriteDocumentationTool.withOpenItem("## Open items\n\n- None.\n", "A line."))
                .isEqualTo("## Open items\n\n- A line.\n");
        assertThat(WriteDocumentationTool.withOpenItem("## Open items\n\nNone of the fields is cut.\n", "A line."))
                .contains("None of the fields is cut.")
                .contains("- A line.");
    }

    @Test
    void aLineIsAddedToOpenItemsOnceAtTheEndOfItsSection() {
        assertThat(WriteDocumentationTool.withOpenItem("## Open items\n\n- A.\n\n### Detail\n\nd\n\n## Errors\n\ne\n",
                "B.")).isEqualTo("## Open items\n\n- A.\n\n### Detail\n\nd\n\n- B.\n\n## Errors\n\ne\n");
        assertThat(WriteDocumentationTool.withOpenItem("## Purpose\n\np\n\n## Open items\n\nNone.\n", "B."))
                .isEqualTo("## Purpose\n\np\n\n## Open items\n\n- B.\n");
        assertThat(WriteDocumentationTool.withOpenItem("## Open items\n\n- B.\n", "B.")).isEqualTo(
                "## Open items\n\n- B.\n");
        assertThat(WriteDocumentationTool.withOpenItem("## Purpose\n\np\n", "B.")).isEqualTo(
                "## Purpose\n\np\n\n## Open items\n\n- B.\n");
    }

    @Test
    void warningsTheUserAcceptedWhileTheBuildProcessedAreRecordedWithItsDocumentation() {
        // Accepted while processing (wait_for_processing accept_warnings): they hold after promotion too.
        world.pipeline(BUILD, "Acme", "p");
        world.facts.stages.put("p", "other");
        world.world.records().rememberAcceptedWarnings(BUILD, List.of(AcceptedErrors.entry("decorationFilter",
                "Lookup - Key not found (map 'Logins', key 'system')", "service accounts have no HR record",
                "2026-12-09", null)));

        final Map<String, Object> made = world.call(tool, context, "{\"build\": \"bb\", \"pipeline_uuid\": \"p\", "
                                                                   + "\"markdown\": \"" + SECTIONS_JSON
                                                                   + "## Purpose and data\\n\\nx\\n"
                                                                   + "\\n## Field mapping\\n\\nHand written.\\n\"}");

        final String text = world.world.body(String.valueOf(made.get("uuid")));
        assertThat(AcceptedErrors.match(AcceptedErrors.readAccepted(text), "decorationFilter",
                "Lookup - Key not found (map 'Logins', key 'svc-backup')")).isNotNull()
                .extracting(AcceptedErrors.Entry::reason).isEqualTo("service accounts have no HR record");
    }

    @Test
    void anErrorAlreadyRecordedAsBenignIsNotPutToTheUserAgain() {
        // The agent may give the same accept_errors in a later call that only widens field descriptions; the user must
        // not be asked to record the same error as benign a second time.
        world.pipeline(BUILD, "Acme", "p");
        world.facts.stages.put("p", "other");
        world.documentation(BUILD, "Acme", "d", "## Purpose and data\n\nx\n\n"
                                                + AcceptedErrors.block(List.of(AcceptedErrors.entry(
                "decorationFilter", "No HR record for user svc-backup", "service accounts have none", "2026-10-21",
                "No HR record for user svc-*"))));
        final String accepted = "{\"element\": \"decorationFilter\", \"example\": \"No HR record for user "
                                + "svc-backup\", \"reason\": \"service accounts have none\", \"matches\": \"No HR "
                                + "record for user svc-*\"}";
        final String another = "{\"element\": \"xsltFilter\", \"example\": \"Value too long\", \"reason\": "
                               + "\"ignored field\"}";
        final String body = "\"" + SECTIONS_JSON
                + "## Purpose and data\\n\\nx\\n\\n## Field mapping\\n\\nHand written.\\n\"";

        // The recorded one and a new one: only the new one is put to the user.
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> made = world.call(tool, user.context(), "{\"build\": \"bb\", "
                                                                          + "\"pipeline_uuid\": \"p\", "
                                                                          + "\"markdown\": " + body + ", "
                                                                          + "\"change\": \"More\", "
                                                                          + "\"accept_errors\": [" + accepted
                                                                          + ", " + another + "]}");
        assertThat(user.seen()).singleElement().asString().contains("Record 1 kind(s) of error")
                .contains("xsltFilter: Value too long")
                .doesNotContain("decorationFilter");
        assertThat(String.valueOf(made.get("accept_errors_already_recorded")))
                .contains("decorationFilter: No HR record for user svc-*");

        // Only the recorded one: no form at all, even where none can be shown, and the doc is written with both.
        final Map<String, Object> again = world.call(tool, context, "{\"build\": \"bb\", \"pipeline_uuid\": "
                                                                    + "\"p\", \"markdown\": " + body + ", "
                                                                    + "\"change\": \"Again\", \"accept_errors\": ["
                                                                    + accepted + "]}");
        assertThat(again).containsKey("accept_errors_already_recorded");
        assertThat(world.world.body("d"))
                .contains("- `decorationFilter`: No HR record for user svc-backup (2026-10-21)")
                .contains("- `xsltFilter`: Value too long");
    }

    @Test
    void documentationWithoutConformanceOrOpenItemsIsRefusedAndNothingIsKept() {
        // Otherwise markdown sent again without them replaces the body, and what they said (long values cut, say) is
        // lost.
        world.pipeline(BUILD, "Acme", "p");
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("build", BUILD, "pipeline_uuid", "p",
                "markdown", "## Purpose and data\n\nDoors.\n\n## Conformance\n\nOk.\n", "stream_ids", List.of(5)));

        assertThat(world.refusal(tool, context, DocumentationWorld.args(args)))
                .startsWith("The documentation has no Open items section")
                .contains("Nothing was written");
        assertThat(world.pendingDocs.of(context.session(), "p")).isEmpty();
    }

    @Test
    void theSectionsADocumentationCantBeSavedWithoutAreFoundAtAnyHeadingLevel() {
        assertThat(WriteDocumentationTool.missingSections("## Purpose and data\n\nx\n")).containsExactly(
                "Conformance", "Open items");
        assertThat(WriteDocumentationTool.missingSections("### conformance\n\nOk.\n\n## Open items and "
                                                          + "suggestions\n\nNone.\n")).isEmpty();
        assertThat(WriteDocumentationTool.missingSections("Conformance and Open items, but no headings"))
                .containsExactly(
                "Conformance", "Open items");
        assertThat(WriteDocumentationTool.missingSections(null)).containsExactly("Conformance", "Open items");
    }

    @Test
    void writeDocumentationAsksForDescriptionsBeforeWritingAnything() {
        world.pipeline(BUILD, "Acme", "p");
        world.documentation(BUILD, "Acme", "d", "## Field mapping\n\n<!-- stroom-mcp field descriptions\n"
                                                + "{\"kept\": \"Kept before.\"}\n-->");
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept("index", Map.of())));
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenAnswer(inv -> {
                    final Descriptions described = inv.getArgument(6);
                    for (final String field : List.of("kept", "new")) {
                        described.of(field, "EventDetail/Send/Data", List.of("v"), "schema words");
                    }
                    return "section";
                });
        final String before = world.world.body("d");

        final Map<String, Object> asked = world.call(tool, context, "{\"build\": \"bb\", \"pipeline_uuid\": "
                                                                    + "\"p\", \"markdown\": \"" + SECTIONS_JSON
                                                                    + "## Purpose and "
                                                                    + "data\\n\\nx\\n\", \"change\": \"Changed\", "
                                                                    + "\"stream_ids\": [5]}");

        // Only the field not described before; what the agent said earlier is kept with the doc.
        assertThat(asked).containsEntry("status", "needs_descriptions");
        assertThat(((List<?>) asked.get("fields")).stream()
                .map(field -> String.valueOf(((Map<?, ?>) field).get("field"))))
                .containsExactly("new");
        assertThat(String.valueOf(asked.get("hint"))).contains("field_descriptions")
                .contains("it isn't done until then");
        assertThat(world.world.body("d")).isEqualTo(before);
    }

    @Test
    void descriptionsGivenOverSeveralCallsAreKeptUntilTheDocIsWritten() {
        // Otherwise descriptions given in batches are lost (kept only with a written doc), keys without /@Value match
        // nothing unsaid, the markdown is refused when only descriptions are sent, and the agent says the documentation
        // is done with nothing written.
        world.pipeline(BUILD, "Acme", "p");
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept("index", Map.of())));
        final List<String> fields = List.of("EventDetail/Send/Data[@Name='subject']/@Value",
                "EventDetail/Send/Data[@Name='size']/@Value", "EventSource/Generator");
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenAnswer(inv -> {
                    final Descriptions described = inv.getArgument(6);
                    fields.forEach(field -> described.of(field, "src", List.of("v"), "schema words"));
                    return "section";
                });
        final String call = "{\"build\": \"bb\", \"pipeline_uuid\": \"p\", \"change\": \"Created\", "
                            + "\"stream_ids\": [5]";

        final Map<String, Object> first = world.call(tool, context, call + ", \"markdown\": \"" + SECTIONS_JSON
                + "## Purpose and "
                                                                    + "data\\n\\nMail.\\n\", \"field_descriptions\": "
                                                                    + "{\"EventSource/Generator\": \"The mailer.\", "
                                                                    + "\"EventDetail/Send/Data[@Name=\\\"size\\\"]\": "
                                                                    + "\"Bytes sent.\", \"nothing/here\": \"x\"}}");
        // Said plainly that nothing is written; a key without /@Value or with double quotes still matches; one
        // matching nothing is named.
        assertThat(first).containsEntry("status", "needs_descriptions").containsEntry("written", false)
                .containsEntry("unmatched", List.of("nothing/here"));
        // Said as progress, the descriptions given kept, with the not-done signal (a model may read "NOT WRITTEN" as
        // the descriptions refused, or call documentation done with nothing written).
        assertThat(String.valueOf(first.get("hint"))).startsWith("Kept 2 of 3 descriptions; 1 to go, below. The "
                                                                 + "documentation is saved once the last is given: "
                                                                 + "it isn't done until then.");
        assertThat(((List<?>) first.get("fields")).stream()
                .map(field -> String.valueOf(((Map<?, ?>) field).get("field"))))
                .containsExactly("EventDetail/Send/Data[@Name='subject']/@Value");
        assertThat(world.pendingDocs.warning(context.session())).hasValueSatisfying(warning ->
                assertThat(warning).contains("pipeline 'Acme'", "not written yet"));

        // Only the last description, no markdown: the earlier ones and the markdown are kept.
        final Map<String, Object> written = world.call(tool, context, call + ", \"field_descriptions\": "
                                                                      + "{\"EventDetail/Send/Data[@Name='subject']\": "
                                                                      + "\"Subject line.\"}}");

        assertThat(written).containsKey("uuid").doesNotContainKey("status");
        assertThat(world.world.body(String.valueOf(written.get("uuid")))).contains("Mail.", "Bytes sent.",
                "Subject line.", "The mailer.");
        assertThat(world.pendingDocs.warning(context.session())).isEmpty();
    }

    @Test
    void aPlaceholderMarkdownInADescriptionRoundIsSetAsideForTheOneHeld() {
        // Otherwise 'unused', sent as markdown in a round, is refused for its missing sections and the agent sends the
        // whole markdown again.
        world.pipeline(BUILD, "Acme", "p");
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept("index", Map.of())));
        final List<String> fields = List.of("EventSource/Generator", "EventDetail/Send/Data[@Name='size']/@Value");
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenAnswer(inv -> {
                    final Descriptions described = inv.getArgument(6);
                    fields.forEach(field -> described.of(field, "src", List.of("v"), "schema words"));
                    return "section";
                });
        final String call = "{\"build\": \"bb\", \"pipeline_uuid\": \"p\", \"change\": \"Created\", "
                            + "\"stream_ids\": [5]";
        assertThat(world.call(tool, context, call + ", \"markdown\": \"## Purpose and data\\n\\nMail.\\n\\n"
                                             + "## Conformance\\n\\nOk.\\n\\n## Open items\\n\\nCut values.\\n\", "
                                             + "\"field_descriptions\": {\"EventSource/Generator\": \"The mailer.\"}}"))
                .containsEntry("status", "needs_descriptions");

        final Map<String, Object> written = world.call(tool, context, call + ", \"markdown\": \"unused\", "
                                                                      + "\"field_descriptions\": "
                                                                      + "{\"EventDetail/Send/Data[@Name='size']\": "
                                                                      + "\"Bytes sent.\"}}");

        assertThat(written).containsKey("uuid").doesNotContainKey("status");
        assertThat(String.valueOf(written.get(WriteDocumentationTool.IGNORED_KEY))).contains("no section heading");
        assertThat(world.world.body(String.valueOf(written.get("uuid")))).contains("Mail.", "Cut values.",
                "Bytes sent.", "The mailer.").doesNotContain("unused");
    }

    @Test
    void aPlaceholderMarkdownWithNothingHeldIsStillRefused() {
        world.pipeline(BUILD, "Acme", "p");
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("build", BUILD, "pipeline_uuid", "p",
                "markdown", "unused", "stream_ids", List.of(5)));

        assertThat(world.refusal(tool, context, DocumentationWorld.args(args)))
                .startsWith("The documentation has no Conformance or Open items section");
    }

    @Test
    void aRoundWithoutThePipelineContinuesTheOneDocumentationWaitingForDescriptions() {
        // A second round giving build and field_descriptions without pipeline_uuid is not refused when only one
        // documentation is waiting for them.
        world.pipeline(BUILD, "Acme", "p");
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept("index", Map.of())));
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenAnswer(inv -> {
                    final Descriptions described = inv.getArgument(6);
                    described.of("EventSource/Generator", "src", List.of("v"), "schema words");
                    return "section";
                });
        final Map<String, Object> first = world.call(tool, context, "{\"build\": \"bb\", \"pipeline_uuid\": \"p\", "
                                                                    + "\"change\": \"Created\", \"stream_ids\": [5], "
                                                                    + "\"markdown\": \"" + SECTIONS_JSON
                                                                    + "## Purpose and data\\n\\n"
                                                                    + "Mail.\\n\"}");
        assertThat(first).containsEntry("status", "needs_descriptions");

        final Map<String, Object> written = world.call(tool, context, "{\"build\": \"bb\", \"stream_ids\": [5], "
                                                                      + "\"field_descriptions\": "
                                                                      + "{\"EventSource/Generator\": "
                                                                      + "\"The mailer.\"}}");

        assertThat(written).containsKey("uuid").doesNotContainKey("status");
        assertThat(String.valueOf(written.get("continued")))
                .startsWith("Continued the documentation of pipeline 'Acme' (p) waiting for descriptions")
                .contains("pipeline_uuid was left out");
        assertThat(world.world.body(String.valueOf(written.get("uuid")))).contains("Mail.", "The mailer.");
        assertThat(world.pendingDocs.warning(context.session())).isEmpty();

        // None waiting now: refused as before.
        assertThat(world.refusal(tool, context, "{\"build\": \"bb\", \"field_descriptions\": "
                                                + "{\"EventSource/Generator\": \"The mailer.\"}}"))
                .startsWith("Give pipeline_uuid (or index_uuid)")
                .contains("Nothing was written.");
    }

    @Test
    void aRoundWithoutThePipelineIsRefusedWhenSeveralDocumentationsWait() {
        world.pendingDocs.remember(context.session(), "p1", "Acme", SECTIONS + "## Purpose and data\n\nx\n", Map.of());
        world.pendingDocs.rememberIndex(context.session(), "i1", "Acme-Index", SECTIONS + "## Purpose and data\n\ny\n",
                Map.of());

        assertThat(world.refusal(tool, context, "{\"build\": \"bb\", \"field_descriptions\": "
                                                + "{\"EventSource/Generator\": \"The mailer.\"}}"))
                .startsWith("Give pipeline_uuid (or index_uuid)")
                .contains("pipeline 'Acme' (p1)", "index 'Acme-Index' (i1)", "Nothing was written.");
        // Both still wait.
        assertThat(world.pendingDocs.of(context.session())).hasSize(2);
    }

    @Test
    void anXsltEditedSinceItsMappingIsDocumentedAsItRunsEvenWithTheAgentsOwnSection() {
        // An XSLT saved by hand (save_xslt) with mentions and links in Data arrays would otherwise have its Field
        // mapping section generated from the mapping kept before them: links left out, mentions shown joined. The
        // section is generated from the XSLT as it runs (FieldMappingSections), not refused.
        world.pipeline(BUILD, "Acme", "p");
        final KeptMappings.KeptXslt kept = kept("translation", Map.of("mapping", Map.of()));
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept));
        Mockito.when(world.drift.editDrift(kept)).thenReturn(Optional.of("its XSLT was saved as written by hand "
                                                                         + "(save_xslt) since its mapping was kept."));
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("build", BUILD, "pipeline_uuid", "p",
                "markdown", SECTIONS + "## Purpose and data\n\nTweets.\n\n## Field mapping\n\n(Generated on save.)\n",
                "stream_ids", List.of(5), "change", "Created"));

        // A placeholder isn't a section of its own: the section is generated.
        Mockito.when(world.sections.fieldMappingSection(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn("| `EventDetail/Create/Document/Data[@Name='links']` | as it runs |");
        final Map<String, Object> generated = world.call(tool, context, DocumentationWorld.args(args));
        assertThat(world.world.body(String.valueOf(generated.get("uuid")))).contains("as it runs");
        Mockito.verify(world.sections).fieldMappingSection(any(), any(), any(), any(), any(), any(), any());
        Mockito.clearInvocations(world.sections);

        // One the agent wrote is replaced too (always generated; another pipeline, edited alike).
        world.pipeline(BUILD, "Acme2", "q");
        Mockito.when(world.keptMappings.keptXslt("q")).thenReturn(Optional.of(kept));
        args.put("pipeline_uuid", "q");
        args.put("markdown", SECTIONS + "## Purpose and data\n\nTweets.\n\n## Field mapping\n\n| XPath | From |\n"
                             + "| --- | --- |\n| `EventDetail/Create/Document/Data[@Name='links']` | text |\n");
        final Map<String, Object> made = world.call(tool, context, DocumentationWorld.args(args));

        assertThat(world.world.body(String.valueOf(made.get("uuid")))).contains("as it runs")
                .doesNotContain("| `EventDetail/Create/Document/Data[@Name='links']` | text |");
        Mockito.verify(world.sections).fieldMappingSection(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aDescriptionIsAskedForAgainOnceItsFieldComesFromElsewhere() {
        // A Description must not keep "the tweet's text, including mentions and links" after both are taken out of it.
        world.pipeline(BUILD, "Acme", "p");
        world.documentation(BUILD, "Acme", "d", "## Field mapping\n\n<!-- stroom-mcp field descriptions\n"
                                                + "{\"Description\": \"The tweet's text.\", \"Id\": \"Its id.\"}\n-->"
                                                + "\n\n<!-- stroom-mcp field description sources\n"
                                                + "{\"Description\": \"text\", \"Id\": \"id\"}\n-->");
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept("index", Map.of())));
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenAnswer(inv -> {
                    final Descriptions described = inv.getArgument(6);
                    described.of("Description", "replace(text, '@\\w+', '')", List.of("Facts"), "schema words");
                    described.of("Id", "id", List.of("1"), "schema words");
                    return "section";
                });
        final String call = "{\"build\": \"bb\", \"pipeline_uuid\": \"p\", \"markdown\": \"" + SECTIONS_JSON
                + "## Purpose and data\\n"
                            + "\\nx\\n\", \"change\": \"Changed\", \"stream_ids\": [5]";

        final Map<String, Object> asked = world.call(tool, context, call + "}");

        assertThat(asked).containsEntry("status", "needs_descriptions");
        assertThat((List<?>) asked.get("fields")).singleElement().satisfies(field -> assertThat(stringMap(field))
                .containsEntry("field", "Description")
                .containsEntry("from", "replace(text, '@\\w+', '')")
                .containsEntry("was", "The tweet's text."));
        assertThat(String.valueOf(asked.get("hint"))).contains("describe it as it is now");

        world.call(tool, context, call + ", \"field_descriptions\": {\"Description\": \"The tweet's text, its "
                                  + "mentions taken out.\"}}");

        // Kept with where it came from now.
        assertThat(world.world.body("d")).contains("\"Description\": \"The tweet's text, its mentions taken out.\"")
                .contains("<!-- stroom-mcp field description sources\n{\n \"Description\": \"replace(text, "
                          + "'@\\\\w+', '')\",\n \"Id\": \"id\"\n}\n-->");
    }

    @Test
    void fieldsDescribedAgainInEarlierBatchesAreNotAskedForAThirdTime() {
        // Every field's source changed, so all are asked for again; given ten at a time, the first batch counted, but
        // otherwise each later batch's call would ask for the earlier batches' fields again (their old sources still
        // held against them), the count stuck and the list back at its top.
        world.pipeline(BUILD, "Acme", "p");
        world.documentation(BUILD, "Acme", "d", "## Field mapping\n\n<!-- stroom-mcp field descriptions\n"
                                                + "{\"A\": \"Old a.\", \"B\": \"Old b.\", \"C\": \"Old c.\"}\n-->"
                                                + "\n\n<!-- stroom-mcp field description sources\n"
                                                + "{\"A\": \"a\", \"B\": \"b\", \"C\": \"c\"}\n-->");
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept("index", Map.of())));
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenAnswer(inv -> {
                    final Descriptions described = inv.getArgument(6);
                    for (final String field : List.of("A", "B", "C")) {
                        described.of(field, "new_" + field.toLowerCase(), List.of("v"), "schema words");
                    }
                    return "section";
                });
        final String call = "{\"build\": \"bb\", \"pipeline_uuid\": \"p\", \"markdown\": \"" + SECTIONS_JSON
                + "## Purpose and data\\n"
                            + "\\nx\\n\", \"change\": \"Changed\", \"stream_ids\": [5]";

        final Map<String, Object> first = world.call(tool, context, call + "}");
        assertThat(asked(first)).containsExactly("A", "B", "C");

        final Map<String, Object> second = world.call(tool, context, call + ", \"field_descriptions\": {\"A\": "
                                                                     + "\"New a.\"}}");
        assertThat(asked(second)).containsExactly("B", "C");

        final Map<String, Object> third = world.call(tool, context, call + ", \"field_descriptions\": {\"B\": "
                                                                    + "\"New b.\"}}");
        assertThat(asked(third)).containsExactly("C");
    }

    @Test
    void aFieldDescribedOnceInRowsOfSeveralSourcesIsNotAskedForAgainOnARewrite() {
        // EventDetail/TypeId, EventTime/TimeCreated, EventSource/User/Id... are rows of each event type section, each
        // with its own source; described once, only the last row's source would otherwise be kept, so every rewrite
        // would ask again for each of them (27 fields), their sources unchanged.
        world.pipeline(BUILD, "Acme", "p");
        Mockito.when(world.keptMappings.keptXslt("p")).thenReturn(Optional.of(kept("index", Map.of())));
        final List<String> sources = new ArrayList<>(List.of("\"Authenticate-Logon\" (logon)", "\"View-Page\" (view)"));
        Mockito.when(world.sections.fieldMappingSection(any(), anyString(), any(), any(), any(), anyString(), any()))
                .thenAnswer(inv -> {
                    final Descriptions described = inv.getArgument(6);
                    sources.forEach(source -> described.of("EventDetail/TypeId", source, List.of("v"),
                            "schema words"));
                    described.of("Id", "id", List.of("1"), "schema words");
                    return "section";
                });
        final String call = "{\"build\": \"bb\", \"pipeline_uuid\": \"p\", \"markdown\": \"" + SECTIONS_JSON
                + "## Purpose and data\\n"
                            + "\\nx\\n\", \"change\": \"Created\", \"stream_ids\": [5]";
        assertThat(asked(world.call(tool, context, call + "}"))).containsExactly("EventDetail/TypeId", "Id");
        final Map<String, Object> written = world.call(tool, context, call + ", \"field_descriptions\": "
                                                                      + "{\"EventDetail/TypeId\": \"The event type.\", "
                                                                      + "\"Id\": \"Its id.\"}}");
        assertThat(written).containsEntry("written", "created");
        // The doc as written, listed in the build as the next call finds it.
        world.documentation(BUILD, "Acme", "d", world.world.body(String.valueOf(written.get("uuid"))));

        // Rewritten with the rows as they were: nothing asked.
        final Map<String, Object> rewritten = world.call(tool, context, call.replace("Created", "Changed") + "}");

        assertThat(rewritten).doesNotContainEntry("status", "needs_descriptions");
        // One row's source changed: that field asked again, with what it said.
        sources.set(0, "\"Authenticate-Logon\" (logon_2)");
        final Map<String, Object> changed = world.call(tool, context, call.replace("Created", "Changed") + "}");
        assertThat(asked(changed)).containsExactly("EventDetail/TypeId");
    }

    private static List<String> asked(final Map<String, Object> result) {
        assertThat(result).containsEntry("status", "needs_descriptions");
        return ((List<?>) result.get("fields")).stream()
                .map(field -> String.valueOf(((Map<?, ?>) field).get("field")))
                .toList();
    }

    @Test
    void aNewDocumentationDocSaysPlainlyItWasCreated() {
        // Otherwise a doc just created comes back as updated: false, and the agent spends two or three calls
        // checking it has been written.
        world.pipeline(BUILD, "ACME-Events", "p");

        final Map<String, Object> made = world.call(tool, context, "{\"build\": \"bb\", \"pipeline_uuid\": \"p\", "
                                                                   + "\"markdown\": \"## Findings\\n\\nClean.\\n\", "
                                                                   + "\"evaluation\": true}");

        assertThat(made).containsEntry("written", "created").containsEntry("name", "ACME-Events - Evaluation")
                .doesNotContainKey("updated");
        assertThat(String.valueOf(made.get("hint"))).contains("promote_build puts it beside pipeline 'ACME-Events'");
        assertThat(world.world.body(String.valueOf(made.get("uuid")))).startsWith("# ACME-Events - Evaluation\n\n"
                                                                                 + "## Findings\n\nClean.");
    }

    @Test
    void aPromotedPipelinesDocumentationIsChangedThroughAWorkingCopy() {
        // Documented after promotion, the promoted doc is written, not a second doc of its name made in a new workspace
        // folder with the promoted one left as it was.
        final String feeds = world.world.folder("System/Feeds/Acme").uuid;
        world.world.add(PipelineDoc.TYPE, "ACME-Events", feeds, "prod");
        final String beside = world.world.add(DocumentationDoc.TYPE, "ACME-Events", feeds, "prod-doc").uuid;
        world.world.docs.put(beside, ((DocumentationDoc) world.world.docs.get(beside)).copy()
                .data(DocumentationVersions.withPending("# ACME-Events\n\nOld.", "", "Created", "jane", "",
                        Instant.parse("2026-10-01T00:00:00Z"))).build());
        world.facts.stages.put("prod", "other");

        final Map<String, Object> made = world.call(tool, context, "{\"build\": \"bb\", \"pipeline_uuid\": \"prod\", "
                                                                   + "\"markdown\": \"" + SECTIONS_JSON
                                                                   + "## Purpose and data\\n\\nNew."
                                                                   + "\\n\", \"change\": \"Clarified\"}");

        assertThat(made).containsEntry("written", "created, as a working copy of the promoted doc (written back "
                                                  + "over it at promotion)")
                .containsEntry("working_copy_of", Map.of("type", DocumentationDoc.TYPE, "uuid", "prod-doc", "name",
                        "ACME-Events"));
        assertThat(String.valueOf(made.get("next"))).contains("is promoted, so its documentation is changed through "
                                                              + "this working copy in build 'bb'");
        final DocRef copy = new DocRef(DocumentationDoc.TYPE, String.valueOf(made.get("uuid")), "ACME-Events");
        assertThat(world.world.guard().copyOf(copy)).contains("prod-doc");
        // Its change log carries on: the promoted doc's pending change, then this one.
        assertThat(DocumentationVersions.pendingOf(world.world.body(copy.getUuid())))
                .extracting(entry -> entry.get("change")).containsExactly("Created", "Clarified");
    }

    @Test
    void documentingAnIndexIgnoresStreamIdsButNotAcceptedErrors() {
        // Refused for stream_ids, an agent may send its whole markdown again without them.
        final IndexDocumentation indexing = Mockito.mock(IndexDocumentation.class);
        Mockito.when(indexing.documentIndex(any(), any(), any())).thenReturn(Map.of("type", "Documentation"));
        final WriteDocumentationTool withIndexing = new WriteDocumentationTool(world.docs, world.sections, indexing,
                world.keptMappings, world.pipelineShapes, Mockito.mock(GeneratedDrift.class),
                world.world.documentAccess, world.places, world.writes, world.world.guard(), world.translation.consent,
                world.translation.plan, world.pendingDocs);

        final Map<String, Object> result = world.call(withIndexing, context, "{\"build\": \"bb\", \"index_uuid\": "
                                                                             + "\"i\", \"markdown\": \"" + ""
                                                                             + SECTIONS_JSON + "## Purpose"
                                                                             + " and data\\n\\nx\\n\", \"change\": "
                                                                             + "\"Created\", \"stream_ids\": [1]}");

        assertThat(String.valueOf(((Map<?, ?>) result.get("ignored")).get("stream_ids")))
                .contains("surveyed through Stroom");
        // The user's word that errors are benign isn't dropped unsaid.
        assertThat(world.refusal(withIndexing, context, "{\"build\": \"bb\", \"index_uuid\": \"i\", \"markdown\": "
                                                        + "\"x\", \"accept_errors\": [{\"element\": \"x\", "
                                                        + "\"example\": \"boom\", \"reason\": \"known\"}]}"))
                .startsWith("accept_errors are for a pipeline");
    }

    @Test
    void anIndexTheBuildMadeIsDocumentedAsItsIndexingPipeline() {
        // Asked to document the indexing pipeline, an agent may document the build's new index doc instead (a minute's
        // survey), then the pipeline as well.
        world.world.inBuild(BUILD, ElasticIndexDoc.TYPE, "TWITTER-EVENTS", "i");
        world.world.docs.put("i", ElasticIndexDoc.builder().uuid("i").name("TWITTER-EVENTS").version("v0")
                .indexName("stroom-ecs-twitter-v1").build());
        world.facts.docs.add(FakeBuildFacts.doc(ElasticIndexDoc.TYPE, "i", "TWITTER-EVENTS"));
        world.pipeline(BUILD, "TWITTER-Indexing-V1.0", "p");
        final MergedPipeline merged = Mockito.mock(MergedPipeline.class);
        Mockito.when(merged.properties()).thenReturn(Map.of(new MergedPipeline.ElementProperty("indexer",
                "indexName"), "stroom-ecs-twitter-v1"));
        Mockito.when(world.pipelineShapes.merged("p")).thenReturn(merged);

        assertThat(world.refusal(tool, context, "{\"build\": \"bb\", \"index_uuid\": \"i\", \"markdown\": \"x\"}"))
                .contains("pipeline_uuid='p' ('TWITTER-Indexing-V1.0')");

        // The index doc itself as well, where the user asks for it. It goes on, to the user's confirmation.
        final BuildToolCalls.FormUser user = BuildToolCalls.declining();
        assertThat(world.refusal(tool, user.context(), "{\"build\": \"bb\", \"index_uuid\": \"i\", "
                                                      + "\"markdown\": \"x\", \"index_itself\": true}"))
                .startsWith("The user did not agree to:");

        assertThat(user.forms()).singleElement().satisfies(asked -> assertThat(asked.get("summary"))
                .isEqualTo("Document the existing Elastic Index doc 'TWITTER-EVENTS' (System/MCP Workspace/bb)"));
    }

    @Test
    void anIndexsDescriptionsGivenInBatchesAreKeptUntilItsDocIsWritten() {
        // An existing index's doc keeps its descriptions between calls, so each batch given is not lost with the call
        // that gave it.
        world.world.inBuild(BUILD, ElasticIndexDoc.TYPE, "MAIL", "i");
        world.world.docs.put("i", ElasticIndexDoc.builder().uuid("i").name("MAIL").version("v0")
                .indexName("mail-v1").build());
        final Map<String, Object> survey = new LinkedHashMap<>();
        survey.put("index", Map.of("name", "MAIL"));
        survey.put("backend", "elasticsearch");
        survey.put("index_name", "mail-v1");
        survey.put("time_field", "@timestamp");
        survey.put("fields", List.of(Map.of("name", "sender", "type", "keyword"),
                Map.of("name", "subject", "type", "text")));
        survey.put("documents", List.of(Map.of("sender", List.of("jane.doe@mail.com"), "subject", List.of("Hi"))));
        Mockito.when(world.indexSurveys.surveyIndex(any(), any(), anyInt(), anyBoolean())).thenReturn(survey);
        final ToolCallContext agreeing = BuildToolCalls.answering(Map.of("value", true));
        final String call = "{\"build\": \"bb\", \"index_uuid\": \"i\", \"index_itself\": true, "
                            + "\"change\": \"Created\"";

        final Map<String, Object> first = world.call(tool, agreeing, call + ", \"markdown\": \"" + SECTIONS_JSON
                + "## Purpose and "
                                                                    + "data\\n\\nMail.\\n\", "
                                                                    + "\"field_descriptions\": {\"sender\": "
                                                                    + "\"Who sent it.\"}}");
        assertThat(asked(first)).containsExactly("subject");

        // Only the rest, no markdown: the first batch and the markdown are kept.
        final Map<String, Object> written = world.call(tool, agreeing, call + ", \"field_descriptions\": "
                                                                      + "{\"subject\": \"Its subject line.\"}}");
        assertThat(written).containsKey("uuid").doesNotContainKey("status");
        assertThat(world.world.body(String.valueOf(written.get("uuid")))).contains("Mail.", "Who sent it.",
                "Its subject line.");
        assertThat(world.pendingDocs.warning(agreeing.session())).isEmpty();
    }

    @Test
    void theSameIndexDocIsConfirmedOnceASessionAndAnotherAsksAgain() {
        // "Document the existing Elastic Index doc ..." must not ask afresh for one index doc in one session on each
        // call (a round of descriptions, say).
        for (final String uuid : List.of("i", "j")) {
            world.world.inBuild(BUILD, ElasticIndexDoc.TYPE, "MAIL-" + uuid, uuid);
            world.world.docs.put(uuid, ElasticIndexDoc.builder().uuid(uuid).name("MAIL-" + uuid).version("v0")
                    .indexName("mail-" + uuid).build());
        }
        final Map<String, Object> survey = new LinkedHashMap<>();
        survey.put("index", Map.of("name", "MAIL"));
        survey.put("backend", "elasticsearch");
        survey.put("index_name", "mail-v1");
        survey.put("time_field", "@timestamp");
        survey.put("fields", List.of(Map.of("name", "sender", "type", "keyword"),
                Map.of("name", "subject", "type", "text")));
        survey.put("documents", List.of(Map.of("sender", List.of("jane.doe@mail.com"), "subject", List.of("Hi"))));
        Mockito.when(world.indexSurveys.surveyIndex(any(), any(), anyInt(), anyBoolean())).thenReturn(survey);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final String call = "{\"build\": \"bb\", \"index_itself\": true, \"change\": \"Created\", \"markdown\": "
                            + "\"" + SECTIONS_JSON + "## Purpose and data\\n\\nMail.\\n\", \"index_uuid\": ";

        // A round of descriptions, then another: the user confirmed the doc once.
        assertThat(asked(world.call(tool, user.context(), call + "\"i\", \"field_descriptions\": {\"sender\": "
                                                          + "\"Who sent it.\"}}"))).containsExactly("subject");
        world.call(tool, user.context(), call + "\"i\", \"field_descriptions\": {\"subject\": \"Its subject.\"}}");
        assertThat(user.forms()).hasSize(1);

        // Another index doc is another target: asked again.
        world.call(tool, user.context(), call + "\"j\", \"field_descriptions\": {\"sender\": \"Who.\", "
                                         + "\"subject\": \"What.\"}}");
        assertThat(user.forms()).hasSize(2);
        assertThat(user.forms().getLast().get("summary")).asString().contains("'MAIL-j'");
    }

    @Test
    void aLayoutIsOneOfThoseThereAre() {
        assertThat(world.refusal(tool, context, "{\"build\": \"bb\", \"pipeline_uuid\": \"p\", \"markdown\": \"x\", "
                                                + "\"field_mapping_layout\": \"wide\"}"))
                .isEqualTo("field_mapping_layout is one of ['by_event_type', 'compact'], not 'wide'");
        assertThat(world.refusal(tool, context, "{\"build\": \"bb\", \"pipeline_uuid\": \"p\", \"markdown\": \" \"}"))
                .startsWith("The documentation is empty");
        assertThat(world.refusal(tool, context, "{\"build\": \"bb\", \"pipeline_uuid\": \"p\", \"markdown\": \"x\", "
                                                + "\"field_descriptions\": [1]}"))
                .isEqualTo("field_descriptions is an object, {field: description}");
    }

    @Test
    void theSourceFieldsAreListedWithWhatTheDocumentationSays() {
        final Map<String, Object> notes = Map.of("fields", List.of(Map.of("field", "status", "meaning",
                "Logon status | code", "values", Map.of("0xC000006A", "failed: bad password"))));

        assertThat(WriteDocumentationTool.sourceFieldsMarkdown(notes)).isEqualTo(
                "### Source fields\n\nWhat the source's documentation says each field holds.\n\n| Source field | "
                + "Meaning | Codes |\n| --- | --- | --- |\n| `status` | Logon status / code | `0xC000006A`: failed: "
                + "bad password |\n");
        assertThat(WriteDocumentationTool.sourceFieldsMarkdown(Map.of("fields", List.of()))).isEmpty();
    }

    @Test
    void itIsAWriteApprovedAsAWhole() {
        // write_documentation confirms only accepted errors and an index doc itself, so over /mcp a call is approved
        // as a whole.
        assertThat(tool.isReadOnly()).isFalse();
        assertThat(tool.confirmsItself()).isFalse();
        assertThat(tool.usesRunSlot()).isTrue();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> stringMap(final Object value) {
        return (Map<String, Object>) value;
    }

    private static KeptMappings.KeptXslt kept(final String kind, final Map<String, Object> payload) {
        return new KeptMappings.KeptXslt(new KeptMapping.Kept(kind, payload), "translationFilter",
                XsltDoc.builder().uuid("x").name("Acme").data("").build());
    }

    private static String arguments(final String pipelineUuid, final String change) {
        return DocumentationWorld.args(Map.of("build", BUILD, "pipeline_uuid", pipelineUuid, "markdown", MARKDOWN,
                "change", change));
    }
}
