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

package stroom.ai.impl;

import stroom.ai.api.AiService;
import stroom.ai.api.ElasticIndexPresence;
import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.impl.UserActionRecord.Status;
import stroom.ai.impl.extraction.ExtractionActions;
import stroom.ai.impl.extraction.ExtractionField;
import stroom.ai.impl.extraction.ExtractionPlan;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.timeline.TimelineDashboardPlan;
import stroom.ai.impl.tools.timeline.TimelineDashboards;
import stroom.ai.impl.vis.VisualisationActions;
import stroom.ai.shared.AiChangeExtraction;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiCreateExtraction;
import stroom.ai.shared.AiCreateVisualisation;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AiUserActionResult;
import stroom.ai.shared.AiWriteExtractionRequest;
import stroom.ai.shared.AiWriteExtractionResult;
import stroom.dashboard.shared.DashboardConfig;
import stroom.docref.DocRef;
import stroom.explorer.shared.ExplorerNode;
import stroom.explorer.shared.PermissionInheritance;
import stroom.processor.api.ProcessorFilterService;
import stroom.processor.shared.ProcessorFilter;
import stroom.security.api.exception.AuthenticationException;
import stroom.util.json.JsonUtil;
import stroom.util.shared.diff.LineDiff;
import stroom.util.shared.diff.LineDiffResult;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class TestUserActionService {

    private static final int CHAT = 7;
    private static final int MESSAGE = 50;
    private static final String PIPELINE_UUID = "3f2a9c1e-5b7d-4e8a-9c21-7d4e5f6a8b90";
    private static final DocRef PIPELINE = new DocRef("Pipeline", PIPELINE_UUID, "Acme-Events");
    private static final DocRef DASHBOARD = new DocRef("Dashboard", "1c2d3e4f-5a6b-4c7d-8e9f-0a1b2c3d4e5f", "Logons");
    private static final DocRef XSLT = new DocRef("XSLT", "6b1d3c2e-8f4a-4b9c-a1d2-3e4f5a6b7c8d", "Event translation");
    private static final DocRef FOLDER = new DocRef("Folder", "2a3b4c5d-6e7f-4a8b-9c0d-1e2f3a4b5c6d", "Acme");
    private static final DocRef AGENTS = new DocRef("Documentation", "7d8e9f0a-1b2c-4d3e-8f4a-5b6c7d8e9f0a",
            "AGENTS");
    private static final DocRef CLUSTER = new DocRef("ElasticCluster", "9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d",
            "Production");
    private static final String INSTRUCTIONS = "# Standing instructions\n\n- Times are UTC.\n";

    private final AiService aiService = Mockito.mock(AiService.class);
    private final AiDao aiDao = Mockito.mock(AiDao.class);
    private final UserActionLookup lookup = Mockito.mock(UserActionLookup.class);
    private final ProcessorFilterService processorFilterService = Mockito.mock(ProcessorFilterService.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final DashboardBuilder dashboardBuilder = Mockito.mock(DashboardBuilder.class);
    private final VisualisationActions visualisationActions = Mockito.mock(VisualisationActions.class);
    private final ExtractionActions extractionActions = Mockito.mock(ExtractionActions.class);
    private final TimelineDashboards timelineDashboards = Mockito.mock(TimelineDashboards.class);
    private final UserActions userActions = new UserActions(lookup);
    private final UserActionService service = new UserActionService(aiService, aiDao, userActions,
            lookup, processorFilterService, auditLog, dashboardBuilder, visualisationActions, extractionActions,
            timelineDashboards);
    private final ElasticIndexPresence indexPresence = Mockito.mock(ElasticIndexPresence.class);

    @BeforeEach
    void setUp() {
        userActions.setIndexPresence(indexPresence);
        Mockito.when(lookup.filter(31)).thenReturn(Optional.of(filter(false)));
        Mockito.when(lookup.find(PIPELINE)).thenReturn(Optional.of(PIPELINE));
        Mockito.when(aiDao.compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(), Mockito.anyString()))
                .thenReturn(true);
    }

    @Test
    void enablingAFilterChangesItAsTheUserAndUsesTheButtonUp() {
        final String stored = storeResult(enable(Status.PENDING, Long.MAX_VALUE));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "enable-31");

        assertThat(result.isDone()).isTrue();
        Mockito.verify(processorFilterService).setEnabled(31, true);
        final ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        Mockito.verify(aiDao).compareAndSetMessageText(Mockito.eq(MESSAGE), Mockito.eq(stored), written.capture());
        assertThat(JsonUtil.readValue(written.getValue(), ToolResultRecord.class).userActions())
                .singleElement()
                .extracting(UserActionRecord::status)
                .isEqualTo(Status.DONE);
        Mockito.verify(auditLog).userAction(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq("enable_processor_filter"),
                Mockito.anyString(), Mockito.anyString(), Mockito.eq(true));
        // The model is told on its next turn.
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.contains("enabled processor filter 31 on pipeline 'Acme-Events'"));
    }

    @Test
    void onlyTheChatsOwnerCanUseItsButtons() {
        storeResult(enable(Status.PENDING, Long.MAX_VALUE));
        Mockito.doThrow(new AuthenticationException("Not your chat")).when(aiService).verifyOwnership(CHAT);

        assertThatThrownBy(() -> service.doUserAction(CHAT, MESSAGE, "enable-31"))
                .isInstanceOf(AuthenticationException.class);
        Mockito.verifyNoInteractions(processorFilterService);
    }

    @Test
    void aButtonIsOnlyUsedOnce() {
        storeResult(enable(Status.DONE, Long.MAX_VALUE));

        assertThat(service.doUserAction(CHAT, MESSAGE, "enable-31").getMessage()).contains("already been done");
        Mockito.verifyNoInteractions(processorFilterService);
    }

    @Test
    void aClickThatLosesARaceDoesNothing() {
        storeResult(enable(Status.PENDING, Long.MAX_VALUE));
        Mockito.when(aiDao.compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(), Mockito.anyString()))
                .thenReturn(false);

        assertThat(service.doUserAction(CHAT, MESSAGE, "enable-31").isDone()).isFalse();
        Mockito.verifyNoInteractions(processorFilterService);
    }

    @Test
    void anExpiredButtonDoesNothing() {
        storeResult(enable(Status.PENDING, 1L));

        assertThat(service.doUserAction(CHAT, MESSAGE, "enable-31").getMessage()).contains("expired");
        Mockito.verifyNoInteractions(processorFilterService);
    }

    @Test
    void aFilterEnabledByHandInStroomIsMarkedDoneWithoutBeingTouched() {
        final String stored = storeResult(enable(Status.PENDING, Long.MAX_VALUE));
        Mockito.when(lookup.filter(31)).thenReturn(Optional.of(filter(true)));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "enable-31");

        assertThat(result.isDone()).isTrue();
        assertThat(result.getMessage()).isEqualTo("Already enabled in Stroom.");
        assertThat(written(stored)).singleElement().satisfies(action -> {
            assertThat(action.status()).isEqualTo(Status.DONE);
            assertThat(action.outcome()).isEqualTo("Already enabled in Stroom.");
        });
        Mockito.verifyNoInteractions(processorFilterService);
        Mockito.verify(auditLog).userAction(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq("enable_processor_filter"),
                Mockito.anyString(), Mockito.eq("Already enabled in Stroom."), Mockito.eq(true));
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.contains("Processor filter 31 on pipeline 'Acme-Events' was already enabled in Stroom"));
    }

    @Test
    void aFilterDisabledByHandInStroomIsMarkedDone() {
        storeResult(enable(Status.PENDING, Long.MAX_VALUE).copy()
                .id("disable-31")
                .action(UserActions.DISABLE_PROCESSOR_FILTER)
                .label("Disable processor filter 31 on pipeline 'Acme-Events'")
                .build());

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "disable-31");

        assertThat(result.isDone()).isTrue();
        assertThat(result.getMessage()).isEqualTo("Already disabled in Stroom.");
        Mockito.verifyNoInteractions(processorFilterService);
    }

    @Test
    void aStepAfterAFilterEnabledByHandCanBeTakenOnceItIsMarkedDone() {
        final UserActionRecord enable = enable(Status.PENDING, Long.MAX_VALUE);
        final UserActionRecord open = UserActionRecord.builder()
                .id("open")
                .action(UserActions.OPEN_DOCUMENT)
                .label("Open Pipeline 'Acme-Events'")
                .doc(PIPELINE)
                .after(List.of(enable.label()))
                .expiresMs(Long.MAX_VALUE)
                .build();
        final String stored = storeResults(List.of(enable, open));
        Mockito.when(lookup.filter(31)).thenReturn(Optional.of(filter(true)));

        service.doUserAction(CHAT, MESSAGE, "enable-31");

        final List<UserActionRecord> written = written(stored);
        assertThat(UserActions.stepsNotDone(written.get(1), written)).isEmpty();
    }

    @Test
    void aFilterThatIsGoneOrOnAnotherPipelineStillFails() {
        final String stored = storeResult(enable(Status.PENDING, Long.MAX_VALUE));
        Mockito.when(lookup.filter(31)).thenReturn(Optional.empty());

        final AiUserActionResult gone = service.doUserAction(CHAT, MESSAGE, "enable-31");

        assertThat(gone.isDone()).isFalse();
        assertThat(gone.getMessage()).contains("no longer exists");
        assertThat(written(stored)).singleElement().extracting(UserActionRecord::status).isEqualTo(Status.FAILED);

        Mockito.when(lookup.filter(31)).thenReturn(Optional.of(filter(true).copy()
                .pipelineUuid("0d6a5f4e-3c2b-4a19-8e7d-6c5b4a3f2e1d")
                .build()));
        final AiUserActionResult moved = service.doUserAction(CHAT, MESSAGE, "enable-31");

        assertThat(moved.isDone()).isFalse();
        assertThat(moved.getMessage()).contains("no longer on the pipeline named");
        Mockito.verifyNoInteractions(processorFilterService);
    }

    @Test
    void aFailureIsRecorded() {
        storeResult(enable(Status.PENDING, Long.MAX_VALUE));
        Mockito.doThrow(new RuntimeException("You do not have permission to update this processor filter"))
                .when(processorFilterService).setEnabled(31, true);

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "enable-31");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).contains("do not have permission");
        Mockito.verify(auditLog).userAction(Mockito.eq(ToolSession.chat(CHAT)), Mockito.anyString(),
                Mockito.anyString(),
                Mockito.contains("permission"), Mockito.eq(false));
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void openingADocumentGivesItToTheBrowser() {
        storeResult(UserActionRecord.builder()
                .id("open")
                .action(UserActions.OPEN_DOCUMENT)
                .label("Open Pipeline 'Acme-Events'")
                .doc(PIPELINE)
                .expiresMs(Long.MAX_VALUE)
                .build());

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "open");

        assertThat(result.isDone()).isTrue();
        assertThat(result.getOpenDocument()).isEqualTo(PIPELINE);
    }

    @Test
    void aDropsDoneIsOnlyDoneOnceTheClusterNoLongerHasTheName() {
        final String stored = storeResult(drop("DELETE _data_stream/ecs-acme-v1", CLUSTER));
        Mockito.when(indexPresence.check(CLUSTER, "ecs-acme-v1")).thenReturn(Presence.absent());

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "drop");

        // Stroom never runs it: it only looks the name up, as the user.
        assertThat(result.isDone()).isTrue();
        assertThat(result.isPending()).isFalse();
        assertThat(result.getMessage()).isEqualTo("Done: 'ecs-acme-v1' no longer exists on cluster 'Production'.");
        assertThat(written(stored)).singleElement().satisfies(action -> {
            assertThat(action.status()).isEqualTo(Status.DONE);
            assertThat(action.outcome()).isEqualTo(result.getMessage());
        });
        Mockito.verify(auditLog).userAction(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq("elasticsearch_request"),
                Mockito.anyString(), Mockito.anyString(), Mockito.eq(true));
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.contains("'DELETE _data_stream/ecs-acme-v1' has been run"));
    }

    @Test
    void aDropStillOnTheClusterStaysPendingSayingSo() {
        final String stored = storeResult(drop("DELETE ecs-acme-v1", CLUSTER));
        Mockito.when(indexPresence.check(CLUSTER, "ecs-acme-v1")).thenReturn(new Presence(State.PRESENT, List.of(),
                List.of("ecs-acme-v1"), List.of(), 12L, null));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "drop");

        assertThat(result.isDone()).isFalse();
        assertThat(result.isPending()).isTrue();
        assertThat(result.getMessage())
                .isEqualTo("'ecs-acme-v1' still exists on cluster 'Production': run the request, then click Done "
                           + "again.");
        // Kept with the button, so the card says it however often it is drawn, and the button can be used again.
        assertThat(written(stored)).singleElement().satisfies(action -> {
            assertThat(action.status()).isEqualTo(Status.PENDING);
            assertThat(action.outcome()).isEqualTo(result.getMessage());
        });
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void aDropThatCannotBeCheckedStaysPendingSayingWhy() {
        storeResult(drop("DELETE ecs-acme-v1", CLUSTER));
        Mockito.when(indexPresence.check(CLUSTER, "ecs-acme-v1"))
                .thenReturn(Presence.unknown("Connection refused"));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "drop");

        assertThat(result.isDone()).isFalse();
        assertThat(result.isPending()).isTrue();
        assertThat(result.getMessage()).isEqualTo("Couldn't check that 'ecs-acme-v1' no longer exists on cluster "
                                                  + "'Production': Connection refused. Click Done again once it can "
                                                  + "be checked.");
    }

    @Test
    void aDropCannotBeCheckedWithoutAnElasticsearchModule() {
        final UserActionService noElastic = new UserActionService(aiService, aiDao, new UserActions(lookup),
                lookup, processorFilterService, auditLog, dashboardBuilder, visualisationActions, extractionActions,
                timelineDashboards);
        storeResult(drop("DELETE ecs-acme-v1", CLUSTER));

        final AiUserActionResult result = noElastic.doUserAction(CHAT, MESSAGE, "drop");

        assertThat(result.isPending()).isTrue();
        assertThat(result.getMessage()).contains("this Stroom has no Elasticsearch module");
    }

    @Test
    void aTemplatesRequestOrADropOfNoKnownClusterIsDoneWithoutACheck() {
        storeResult(drop("PUT _index_template/ecs-acme-v1\n{}", null));
        assertThat(service.doUserAction(CHAT, MESSAGE, "drop").getMessage()).isEqualTo("Done.");

        storeResult(drop("DELETE ecs-acme-v1", null));
        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "drop");
        assertThat(result.isDone()).isTrue();
        assertThat(result.getMessage()).contains("not checked");
        Mockito.verifyNoInteractions(indexPresence);
    }

    @Test
    void aCardFirstDrawnHasItsStepsDoneInStroomMarkedDoneAndTheModelTold() {
        final UserActionRecord drop = drop("DELETE _data_stream/ecs-acme-v1", CLUSTER);
        final UserActionRecord enable = enable(Status.PENDING, Long.MAX_VALUE).copy()
                .after(List.of(drop.label()))
                .build();
        final String stored = storeResults(List.of(drop, enable));
        Mockito.when(indexPresence.check(CLUSTER, "ecs-acme-v1")).thenReturn(Presence.absent());
        Mockito.when(lookup.filter(31)).thenReturn(Optional.of(filter(true)));

        final AiChatMessage refreshed = service.refreshUserActions(CHAT, MESSAGE);

        final List<UserActionRecord> written = written(stored);
        assertThat(written).extracting(UserActionRecord::status, UserActionRecord::outcome).containsExactly(
                tuple(Status.DONE, "Not needed: 'ecs-acme-v1' doesn't exist on cluster 'Production'."),
                tuple(Status.DONE, "Already enabled in Stroom."));
        assertThat(JsonUtil.readValue(refreshed.getMessage(), ToolResultRecord.class).userActions())
                .isEqualTo(written);
        assertThat(refreshed.getId()).isEqualTo(MESSAGE);
        // Nothing is changed in Stroom; the model is told once.
        Mockito.verifyNoInteractions(processorFilterService);
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.contains("Already done in Stroom, so no longer steps for me: Elasticsearch request, for "
                                 + "the cluster admin to copy (Not needed: 'ecs-acme-v1' doesn't exist on cluster "
                                 + "'Production'.); Enable processor filter 31 on pipeline 'Acme-Events' (Already "
                                 + "enabled in Stroom.)"));
    }

    @Test
    void aCardFirstDrawnWithNothingDoneInStroomIsLeftAsItIs() {
        final UserActionRecord drop = drop("DELETE ecs-acme-v1", CLUSTER);
        final String stored = storeResults(List.of(drop, enable(Status.PENDING, Long.MAX_VALUE),
                drop("DELETE ecs-acme-v2", null).copy().id("unknown-cluster").build()));
        Mockito.when(indexPresence.check(CLUSTER, "ecs-acme-v1")).thenReturn(Presence.unknown("Connection refused"));

        final AiChatMessage refreshed = service.refreshUserActions(CHAT, MESSAGE);

        assertThat(refreshed.getMessage()).isEqualTo(stored);
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(),
                Mockito.anyString());
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString());
        // A drop still on its cluster is left too.
        Mockito.when(indexPresence.check(CLUSTER, "ecs-acme-v1")).thenReturn(new Presence(State.PRESENT, List.of(),
                List.of("ecs-acme-v1"), List.of(), 1L, null));
        assertThat(service.refreshUserActions(CHAT, MESSAGE).getMessage()).isEqualTo(stored);
    }

    @Test
    void aCardFirstDrawnOnlyHasItsPendingUnexpiredStepsLookedAt() {
        final String stored = storeResults(List.of(
                drop("DELETE ecs-acme-v1", CLUSTER).withStatus(Status.FAILED, "Failed."),
                enable(Status.PENDING, 1L)));
        Mockito.when(lookup.filter(31)).thenReturn(Optional.of(filter(true)));

        assertThat(service.refreshUserActions(CHAT, MESSAGE).getMessage()).isEqualTo(stored);
        Mockito.verifyNoInteractions(indexPresence);
    }

    @Test
    void aCardChangedAsItIsBroughtUpToDateIsReadAgain() {
        final String stored = storeResult(enable(Status.PENDING, Long.MAX_VALUE));
        Mockito.when(lookup.filter(31)).thenReturn(Optional.of(filter(true)));
        Mockito.when(aiDao.compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(), Mockito.anyString()))
                .thenReturn(false, true);

        final AiChatMessage refreshed = service.refreshUserActions(CHAT, MESSAGE);

        Mockito.verify(aiDao, Mockito.times(2)).compareAndSetMessageText(Mockito.eq(MESSAGE), Mockito.eq(stored),
                Mockito.anyString());
        assertThat(JsonUtil.readValue(refreshed.getMessage(), ToolResultRecord.class).userActions())
                .extracting(UserActionRecord::status)
                .containsExactly(Status.DONE);
    }

    @Test
    void onlyTheChatsOwnerCanBringItsCardUpToDate() {
        storeResult(enable(Status.PENDING, Long.MAX_VALUE));
        Mockito.doThrow(new AuthenticationException("Not your chat")).when(aiService).verifyOwnership(CHAT);

        assertThatThrownBy(() -> service.refreshUserActions(CHAT, MESSAGE))
                .isInstanceOf(AuthenticationException.class);
        Mockito.verifyNoInteractions(aiDao);
    }

    @Test
    void aCardNotInTheChatIsNotBroughtUpToDate() {
        storeResult(enable(Status.PENDING, Long.MAX_VALUE));

        assertThat(service.refreshUserActions(CHAT, MESSAGE + 1)).isNull();
    }

    @Test
    void dismissingACardOnlyHidesItsPendingStepsAndNeverTellsTheModelTheUserTookTheTaskOver() {
        final UserActionRecord drop = drop("DELETE ecs-acme-v1", CLUSTER);
        final UserActionRecord open = UserActionRecord.builder()
                .id("open")
                .action(UserActions.OPEN_DOCUMENT)
                .label("Open Pipeline 'Acme-Events'")
                .doc(PIPELINE)
                .expiresMs(Long.MAX_VALUE)
                .build()
                .withStatus(Status.DONE, "Opened.");
        final UserActionRecord enable = enable(Status.PENDING, Long.MAX_VALUE).copy()
                .after(List.of(drop.label()))
                .build();
        final String stored = storeResults(List.of(drop, open, enable));

        final AiChatMessage dismissed = service.dismissUserActions(CHAT, MESSAGE);

        final List<UserActionRecord> written = written(stored);
        assertThat(written).extracting(UserActionRecord::id, UserActionRecord::status, UserActionRecord::outcome)
                .containsExactly(
                        tuple("drop", Status.DISMISSED, "Left to you."),
                        tuple("open", Status.DONE, "Opened."),
                        tuple("enable-31", Status.DISMISSED, "Left to you."));
        assertThat(JsonUtil.readValue(dismissed.getMessage(), ToolResultRecord.class).userActions())
                .isEqualTo(written);
        // Nothing is done in Stroom.
        Mockito.verifyNoInteractions(processorFilterService, indexPresence);
        Mockito.verify(auditLog).userAction(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq("Dismiss steps card"),
                Mockito.contains("Enable processor filter 31 on pipeline 'Acme-Events'"), Mockito.eq("Left to you."),
                Mockito.eq(true));
        // Only that the steps weren't taken from the card: never "I'll do the rest myself", on which an agent stops
        // the task.
        Mockito.verify(aiService).storeMessage(CHAT, AiMessageType.STEER_MESSAGE, "I hid the steps card without "
                + "using its buttons (Elasticsearch request, for the cluster admin to copy; Enable processor filter 31 "
                + "on pipeline 'Acme-Events'). This doesn't change the task.");
    }

    @Test
    void dismissingACardOfLinksOnlySaysNothingToTheModel() {
        final UserActionRecord open = UserActionRecord.builder()
                .id("open")
                .action(UserActions.OPEN_DOCUMENT)
                .label("Open Documentation 'Acme-Events'")
                .doc(PIPELINE)
                .expiresMs(Long.MAX_VALUE)
                .build();
        final String stored = storeResults(List.of(open));

        service.dismissUserActions(CHAT, MESSAGE);

        assertThat(written(stored)).extracting(UserActionRecord::status).containsExactly(Status.DISMISSED);
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void aDismissedStepsButtonDoesNothing() {
        storeResult(enable(Status.PENDING, Long.MAX_VALUE).withStatus(Status.DISMISSED, "Left to you."));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "enable-31");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).contains("You dismissed this step");
        Mockito.verifyNoInteractions(processorFilterService);
    }

    @Test
    void dismissingACardWithNothingPendingChangesNothing() {
        final String stored = storeResult(enable(Status.DONE, Long.MAX_VALUE));

        assertThat(service.dismissUserActions(CHAT, MESSAGE).getMessage()).isEqualTo(stored);
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(),
                Mockito.anyString());
        Mockito.verifyNoInteractions(auditLog);
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void onlyTheChatsOwnerCanDismissItsCard() {
        storeResult(enable(Status.PENDING, Long.MAX_VALUE));
        Mockito.doThrow(new AuthenticationException("Not your chat")).when(aiService).verifyOwnership(CHAT);

        assertThatThrownBy(() -> service.dismissUserActions(CHAT, MESSAGE))
                .isInstanceOf(AuthenticationException.class);
        Mockito.verifyNoInteractions(aiDao);
    }

    @Test
    void aCardNotInTheChatIsNotDismissed() {
        storeResult(enable(Status.PENDING, Long.MAX_VALUE));

        assertThat(service.dismissUserActions(CHAT, MESSAGE + 1)).isNull();
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void aButtonIsRefusedWhileAStepOfItsCardThatComesFirstIsNotDone() {
        final UserActionRecord drop = drop("DELETE ecs-acme-v1", CLUSTER);
        final UserActionRecord enable = enable(Status.PENDING, Long.MAX_VALUE).copy()
                .after(List.of(drop.label(), "the build's streams have been processed"))
                .build();
        storeResults(List.of(drop, enable));

        final AiUserActionResult refused = service.doUserAction(CHAT, MESSAGE, "enable-31");

        assertThat(refused.isDone()).isFalse();
        assertThat(refused.isPending()).isTrue();
        assertThat(refused.getMessage()).isEqualTo("Do first: " + drop.label() + ".");
        Mockito.verifyNoInteractions(processorFilterService);

        // Once the drop is done, the condition in words doesn't hold it back.
        storeResults(List.of(drop.withStatus(Status.DONE, "Done."), enable));
        assertThat(service.doUserAction(CHAT, MESSAGE, "enable-31").isDone()).isTrue();
        Mockito.verify(processorFilterService).setEnabled(31, true);
    }

    @Test
    void createQueryLetsTheBrowserOpenTheNewQueryDialogWithoutCreatingAnything() {
        final String query = "from \"Windows events\" select User";
        Mockito.when(lookup.usableDataSource(query)).thenReturn(Optional.of(new DocRef("View", "v", "V")));
        storeResult(createQuery(query));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "q1");

        assertThat(result.isDone()).isTrue();
        assertThat(result.getCreateQueryName()).isEqualTo("Windows users");
        assertThat(result.getCreateQueryText()).isEqualTo(query);
        // The button can be used again (e.g. after the dialog was cancelled), so the result isn't changed.
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(),
                Mockito.anyString());
        Mockito.verify(auditLog).userAction(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(UserActions.CREATE_QUERY),
                Mockito.anyString(), Mockito.eq("Opened the New Query dialog"), Mockito.eq(true));
    }

    @Test
    void createDictionaryLetsTheBrowserOpenTheNewDictionaryDialogWithTheWordsWithoutCreatingAnything() {
        storeResult(UserActionRecord.builder()
                .id("d1")
                .action(UserActions.CREATE_DICTIONARY)
                .label("Create dictionary 'Top hosts' with 2 words")
                .name("Top hosts")
                .request("fw1\nfw2\n")
                .expiresMs(Long.MAX_VALUE)
                .build());

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "d1");

        assertThat(result.isDone()).isTrue();
        assertThat(result.getCreateDictionaryName()).isEqualTo("Top hosts");
        assertThat(result.getCreateDictionaryWords()).isEqualTo("fw1\nfw2\n");
        // The button can be used again (e.g. after the dialog was cancelled), so the result isn't changed.
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(),
                Mockito.anyString());
        Mockito.verify(auditLog).userAction(Mockito.eq(ToolSession.chat(CHAT)),
                Mockito.eq(UserActions.CREATE_DICTIONARY), Mockito.anyString(),
                Mockito.eq("Opened the New Dictionary dialog"), Mockito.eq(true));
    }

    @Test
    void aDictionaryChangeIsAppliedAndUndoneAsACodeChangeIsWithEditOnTheDictionary() {
        final DocRef dictionary = new DocRef("Dictionary", "7c1d3c2e-8f4a-4b9c-a1d2-3e4f5a6b7c8d", "Top hosts");
        Mockito.when(lookup.find(dictionary)).thenReturn(Optional.of(dictionary));
        Mockito.when(lookup.canEdit(dictionary)).thenReturn(true);
        storeResult(dictionaryChange(dictionary, Status.PENDING));

        final AiUserActionResult applied = service.doUserAction(CHAT, MESSAGE, "dict-1");

        assertThat(applied.isDone()).isTrue();
        assertThat(applied.getMessage()).isEqualTo("Applied, not saved");
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(dictionary),
                Mockito.eq(UserActionService.APPLY_DICTIONARY_COMMAND),
                Mockito.eq("the words of Dictionary 'Top hosts'"),
                Mockito.eq("Applied a proposed change, not saved: +1 −1 words"), Mockito.eq(true));
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.eq("(With a button in the chat) I applied the proposed change to the words of Dictionary "
                           + "'Top hosts' (+1 −1 words). It is not saved."));

        // Without Edit, it isn't applied.
        Mockito.when(lookup.canEdit(dictionary)).thenReturn(false);
        storeResult(dictionaryChange(dictionary, Status.PENDING));
        assertThat(service.doUserAction(CHAT, MESSAGE, "dict-1").isDone()).isFalse();

        // Once applied, it can be undone.
        Mockito.when(lookup.canEdit(dictionary)).thenReturn(true);
        storeResult(dictionaryChange(dictionary, Status.DONE));
        assertThat(service.undoUserAction(CHAT, MESSAGE, "dict-1").isDone()).isTrue();
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(dictionary),
                Mockito.eq(UserActionService.UNDO_DICTIONARY_COMMAND), Mockito.anyString(), Mockito.anyString(),
                Mockito.eq(true));
    }

    private static UserActionRecord dictionaryChange(final DocRef dictionary, final Status status) {
        return UserActionRecord.builder()
                .id("dict-1")
                .action(UserActions.APPLY_DICTIONARY_CHANGE)
                .label("Replace the words of Dictionary 'Top hosts'")
                .doc(dictionary)
                .request("fw1\nweb2\n")
                .expiresMs(Long.MAX_VALUE)
                .status(status)
                .codeChange(new UserActionRecord.CodeChange(null, null, "fw1\nweb1\n", "0".repeat(64), "h", 1, 1))
                .build();
    }

    @Test
    void createQueryIsRefusedOnceTheUserCanNoLongerRunTheQuery() {
        final String query = "from \"Windows events\" select User";
        Mockito.when(lookup.usableDataSource(query)).thenReturn(Optional.empty());
        storeResult(createQuery(query));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "q1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getCreateQueryText()).isNull();
        Mockito.verify(auditLog).userAction(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(UserActions.CREATE_QUERY),
                Mockito.anyString(), Mockito.contains("can't use"), Mockito.eq(false));
    }

    @Test
    void createDashboardGivesTheBrowserTheSettingsBuiltFromTheQueryNow() {
        final String query = "from \"Windows events\" select User";
        Mockito.when(lookup.usableDataSource(query)).thenReturn(Optional.of(new DocRef("View", "v", "V")));
        final DashboardConfig config = DashboardConfig.builder().build();
        Mockito.when(dashboardBuilder.build("Windows users", query, DashboardBuilder.CLASSIC, true))
                .thenReturn(new DashboardBuilder.Built(config, new DocRef("View", "v", "V"),
                        DashboardBuilder.CLASSIC, List.of("User"), false, true, List.of()));
        storeResult(createDashboard(query));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "d1");

        assertThat(result.isDone()).isTrue();
        assertThat(result.getCreateDashboardName()).isEqualTo("Windows users");
        assertThat(result.getCreateDashboardConfig()).isSameAs(config);
        // The button can be used again (e.g. after the dialog was cancelled), so the result isn't changed.
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(),
                Mockito.anyString());
        Mockito.verify(auditLog).userAction(Mockito.eq(ToolSession.chat(CHAT)),
                Mockito.eq(UserActions.CREATE_DASHBOARD),
                Mockito.anyString(), Mockito.eq("Opened the New Dashboard dialog"), Mockito.eq(true));
    }

    @Test
    void createDashboardIsRefusedOnceTheUserCanNoLongerRunTheQuery() {
        final String query = "from \"Windows events\" select User";
        Mockito.when(lookup.usableDataSource(query)).thenReturn(Optional.empty());
        storeResult(createDashboard(query));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "d1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getCreateDashboardConfig()).isNull();
        Mockito.verifyNoInteractions(dashboardBuilder);
        Mockito.verify(auditLog).userAction(Mockito.eq(ToolSession.chat(CHAT)),
                Mockito.eq(UserActions.CREATE_DASHBOARD),
                Mockito.anyString(), Mockito.contains("can't use"), Mockito.eq(false));
    }

    @Test
    void createDashboardIsRefusedIfItCanNoLongerBeBuilt() {
        final String query = "from \"Windows events\" select User";
        Mockito.when(lookup.usableDataSource(query)).thenReturn(Optional.of(new DocRef("View", "v", "V")));
        Mockito.when(dashboardBuilder.build(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean()))
                .thenThrow(new IllegalArgumentException("The query can't be read: bad field"));
        storeResult(createDashboard(query));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "d1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).isEqualTo("The dashboard can no longer be built from the query: The query "
                                                  + "can't be read: bad field");
    }

    @Test
    void aTimelineDashboardIsWrittenThenTheNewDashboardDialogOpensInItsFolder() {
        final DocRef folder = new DocRef("Folder", "f", "Case 12");
        final TimelineDashboardPlan plan = timelinePlan();
        final DashboardConfig config = DashboardConfig.builder().build();
        final ExplorerNode node = ExplorerNode.builder().docRef(folder).build();
        Mockito.when(timelineDashboards.write(CHAT, folder, "Timeline jsmith (spans)", plan)).thenReturn(
                // Numbered: another build's documents took the name after the button was offered.
                new TimelineDashboards.Written(new DocRef("DataConnection", "dc", "Timeline jsmith (spans 2)"),
                        new DocRef("Visualisation", "vis", "Timeline jsmith (spans 2)"), null, config, node, null,
                        null));
        storeResult(timelineDashboard(folder, plan));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "t1");

        assertThat(result.isDone()).isTrue();
        assertThat(result.getCreateDashboardName()).isEqualTo("Timeline jsmith (spans 2)");
        assertThat(result.getCreateDashboardConfig()).isSameAs(config);
        assertThat(result.getCreateDashboardFolder()).isSameAs(node);
        // The button can be used again (e.g. after the dialog was cancelled): it writes the same documents again.
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(),
                Mockito.anyString());
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)),
                Mockito.eq(new DocRef("DataConnection", "dc", "Timeline jsmith (spans 2)")),
                Mockito.eq(UserActionService.WRITE_TIMELINE_COMMAND), Mockito.anyString(),
                Mockito.startsWith("Created Data Connection 'Timeline jsmith (spans 2)'"), Mockito.eq(true));
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.contains("I wrote the timeline to Folder 'Case 12'"));
    }

    @Test
    void aTimelineDashboardThatCantBeWrittenSaysWhy() {
        final DocRef folder = new DocRef("Folder", "f", "Case 12");
        final TimelineDashboardPlan plan = timelinePlan();
        Mockito.when(timelineDashboards.write(CHAT, folder, "Timeline jsmith (spans)", plan)).thenThrow(
                new IllegalStateException("The timeline has been built again since this button was offered"));
        storeResult(timelineDashboard(folder, plan));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "t1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).isEqualTo("The timeline has been built again since this button was offered");
        assertThat(result.getCreateDashboardConfig()).isNull();
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(folder),
                Mockito.eq(UserActionService.WRITE_TIMELINE_COMMAND), Mockito.anyString(),
                Mockito.contains("built again"), Mockito.eq(false));
    }

    private static TimelineDashboardPlan timelinePlan() {
        return new TimelineDashboardPlan("jsmith", "spans", "/outputs/timelines/jsmith/spans.csv", "abc", 2, 0L, 1L,
                "A snapshot.", Map.of("start", "start", "end", "end", "label", "label"), null);
    }

    private static UserActionRecord timelineDashboard(final DocRef folder, final TimelineDashboardPlan plan) {
        return UserActionRecord.builder()
                .id("t1")
                .action(UserActions.CREATE_TIMELINE_DASHBOARD)
                .label("Write Data Connection")
                .doc(folder)
                .request(plan.toJson())
                .expiresMs(Long.MAX_VALUE)
                .name("Timeline jsmith (spans)")
                .build();
    }

    @Test
    void anUnknownActionOrMessageDoesNothing() {
        storeResult(enable(Status.PENDING, Long.MAX_VALUE));

        assertThat(service.doUserAction(CHAT, MESSAGE, "other").getMessage()).contains("not in the chat");
        assertThat(service.doUserAction(CHAT, MESSAGE + 1, "enable-31").getMessage()).contains("not in the chat");
    }

    @Test
    void applyingACodeChangeNeedsEditAndRecordsItWithoutSavingAnything() {
        Mockito.when(lookup.find(XSLT)).thenReturn(Optional.of(XSLT));
        Mockito.when(lookup.canEdit(XSLT)).thenReturn(true);
        final String stored = storeResult(codeChange(Status.PENDING));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "code-1");

        assertThat(result.isDone()).isTrue();
        assertThat(result.getMessage()).isEqualTo("Applied, not saved");
        final ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        Mockito.verify(aiDao).compareAndSetMessageText(Mockito.eq(MESSAGE), Mockito.eq(stored), written.capture());
        assertThat(JsonUtil.readValue(written.getValue(), ToolResultRecord.class).userActions())
                .singleElement()
                .satisfies(action -> {
                    assertThat(action.status()).isEqualTo(Status.DONE);
                    assertThat(action.outcome()).isEqualTo("Applied, not saved");
                    // What it was proposed against is kept, for Undo apply and the card.
                    assertThat(action.codeChange().baseCode()).isEqualTo("<a/>");
                });
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(XSLT),
                Mockito.eq(UserActionService.APPLY_COMMAND), Mockito.contains("element 'xsltFilter'"),
                Mockito.eq("Applied a proposed change, not saved: +2 −1 lines"), Mockito.eq(true));
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.contains("It is not saved"));
        // The browser applies it to the editor; nothing on the server changes the document.
        Mockito.verifyNoInteractions(processorFilterService);
    }

    @Test
    void aCodeChangeAppliedInPartRecordsWhatWasAppliedAndWhatWasRejected() {
        Mockito.when(lookup.find(XSLT)).thenReturn(Optional.of(XSLT));
        Mockito.when(lookup.canEdit(XSLT)).thenReturn(true);
        // Two parts: the value changed, and the final line break removed.
        storeResult(codeChange(Status.PENDING, "<a>\n  <b>Test</b>\n</a>\n", "<a>\n  <b>Development</b>\n</a>"));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "code-1", "1");

        assertThat(result.isDone()).isTrue();
        assertThat(result.getMessage()).isEqualTo("Applied, not saved (1 of 2 parts)");
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(XSLT),
                Mockito.eq(UserActionService.APPLY_COMMAND), Mockito.contains("element 'xsltFilter'"),
                Mockito.eq("Applied part of a proposed change, not saved: +1 −1 lines, 1 of 2 parts"),
                Mockito.eq(true));
        final ArgumentCaptor<String> note = ArgumentCaptor.forClass(String.class);
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                note.capture());
        assertThat(note.getValue())
                .contains("I applied part of the proposed change")
                .contains("(+1 −1 lines, 1 of 2 parts)")
                .contains("- Part 2, at line 4: the removal of the final line break");
    }

    @Test
    void aRejectedPartOfAChangeIsDescribedByItsLines() {
        final LineDiffResult diff = LineDiff.diff("a\nb\nc", "a\nB\nc");

        assertThat(UserActionService.describeParts(diff, Set.of(0)))
                .isEqualTo("- Part 1, at line 2:\n  - b\n  + B");
    }

    @Test
    void rejectingEveryPartOrPartsThatArentThereIsRefused() {
        Mockito.when(lookup.find(XSLT)).thenReturn(Optional.of(XSLT));
        Mockito.when(lookup.canEdit(XSLT)).thenReturn(true);
        storeResult(codeChange(Status.PENDING, "<a>\n  <b>Test</b>\n</a>\n", "<a>\n  <b>Development</b>\n</a>"));

        assertThat(service.doUserAction(CHAT, MESSAGE, "code-1", "0,1").getMessage())
                .contains("Every part of the change was rejected");
        assertThat(service.doUserAction(CHAT, MESSAGE, "code-1", "2").getMessage())
                .contains("aren't parts of this change");
        assertThat(service.doUserAction(CHAT, MESSAGE, "code-1", "x").getMessage()).contains("weren't understood");
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.any(),
                Mockito.any());

        // Only a code change can be applied in part.
        storeResult(enable(Status.PENDING, Long.MAX_VALUE));
        assertThat(service.doUserAction(CHAT, MESSAGE, "enable-31", "0").getMessage())
                .contains("Only a proposed code change");
        Mockito.verifyNoInteractions(processorFilterService);
    }

    @Test
    void applyingADashboardChangeNeedsEditAndRecordsTheOperationsWithoutSaving() {
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        Mockito.when(lookup.canEdit(DASHBOARD)).thenReturn(true);
        final String stored = storeResult(dashboardChange());

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "dash-1");

        assertThat(result.isDone()).isTrue();
        assertThat(result.getMessage()).isEqualTo(UserActionService.APPLIED_DASHBOARD);
        final ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        Mockito.verify(aiDao).compareAndSetMessageText(Mockito.eq(MESSAGE), Mockito.eq(stored), written.capture());
        assertThat(JsonUtil.readValue(written.getValue(), ToolResultRecord.class).userActions())
                .singleElement()
                .satisfies(action -> {
                    assertThat(action.status()).isEqualTo(Status.DONE);
                    assertThat(action.dashboardChange().operations()).hasSize(1);
                });
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(DASHBOARD),
                Mockito.eq(UserActionService.APPLY_DASHBOARD_COMMAND), Mockito.contains("table 'Events'"),
                Mockito.eq("Applied a proposed change, not saved: Group by 'EventType' (level 1)"), Mockito.eq(true));
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.contains("It is not saved"));
    }

    @Test
    void aDashboardChangeIsNotAppliedWithoutEdit() {
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        Mockito.when(lookup.canEdit(DASHBOARD)).thenReturn(false);
        storeResult(dashboardChange());

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "dash-1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).contains("don't have permission to edit Dashboard 'Logons'");
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.any(),
                Mockito.any());
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(DASHBOARD),
                Mockito.eq(UserActionService.APPLY_DASHBOARD_COMMAND), Mockito.anyString(), Mockito.anyString(),
                Mockito.eq(false));
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.any());
    }

    @Test
    void aDashboardChangeGivesTheChartsItNamesTheirCurrentSettingsFirst() {
        final DocRef chart = new DocRef("Visualisation", "6d1c2f0a-1b2c-4d3e-8f90-a1b2c3d4e5f6", "People");
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        Mockito.when(lookup.canEdit(DASHBOARD)).thenReturn(true);
        storeResult(dashboardChange(List.of(chart)));

        assertThat(service.doUserAction(CHAT, MESSAGE, "dash-1").isDone()).isTrue();

        Mockito.verify(visualisationActions).updateSettings(chart);
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(chart),
                Mockito.eq(UserActionService.APPLY_DASHBOARD_COMMAND), Mockito.contains("Visualisation 'People'"),
                Mockito.contains("saved"), Mockito.eq(true));
    }

    @Test
    void aDashboardChangeIsNotAppliedIfItsChartCantBeGivenItsSettings() {
        final DocRef chart = new DocRef("Visualisation", "6d1c2f0a-1b2c-4d3e-8f90-a1b2c3d4e5f6", "People");
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        Mockito.when(lookup.canEdit(DASHBOARD)).thenReturn(true);
        Mockito.when(visualisationActions.updateSettings(chart)).thenReturn("needs Edit permission on it");
        storeResult(dashboardChange(List.of(chart)));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "dash-1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).isEqualTo("needs Edit permission on it");
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.any(),
                Mockito.any());
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.any());
    }

    @Test
    void anExtractionsButtonShowsWhatWouldBeWrittenAndWritesNothing() {
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        final AiCreateExtraction create = new AiCreateExtraction("Logons extraction", null, DASHBOARD, "table-1",
                "Events", "a child of the template", "<xsl:stylesheet/>", List.of("UserId"), List.of(), "x", "p",
                null, "hash");
        Mockito.when(extractionActions.prepare(Mockito.eq(DASHBOARD), Mockito.eq("Logons extraction"),
                Mockito.any(), Mockito.eq(ToolSession.chat(CHAT)))).thenReturn(create);
        storeResult(extraction());

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "extract-1");

        assertThat(result.isDone()).isTrue();
        assertThat(result.getCreateExtraction()).isSameAs(create);
        // Nothing is written, and the button is still to be used.
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.any(),
                Mockito.any());
        Mockito.verify(extractionActions, Mockito.never()).write(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any());
    }

    @Test
    void aConfirmedExtractionIsWrittenOnceAndRecorded() {
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        final DocRef pipeline = new DocRef("Pipeline", "p1", "Logons extraction");
        final DocRef xslt = new DocRef("XSLT", "x1", "Logons extraction");
        final AiWriteExtractionRequest request = new AiWriteExtractionRequest("Logons extraction",
                new DocRef("Folder", "f1", "Reports"), PermissionInheritance.DESTINATION, "hash");
        Mockito.when(extractionActions.write(Mockito.eq(DASHBOARD), Mockito.any(), Mockito.eq(request), Mockito.any()))
                .thenReturn(new ExtractionActions.Written(pipeline, xslt, "[]"));
        final String stored = storeResult(extraction());

        final AiWriteExtractionResult result = service.writeExtraction(CHAT, MESSAGE, "extract-1", request);

        assertThat(result.isDone()).isTrue();
        assertThat(result.getPipeline()).isEqualTo(pipeline);
        assertThat(result.getTableChanges()).isEqualTo("[]");
        // Claimed before it was written.
        final ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        final InOrder order = Mockito.inOrder(aiDao, extractionActions);
        order.verify(aiDao).compareAndSetMessageText(Mockito.eq(MESSAGE), Mockito.eq(stored), written.capture());
        order.verify(extractionActions).write(Mockito.eq(DASHBOARD), Mockito.any(), Mockito.eq(request),
                Mockito.eq(ToolSession.chat(CHAT)));
        assertThat(JsonUtil.readValue(written.getValue(), ToolResultRecord.class).userActions())
                .singleElement()
                .extracting(UserActionRecord::status)
                .isEqualTo(Status.DONE);
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(pipeline),
                Mockito.eq(UserActionService.WRITE_EXTRACTION_COMMAND), Mockito.anyString(),
                Mockito.contains("Created pipeline 'Logons extraction'"), Mockito.eq(true));
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.contains("I created the extraction"));
    }

    @Test
    void anExtractionThatCantBeWrittenLeavesTheButtonToUseAgain() {
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        Mockito.when(extractionActions.write(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenThrow(new IllegalStateException("What would be written has changed since you were shown it"));
        final String stored = storeResult(extraction());

        final AiWriteExtractionResult result = service.writeExtraction(CHAT, MESSAGE, "extract-1",
                new AiWriteExtractionRequest("Logons extraction", null, null, "old"));

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).contains("has changed since you were shown it");
        // Claimed, then given back.
        final ArgumentCaptor<String> before = ArgumentCaptor.forClass(String.class);
        final ArgumentCaptor<String> after = ArgumentCaptor.forClass(String.class);
        Mockito.verify(aiDao, Mockito.times(2)).compareAndSetMessageText(Mockito.eq(MESSAGE), before.capture(),
                after.capture());
        assertThat(after.getAllValues().get(1)).isEqualTo(stored);
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.any());
    }

    @Test
    void anyFailureToWriteAnExtractionLeavesTheButtonToUseAgain() {
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        Mockito.when(extractionActions.write(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenThrow(new NullPointerException("folder"));
        final String stored = storeResult(extraction());

        final AiWriteExtractionResult result = service.writeExtraction(CHAT, MESSAGE, "extract-1",
                new AiWriteExtractionRequest("Logons extraction", null, null, "hash"));

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).isEqualTo("The extraction couldn't be written: folder");
        final ArgumentCaptor<String> after = ArgumentCaptor.forClass(String.class);
        Mockito.verify(aiDao, Mockito.times(2)).compareAndSetMessageText(Mockito.eq(MESSAGE), Mockito.any(),
                after.capture());
        assertThat(after.getAllValues().get(1)).isEqualTo(stored);
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(DASHBOARD),
                Mockito.eq(UserActionService.WRITE_EXTRACTION_COMMAND), Mockito.anyString(),
                Mockito.eq("The extraction couldn't be written: folder"), Mockito.eq(false));
    }

    @Test
    void aButtonChangedSinceItWasClaimedIsStillMadePendingAgain() {
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        Mockito.when(extractionActions.write(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenThrow(new IllegalStateException("No"));
        // Claimed; the message then changes, so it can't simply be put back; it is made pending in it as it is.
        Mockito.when(aiDao.compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(), Mockito.anyString()))
                .thenReturn(true, false, true);
        storeResult(extraction());

        service.writeExtraction(CHAT, MESSAGE, "extract-1", new AiWriteExtractionRequest("x", null, null, "h"));

        final ArgumentCaptor<String> after = ArgumentCaptor.forClass(String.class);
        Mockito.verify(aiDao, Mockito.times(3)).compareAndSetMessageText(Mockito.eq(MESSAGE), Mockito.any(),
                after.capture());
        assertThat(JsonUtil.readValue(after.getAllValues().get(2), ToolResultRecord.class).userActions())
                .singleElement()
                .extracting(UserActionRecord::status)
                .isEqualTo(Status.PENDING);
    }

    @Test
    void anExpiredExtractionsButtonWritesNothing() {
        final UserActionRecord action = extraction();
        storeResult(action.copy()
                .expiresMs(1L)
                .build());

        assertThat(service.writeExtraction(CHAT, MESSAGE, "extract-1", new AiWriteExtractionRequest("x", null,
                null, "h")).getMessage()).contains("has expired");
        Mockito.verifyNoInteractions(extractionActions);
    }

    @Test
    void aChangeToAnExtractionPipelineIsShownThenWrittenInPlaceOnce() {
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        final DocRef pipeline = new DocRef("Pipeline", "p1", "Logons extraction");
        final DocRef xslt = new DocRef("XSLT", "x1", "Logons extraction");
        final AiChangeExtraction shown = new AiChangeExtraction(DASHBOARD, "table-1", "Events", pipeline, xslt,
                "<a/>", "<b/>", "Written again", List.of(), List.of(), "hash");
        Mockito.when(extractionActions.prepareChange(Mockito.eq(DASHBOARD), Mockito.any(), Mockito.any()))
                .thenReturn(shown);
        Mockito.when(extractionActions.writeChange(Mockito.eq(DASHBOARD), Mockito.any(), Mockito.eq("hash"),
                Mockito.any()))
                .thenReturn(new ExtractionActions.Written(pipeline, xslt, "[]"));
        final String stored = storeResult(change());

        // Shown: nothing written.
        assertThat(service.doUserAction(CHAT, MESSAGE, "change-1").getChangeExtraction()).isSameAs(shown);
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.any(),
                Mockito.any());

        final AiWriteExtractionResult result = service.writeExtraction(CHAT, MESSAGE, "change-1",
                new AiWriteExtractionRequest(null, null, null, "hash"));

        assertThat(result.isDone()).isTrue();
        assertThat(result.getMessage()).isEqualTo(UserActionService.CHANGED_EXTRACTION);
        final ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        Mockito.verify(aiDao).compareAndSetMessageText(Mockito.eq(MESSAGE), Mockito.eq(stored), written.capture());
        assertThat(JsonUtil.readValue(written.getValue(), ToolResultRecord.class).userActions())
                .singleElement()
                .extracting(UserActionRecord::status)
                .isEqualTo(Status.DONE);
        Mockito.verify(extractionActions, Mockito.never()).write(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any());
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(xslt),
                Mockito.eq(UserActionService.WRITE_EXTRACTION_COMMAND), Mockito.anyString(),
                Mockito.contains("Changed XSLT 'Logons extraction' of pipeline 'Logons extraction' in place"),
                Mockito.eq(true));
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.contains("I confirmed the change"));
    }

    @Test
    void usingOneOfAnExtractionsTwoButtonsMakesTheOtherUnusable() {
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        final DocRef pipeline = new DocRef("Pipeline", "p2", "New");
        Mockito.when(extractionActions.write(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(new ExtractionActions.Written(pipeline, new DocRef("XSLT", "x2", "New"), "[]"));
        // Offered together for the same extraction: change in place, or a new child.
        final UserActionRecord change = change();
        final UserActionRecord create = UserActionRecord.builder()
                .id("create-1")
                .action(UserActions.CREATE_EXTRACTION_PIPELINE)
                .label("Create")
                .doc(DASHBOARD)
                .request(change.request())
                .expiresMs(Long.MAX_VALUE)
                .name("New")
                .build();
        final String json = JsonUtil.writeValueAsString(new ToolResultRecord("c1", "propose_extraction_pipeline",
                false, "offered", null, 7, 1, List.of(change, create)), false);
        Mockito.when(aiDao.getMessagesSince(CHAT, MESSAGE - 1)).thenReturn(List.of(
                new AiChatMessage(MESSAGE, CHAT, 0L, AiMessageType.TOOL_RESULT, null, json, 1, null)));

        assertThat(service.writeExtraction(CHAT, MESSAGE, "create-1", new AiWriteExtractionRequest("New", null,
                null, "h")).isDone()).isTrue();

        final ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        Mockito.verify(aiDao).compareAndSetMessageText(Mockito.eq(MESSAGE), Mockito.eq(json), written.capture());
        assertThat(JsonUtil.readValue(written.getValue(), ToolResultRecord.class).userActions())
                .extracting(UserActionRecord::id, UserActionRecord::status, UserActionRecord::outcome)
                .containsExactly(
                        tuple("change-1", Status.DONE,
                                UserActionService.OTHER_EXTRACTION_USED),
                        tuple("create-1", Status.DONE,
                                UserActionService.WROTE_EXTRACTION));

        // Its sibling, clicked now, says why it can't be used.
        Mockito.when(aiDao.getMessagesSince(CHAT, MESSAGE - 1)).thenReturn(List.of(
                new AiChatMessage(MESSAGE, CHAT, 0L, AiMessageType.TOOL_RESULT, null, written.getValue(), 1, null)));
        assertThat(service.doUserAction(CHAT, MESSAGE, "change-1").getMessage())
                .isEqualTo(UserActionService.OTHER_EXTRACTION_USED);
        Mockito.verify(extractionActions, Mockito.never()).prepareChange(Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void aChangeToAnXsltChangedSinceIsntShown() {
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        Mockito.when(extractionActions.prepareChange(Mockito.any(), Mockito.any(), Mockito.any()))
                .thenThrow(new IllegalStateException("XSLT 'X' has changed since this was proposed"));
        storeResult(change());

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "change-1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).contains("has changed since this was proposed");
    }

    @Test
    void onlyAnExtractionsButtonWritesOne() {
        storeResult(dashboardChange());

        assertThat(service.writeExtraction(CHAT, MESSAGE, "dash-1", new AiWriteExtractionRequest("x", null, null,
                "h")).isDone()).isFalse();
        storeResult(extraction().withStatus(Status.DONE, "Written"));
        assertThat(service.writeExtraction(CHAT, MESSAGE, "extract-1", new AiWriteExtractionRequest("x", null,
                null, "h")).getMessage()).isEqualTo("This has already been done.");
        Mockito.verifyNoInteractions(extractionActions);
    }

    @Test
    void aDashboardChangeIsAppliedOnce() {
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        Mockito.when(lookup.canEdit(DASHBOARD)).thenReturn(true);
        storeResult(dashboardChange().withStatus(Status.DONE, UserActionService.APPLIED_DASHBOARD));

        assertThat(service.doUserAction(CHAT, MESSAGE, "dash-1").getMessage()).isEqualTo("This has already been done.");
    }

    @Test
    void aCodeChangeIsNotAppliedWithoutEdit() {
        Mockito.when(lookup.find(XSLT)).thenReturn(Optional.of(XSLT));
        Mockito.when(lookup.canEdit(XSLT)).thenReturn(false);
        storeResult(codeChange(Status.PENDING));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "code-1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).contains("permission to edit XSLT 'Event translation'");
        // The button stays, in case the user is given Edit.
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(),
                Mockito.anyString());
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(XSLT),
                Mockito.eq(UserActionService.APPLY_COMMAND), Mockito.anyString(), Mockito.contains("permission"),
                Mockito.eq(false));
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void aCodeChangeForADocumentTheUserCanNoLongerSeeIsNotApplied() {
        Mockito.when(lookup.find(XSLT)).thenReturn(Optional.empty());
        Mockito.when(lookup.canEdit(XSLT)).thenReturn(true);
        storeResult(codeChange(Status.PENDING));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "code-1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).contains("no longer exists, or you cannot see it");
    }

    @Test
    void undoingAnAppliedCodeChangeIsRecordedAndOffersTheChangeAgain() {
        Mockito.when(lookup.canEdit(XSLT)).thenReturn(true);
        final String stored = storeResult(codeChange(Status.DONE));

        final AiUserActionResult result = service.undoUserAction(CHAT, MESSAGE, "code-1");

        assertThat(result.isDone()).isTrue();
        final ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        Mockito.verify(aiDao).compareAndSetMessageText(Mockito.eq(MESSAGE), Mockito.eq(stored), written.capture());
        assertThat(JsonUtil.readValue(written.getValue(), ToolResultRecord.class).userActions())
                .singleElement()
                .extracting(UserActionRecord::status)
                .isEqualTo(Status.PENDING);
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(XSLT),
                Mockito.eq(UserActionService.UNDO_COMMAND), Mockito.anyString(),
                Mockito.eq("Undid an applied change: +2 −1 lines"), Mockito.eq(true));
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.contains("I undid the proposed change"));
    }

    @Test
    void aQueryChangeIsAppliedAndUndoneAsACodeChangeIsWithEditOnTheQuery() {
        final DocRef query = new DocRef("Query", "7c1d3c2e-8f4a-4b9c-a1d2-3e4f5a6b7c8d", "Twitter tweets");
        Mockito.when(lookup.find(query)).thenReturn(Optional.of(query));
        Mockito.when(lookup.canEdit(query)).thenReturn(true);
        storeResult(UserActionRecord.builder()
                .id("query-1")
                .action(UserActions.APPLY_QUERY_CHANGE)
                .label("Change to Query")
                .doc(query)
                .request("from v\nselect a, b")
                .expiresMs(Long.MAX_VALUE)
                .codeChange(new UserActionRecord.CodeChange(null, null, "from v\nselect a", "0".repeat(64), "h", 1, 1))
                .build());

        final AiUserActionResult applied = service.doUserAction(CHAT, MESSAGE, "query-1");

        assertThat(applied.isDone()).isTrue();
        assertThat(applied.getMessage()).isEqualTo("Applied, not saved");
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(query),
                Mockito.eq(UserActionService.APPLY_COMMAND), Mockito.eq("Query 'Twitter tweets'"),
                Mockito.eq("Applied a proposed change, not saved: +1 −1 lines"), Mockito.eq(true));
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.eq("(With a button in the chat) I applied the proposed change to Query 'Twitter tweets' "
                           + "(+1 −1 lines). It is not saved."));

        // Without Edit, it isn't applied.
        Mockito.when(lookup.canEdit(query)).thenReturn(false);
        storeResult(UserActionRecord.builder()
                .id("query-1")
                .action(UserActions.APPLY_QUERY_CHANGE)
                .label("Change to Query")
                .doc(query)
                .request("from v\nselect a, b")
                .expiresMs(Long.MAX_VALUE)
                .codeChange(new UserActionRecord.CodeChange(null, null, "from v\nselect a", "0".repeat(64), "h", 1, 1))
                .build());
        assertThat(service.doUserAction(CHAT, MESSAGE, "query-1").isDone()).isFalse();

        // Once applied, it can be undone.
        Mockito.when(lookup.canEdit(query)).thenReturn(true);
        storeResult(UserActionRecord.builder()
                .id("query-1")
                .action(UserActions.APPLY_QUERY_CHANGE)
                .label("Change to Query")
                .doc(query)
                .request("from v\nselect a, b")
                .expiresMs(Long.MAX_VALUE)
                .status(Status.DONE)
                .outcome("Applied, not saved")
                .codeChange(new UserActionRecord.CodeChange(null, null, "from v\nselect a", "0".repeat(64), "h", 1, 1))
                .build());
        assertThat(service.undoUserAction(CHAT, MESSAGE, "query-1").isDone()).isTrue();
    }

    @Test
    void aDocumentationChangeIsAppliedAndUndoneWithEditOnTheDocument() {
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        Mockito.when(lookup.canEdit(DASHBOARD)).thenReturn(true);
        storeResult(documentationChange(Status.PENDING, "snap-hash"));

        final AiUserActionResult applied = service.doUserAction(CHAT, MESSAGE, "docs-1");

        assertThat(applied.isDone()).isTrue();
        assertThat(applied.getMessage()).isEqualTo("Applied, not saved");
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(DASHBOARD),
                Mockito.eq(UserActionService.APPLY_DOCUMENTATION_COMMAND),
                Mockito.eq("the documentation of Dashboard 'Logons'"),
                Mockito.eq("Applied a proposed change, not saved: +1 −1 lines"), Mockito.eq(true));
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.eq("(With a button in the chat) I applied the proposed change to the documentation of "
                           + "Dashboard 'Logons' (+1 −1 lines). It is not saved."));
        // Proposed against the tab's text as the user had it, which only the browser can check.
        Mockito.verify(lookup, Mockito.never()).savedDocumentation(Mockito.any());

        storeResult(documentationChange(Status.DONE, "snap-hash"));
        assertThat(service.undoUserAction(CHAT, MESSAGE, "docs-1").isDone()).isTrue();
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(DASHBOARD),
                Mockito.eq(UserActionService.UNDO_DOCUMENTATION_COMMAND),
                Mockito.eq("the documentation of Dashboard 'Logons'"),
                Mockito.eq("Undid an applied change: +1 −1 lines"), Mockito.eq(true));
    }

    @Test
    void aDocumentationChangeIsNotAppliedWithoutEdit() {
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        Mockito.when(lookup.canEdit(DASHBOARD)).thenReturn(false);
        storeResult(documentationChange(Status.PENDING, "snap-hash"));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "docs-1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).contains("You don't have permission to edit Dashboard 'Logons'");
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(DASHBOARD),
                Mockito.eq(UserActionService.APPLY_DOCUMENTATION_COMMAND), Mockito.anyString(),
                Mockito.contains("permission"), Mockito.eq(false));
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(),
                Mockito.anyString());
    }

    @Test
    void aDocumentationChangeToTheSavedTextIsNotAppliedOnceThatHasChanged() {
        Mockito.when(lookup.find(DASHBOARD)).thenReturn(Optional.of(DASHBOARD));
        Mockito.when(lookup.canEdit(DASHBOARD)).thenReturn(true);

        // Saved with other text since it was proposed.
        Mockito.when(lookup.savedDocumentation(DASHBOARD)).thenReturn(Optional.of("Someone else's text"));
        storeResult(documentationChange(Status.PENDING, null));
        final AiUserActionResult stale = service.doUserAction(CHAT, MESSAGE, "docs-1");
        assertThat(stale.isDone()).isFalse();
        assertThat(stale.getMessage()).isEqualTo(UserActionService.DOCUMENTATION_CHANGED);
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(DASHBOARD),
                Mockito.eq(UserActionService.APPLY_DOCUMENTATION_COMMAND), Mockito.anyString(),
                Mockito.eq(UserActionService.DOCUMENTATION_CHANGED), Mockito.eq(false));

        // No longer readable.
        Mockito.when(lookup.savedDocumentation(DASHBOARD)).thenReturn(Optional.empty());
        assertThat(service.doUserAction(CHAT, MESSAGE, "docs-1").isDone()).isFalse();

        // As it was proposed against.
        Mockito.when(lookup.savedDocumentation(DASHBOARD)).thenReturn(Optional.of("Old text"));
        assertThat(service.doUserAction(CHAT, MESSAGE, "docs-1").isDone()).isTrue();
    }

    @Test
    void newStandingInstructionsAreCreatedAndSavedAsTheUserAndOpened() {
        Mockito.when(lookup.find(FOLDER)).thenReturn(Optional.of(FOLDER));
        Mockito.when(lookup.instructionsIn(FOLDER)).thenReturn(Optional.empty());
        Mockito.when(lookup.createInstructions(FOLDER, INSTRUCTIONS)).thenReturn(AGENTS);
        storeResult(newInstructions());

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "instructions-1");

        assertThat(result.isDone()).isTrue();
        assertThat(result.getMessage()).isEqualTo(UserActionService.CREATED);
        assertThat(result.getOpenDocument()).isEqualTo(AGENTS);
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(AGENTS),
                Mockito.eq(UserActionService.CREATE_INSTRUCTIONS_COMMAND), Mockito.anyString(),
                Mockito.eq("Created and saved the proposed standing instructions"), Mockito.eq(true));
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.contains("I created the standing instructions in Folder 'Acme' and saved it"));
    }

    @Test
    void aNewSkillsDocIsCreatedAndSavedAsTheUserUnlessTheFolderHasOneByThen() {
        final DocRef skills = new DocRef("Documentation", "5e6f7a8b-9c0d-4e1f-8a2b-3c4d5e6f7a8b", "SKILLS");
        Mockito.when(lookup.find(FOLDER)).thenReturn(Optional.of(FOLDER));
        Mockito.when(lookup.skillsIn(FOLDER)).thenReturn(Optional.empty());
        Mockito.when(lookup.instructionsIn(FOLDER)).thenReturn(Optional.of(AGENTS));
        Mockito.when(lookup.createSkills(FOLDER, INSTRUCTIONS)).thenReturn(skills);
        storeResult(newSkills());

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "skills-1");

        assertThat(result.isDone()).as(result.getMessage()).isTrue();
        assertThat(result.getOpenDocument()).isEqualTo(skills);
        Mockito.verify(lookup, Mockito.never()).createInstructions(Mockito.any(), Mockito.anyString());
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(skills),
                Mockito.eq(UserActionService.CREATE_SKILLS_COMMAND), Mockito.anyString(),
                Mockito.eq("Created and saved the proposed skills doc"), Mockito.eq(true));
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.contains("I created the skills (SKILLS) in Folder 'Acme' and saved it"));
    }

    @Test
    void aNewSkillsDocIsNotCreatedOnceTheFolderHasOne() {
        Mockito.when(lookup.find(FOLDER)).thenReturn(Optional.of(FOLDER));
        Mockito.when(lookup.skillsIn(FOLDER)).thenReturn(Optional.of(AGENTS));
        storeResult(newSkills());

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "skills-1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).contains("has a skills doc (SKILLS) now");
        Mockito.verify(lookup, Mockito.never()).createSkills(Mockito.any(), Mockito.anyString());
    }

    @Test
    void newStandingInstructionsAreKeptToThePartsTheUserKept() {
        Mockito.when(lookup.find(FOLDER)).thenReturn(Optional.of(FOLDER));
        Mockito.when(lookup.instructionsIn(FOLDER)).thenReturn(Optional.empty());
        Mockito.when(lookup.createInstructions(Mockito.eq(FOLDER), Mockito.anyString())).thenReturn(AGENTS);
        storeResult(newInstructions());

        // Everything is one added part, so rejecting it leaves nothing.
        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "instructions-1", "0");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).contains("nothing to create");
        Mockito.verify(lookup, Mockito.never()).createInstructions(Mockito.any(), Mockito.anyString());
    }

    @Test
    void newStandingInstructionsAreNotCreatedOnceTheFolderHasSome() {
        Mockito.when(lookup.find(FOLDER)).thenReturn(Optional.of(FOLDER));
        Mockito.when(lookup.instructionsIn(FOLDER)).thenReturn(Optional.of(AGENTS));
        storeResult(newInstructions());

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "instructions-1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).contains("has standing instructions (an AGENTS doc) now");
        Mockito.verify(lookup, Mockito.never()).createInstructions(Mockito.any(), Mockito.anyString());
    }

    @Test
    void newStandingInstructionsTheUserMayNotCreateAreRefusedWithTheReason() {
        Mockito.when(lookup.find(FOLDER)).thenReturn(Optional.of(FOLDER));
        Mockito.when(lookup.instructionsIn(FOLDER)).thenReturn(Optional.empty());
        Mockito.when(lookup.createInstructions(FOLDER, INSTRUCTIONS))
                .thenThrow(new IllegalStateException("You do not have permission to create in Acme"));
        storeResult(newInstructions());

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "instructions-1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).isEqualTo("The standing instructions couldn't be created: You do not have "
                                                  + "permission to create in Acme");
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(FOLDER),
                Mockito.eq(UserActionService.CREATE_INSTRUCTIONS_COMMAND), Mockito.anyString(),
                Mockito.contains("permission"), Mockito.eq(false));
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(),
                Mockito.anyString());
    }

    @Test
    void undoingAnAppliedDashboardChangeIsRecordedAndOffersTheChangeAgain() {
        Mockito.when(lookup.canEdit(DASHBOARD)).thenReturn(true);
        final String stored = storeResult(dashboardChange().withStatus(Status.DONE,
                UserActionService.APPLIED_DASHBOARD));

        final AiUserActionResult result = service.undoUserAction(CHAT, MESSAGE, "dash-1");

        assertThat(result.isDone()).isTrue();
        final ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        Mockito.verify(aiDao).compareAndSetMessageText(Mockito.eq(MESSAGE), Mockito.eq(stored), written.capture());
        assertThat(JsonUtil.readValue(written.getValue(), ToolResultRecord.class).userActions())
                .singleElement()
                .extracting(UserActionRecord::status)
                .isEqualTo(Status.PENDING);
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(DASHBOARD),
                Mockito.eq(UserActionService.UNDO_DASHBOARD_COMMAND), Mockito.contains("table 'Events'"),
                Mockito.eq("Undid an applied change: Group by 'EventType' (level 1)"), Mockito.eq(true));
        Mockito.verify(aiService).storeMessage(Mockito.eq(CHAT), Mockito.eq(AiMessageType.STEER_MESSAGE),
                Mockito.contains("I undid the proposed change I had applied to table 'Events'"));
    }

    @Test
    void undoingADashboardChangeNeedsEditAndThatItWasApplied() {
        Mockito.when(lookup.canEdit(DASHBOARD)).thenReturn(false);
        storeResult(dashboardChange().withStatus(Status.DONE, UserActionService.APPLIED_DASHBOARD));

        final AiUserActionResult result = service.undoUserAction(CHAT, MESSAGE, "dash-1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).contains("permission to edit");
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(DASHBOARD),
                Mockito.eq(UserActionService.UNDO_DASHBOARD_COMMAND), Mockito.anyString(), Mockito.anyString(),
                Mockito.eq(false));

        // Not yet applied.
        Mockito.when(lookup.canEdit(DASHBOARD)).thenReturn(true);
        storeResult(dashboardChange());
        assertThat(service.undoUserAction(CHAT, MESSAGE, "dash-1").getMessage())
                .contains("no applied change to undo");
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(),
                Mockito.anyString());
    }

    @Test
    void onlyAnAppliedCodeChangeCanBeUndone() {
        Mockito.when(lookup.canEdit(XSLT)).thenReturn(true);
        storeResult(codeChange(Status.PENDING));

        assertThat(service.undoUserAction(CHAT, MESSAGE, "code-1").getMessage())
                .contains("no applied change to undo");

        storeResult(enable(Status.DONE, Long.MAX_VALUE));
        assertThat(service.undoUserAction(CHAT, MESSAGE, "enable-31").isDone()).isFalse();
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(),
                Mockito.anyString());
    }

    @Test
    void undoingNeedsEditAndTheChatsOwner() {
        Mockito.when(lookup.canEdit(XSLT)).thenReturn(false);
        storeResult(codeChange(Status.DONE));

        final AiUserActionResult result = service.undoUserAction(CHAT, MESSAGE, "code-1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).contains("Ctrl+Z");
        Mockito.verify(auditLog).processed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(XSLT),
                Mockito.eq(UserActionService.UNDO_COMMAND), Mockito.anyString(), Mockito.contains("permission"),
                Mockito.eq(false));

        Mockito.doThrow(new AuthenticationException("Not your chat")).when(aiService).verifyOwnership(CHAT);
        assertThatThrownBy(() -> service.undoUserAction(CHAT, MESSAGE, "code-1"))
                .isInstanceOf(AuthenticationException.class);
    }

    @Test
    void createVisualisationGivesTheBrowserWhatToCreate() {
        final DocRef dashboard = new DocRef("Dashboard", "d", "Chats");
        Mockito.when(lookup.find(dashboard)).thenReturn(Optional.of(dashboard));
        final AiCreateVisualisation create = new AiCreateVisualisation("Chat user connections", null,
                "visualisations.EChartsGeneric", new DocRef("Script", "s", "ECharts Generic"), "{}", "Generated",
                dashboard, "table-1", "Messages", "Chat user connections", "{}", "below", "abc", null, null, null,
                null, null, null);
        Mockito.when(visualisationActions.prepare(dashboard, "Chat user connections", "{\"kind\":\"graph\"}"))
                .thenReturn(create);
        storeResult(createVisualisation(dashboard));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "v1");

        assertThat(result.isDone()).isTrue();
        assertThat(result.getCreateVisualisation()).isSameAs(create);
        // The button can be used again (e.g. after the dialog was cancelled), so the result isn't changed.
        Mockito.verify(aiDao, Mockito.never()).compareAndSetMessageText(Mockito.anyInt(), Mockito.anyString(),
                Mockito.anyString());
        Mockito.verify(auditLog).userAction(Mockito.eq(ToolSession.chat(CHAT)),
                Mockito.eq(UserActions.CREATE_VISUALISATION), Mockito.anyString(),
                Mockito.eq("Opened the New Visualisation dialog"), Mockito.eq(true));
    }

    @Test
    void createVisualisationSaysWhyItCantBeMadeNow() {
        final DocRef dashboard = new DocRef("Dashboard", "d", "Chats");
        Mockito.when(lookup.find(dashboard)).thenReturn(Optional.of(dashboard));
        Mockito.when(visualisationActions.prepare(Mockito.any(), Mockito.any(), Mockito.any()))
                .thenThrow(new IllegalStateException("ECharts is no longer installed as a Script doc"));
        storeResult(createVisualisation(dashboard));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "v1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).isEqualTo("ECharts is no longer installed as a Script doc");
        assertThat(result.getCreateVisualisation()).isNull();
        Mockito.verify(auditLog).userAction(Mockito.eq(ToolSession.chat(CHAT)),
                Mockito.eq(UserActions.CREATE_VISUALISATION), Mockito.anyString(),
                Mockito.contains("no longer installed"), Mockito.eq(false));
    }

    @Test
    void createVisualisationIsRefusedOnceTheDashboardIsGone() {
        final DocRef dashboard = new DocRef("Dashboard", "d", "Chats");
        Mockito.when(lookup.find(dashboard)).thenReturn(Optional.empty());
        storeResult(createVisualisation(dashboard));

        final AiUserActionResult result = service.doUserAction(CHAT, MESSAGE, "v1");

        assertThat(result.isDone()).isFalse();
        assertThat(result.getMessage()).contains("no longer exists");
        Mockito.verifyNoInteractions(visualisationActions);
    }

    private static UserActionRecord createVisualisation(final DocRef dashboard) {
        return UserActionRecord.builder()
                .id("v1")
                .action(UserActions.CREATE_VISUALISATION)
                .label("Create visualisation 'Chat user connections'")
                .doc(dashboard)
                .request("{\"kind\":\"graph\"}")
                .expiresMs(Long.MAX_VALUE)
                .name("Chat user connections")
                .build();
    }

    private static UserActionRecord createDashboard(final String query) {
        return UserActionRecord.builder()
                .id("d1")
                .action(UserActions.CREATE_DASHBOARD)
                .label("Create dashboard 'Windows users'")
                .doc(new DocRef("View", "v", "V"))
                .request(query)
                .expiresMs(Long.MAX_VALUE)
                .name("Windows users")
                .newDashboard(new UserActionRecord.NewDashboard(DashboardBuilder.CLASSIC, true, List.of()))
                .build();
    }

    private String storeResult(final UserActionRecord action) {
        return storeResults(List.of(action));
    }

    private String storeResults(final List<UserActionRecord> actions) {
        final String json = JsonUtil.writeValueAsString(new ToolResultRecord("c1", "fastmcp__create_filter", false,
                "created", null, 7, 1, actions), false);
        Mockito.when(aiDao.getMessagesSince(CHAT, MESSAGE - 1)).thenReturn(List.of(
                new AiChatMessage(MESSAGE, CHAT, 0L, AiMessageType.TOOL_RESULT, null, json, 1, null)));
        return json;
    }

    // The actions of the result as written over the stored one.
    private List<UserActionRecord> written(final String stored) {
        final ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        Mockito.verify(aiDao).compareAndSetMessageText(Mockito.eq(MESSAGE), Mockito.eq(stored), written.capture());
        return JsonUtil.readValue(written.getValue(), ToolResultRecord.class).userActions();
    }

    private static UserActionRecord drop(final String request, final DocRef cluster) {
        return UserActionRecord.builder()
                .id("drop")
                .action(UserActions.ELASTICSEARCH_REQUEST)
                .label("Elasticsearch request, for the cluster admin to copy")
                .request(request)
                .doc(cluster)
                .expiresMs(Long.MAX_VALUE)
                .build();
    }

    private static UserActionRecord enable(final Status status, final long expiresMs) {
        return UserActionRecord.builder()
                .id("enable-31")
                .action(UserActions.ENABLE_PROCESSOR_FILTER)
                .label("Enable processor filter 31 on pipeline 'Acme-Events'")
                .filterId(31)
                .doc(PIPELINE)
                .expiresMs(expiresMs)
                .status(status)
                .build();
    }

    private static UserActionRecord extraction() {
        final ExtractionPlan plan = new ExtractionPlan("Events", "table-1", new ExtractionPlan.Sample(7, 1),
                List.of(new ExtractionField("UserId", "EventSource/User/Id", null)), List.of());
        return UserActionRecord.builder()
                .id("extract-1")
                .action(UserActions.CREATE_EXTRACTION_PIPELINE)
                .label("Create extraction pipeline 'Logons extraction'")
                .doc(DASHBOARD)
                .request(plan.toJson())
                .expiresMs(Long.MAX_VALUE)
                .name("Logons extraction")
                .build();
    }

    private static UserActionRecord change() {
        final ExtractionPlan plan = new ExtractionPlan("Events", "table-1", new ExtractionPlan.Sample(7, 1),
                List.of(new ExtractionField("UserId", "EventSource/User/Id", null)), List.of(),
                new ExtractionPlan.Existing(new DocRef("Pipeline", "p1", "Logons extraction"), "xsltFilter",
                        new DocRef("XSLT", "x1", "Logons extraction"), "0".repeat(64)));
        return UserActionRecord.builder()
                .id("change-1")
                .action(UserActions.CHANGE_EXTRACTION_PIPELINE)
                .label("Change extraction pipeline 'Logons extraction'")
                .doc(DASHBOARD)
                .request(plan.toJson())
                .expiresMs(Long.MAX_VALUE)
                .name("Logons extraction")
                .build();
    }

    private static UserActionRecord createQuery(final String query) {
        return UserActionRecord.builder()
                .id("q1")
                .action(UserActions.CREATE_QUERY)
                .label("Create query 'Windows users'")
                .request(query)
                .expiresMs(Long.MAX_VALUE)
                .name("Windows users")
                .build();
    }

    private static UserActionRecord codeChange(final Status status) {
        return UserActionRecord.builder()
                .id("code-1")
                .action(UserActions.APPLY_CODE_CHANGE)
                .label("Change to XSLT 'Event translation'")
                .details("Lower-cases the user name.")
                .doc(XSLT)
                .request("<b/>\n<c/>")
                .expiresMs(Long.MAX_VALUE)
                .status(status)
                .codeChange(new UserActionRecord.CodeChange(PIPELINE, "xsltFilter", "<a/>", "0".repeat(64), "h", 2, 1))
                .build();
    }

    private static UserActionRecord codeChange(final Status status, final String base, final String proposed) {
        return UserActionRecord.builder()
                .id("code-1")
                .action(UserActions.APPLY_CODE_CHANGE)
                .label("Change to XSLT 'Event translation'")
                .doc(XSLT)
                .request(proposed)
                .expiresMs(Long.MAX_VALUE)
                .status(status)
                .codeChange(new UserActionRecord.CodeChange(PIPELINE, "xsltFilter", base, "0".repeat(64), "h", 1, 2))
                .build();
    }

    // A documentation change, proposed against the attached tab's text (with the snapshot's hash) or, with no
    // snapshot hash, against the documentation as saved.
    private static UserActionRecord documentationChange(final Status status, final String snapshotHash) {
        return UserActionRecord.builder()
                .id("docs-1")
                .action(UserActions.APPLY_DOCUMENTATION_CHANGE)
                .label("Change the documentation of Dashboard 'Logons': +1 −1 lines")
                .doc(DASHBOARD)
                .request("New text")
                .expiresMs(Long.MAX_VALUE)
                .status(status)
                .codeChange(new UserActionRecord.CodeChange(null, null, "Old text",
                        UserActionService.sha256("Old text"), snapshotHash, 1, 1))
                .build();
    }

    private static UserActionRecord newInstructions() {
        return UserActionRecord.builder()
                .id("instructions-1")
                .action(UserActions.CREATE_INSTRUCTIONS)
                .label("Create standing instructions (AGENTS) in folder 'Acme': +3 lines")
                .doc(FOLDER)
                .request(INSTRUCTIONS)
                .expiresMs(Long.MAX_VALUE)
                .codeChange(new UserActionRecord.CodeChange(null, null, "", UserActionService.sha256(""), null, 3, 0))
                .build();
    }

    private static UserActionRecord newSkills() {
        return UserActionRecord.builder()
                .id("skills-1")
                .action(UserActions.CREATE_INSTRUCTIONS)
                .label("Create skills (SKILLS) in folder 'Acme': +3 lines")
                .doc(FOLDER)
                .request(INSTRUCTIONS)
                .expiresMs(Long.MAX_VALUE)
                .name("SKILLS")
                .codeChange(new UserActionRecord.CodeChange(null, null, "", UserActionService.sha256(""), null, 3, 0))
                .build();
    }

    private static UserActionRecord dashboardChange() {
        return dashboardChange(null);
    }

    private static UserActionRecord dashboardChange(final List<DocRef> charts) {
        return UserActionRecord.builder()
                .id("dash-1")
                .action(UserActions.APPLY_DASHBOARD_CHANGE)
                .label("Change to table 'Events' on dashboard 'Logons': 1 change(s)")
                .doc(DASHBOARD)
                .expiresMs(Long.MAX_VALUE)
                .dashboardChange(new UserActionRecord.DashboardChange("Events", "table-1", "abc", true,
                        List.of(Map.of("op", "group", "column", "EventType", "level", 1)),
                        List.of("Group by 'EventType' (level 1)"), charts))
                .build();
    }

    private static ProcessorFilter filter(final boolean enabled) {
        return ProcessorFilter.builder()
                .id(31)
                .pipelineUuid(PIPELINE_UUID)
                .enabled(enabled)
                .build();
    }
}
