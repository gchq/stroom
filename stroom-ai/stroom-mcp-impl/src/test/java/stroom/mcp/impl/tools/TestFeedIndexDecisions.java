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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.ElicitationSchema;
import stroom.ai.impl.tools.NeedsShowing;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.indexing.FeedIndexes;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.docref.DocRef;
import stroom.meta.shared.Meta;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineData;
import stroom.pipeline.shared.data.PipelineProperties;
import stroom.pipeline.shared.data.PipelineProperty;
import stroom.pipeline.shared.data.PipelinePropertyValue;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/// What an aggregated feed's indexes say and are named with, outside Stroom: each source type group's Events get an
/// index of their own, another group's shared only at the user's word. The end-to-end behaviour is
/// TestE2eSourceTypeIndexes'.
class TestFeedIndexDecisions {

    private static final String BUILD = "pega-2";
    private static final String FEED = "PEGA";
    private static final String SECURITY = "PEGA security";
    private static final String MAIL = "PEGA mail";
    private static final String SECURITY_INDEX = "pega-security-events";
    private static final long MAIL_EVENTS = 10L;

    // A client that can't show forms: the form questions are Consent's, mocked here.
    private final ToolCallContext context = BuildToolCalls.context();
    private SourceTypeGroups groups;
    private StreamReader streamReader;
    private FeedIndexDecisions decisions;
    private Map<String, Object> state;

    @BeforeEach
    void setUp() {
        groups = mock(SourceTypeGroups.class);
        streamReader = mock(StreamReader.class);
        decisions = new FeedIndexDecisions(groups, mock(SourceTypeRegistries.class), streamReader,
                mock(BuildRecords.class), mock(WriteGuard.class), mock(DocumentAccess.class), mock(Consent.class),
                () -> mock(BuildPlan.class));
        // Two groups whose Events go into the feed's own, the security group's index promoted by an earlier build.
        final List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(row("PegaSecurityEvent", SECURITY, "p-security"));
        rows.add(row("PegaMail", MAIL, "p-mail"));
        state = new LinkedHashMap<>();
        state.put("feed", FEED);
        state.put("rows", rows);
        FeedIndexes.record(state, SECURITY, FEED, plan(SECURITY_INDEX, PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("UserId", "keyword", "EventSource/User/Id"), PlannedField.of("TypeId", "keyword",
                        "EventDetail/TypeId")), null, new FeedIndexes.Decided("user", "2026-11-14T10:00:00Z",
                "pega-1"));
        when(groups.registry(BUILD, List.of())).thenReturn(new SourceTypeGroups.Registry(FEED,
                new SourceTypeRegistries.Found(null, false, state)));
        when(groups.scopedGroup(BUILD, List.of(FEED))).thenReturn(Optional.of(MAIL));
        when(streamReader.meta(MAIL_EVENTS)).thenReturn(Meta.builder()
                .id(MAIL_EVENTS)
                .feedName(FEED)
                .typeName("Events")
                .pipelineUuid("p-mail")
                .build());
    }

    @Test
    void aGroupsEventsGetAnIndexOfTheirOwnThoughAnotherGroupsGoIntoTheSameFeed() {
        final FieldPlan mine = plan("pega-mail-events", PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("Direction", "keyword", "EventDetail/TypeId"));

        final FeedIndexDecisions.ForPlan forPlan = decisions.forPlan(call("{}"), context, BUILD, List.of(MAIL_EVENTS),
                mine, "draft_index_mapping");

        // Nothing of the security group's inherited, nothing clashing.
        assertThat(forPlan.plan()).isEqualTo(mine);
        assertThat(forPlan.said()).containsEntry("output_feed", FEED)
                .containsEntry("group", MAIL)
                .containsEntry("groups", List.of(MAIL))
                .containsEntry("index", "pega-mail-events")
                .doesNotContainKeys("inherited_fields", "shared_with", "index_clashes");
        assertThat(String.valueOf(forPlan.said().get("kept"))).contains("an index of its own",
                "source_pipeline_uuid");
    }

    @Test
    void aDraftedPlanTakesTheNameAnotherGroupsIndexGivesTheSameEventsPathAndSaysSo() {
        final FieldPlan mine = plan("pega-mail-events", PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("Direction", "keyword", "EventDetail/TypeId"));

        final FeedIndexDecisions.ForPlan drafted = decisions.forPlan(call("{}"), context, BUILD, List.of(MAIL_EVENTS),
                mine, "draft_index_mapping", true);
        final FeedIndexDecisions.ForPlan amended = decisions.forPlan(call("{}"), context, BUILD, List.of(MAIL_EVENTS),
                mine, "draft_index_mapping");

        assertThat(drafted.plan().fields()).extracting(PlannedField::name).containsExactly("StreamId", "TypeId");
        assertThat(String.valueOf(drafted.said().get("across_groups"))).contains("Field TypeId (was Direction)",
                SECURITY_INDEX);
        // Amended, the names given are kept: the difference said only.
        assertThat(amended.plan()).isEqualTo(mine);
        assertThat(String.valueOf(amended.said().get("across_groups"))).contains("Field Direction reads Events "
                                                                                 + "path EventDetail/TypeId");
    }

    @Test
    void anotherGroupsIndexIsRefusedUnlessTheUserAskedToShareIt() {
        assertThatThrownBy(() -> decisions.forPlan(call("{}"), context, BUILD, List.of(MAIL_EVENTS),
                plan(SECURITY_INDEX, PlannedField.of("StreamId", "id", "@StreamId")), "draft_index_mapping"))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("is the index of group(s) " + SECURITY)
                .hasMessageContaining("an index of its own")
                .hasMessageContaining("'pega-mail-events', say")
                .hasMessageContaining("share_index_with='" + SECURITY + "'");
        assertThatThrownBy(() -> decisions.forPlan(call("{\"share_index_with\": \"PEGA nothing\"}"), context, BUILD,
                List.of(MAIL_EVENTS), plan(SECURITY_INDEX, PlannedField.of("StreamId", "id", "@StreamId")),
                "draft_index_mapping"))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("names no index of feed 'PEGA'")
                .hasMessageContaining(SECURITY_INDEX + " (group(s) " + SECURITY + ")");
    }

    @Test
    void anIndexSharedAtTheUsersWordIsTheUnionOfTheGroupsFieldsAndItsClashesAreAsked() {
        final FieldPlan shared = plan(SECURITY_INDEX, PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("TypeId", "long", "EventDetail/TypeId"));

        final FeedIndexDecisions.ForPlan forPlan = decisions.forPlan(call("{\"share_index_with\": \"" + SECURITY
                                                                           + "\"}"), context, BUILD,
                List.of(MAIL_EVENTS), shared, "draft_index_mapping");

        assertThat(forPlan.plan().fields()).extracting(PlannedField::name).contains("StreamId", "TypeId", "UserId");
        assertThat(forPlan.said()).containsEntry("shared_with", List.of(SECURITY))
                .containsEntry("groups", List.of(SECURITY, MAIL))
                .containsEntry("inherited_fields", List.of("UserId"));
        // No form here: the clash is said for the agent to ask about.
        assertThat(String.valueOf(forPlan.said().get("index_clashes"))).contains("Field TypeId: long",
                "keyword in index " + SECURITY_INDEX);
        // Named by its index, as by its group.
        assertThat(decisions.forPlan(call("{\"share_index_with\": \"" + SECURITY_INDEX + "\"}"), context, BUILD,
                List.of(MAIL_EVENTS), plan(SECURITY_INDEX, PlannedField.of("StreamId", "id", "@StreamId")),
                "draft_index_mapping").said()).containsEntry("shared_with", List.of(SECURITY));
    }

    @Test
    void theBuildsGroupsIndexIsSuggestedNamedLikeTheFeedsFirst() {
        assertThat(decisions.suggestedIndexName(BUILD)).contains("pega-mail-events");
    }

    @Test
    void theBuildsGroupsIndexingDocumentsAreNamedAfterTheFeedAndGroup() {
        // The index doc `<feed> <group> V1.0`, the indexing pipeline and its XSLT `<feed> <group> Indexing V1.0`.
        assertThat(decisions.groupIndexingNames(BUILD)).contains(new FeedIndexDecisions.GroupIndexingNames(
                FEED + " " + MAIL + " V1.0", FEED + " " + MAIL + " Indexing V1.0"));
        assertThat(decisions.groupIndexingNames("no-such-build")).isEmpty();
        assertThat(decisions.groupIndexingNames(null)).isEmpty();
    }

    @Test
    void aLaterBuildOfAGroupWhoseIndexIsRecordedGetsNoFirstVersionNames() {
        // A later build of the promoted security group was proposed "<feed> <group> Indexing V1.0" again, beside the
        // production pipeline of that name; its pipeline is a new version of the recorded one, named by copy_pipeline.
        final String later = "pega-3";
        when(groups.registry(later, List.of())).thenReturn(new SourceTypeGroups.Registry(FEED,
                new SourceTypeRegistries.Found(null, false, state)));
        when(groups.scopedGroup(later, List.of(FEED))).thenReturn(Optional.of(SECURITY));

        assertThat(decisions.groupIndexingNames(later)).isEmpty();
        // The group with no index recorded yet: its first indexing, named.
        assertThat(decisions.groupIndexingNames(BUILD)).isPresent();
    }

    @Test
    void aGroupsFieldsOfItsOwnEndWithItsNameInLowerCase() {
        assertThat(FeedIndexDecisions.suffixOf("PEGA integration")).isEqualTo("pega_integration");
        assertThat(FeedIndexDecisions.suffixOf(" Mail / Audit (v2) ")).isEqualTo("mail_audit_v2");
        assertThat(FeedIndexDecisions.suffixOf(null)).isEmpty();
    }

    @Test
    void aChangeToASharedDecisionIsTheUsersOnlyWhenSaidSo() {
        assertThat(FeedIndexDecisions.changeAsked(new ToolCall("1", "draft_index_mapping",
                "{\"change_shared\": true}"))).isTrue();
        assertThat(FeedIndexDecisions.changeAsked(new ToolCall("1", "draft_index_mapping", "{}"))).isFalse();
        assertThat(FeedIndexDecisions.changeAsked(null)).isFalse();
    }

    @Test
    void whereTheSharedDecisionsAreKeptIsSaid() {
        assertThat(FeedIndexDecisions.kept("PEGA")).isEqualTo("the registry 'PEGA - Source types' (its machine "
                                                              + "block: the feed's shared decisions)");
    }

    @Test
    void eachIndexChangeIsSaidForTheApproval() {
        final FieldPlan plan = new FieldPlan(FieldPlan.LUCENE, "pega-events", "EventTime", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("Direction", "keyword",
                        "EventDetail/TypeId")), List.of(), null, List.of(), List.of(), true, null, List.of(), null,
                Map.of(), null);
        final DocRef doc = new DocRef("Index", "u-1", "pega-events");

        assertThat(new FeedIndexDecisions.IndexChange("PEGA", "PEGA mail", "PEGA", plan, List.of("Direction"), doc,
                false, "pega-events").said()).isEqualTo("index pega-events (group PEGA mail, feed PEGA): adds "
                                                        + "Direction (forward only: documents indexed before don't "
                                                        + "have them)");
        assertThat(new FeedIndexDecisions.IndexChange("PEGA", "PEGA mail", "PEGA", plan, List.of("StreamId",
                "Direction"), doc, true, "").said()).isEqualTo("index pega-events (group PEGA mail, feed PEGA): "
                                                               + "recorded as its index, with 2 fields");
        assertThat(new FeedIndexDecisions.IndexChange("PEGA", "PEGA mail", "PEGA", plan.withIndexName(
                "pega-events-v2"), List.of(), null, true, "pega-events").said())
                .isEqualTo("index pega-events-v2 (group PEGA mail, feed PEGA): a new version of pega-events, with 2 "
                           + "fields, from now on");
        // A field of objects counts as its parts, each a field of the index, as draft_index_mapping counts them.
        final FieldPlan withObjects = new FieldPlan(FieldPlan.ELASTICSEARCH, "pega-events", "EventTime", List.of(
                PlannedField.of("Direction", "keyword", "EventDetail/TypeId"), PlannedField.builder()
                        .name("users")
                        .type(PlannedField.OBJECT)
                        .source("EventSource/User")
                        .items(List.of(PlannedField.of("login", "keyword", "Id"),
                                PlannedField.of("email", "keyword", "EmailAddress")))
                        .build()), List.of(), null, List.of(), List.of(), true, null, List.of(), null, Map.of(), null);
        assertThat(new FeedIndexDecisions.IndexChange("PEGA", "PEGA mail", "PEGA", withObjects, List.of(), doc, true,
                "").said()).isEqualTo("index pega-events (group PEGA mail, feed PEGA): recorded as its index, with 3 "
                                      + "fields");
        assertThat(new FeedIndexDecisions.IndexChange("PEGA", "PEGA mail", "PEGA", withObjects.withIndexName(
                "pega-events-v2"), List.of(), null, true, "pega-events").said())
                .isEqualTo("index pega-events-v2 (group PEGA mail, feed PEGA): a new version of pega-events, with 3 "
                           + "fields, from now on");
    }

    @Test
    void promotionTakesThePlanOfTheXsltTheBuildsIndexingPipelineRuns() {
        // The plan saved as the new version's indexing XSLT, and the copy's own XSLT (renamed, run by nothing) keeping
        // the earlier version's plan, listed after it: its plan was taken, promotion said "no new fields" and the
        // production index never gained the build's.
        final PlannedField streamId = PlannedField.of("StreamId", "id", "@StreamId");
        final PlannedField direction = PlannedField.of("Direction", "keyword", "EventDetail/TypeId");
        FeedIndexes.record(state, MAIL, FEED, plan("pega-mail-events", streamId, direction),
                Map.of("type", "Index", "uuid", "ix-mail", "name", "pega-mail-events"),
                new FeedIndexes.Decided("user", "2026-11-14T10:00:00Z", "pega-1"));
        final DocumentAccess documentAccess = mock(DocumentAccess.class);
        keepsPlan(documentAccess, "x-plan", plan("pega-mail-events", streamId, direction,
                PlannedField.of("FileName", "keyword", "EventDetail/View/File/Name")));
        keepsPlan(documentAccess, "x-copied", plan("pega-mail-events", streamId, direction));
        final PipelineDoc indexing = PipelineDoc.builder().uuid("p-ix").name("PEGA mail Indexing V1.1")
                .pipelineData(new PipelineData(null, new PipelineProperties(List.of(new PipelineProperty(
                        "xsltFilter", "xslt", new PipelinePropertyValue(new DocRef(XsltDoc.TYPE, "x-plan")))),
                        List.of()), null, null))
                .build();
        when(documentAccess.read(new DocRef(PipelineDoc.TYPE, "p-ix"), PipelineDoc.class))
                .thenReturn(Optional.of(indexing));
        decisions = new FeedIndexDecisions(groups, mock(SourceTypeRegistries.class), streamReader,
                mock(BuildRecords.class), mock(WriteGuard.class), documentAccess, mock(Consent.class),
                () -> mock(BuildPlan.class));
        final List<Map<String, Object>> docs = List.of(
                doc(PipelineDoc.TYPE, "p-ix", "PEGA mail Indexing V1.1"),
                doc(XsltDoc.TYPE, "x-plan", "PEGA mail Indexing V1.1"),
                doc(XsltDoc.TYPE, "x-copied", "PEGA mail Indexing V1.1 (copied code, unused)"));

        // The running XSLT's plan taken: it adds FileName, which promotion never gives a production Lucene index.
        assertThatThrownBy(() -> decisions.changes(BUILD, docs))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("Not promoted: production index pega-mail-events lacks FileName, which group "
                                      + "'PEGA mail''s index plan writes")
                .hasMessageContaining("Promotion never changes a production Lucene index")
                .hasMessageContaining("copy_pipeline");

        // With no pipeline running either, the last listed is taken, as before.
        final List<FeedIndexDecisions.IndexChange> unrun = decisions.changes(BUILD, docs.subList(1, 3));
        assertThat(unrun).singleElement().satisfies(change -> assertThat(change.added()).isEmpty());
    }

    @Test
    void aNewVersionsOwnIndexDocIsTheGroupsIndexFromNowOnWithThePlansFields() {
        // The new version of the group's indexing pipeline writes to a new Index doc of its own (version_of the
        // group's): promotion records it as the group's index, a new index, and never touches the old one.
        final PlannedField streamId = PlannedField.of("StreamId", "id", "@StreamId");
        final PlannedField direction = PlannedField.of("Direction", "keyword", "EventDetail/TypeId");
        FeedIndexes.record(state, MAIL, FEED, plan("pega-mail-events", streamId, direction),
                Map.of("type", "Index", "uuid", "ix-mail", "name", "pega-mail-events"),
                new FeedIndexes.Decided("user", "2026-11-14T10:00:00Z", "pega-1"));
        final DocumentAccess documentAccess = mock(DocumentAccess.class);
        keepsPlan(documentAccess, "x-plan", plan("pega-mail-events V1.1", streamId, direction,
                PlannedField.of("FileName", "keyword", "EventDetail/View/File/Name")));
        final WriteGuard guard = mock(WriteGuard.class);
        final DocRef fresh = new DocRef("Index", "ix-mail-2", "pega-mail-events V1.1");
        when(guard.folderContents(BUILD)).thenReturn(List.of(new WriteGuard.BuildDoc(fresh.getType(), fresh.getUuid(),
                fresh.getName(), List.of(), "/" + BUILD, null)));
        when(guard.buildOf(fresh)).thenReturn(Optional.of(BUILD));
        final BuildRecords records = mock(BuildRecords.class);
        final Map<String, Object> kept = new LinkedHashMap<>();
        kept.put("docs", new LinkedHashMap<>(Map.of("ix-mail-2", Map.of(LuceneIndexVersions.VERSION_OF, "ix-mail"))));
        when(records.load(BUILD)).thenReturn(kept);
        decisions = new FeedIndexDecisions(groups, mock(SourceTypeRegistries.class), streamReader, records, guard,
                documentAccess, mock(Consent.class), () -> mock(BuildPlan.class));

        final List<FeedIndexDecisions.IndexChange> changes = decisions.changes(BUILD, List.of(
                doc(XsltDoc.TYPE, "x-plan", "PEGA mail Indexing V1.1")));

        assertThat(changes).singleElement().satisfies(change -> {
            assertThat(change.indexDoc()).isEqualTo(fresh);
            assertThat(change.newIndex()).isTrue();
            assertThat(change.added()).containsExactly("StreamId", "Direction", "FileName");
        });
    }

    @Test
    void aSecondDocForAGroupsIndexIsRefusedNamingTheCopyFirstThenThePlanSavedIntoIt() {
        // Told "copy_pipeline ... save_xslt index_plan=", the agent saved the plan under the new version's name first,
        // and copy_pipeline then refused the name.
        FeedIndexes.record(state, MAIL, FEED, plan("pega-mail-events", PlannedField.of("StreamId", "id",
                "@StreamId")), Map.of("type", "Index", "uuid", "ix-mail", "name", "pega-mail-events"),
                new FeedIndexes.Decided("user", "2026-11-14T10:00:00Z", "pega-1"));
        final IndexSurveys surveys = mock(IndexSurveys.class);
        when(surveys.feedingPipelines(new DocRef("Index", "ix-mail", "pega-mail-events"), "pega-mail-events"))
                .thenReturn(List.of(
                        Map.of("uuid", "p-10", "name", "PEGA PEGA mail Indexing V1.0"),
                        Map.of("uuid", "p-11", "name", "PEGA PEGA mail Indexing V1.1")));
        decisions.setIndexSurveys(() -> surveys);

        assertThatThrownBy(() -> decisions.refuseIndexMade(BUILD, "pega-mail-events"))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("is the index of group(s) PEGA mail, made by an earlier build")
                .hasMessageContaining("first copy_pipeline build=pega-2 source_uuid=p-11 ('PEGA PEGA mail Indexing "
                                      + "V1.1') new_name='PEGA PEGA mail Indexing V1.2', then save_xslt uuid=<the "
                                      + "copy's XSLT, from copied_documents> index_plan=<the plan>");
        assertThat(decisions.groupIndexing(BUILD, "pega-mail-events")).hasValueSatisfying(made ->
                assertThat(made.nextName()).isEqualTo("PEGA PEGA mail Indexing V1.2"));
        // An index of no group, or one in the build: nothing refused.
        decisions.refuseIndexMade(BUILD, "pega-other-events");
        assertThat(decisions.groupIndexing(BUILD, "pega-other-events")).isEmpty();
    }

    @Test
    void clashesPastWhatAFormHoldsAreAskedTheFirstOneByOneAndTheRestTogether() {
        // One question a clash, uncapped: past what a form holds, the form was never shown.
        final List<PlannedField> theirs = new ArrayList<>(List.of(PlannedField.of("StreamId", "id", "@StreamId")));
        final List<PlannedField> ours = new ArrayList<>(theirs);
        for (int i = 1; i <= 30; i++) {
            theirs.add(PlannedField.of("Field" + i, "keyword", "EventDetail/F" + i));
            ours.add(PlannedField.of("Field" + i, "long", "EventDetail/F" + i));
        }
        FeedIndexes.record(state, SECURITY, FEED, plan(SECURITY_INDEX, theirs.toArray(PlannedField[]::new)), null,
                new FeedIndexes.Decided("user", "2026-11-14T10:00:00Z", "pega-1"));
        decisions = new FeedIndexDecisions(groups, mock(SourceTypeRegistries.class), streamReader,
                mock(BuildRecords.class), mock(WriteGuard.class), mock(DocumentAccess.class),
                new Consent(() -> mock(AiAuditLog.class)), () -> mock(BuildPlan.class));
        final Renaming user = new Renaming();

        final FeedIndexDecisions.ForPlan forPlan = ShownFirst.again(() -> decisions.forPlan(call(
                "{\"share_index_with\": \"" + SECURITY + "\"}"), user.context(), BUILD, List.of(MAIL_EVENTS),
                plan(SECURITY_INDEX, ours.toArray(PlannedField[]::new)), "draft_index_mapping"));

        assertThat(user.forms).singleElement().satisfies(form -> assertThat((Map<?, ?>) form.get("properties"))
                .hasSize(ElicitationSchema.MAX_FIELDS));
        // The clashes shown first, over /mcp too, the form's text short.
        assertThat(user.tables).singleElement().asString().contains("- **Field Field1:**", "- **Field Field30:**");
        assertThat(user.intros.getFirst()).startsWith("30 field(s) of this build clash with index ");
        assertThat((List<?>) forPlan.said().get("clashes_resolved")).hasSize(30);
        assertThat(forPlan.plan().fields()).extracting(PlannedField::name)
                .contains("Field1_pega_mail", "Field30_pega_mail");
    }

    @Test
    void inTheChatTheClashesAreListedAboveAShortFormOfShortLabels() {
        // Form wording short, the clashes in the chat before the form (not up to five clash lines, about 1,100
        // characters, and 90-character labels in the form).
        final List<PlannedField> theirs = new ArrayList<>(List.of(PlannedField.of("StreamId", "id", "@StreamId")));
        final List<PlannedField> ours = new ArrayList<>(theirs);
        for (int i = 1; i <= 3; i++) {
            theirs.add(PlannedField.of("Field" + i, "keyword", "EventDetail/F" + i));
            ours.add(PlannedField.of("Field" + i, "long", "EventDetail/F" + i));
        }
        FeedIndexes.record(state, SECURITY, FEED, plan(SECURITY_INDEX, theirs.toArray(PlannedField[]::new)), null,
                new FeedIndexes.Decided("user", "2026-11-14T10:00:00Z", "pega-1"));
        decisions = new FeedIndexDecisions(groups, mock(SourceTypeRegistries.class), streamReader,
                mock(BuildRecords.class), mock(WriteGuard.class), mock(DocumentAccess.class),
                new Consent(() -> mock(AiAuditLog.class)), () -> mock(BuildPlan.class));
        final Renaming user = new Renaming();
        user.showsTables = true;

        final FeedIndexDecisions.ForPlan forPlan = decisions.forPlan(call("{\"share_index_with\": \"" + SECURITY
                                                                           + "\"}"), user.context(), BUILD,
                List.of(MAIL_EVENTS), plan(SECURITY_INDEX, ours.toArray(PlannedField[]::new)),
                "draft_index_mapping");

        assertThat(user.intros).containsExactly("3 field(s) of this build clash with index " + SECURITY_INDEX
                                                + " (listed above). Choose for each.");
        assertThat(user.tables).singleElement().asString().startsWith("Fields of this build clash with index "
                                                                      + SECURITY_INDEX)
                .contains("\n- **Field Field1:** long in this build's plan, keyword in index " + SECURITY_INDEX,
                        "\n- **Field Field3:**");
        assertThat(String.valueOf(user.forms.getFirst())).contains("Rename: rename it Field1_pega_mail")
                .doesNotContain("rename this build's field");
        assertThat((List<?>) forPlan.said().get("clashes_resolved")).hasSize(3);
    }

    @Test
    void aGroupsLaterBuildTellsAConstantByItsValue() {
        // The mail group's own index, built before with a constant Org: a later build of the same group.
        for (final String backend : List.of(FieldPlan.LUCENE, FieldPlan.ELASTICSEARCH)) {
            FeedIndexes.record(state, MAIL, FEED, plan(backend, "pega-mail-events", PlannedField.of("StreamId", "id",
                    "@StreamId"), PlannedField.constant("Org", "ACME", "The organisation.")), null,
                    new FeedIndexes.Decided("user", "2026-11-14T10:00:00Z", "pega-1"));

            // Re-worded: the same value, the same field.
            final FeedIndexDecisions.ForPlan reworded = decisions.forPlan(call("{}"), context, BUILD,
                    List.of(MAIL_EVENTS), plan(backend, "pega-mail-events", PlannedField.of("StreamId", "id",
                            "@StreamId"), PlannedField.constant("Org", "ACME", "Organisation name.")),
                    "draft_index_mapping");
            assertThat(reworded.said()).as(backend).doesNotContainKeys("index_clashes", "constant_changes");

            // A new value: taken on Lucene, said; asked on Elasticsearch (no form here: said for the agent).
            final FeedIndexDecisions.ForPlan changed = decisions.forPlan(call("{}"), context, BUILD,
                    List.of(MAIL_EVENTS), plan(backend, "pega-mail-events", PlannedField.of("StreamId", "id",
                            "@StreamId"), PlannedField.constant("Org", "ACME Pty Ltd", "The organisation.")),
                    "draft_index_mapping");
            if (FieldPlan.LUCENE.equals(backend)) {
                assertThat(changed.said()).doesNotContainKey("index_clashes");
                assertThat(String.valueOf(changed.said().get("constant_changes"))).contains("'ACME' to "
                                                                                           + "'ACME Pty Ltd'");
            } else {
                assertThat(changed.said()).doesNotContainKey("constant_changes");
                assertThat(String.valueOf(changed.said().get("index_clashes"))).contains("Constant field Org",
                        "constant_keyword");
            }
        }
    }

    @Test
    void aConstantsNewValueAmongTheClashesAnsweredTogetherKeepsTheIndexsValueOnRename() {
        // A rename can't resolve a constant's new value on Elasticsearch: the others' "rename" keeps the index's.
        final List<PlannedField> theirs = new ArrayList<>(List.of(PlannedField.of("StreamId", "id", "@StreamId")));
        final List<PlannedField> ours = new ArrayList<>(theirs);
        for (int i = 1; i <= 25; i++) {
            theirs.add(PlannedField.of("Field" + i, "keyword", "EventDetail/F" + i));
            ours.add(PlannedField.of("Field" + i, "long", "EventDetail/F" + i));
        }
        theirs.add(PlannedField.constant("Org", "ACME", "The organisation."));
        ours.add(PlannedField.constant("Org", "ACME Pty Ltd", "The organisation."));
        FeedIndexes.record(state, MAIL, FEED, plan(FieldPlan.ELASTICSEARCH, "pega-mail-events",
                theirs.toArray(PlannedField[]::new)), null, new FeedIndexes.Decided("user", "2026-11-14T10:00:00Z",
                "pega-1"));
        decisions = new FeedIndexDecisions(groups, mock(SourceTypeRegistries.class), streamReader,
                mock(BuildRecords.class), mock(WriteGuard.class), mock(DocumentAccess.class),
                new Consent(() -> mock(AiAuditLog.class)), () -> mock(BuildPlan.class));
        final Renaming user = new Renaming();

        final FeedIndexDecisions.ForPlan forPlan = ShownFirst.again(() -> decisions.forPlan(call("{}"),
                user.context(), BUILD, List.of(MAIL_EVENTS), plan(FieldPlan.ELASTICSEARCH, "pega-mail-events",
                        ours.toArray(PlannedField[]::new)), "draft_index_mapping"));

        assertThat(forPlan.plan().indexName()).isEqualTo("pega-mail-events");
        assertThat(forPlan.plan().fields()).filteredOn(field -> "Org".equals(field.name()))
                .singleElement()
                .satisfies(field -> assertThat(field.constant()).isEqualTo("ACME"));
        assertThat(forPlan.plan().fields()).extracting(PlannedField::name).contains("Field25_pega_mail");
    }

    @Test
    void aClashAnsweredEarlierInTheBuildIsNotAskedAgainUntilItChanges() {
        // Drafted again on another Events stream, the same clash was put to the user a second time.
        final List<PlannedField> theirs = List.of(PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("Size", "keyword", "EventDetail/Size"));
        FeedIndexes.record(state, SECURITY, FEED, plan(SECURITY_INDEX, theirs.toArray(PlannedField[]::new)), null,
                new FeedIndexes.Decided("user", "2026-11-14T10:00:00Z", "pega-1"));
        final BuildRecords records = mock(BuildRecords.class);
        final Map<String, Object> choices = new LinkedHashMap<>();
        when(records.indexingChoices(BUILD)).thenAnswer(invocation -> new LinkedHashMap<>(choices));
        when(records.rememberIndexingChoice(eq(BUILD), anyString(), any())).thenAnswer(invocation -> {
            choices.put(invocation.getArgument(1), invocation.getArgument(2));
            return choices;
        });
        decisions = new FeedIndexDecisions(groups, mock(SourceTypeRegistries.class), streamReader, records,
                mock(WriteGuard.class), mock(DocumentAccess.class), new Consent(() -> mock(AiAuditLog.class)),
                () -> mock(BuildPlan.class));
        final Renaming user = new Renaming();
        user.showsTables = true;
        final FieldPlan clashing = plan(SECURITY_INDEX, PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("Size", "long", "EventDetail/Size"));

        final FeedIndexDecisions.ForPlan first = decisions.forPlan(sharing(), user.context(), BUILD,
                List.of(MAIL_EVENTS), clashing, "draft_index_mapping");
        final FeedIndexDecisions.ForPlan again = decisions.forPlan(sharing(), user.context(), BUILD,
                List.of(MAIL_EVENTS), clashing, "draft_index_mapping");

        // One form: the second draft takes the answer kept, and says so.
        assertThat(user.forms).hasSize(1);
        assertThat(first.said()).doesNotContainKey("clashes_kept");
        assertThat(again.plan()).isEqualTo(first.plan());
        assertThat(again.plan().fields()).extracting(PlannedField::name).contains("Size_pega_mail");
        assertThat((List<?>) again.said().get("clashes_kept")).singleElement().asString()
                .startsWith("Size: Rename: rename it Size_pega_mail")
                .contains("earlier in this build");
        assertThat((List<?>) again.said().get("clashes_resolved")).singleElement().asString()
                .isEqualTo("Size: Rename: rename it Size_pega_mail");

        // The clash changed (another type here): asked again.
        decisions.forPlan(sharing(), user.context(), BUILD, List.of(MAIL_EVENTS), plan(SECURITY_INDEX,
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("Size", "double",
                        "EventDetail/Size")), "draft_index_mapping");
        assertThat(user.forms).hasSize(2);
        // Read from another path: a different clash too.
        decisions.forPlan(sharing(), user.context(), BUILD, List.of(MAIL_EVENTS), plan(SECURITY_INDEX,
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("Size", "long",
                        "EventDetail/Length")), "draft_index_mapping");
        assertThat(user.forms).hasSize(3);
    }

    @Test
    void aClashIsTheSameOnlyWhereItsKindIndexAndBothFieldsAreTheSame() {
        final FeedIndexes.Clash.Context where = new FeedIndexes.Clash.Context(SECURITY_INDEX, FieldPlan.LUCENE,
                "pega-1");
        final PlannedField theirs = PlannedField.of("Size", "keyword", "EventDetail/Size");
        final FeedIndexes.Clash clash = new FeedIndexes.Clash(FeedIndexes.TYPE_CLASH,
                PlannedField.of("Size", "long", "EventDetail/Size"), theirs, where);

        // The build that added the field is not part of the clash.
        assertThat(FeedIndexDecisions.clashKey(clash)).isEqualTo(FeedIndexDecisions.clashKey(
                new FeedIndexes.Clash(FeedIndexes.TYPE_CLASH, PlannedField.of("Size", "long", "EventDetail/Size"),
                        theirs, new FeedIndexes.Clash.Context(SECURITY_INDEX, FieldPlan.LUCENE, "pega-0"))));
        assertThat(FeedIndexDecisions.clashKey(clash)).isNotEqualTo(FeedIndexDecisions.clashKey(
                new FeedIndexes.Clash(FeedIndexes.TYPE_CLASH, PlannedField.of("Size", "long", "EventDetail/Size"),
                        PlannedField.of("Size", "text", "EventDetail/Size"), where)));
        assertThat(FeedIndexDecisions.clashKey(clash)).isNotEqualTo(FeedIndexDecisions.clashKey(
                new FeedIndexes.Clash(FeedIndexes.TYPE_CLASH, PlannedField.of("Size", "long", "EventDetail/Size"),
                        theirs, new FeedIndexes.Clash.Context(SECURITY_INDEX + "-v2", FieldPlan.LUCENE, null))));
        assertThat(FeedIndexDecisions.clashKey(clash)).isNotEqualTo(FeedIndexDecisions.clashKey(
                new FeedIndexes.Clash(FeedIndexes.TYPE_CLASH, PlannedField.builder()
                        .name("Size")
                        .type("long")
                        .source("EventDetail/Size")
                        .description("The size in bytes.")
                        .build(), theirs, where)));
    }

    // An XSLT keeping an index plan, as save_xslt index_plan= keeps it.
    private static void keepsPlan(final DocumentAccess documentAccess, final String uuid, final FieldPlan plan) {
        when(documentAccess.read(new DocRef(XsltDoc.TYPE, uuid), XsltDoc.class)).thenReturn(Optional.of(
                XsltDoc.builder().uuid(uuid).name(uuid).description(KeptMapping.withMapping("", "index",
                        plan.toJson())).build()));
    }

    private static Map<String, Object> doc(final String type, final String uuid, final String name) {
        return Map.of("type", type, "uuid", uuid, "name", name);
    }

    // A call drafting into the security group's index, shared at the user's word.
    private static ToolCall sharing() {
        return call("{\"share_index_with\": \"" + SECURITY + "\"}");
    }

    private static ToolCall call(final String arguments) {
        return new ToolCall("1", "draft_index_mapping", arguments);
    }

    private static FieldPlan plan(final String index, final PlannedField... fields) {
        return plan(FieldPlan.LUCENE, index, fields);
    }

    private static FieldPlan plan(final String backend, final String index, final PlannedField... fields) {
        return new FieldPlan(backend, index, "EventTime", List.of(fields), List.of(), null, List.of(),
                List.of(), true, "stroom-flat", List.of(), null, Map.of(), null);
    }

    private static Map<String, Object> row(final String name, final String group, final String pipeline) {
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", name);
        row.put("match", "value");
        row.put("value", name);
        row.put("status", "translated");
        row.put("group", group);
        row.put("pipeline", Map.of("name", FEED + " " + group, "uuid", pipeline));
        return row;
    }

    // --------------------------------------------------------------------------------


    // A user of a client that shows forms, who gives this build's fields other names: the first choice of each
    // question. Stroom shows no form too large to show: a tool asking one fails the test.
    private static final class Renaming implements UserQuestions {

        private final List<String> intros = new ArrayList<>();
        private final List<Map<String, Object>> forms = new ArrayList<>();
        // The tables Stroom AI's chat showed above the forms, where it shows them.
        private final List<String> tables = new ArrayList<>();
        private boolean showsTables;

        private ToolCallContext context() {
            return ToolCallContext.builder(BuildToolCalls.context().session()).userQuestions(this).build();
        }

        @Override
        public boolean canAsk() {
            return true;
        }

        @Override
        public boolean canShow() {
            return showsTables;
        }

        @Override
        public boolean show(final String toolName, final String callId, final String key, final String markdown) {
            tables.add(markdown);
            return showsTables;
        }

        @Override
        public void showingFirst(final NeedsShowing showing) {
            tables.add(String.valueOf(showing.result().get("table")));
        }

        @Override
        public ElicitResult ask(final String toolName,
                                final String callId,
                                final String intro,
                                final Map<String, Object> form) {
            assertThat(ElicitationSchema.check(intro, form)).as("a form too large to show: %s", intro).isNull();
            intros.add(intro);
            forms.add(form);
            final Map<String, Object> content = new LinkedHashMap<>();
            ((Map<?, ?>) form.get("properties")).forEach((key, field) -> content.put(String.valueOf(key),
                    ((List<?>) ((Map<?, ?>) field).get("enum")).getFirst()));
            return new ElicitResult(ElicitResult.Action.ACCEPT, content);
        }
    }
}
