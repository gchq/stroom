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
import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.impl.UserActionRecord.CodeChange;
import stroom.ai.impl.UserActionRecord.DashboardChange;
import stroom.ai.impl.UserActionRecord.Status;
import stroom.ai.impl.extraction.ExtractionActions;
import stroom.ai.impl.extraction.ExtractionField;
import stroom.ai.impl.extraction.ExtractionPlan;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.skills.SkillDoc;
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
import stroom.docref.DocRef;
import stroom.processor.api.ProcessorFilterService;
import stroom.search.elastic.shared.ElasticClusterDoc;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.diff.DiffBlock;
import stroom.util.shared.diff.LineDiff;
import stroom.util.shared.diff.LineDiffResult;

import jakarta.inject.Inject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;

/// Does what a button that a tool's result offered does, when the user clicks it (see [UserActions]).
///
/// The click is the user's consent, so it is only done for the user who owns the chat, once, within its expiry,
/// and only if it can still be done. A filter is changed as the user, so their permissions apply. Each click is
/// recorded in the audit log, and noted in the chat so the model knows on its next turn.
public class UserActionService {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(UserActionService.class);

    /// What a proposed code change's card says once it has been applied.
    static final String APPLIED = "Applied, not saved";
    /// What a proposed dashboard change's card says once it has been applied.
    static final String APPLIED_DASHBOARD = "Applied, not saved. Save the dashboard to keep it, or use Undo apply.";
    static final String APPLY_COMMAND = "Apply proposed code change";
    static final String UNDO_COMMAND = "Undo applied code change";
    static final String APPLY_DASHBOARD_COMMAND = "Apply proposed dashboard change";
    static final String UNDO_DASHBOARD_COMMAND = "Undo applied dashboard change";
    static final String APPLY_DOCUMENTATION_COMMAND = "Apply proposed documentation change";
    static final String APPLY_DICTIONARY_COMMAND = "Apply proposed dictionary words";
    static final String UNDO_DICTIONARY_COMMAND = "Undo applied dictionary words";
    static final String CREATE_INSTRUCTIONS_COMMAND = "Create proposed standing instructions";
    static final String CREATE_SKILLS_COMMAND = "Create proposed skills doc";
    static final String CREATED = "Created and saved";
    static final String UNDO_DOCUMENTATION_COMMAND = "Undo applied documentation change";
    static final String WRITE_EXTRACTION_COMMAND = "Write proposed search extraction";
    static final String WRITE_TIMELINE_COMMAND = "Write a timeline as a Data Connection";
    /// What a written extraction's card says.
    static final String WROTE_EXTRACTION = "Written. The table now uses it, unsaved: save the dashboard to keep it.";
    // The outcome of an extraction button offered with another for the same extraction, once the other is used.
    static final String OTHER_EXTRACTION_USED = "Not needed: the other button for this extraction was used.";
    static final String CHANGED_EXTRACTION = "Written. The pipeline gives the fields now; any new columns are on the "
                                             + "table, unsaved.";
    /// Why a proposed documentation change can't be applied, as the documentation was saved since.
    static final String DOCUMENTATION_CHANGED = "The documentation has been saved with other text since this was "
                                                + "proposed. Ask again for a change to the current documentation.";
    private static final String NOT_IN_CHAT = "This action is not in the chat.";
    /// What a step says once the user dismissed its card.
    static final String LEFT_TO_YOU = "Left to you.";
    static final String DISMISS_COMMAND = "Dismiss steps card";
    private static final String DISMISSED = "You dismissed this step, leaving it to you to do in Stroom.";
    // How often a card's steps are changed again when the message changed as they were (e.g. a click elsewhere).
    private static final int MAX_CARD_UPDATES = 3;

    /// The most lines of each rejected part of a code change described to the model, on each side.
    static final int MAX_DESCRIBED_LINES = 10;

    private final AiService aiService;
    private final AiDao aiDao;
    private final UserActions userActions;
    private final UserActionLookup lookup;
    private final ProcessorFilterService processorFilterService;
    private final AiAuditLog auditLog;
    private final DashboardBuilder dashboardBuilder;
    private final VisualisationActions visualisationActions;
    private final ExtractionActions extractionActions;
    private final TimelineDashboards timelineDashboards;

    @Inject
    UserActionService(final AiService aiService,
                      final AiDao aiDao,
                      final UserActions userActions,
                      final UserActionLookup lookup,
                      final ProcessorFilterService processorFilterService,
                      final AiAuditLog auditLog,
                      final DashboardBuilder dashboardBuilder,
                      final VisualisationActions visualisationActions,
                      final ExtractionActions extractionActions,
                      final TimelineDashboards timelineDashboards) {
        this.aiService = aiService;
        this.aiDao = aiDao;
        this.userActions = userActions;
        this.lookup = lookup;
        this.processorFilterService = processorFilterService;
        this.auditLog = auditLog;
        this.dashboardBuilder = dashboardBuilder;
        this.visualisationActions = visualisationActions;
        this.extractionActions = extractionActions;
        this.timelineDashboards = timelineDashboards;
    }

    /// Does a user action, if it can still be done.
    ///
    /// @param chatId    The chat, which the user must own.
    /// @param messageId The tool result message the action is in.
    /// @param actionId  The action's id.
    /// @return What happened.
    public AiUserActionResult doUserAction(final int chatId, final int messageId, final String actionId) {
        return doUserAction(chatId, messageId, actionId, null);
    }

    /// Does a user action, if it can still be done, leaving out the parts of a proposed code change the user
    /// rejected in its review.
    ///
    /// @param chatId          The chat, which the user must own.
    /// @param messageId       The tool result message the action is in.
    /// @param actionId        The action's id.
    /// @param rejectedChanges For a proposed code change, the parts the user rejected, by their index among the
    ///                        change's changed blocks, comma separated; null or blank for none.
    /// @return What happened.
    public AiUserActionResult doUserAction(final int chatId,
                                           final int messageId,
                                           final String actionId,
                                           final String rejectedChanges) {
        aiService.verifyOwnership(chatId);
        final AiChatMessage message = findMessage(chatId, messageId);
        final ToolResultRecord result = message == null
                ? null
                : read(message.getMessage());
        final UserActionRecord action = result == null
                ? null
                : find(result, actionId);
        if (action == null) {
            return new AiUserActionResult(false, NOT_IN_CHAT, null);
        }
        if (action.status() != Status.PENDING) {
            return new AiUserActionResult(false, notPending(action), null);
        }
        if (System.currentTimeMillis() > action.expiresMs()) {
            return new AiUserActionResult(false, "This button has expired. Ask again for an up-to-date one.", null);
        }
        // The card greys a button out while a step of the card it says comes first isn't done; a click from
        // elsewhere (an older page, another tab) is refused here too.
        final List<String> notDone = UserActions.stepsNotDone(action, NullSafe.list(result.userActions()));
        if (!notDone.isEmpty()) {
            return AiUserActionResult.stillPending("Do first: " + String.join("; ", notDone) + ".");
        }
        final Set<Integer> rejected;
        try {
            rejected = parseRejected(rejectedChanges);
        } catch (final NumberFormatException e) {
            return new AiUserActionResult(false, "The rejected parts of the change weren't understood.", null);
        }
        if (!rejected.isEmpty() && !isCodeChange(action)
            && !UserActions.CREATE_INSTRUCTIONS.equals(action.action())) {
            return new AiUserActionResult(false, "Only a proposed code change can be applied in part.", null);
        }

        return switch (action.action()) {
            case UserActions.OPEN_DOCUMENT -> openDocument(chatId, action);
            case UserActions.ENABLE_PROCESSOR_FILTER, UserActions.DISABLE_PROCESSOR_FILTER ->
                changeFilter(chatId, message, result, action);
            case UserActions.CREATE_QUERY -> createQuery(chatId, action);
            case UserActions.CREATE_DICTIONARY -> createDictionary(chatId, action);
            case UserActions.CREATE_DASHBOARD -> createDashboard(chatId, action);
            case UserActions.CREATE_VISUALISATION -> createVisualisation(chatId, action);
            case UserActions.CREATE_VISUALISATIONS -> createVisualisations(chatId, action);
            case UserActions.CREATE_EXTRACTION_PIPELINE -> createExtraction(chatId, action);
            case UserActions.CREATE_TIMELINE_DASHBOARD -> createTimelineDashboard(chatId, action);
            case UserActions.CHANGE_EXTRACTION_PIPELINE -> changeExtraction(chatId, action);
            case UserActions.APPLY_CODE_CHANGE, UserActions.APPLY_QUERY_CHANGE,
                 UserActions.APPLY_DOCUMENTATION_CHANGE, UserActions.APPLY_DICTIONARY_CHANGE -> applyCodeChange(
                    chatId, message, result, action, rejected);
            case UserActions.APPLY_DASHBOARD_CHANGE -> applyDashboardChange(chatId, message, result, action);
            case UserActions.CREATE_INSTRUCTIONS -> createInstructions(chatId, message, result, action, rejected);
            // Only shown, for the cluster admin to copy: Stroom never runs these, its Done only says it was run.
            case UserActions.ELASTICSEARCH_REQUEST -> requestRun(chatId, message, result, action);
            default -> new AiUserActionResult(false, "Stroom does not run this action.", null);
        };
    }

    /// Brings a card's steps up to date with what is already done in Stroom, as the card is first drawn, so a step
    /// done since it was offered is not shown as one for the user to take: a filter's step whose filter is already
    /// in the state it wants ([UserActions#alreadyDone]), and an Elasticsearch drop whose cluster has nothing of
    /// that name ([UserActions#notNeeded]), are marked DONE, looked up as the user. Only pending steps that haven't
    /// expired are looked at. The model is told with a steer message when any step changed.
    ///
    /// @param chatId    The chat, which the user must own.
    /// @param messageId The tool result message the card is of.
    /// @return The message as it now is, or null if it is not a tool result in the chat.
    public AiChatMessage refreshUserActions(final int chatId, final int messageId) {
        aiService.verifyOwnership(chatId);
        final long nowMs = System.currentTimeMillis();
        final CardUpdate update = updateCard(chatId, messageId, action -> {
            if (action.status() != Status.PENDING || nowMs > action.expiresMs()) {
                return action;
            }
            return userActions.alreadyDone(action)
                    .or(() -> userActions.notNeeded(action))
                    .map(outcome -> action.withStatus(Status.DONE, outcome))
                    .orElse(action);
        });
        if (!update.changed().isEmpty()) {
            final List<String> steps = update.changed().stream()
                    .map(action -> action.label() + " (" + action.outcome() + ")")
                    .toList();
            // So the model knows on its next turn (or now, if it is working).
            aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, "(Stroom checked the steps card as it was "
                    + "shown) Already done in Stroom, so no longer steps for me: " + String.join("; ", steps));
        }
        return update.message();
    }

    /// Hides a card the user dismissed: each pending step is marked DISMISSED, "Left to you.", so its button is gone
    /// and the card no longer waits for them. Nothing is done in Stroom. The dismissal is audited; the model is told
    /// only that the card's steps weren't taken from it, never that the user is taking the task over, and nothing
    /// for a card of links only.
    ///
    /// @param chatId    The chat, which the user must own.
    /// @param messageId The tool result message the card is of.
    /// @return The message as it now is, or null if it is not a tool result in the chat.
    public AiChatMessage dismissUserActions(final int chatId, final int messageId) {
        aiService.verifyOwnership(chatId);
        final CardUpdate update = updateCard(chatId, messageId, action -> action.status() == Status.PENDING
                ? action.withStatus(Status.DISMISSED, LEFT_TO_YOU)
                : action);
        if (!update.changed().isEmpty()) {
            final List<String> steps = update.changed().stream()
                    .map(UserActionRecord::label)
                    .toList();
            auditLog.userAction(ToolSession.chat(chatId), DISMISS_COMMAND, "Dismissed the steps card, leaving to the "
                    + "user: " + String.join("; ", steps), LEFT_TO_YOU, true);
            // Dismissing only hides the card: never a request to stop the task. A card of links only says nothing to
            // the model; one with steps says only that they weren't taken from the card.
            final boolean linksOnly = update.changed().stream()
                    .allMatch(action -> UserActions.OPEN_DOCUMENT.equals(action.action()));
            if (!linksOnly) {
                aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, "I hid the steps card without using its "
                        + "buttons (" + String.join("; ", steps) + "). This doesn't change the task.");
            }
        }
        return update.message();
    }

    /// Writes the search extraction a `create_extraction_pipeline` button proposed (its XSLT and pipeline), with the
    /// name and folder the user chose, or the change to a table's extraction pipeline a `change_extraction_pipeline`
    /// button proposed (its XSLT, in place), once the user has chosen the name and folder, or written the change
    /// they were shown, as the user. Nothing else is written: the hash of what was prepared when the button was
    /// clicked must be that of what would be written now. The
    /// button is claimed first, so it writes once; if the write fails, it can be used again. The browser then sets
    /// the table up, unsaved.
    ///
    /// @param chatId    The chat, which the user must own.
    /// @param messageId The tool result message the action is in.
    /// @param actionId  The action's id.
    /// @param request   The name and folder the user chose, and the hash of what was prepared.
    /// @return What happened: the new pipeline and the table's changes, or why nothing was written.
    public AiWriteExtractionResult writeExtraction(final int chatId,
                                                   final int messageId,
                                                   final String actionId,
                                                   final AiWriteExtractionRequest request) {
        aiService.verifyOwnership(chatId);
        final AiChatMessage message = findMessage(chatId, messageId);
        final ToolResultRecord result = message == null
                ? null
                : read(message.getMessage());
        final UserActionRecord action = result == null
                ? null
                : find(result, actionId);
        if (action == null || !(UserActions.CREATE_EXTRACTION_PIPELINE.equals(action.action())
                                || UserActions.CHANGE_EXTRACTION_PIPELINE.equals(action.action()))) {
            return AiWriteExtractionResult.failed(NOT_IN_CHAT);
        }
        final boolean change = UserActions.CHANGE_EXTRACTION_PIPELINE.equals(action.action());
        if (action.status() != Status.PENDING) {
            return AiWriteExtractionResult.failed(notPending(action));
        }
        if (System.currentTimeMillis() > action.expiresMs()) {
            return AiWriteExtractionResult.failed("This button has expired. Ask again for an up-to-date one.");
        }
        final String target = "the extraction of " + describeDoc(action);
        if (action.doc() == null || lookup.find(action.doc()).isEmpty()) {
            final String problem = "The dashboard no longer exists, or you cannot see it.";
            auditLog.processed(ToolSession.chat(chatId), action.doc(), WRITE_EXTRACTION_COMMAND, target, problem,
                    false);
            return AiWriteExtractionResult.failed(problem);
        }
        final ExtractionPlan plan;
        try {
            plan = ExtractionPlan.fromJson(action.request());
        } catch (final IllegalArgumentException e) {
            return AiWriteExtractionResult.failed(e.getMessage());
        }
        // Claimed before anything is written, so a second click writes nothing; the other button offered for the
        // same extraction (a change in place, or a new pipeline) with it, so only one is used.
        final String claimed = update(message, otherExtractionsUsed(result, action), action.withStatus(Status.DONE,
                change
                        ? CHANGED_EXTRACTION
                        : WROTE_EXTRACTION));
        if (claimed == null) {
            return AiWriteExtractionResult.failed("This has already been done.");
        }
        final ExtractionActions.Written written;
        try {
            written = change
                    ? extractionActions.writeChange(action.doc(), plan, NullSafe.get(request,
                    AiWriteExtractionRequest::getContentHash), ToolSession.chat(chatId))
                    : extractionActions.write(action.doc(), plan, request, ToolSession.chat(chatId));
        } catch (final RuntimeException e) {
            final String problem = e instanceof IllegalStateException
                    ? e.getMessage()
                    : "The extraction couldn't be written: " + NullSafe.nonBlankStringElse(e.getMessage(),
                            e.getClass().getSimpleName());
            if (!(e instanceof IllegalStateException)) {
                LOGGER.error(() -> LogUtil.message("Unable to write the extraction of {}", target), e);
            }
            // So the button can be used again.
            release(chatId, messageId, actionId, claimed, message.getMessage());
            auditLog.processed(ToolSession.chat(chatId), action.doc(), WRITE_EXTRACTION_COMMAND, target, problem,
                    false);
            return AiWriteExtractionResult.failed(problem);
        }
        final String fields = String.join(", ", plan.fields().stream().map(ExtractionField::name).toList());
        if (change) {
            auditLog.processed(ToolSession.chat(chatId), written.xslt(), WRITE_EXTRACTION_COMMAND, target,
                    "Changed XSLT '" + written.xslt().getName() + "' of pipeline '" + written.pipeline().getName()
                    + "' in place, with " + fields, true);
            aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, "(With a button in the chat) I confirmed "
                                                                         + "the change: Stroom changed XSLT '"
                                                                         + written.xslt().getName() + "' of pipeline '"
                                                                         + written.pipeline().getName()
                                                                         + "' in place, with " + fields
                                                                         + ", and added any new columns to table '"
                                                                         + plan.component() + "', unsaved.");
            return new AiWriteExtractionResult(true, CHANGED_EXTRACTION, written.pipeline(), written.tableChanges());
        }
        auditLog.processed(ToolSession.chat(chatId), written.xslt(), WRITE_EXTRACTION_COMMAND, target,
                "Created XSLT '" + written.xslt().getName() + "', extracting " + fields, true);
        auditLog.processed(ToolSession.chat(chatId), written.pipeline(), WRITE_EXTRACTION_COMMAND, target,
                "Created pipeline '" + written.pipeline().getName() + "' using XSLT '" + written.xslt().getName()
                + "'", true);
        // So the model knows on its next turn (or now, if it is working).
        aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, "(With a button in the chat) I created the "
                                                                     + "extraction: Stroom wrote XSLT and pipeline '"
                                                                     + written.pipeline().getName() + "' ("
                                                                     + written.pipeline().getUuid() + "), "
                                                                     + "extracting " + fields + ", and set table '"
                                                                     + plan.component() + "' to use it, unsaved.");
        return new AiWriteExtractionResult(true, WROTE_EXTRACTION, written.pipeline(), written.tableChanges());
    }

    /// Records that the user undid a proposed code change they had applied to a stepping element's editor with a
    /// button in the chat, if they may still edit the element's document. The browser puts the editor's previous
    /// text back once this says it may; nothing is saved. The button can then be used to apply the change again.
    ///
    /// @param chatId    The chat, which the user must own.
    /// @param messageId The tool result message the action is in.
    /// @param actionId  The action's id.
    /// @return What happened.
    public AiUserActionResult undoUserAction(final int chatId, final int messageId, final String actionId) {
        aiService.verifyOwnership(chatId);
        final AiChatMessage message = findMessage(chatId, messageId);
        final ToolResultRecord result = message == null
                ? null
                : read(message.getMessage());
        final UserActionRecord action = result == null
                ? null
                : find(result, actionId);
        if (action == null) {
            return new AiUserActionResult(false, NOT_IN_CHAT, null);
        }
        if (UserActions.APPLY_DASHBOARD_CHANGE.equals(action.action()) && action.status() == Status.DONE) {
            return undoDashboardChange(chatId, message, result, action);
        }
        if (!isCodeChange(action) || action.status() != Status.DONE) {
            return new AiUserActionResult(false, "There is no applied change to undo.", null);
        }
        final String target = describeTarget(action);
        if (!lookup.canEdit(action.doc())) {
            final String problem = "You don't have permission to edit " + describeDoc(action) + ", so the change "
                                   + "can't be undone here. Use Ctrl+Z in the editor.";
            auditLog.processed(ToolSession.chat(chatId), action.doc(), command(action, true), target, problem, false);
            return new AiUserActionResult(false, problem, null);
        }
        final String outcome = "Undid the applied change, not saved";
        if (update(message, result, action.withStatus(Status.PENDING, outcome)) == null) {
            return new AiUserActionResult(false, "This has already changed. Try again.", null);
        }
        auditLog.processed(ToolSession.chat(chatId), action.doc(), command(action, true), target,
                "Undid an applied change: " + lineCounts(action), true);
        aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, "(With a button in the chat) I undid the "
                                                                     + "proposed change I had applied to "
                                                                     + target + ". Nothing was saved.");
        return new AiUserActionResult(true, outcome, null);
    }

    private AiUserActionResult openDocument(final int chatId, final UserActionRecord action) {
        // Opening a document changes nothing, so the button can be used again.
        final Optional<?> found = action.doc() == null
                ? Optional.empty()
                : lookup.find(action.doc());
        if (found.isEmpty()) {
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), "Not found", false);
            return new AiUserActionResult(false, "The document no longer exists, or you cannot see it.", null);
        }
        auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), "Opened", true);
        return new AiUserActionResult(true, null, action.doc());
    }

    /// Lets the browser open Stroom's New Query dialog with the suggested name, if the user may still run the
    /// query. Nothing is created here: the user creates the query in the dialog, which checks their permission to
    /// create it in the folder they choose and logs it as Stroom logs any new document. As it changes nothing, the
    /// button can be used again (e.g. after the dialog was cancelled).
    private AiUserActionResult createQuery(final int chatId, final UserActionRecord action) {
        if (action.request() == null || lookup.usableDataSource(action.request()).isEmpty()) {
            final String problem = "The query's data source no longer exists, or you can't use it.";
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), problem, false);
            return new AiUserActionResult(false, problem, null);
        }
        auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), "Opened the New Query dialog",
                true);
        return new AiUserActionResult(true, null, null, action.name(), action.request());
    }

    /// Lets the browser open Stroom's New Dictionary dialog with the suggested name, giving it the words to put in the
    /// dictionary once the user creates it. Nothing is created here: the user creates the dictionary in the dialog,
    /// which checks their permission to create it in the folder they choose and logs it as Stroom logs any new
    /// document. As it changes nothing, the button can be used again (e.g. after the dialog was cancelled).
    private AiUserActionResult createDictionary(final int chatId, final UserActionRecord action) {
        if (NullSafe.isBlankString(action.request()) || NullSafe.isBlankString(action.name())) {
            final String problem = "The dictionary's words are missing.";
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), problem, false);
            return new AiUserActionResult(false, problem, null);
        }
        auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(),
                "Opened the New Dictionary dialog", true);
        return AiUserActionResult.createDictionary(action.name(), action.request());
    }

    /// Lets the browser open Stroom's New Dashboard dialog with the suggested name, giving it the dashboard's
    /// settings, built again from the query now, if the user may still run the query. Nothing is created here: the
    /// user creates the dashboard in the dialog, which checks their permission to create it in the folder they
    /// choose and logs it as Stroom logs any new document. As it changes nothing, the button can be used again
    /// (e.g. after the dialog was cancelled).
    private AiUserActionResult createDashboard(final int chatId, final UserActionRecord action) {
        if (action.request() == null || action.newDashboard() == null
            || lookup.usableDataSource(action.request()).isEmpty()) {
            final String problem = "The query's data source no longer exists, or you can't use it.";
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), problem, false);
            return new AiUserActionResult(false, problem, null);
        }
        final DashboardBuilder.Built built;
        try {
            built = dashboardBuilder.build(action.name(), action.request(), action.newDashboard().queryType(),
                    action.newDashboard().preview());
        } catch (final IllegalArgumentException e) {
            final String problem = "The dashboard can no longer be built from the query: " + e.getMessage();
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), problem, false);
            return new AiUserActionResult(false, problem, null);
        }
        auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(),
                "Opened the New Dashboard dialog", true);
        return AiUserActionResult.createDashboard(action.name(), built.config());
    }

    /// Writes the timeline a `create_timeline_dashboard` button offered as a CSV Data Connection, with its timeline
    /// chart's Visualisation, in the folder the user chose, as the user (Stroom checks their permission to create, or
    /// edit, each, and logs each as it logs any document written), then lets the browser open Stroom's New Dashboard
    /// dialog in that folder with the settings of a dashboard of them. The button stays usable, as the user may
    /// cancel the dialog: a second click rewrites the same documents. Each build gets its own (an earlier build's are
    /// left for the dashboards built on them), numbered where its name is taken ([TimelineDashboards]).
    private AiUserActionResult createTimelineDashboard(final int chatId, final UserActionRecord action) {
        final String target = "the timeline in " + describeDoc(action);
        final TimelineDashboards.Written written;
        try {
            written = timelineDashboards.write(chatId, action.doc(), action.name(),
                    TimelineDashboardPlan.fromJson(action.request()));
        } catch (final IllegalArgumentException | IllegalStateException e) {
            auditLog.processed(ToolSession.chat(chatId), action.doc(), WRITE_TIMELINE_COMMAND, target,
                    e.getMessage(), false);
            return new AiUserActionResult(false, e.getMessage(), null);
        }
        final String wrote = (written.rewritten() == null
                ? "Created"
                : "Rewrote") + " Data Connection '" + written.dataConnection().getName() + "' ("
                             + written.dataConnection().getUuid() + ") and its timeline chart, Visualisation '"
                             + written.visualisation().getName() + "'"
                             + (written.events() != null
                ? ", with Data Connection '" + written.events().getName() + "' of its events, which the dashboard's "
                  + "table lists a clicked bar's from"
                : "")
                             + (written.eventsProblem() != null
                ? " (its events couldn't be written beside it, so the dashboard's table lists the timeline's own "
                  + "rows: " + written.eventsProblem() + ")"
                : "");
        auditLog.processed(ToolSession.chat(chatId), written.dataConnection(), WRITE_TIMELINE_COMMAND, target,
                wrote, true);
        // So the model knows on its next turn (or now, if it is working).
        aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, "(With a button in the chat) I wrote the "
                                                                     + "timeline to " + describeDoc(action)
                                                                     + ": " + wrote + ". Stroom opened the New "
                                                                     + "Dashboard dialog for a dashboard of them.");
        return AiUserActionResult.createDashboard(written.dataConnection().getName(), written.config(),
                written.folder());
    }

    /// Lets the browser open Stroom's New Visualisation dialog with the suggested name in the dashboard's (or
    /// query's) folder, giving it the Visualisation's settings, built again from the plan now, and puts the ECharts
    /// adapter in place if it isn't. The user creates the Visualisation in the dialog, which checks their
    /// permission to create it in the folder they choose; the browser then adds it to the dashboard (or the
    /// query's `show` clause), unsaved. As it creates nothing the user sees, the button can be used again.
    /// A chart replacing one Stroom AI generated has its Visualisation rewritten and renamed here instead, if the
    /// user may edit it, and the browser shows it in the same vis component; using the button again writes the
    /// same chart again.
    private AiUserActionResult createVisualisation(final int chatId, final UserActionRecord action) {
        if (action.request() == null || action.doc() == null || lookup.find(action.doc()).isEmpty()) {
            final String problem = "The dashboard or query no longer exists, or you can't see it.";
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), problem, false);
            return new AiUserActionResult(false, problem, null);
        }
        final AiCreateVisualisation create;
        try {
            create = visualisationActions.prepare(action.doc(), action.name(), action.request());
        } catch (final IllegalStateException e) {
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), e.getMessage(), false);
            return new AiUserActionResult(false, e.getMessage(), null);
        }
        auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(),
                create.getReplaced() != null
                        ? "Rewrote Visualisation '" + create.getReplaced().getName() + "' for the new chart"
                        : "Opened the New Visualisation dialog", true);
        return AiUserActionResult.createVisualisation(create);
    }

    /// Prepares what a proposed search extraction would write, for the browser to have written once the user chooses
    /// its name and folder. Nothing is written here (see [#writeExtraction]), so the button can be used again (e.g.
    /// if the user cancels the New dialog).
    private AiUserActionResult createExtraction(final int chatId, final UserActionRecord action) {
        if (action.request() == null || action.doc() == null || lookup.find(action.doc()).isEmpty()) {
            final String problem = "The dashboard no longer exists, or you can't see it.";
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), problem, false);
            return new AiUserActionResult(false, problem, null);
        }
        final AiCreateExtraction create;
        try {
            create = extractionActions.prepare(action.doc(), action.name(), ExtractionPlan.fromJson(action.request()),
                    ToolSession.chat(chatId));
        } catch (final IllegalArgumentException | IllegalStateException e) {
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), e.getMessage(), false);
            return new AiUserActionResult(false, e.getMessage(), null);
        }
        auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(),
                "Prepared what would be written, for the user to name", true);
        return AiUserActionResult.createExtraction(create);
    }

    /// Shows the user a change to a dashboard table's extraction pipeline in place, to confirm: its XSLT changed, as a
    /// diff, and the other documents that use it. Nothing is written until they confirm it (see [#writeExtraction]),
    /// so the button stays pending.
    private AiUserActionResult changeExtraction(final int chatId, final UserActionRecord action) {
        if (action.request() == null || action.doc() == null || lookup.find(action.doc()).isEmpty()) {
            final String problem = "The dashboard no longer exists, or you can't see it.";
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), problem, false);
            return new AiUserActionResult(false, problem, null);
        }
        final AiChangeExtraction changeExtraction;
        try {
            changeExtraction = extractionActions.prepareChange(action.doc(), ExtractionPlan.fromJson(
                    action.request()), ToolSession.chat(chatId));
        } catch (final IllegalArgumentException | IllegalStateException e) {
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), e.getMessage(), false);
            return new AiUserActionResult(false, e.getMessage(), null);
        }
        auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(),
                "Showed the change that would be written, to confirm", true);
        return AiUserActionResult.changeExtraction(changeExtraction);
    }

    /// Lets the browser create several planned charts: each one's Visualisation settings, built again from its plan
    /// now, with the ECharts adapter put in place if it isn't. The browser asks the user for one folder, creates a
    /// Visualisation for each there (checking their permission to create in it), and adds them to the dashboard,
    /// unsaved. As it creates nothing the user sees, the button can be used again.
    private AiUserActionResult createVisualisations(final int chatId, final UserActionRecord action) {
        if (action.request() == null || action.doc() == null || lookup.find(action.doc()).isEmpty()) {
            final String problem = "The dashboard no longer exists, or you can't see it.";
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), problem, false);
            return new AiUserActionResult(false, problem, null);
        }
        final List<AiCreateVisualisation> creates = new ArrayList<>();
        try {
            for (final Object item : JsonUtil.readValue(action.request(), List.class)) {
                final Map<?, ?> chart = (Map<?, ?>) item;
                creates.add(visualisationActions.prepare(action.doc(), String.valueOf(chart.get("name")),
                        String.valueOf(chart.get("plan"))));
            }
        } catch (final IllegalStateException | ClassCastException e) {
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), e.getMessage(), false);
            return new AiUserActionResult(false, e.getMessage(), null);
        }
        auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(),
                "Asked where to create " + creates.size() + " Visualisations", true);
        return AiUserActionResult.createVisualisations(creates);
    }

    /// Lets the browser apply a proposed code change to a stepping element's editor, unsaved, if the user may edit
    /// the element's document (as editing it by hand needs). The button is claimed first, so it applies once; it
    /// is put back if the change is undone. Nothing is saved: a later Save is logged by the document's own Save.
    private AiUserActionResult applyCodeChange(final int chatId,
                                               final AiChatMessage message,
                                               final ToolResultRecord result,
                                               final UserActionRecord action,
                                               final Set<Integer> rejected) {
        final String target = describeTarget(action);
        final String command = command(action, false);
        if (action.doc() == null || action.codeChange() == null || lookup.find(action.doc()).isEmpty()) {
            final String problem = "The document no longer exists, or you cannot see it.";
            auditLog.processed(ToolSession.chat(chatId), action.doc(), command, target, problem, false);
            return new AiUserActionResult(false, problem, null);
        }
        if (!lookup.canEdit(action.doc())) {
            final String problem = "You don't have permission to edit " + describeDoc(action)
                                   + ", so the change can't be applied.";
            auditLog.processed(ToolSession.chat(chatId), action.doc(), command, target, problem, false);
            return new AiUserActionResult(false, problem, null);
        }
        if (isStaleDocumentation(action)) {
            auditLog.processed(ToolSession.chat(chatId), action.doc(), command, target, DOCUMENTATION_CHANGED,
                    false);
            return new AiUserActionResult(false, DOCUMENTATION_CHANGED, null);
        }
        final LineDiffResult proposed = LineDiff.diff(action.codeChange().baseCode(), action.request());
        final int parts = proposed.getChangedBlocks().size();
        if (rejected.stream().anyMatch(index -> index < 0 || index >= parts)) {
            return new AiUserActionResult(false, "The rejected parts aren't parts of this change.", null);
        }
        if (!rejected.isEmpty() && rejected.size() >= parts) {
            return new AiUserActionResult(false, "Every part of the change was rejected, so there is nothing to "
                                                 + "apply.", null);
        }
        if (rejected.isEmpty()) {
            if (update(message, result, action.withStatus(Status.DONE, APPLIED)) == null) {
                return new AiUserActionResult(false, "This has already been done.", null);
            }
            auditLog.processed(ToolSession.chat(chatId), action.doc(), command, target,
                    "Applied a proposed change, not saved: " + lineCounts(action), true);
            // So the model knows on its next turn (or now, if it is working).
            aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, "(With a button in the chat) I applied the "
                                                                         + "proposed change to " + target + " ("
                                                                         + lineCounts(action) + "). It is not "
                                                                         + "saved.");
            return new AiUserActionResult(true, APPLIED, null);
        }

        // Worked out here, as the browser does, so what is recorded is what the user applied.
        final String baseCode = action.codeChange().baseCode();
        final LineDiffResult applied = LineDiff.diff(baseCode,
                proposed.withChangesExcept(rejected, LineDiff.lineSeparatorOf(baseCode)));
        final String counts = "+" + applied.getAddedLineCount() + " −" + applied.getRemovedLineCount()
                              + " lines, " + (parts - rejected.size()) + " of " + parts + " parts";
        final String outcome = APPLIED + " (" + (parts - rejected.size()) + " of " + parts + " parts)";
        if (update(message, result, action.withStatus(Status.DONE, outcome)) == null) {
            return new AiUserActionResult(false, "This has already been done.", null);
        }
        auditLog.processed(ToolSession.chat(chatId), action.doc(), command, target,
                "Applied part of a proposed change, not saved: " + counts, true);
        aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, "(With a button in the chat) I applied part of "
                                                                     + "the proposed change to " + target + " ("
                                                                     + counts + "). It is not saved. I rejected "
                                                                     + "these parts, so they weren't applied:\n"
                                                                     + describeParts(proposed, rejected));
        return new AiUserActionResult(true, outcome, null);
    }

    /// @param rejectedChanges The rejected parts, comma separated, or null.
    /// @return Them, by index.
    /// @throws NumberFormatException if one isn't a number.
    static Set<Integer> parseRejected(final String rejectedChanges) {
        final Set<Integer> rejected = new TreeSet<>();
        if (NullSafe.isBlankString(rejectedChanges)) {
            return rejected;
        }
        for (final String part : rejectedChanges.split(",")) {
            if (!part.isBlank()) {
                rejected.add(Integer.parseInt(part.strip()));
            }
        }
        return rejected;
    }

    /// @return Each rejected part of a change, as the lines it would have removed and added, for the model.
    static String describeParts(final LineDiffResult diff, final Set<Integer> rejected) {
        final StringBuilder sb = new StringBuilder();
        final List<DiffBlock> blocks = diff.getChangedBlocks();
        for (final int index : rejected) {
            final DiffBlock block = blocks.get(index);
            sb.append("- Part ").append(index + 1).append(", at line ").append(block.getOldFrom() + 1);
            if (isFinalLineBreak(diff, block)) {
                sb.append(": the ").append(block.getOldCount() > 0
                        ? "removal"
                        : "addition").append(" of the final line break\n");
                continue;
            }
            sb.append(":\n");
            appendLines(sb, "-", diff.getOldLines().subList(block.getOldFrom(), block.getOldTo()));
            appendLines(sb, "+", diff.getNewLines().subList(block.getNewFrom(), block.getNewTo()));
        }
        return sb.toString().stripTrailing();
    }

    // A part that only removes or adds the empty last line: the text's final line break.
    private static boolean isFinalLineBreak(final LineDiffResult diff, final DiffBlock block) {
        if (block.getOldCount() == 1 && block.getNewCount() == 0) {
            return block.getOldTo() == diff.getOldLines().size() && diff.getOldLines().getLast().isEmpty();
        }
        if (block.getOldCount() == 0 && block.getNewCount() == 1) {
            return block.getNewTo() == diff.getNewLines().size() && diff.getNewLines().getLast().isEmpty();
        }
        return false;
    }

    private static void appendLines(final StringBuilder sb, final String prefix, final List<String> lines) {
        lines.stream()
                .limit(MAX_DESCRIBED_LINES)
                .forEach(line -> sb.append("  ").append(prefix).append(' ').append(line).append('\n'));
        if (lines.size() > MAX_DESCRIBED_LINES) {
            sb.append("  ").append(prefix).append(" … and ").append(lines.size() - MAX_DESCRIBED_LINES)
                    .append(" more line(s)\n");
        }
    }

    /// Lets the browser apply a proposed change to a dashboard table, unsaved, if the user may edit the dashboard
    /// (as changing it by hand needs). The browser applies it on top of the dashboard as it then is, changes made
    /// since the proposal included, refusing only what it can't find again or a query expression changed since.
    /// The button is claimed first, so it applies once. Nothing is saved here or after.
    private AiUserActionResult applyDashboardChange(final int chatId,
                                                    final AiChatMessage message,
                                                    final ToolResultRecord result,
                                                    final UserActionRecord action) {
        final DashboardChange change = action.dashboardChange();
        final String target = change == null
                ? describeDoc(action)
                : "table '" + change.component() + "' on " + describeDoc(action);
        final String operations = change == null
                ? ""
                : String.join("; ", NullSafe.list(change.changes()));
        if (action.doc() == null || change == null || lookup.find(action.doc()).isEmpty()) {
            final String problem = "The dashboard no longer exists, or you cannot see it.";
            auditLog.processed(ToolSession.chat(chatId), action.doc(), APPLY_DASHBOARD_COMMAND, target, problem, false);
            return new AiUserActionResult(false, problem, null);
        }
        if (!lookup.canEdit(action.doc())) {
            final String problem = "You don't have permission to edit " + describeDoc(action)
                                   + ", so the change can't be applied.";
            auditLog.processed(ToolSession.chat(chatId), action.doc(), APPLY_DASHBOARD_COMMAND, target, problem, false);
            return new AiUserActionResult(false, problem, null);
        }
        // Charts generated before a setting the change uses was added are given it first, as the browser's dashboard
        // reads the Visualisation's settings for the controls it may set. What they show is kept; this is saved.
        for (final DocRef chart : NullSafe.list(change.charts())) {
            final String problem = visualisationActions.updateSettings(chart);
            auditLog.processed(ToolSession.chat(chatId), chart, APPLY_DASHBOARD_COMMAND,
                    "Visualisation '" + chart.getName() + "' for " + target,
                    problem == null
                            ? "Gave it the settings added to Stroom since it was generated, saved"
                            : problem,
                    problem == null);
            if (problem != null) {
                return new AiUserActionResult(false, problem, null);
            }
        }
        if (update(message, result, action.withStatus(Status.DONE, APPLIED_DASHBOARD)) == null) {
            return new AiUserActionResult(false, "This has already been done.", null);
        }
        auditLog.processed(ToolSession.chat(chatId), action.doc(), APPLY_DASHBOARD_COMMAND, target + ": " + operations,
                "Applied a proposed change, not saved: " + operations, true);
        // So the model knows on its next turn (or now, if it is working).
        aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, "(With a button in the chat) I applied the "
                                                                     + "proposed change to " + target + " ("
                                                                     + operations + "). It is not saved.");
        return new AiUserActionResult(true, APPLIED_DASHBOARD, null);
    }

    /// Records that the user undid a proposed dashboard change they had applied, if they may still edit the
    /// dashboard. The browser puts the table back as it was once this says it may; nothing is saved. The button
    /// can then be used to apply the change again.
    private AiUserActionResult undoDashboardChange(final int chatId,
                                                   final AiChatMessage message,
                                                   final ToolResultRecord result,
                                                   final UserActionRecord action) {
        final DashboardChange change = action.dashboardChange();
        final String target = change == null
                ? describeDoc(action)
                : "table '" + change.component() + "' on " + describeDoc(action);
        if (action.doc() == null || !lookup.canEdit(action.doc())) {
            final String problem = "You don't have permission to edit " + describeDoc(action) + ", so the change "
                                   + "can't be undone here. Close the dashboard without saving to go back.";
            auditLog.processed(ToolSession.chat(chatId), action.doc(), UNDO_DASHBOARD_COMMAND, target, problem, false);
            return new AiUserActionResult(false, problem, null);
        }
        final String outcome = "Undid the applied change, not saved";
        if (update(message, result, action.withStatus(Status.PENDING, outcome)) == null) {
            return new AiUserActionResult(false, "This has already changed. Try again.", null);
        }
        auditLog.processed(ToolSession.chat(chatId), action.doc(), UNDO_DASHBOARD_COMMAND, target,
                "Undid an applied change: " + String.join("; ", NullSafe.list(NullSafe.get(change,
                        DashboardChange::changes))), true);
        aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, "(With a button in the chat) I undid the "
                                                                     + "proposed change I had applied to "
                                                                     + target + ". Nothing was saved.");
        return new AiUserActionResult(true, outcome, null);
    }

    private static String describeDoc(final UserActionRecord action) {
        final DocRef doc = action.doc();
        return doc == null
                ? "the document"
                : doc.getType() + " '" + NullSafe.nonBlankStringElse(doc.getName(), doc.getUuid()) + "'";
    }

    /// Creates the standing instructions doc (AGENTS) a `create_instructions` button proposed for a folder, with the
    /// parts of it the user kept, and saves it, as the user: creating it checks their permission to create in the
    /// folder, and logs it as any new document is. Refused if the folder has one by now, as the proposal was
    /// written for a folder with none.
    private AiUserActionResult createInstructions(final int chatId,
                                                  final AiChatMessage message,
                                                  final ToolResultRecord result,
                                                  final UserActionRecord action,
                                                  final Set<Integer> rejected) {
        final boolean skills = SkillDoc.DOC_NAME.equals(action.name());
        final String target = (skills
                ? "skills (" + SkillDoc.DOC_NAME + ") in "
                : "standing instructions in ") + describeDoc(action);
        final String command = skills
                ? CREATE_SKILLS_COMMAND
                : CREATE_INSTRUCTIONS_COMMAND;
        if (action.doc() == null || lookup.find(action.doc()).isEmpty()) {
            final String problem = "The folder no longer exists, or you cannot see it.";
            auditLog.processed(ToolSession.chat(chatId), action.doc(), command, target, problem,
                    false);
            return new AiUserActionResult(false, problem, null);
        }
        if ((skills
                ? lookup.skillsIn(action.doc())
                : lookup.instructionsIn(action.doc())).isPresent()) {
            final String problem = skills
                    ? "The folder has a skills doc (SKILLS) now, so this can't create one: ask for the change to be "
                      + "proposed to that doc."
                    : "The folder has standing instructions (an AGENTS doc) now, so this can't create them: ask "
                      + "for the change to be proposed to that doc.";
            auditLog.processed(ToolSession.chat(chatId), action.doc(), command, target, problem,
                    false);
            return new AiUserActionResult(false, problem, null);
        }
        final LineDiffResult proposed = LineDiff.diff("", action.request());
        final int parts = proposed.getChangedBlocks().size();
        if (rejected.stream().anyMatch(index -> index < 0 || index >= parts)) {
            return new AiUserActionResult(false, "The rejected parts aren't parts of this change.", null);
        }
        if (!rejected.isEmpty() && rejected.size() >= parts) {
            return new AiUserActionResult(false, "Every part was rejected, so there is nothing to create.", null);
        }
        final String text = rejected.isEmpty()
                ? action.request()
                : proposed.withChangesExcept(rejected, "\n");
        final DocRef created;
        try {
            created = skills
                    ? lookup.createSkills(action.doc(), text)
                    : lookup.createInstructions(action.doc(), text);
        } catch (final RuntimeException e) {
            final String problem = (skills
                    ? "The skills doc couldn't be created: "
                    : "The standing instructions couldn't be created: ")
                                   + NullSafe.nonBlankStringElse(e.getMessage(), e.getClass().getSimpleName());
            auditLog.processed(ToolSession.chat(chatId), action.doc(), command, target, problem,
                    false);
            return new AiUserActionResult(false, problem, null);
        }
        if (update(message, result, action.withStatus(Status.DONE, CREATED)) == null) {
            LOGGER.warn(() -> "Created " + created + " but couldn't mark the button in chat " + chatId + " done");
        }
        auditLog.processed(ToolSession.chat(chatId), created, command, target,
                skills
                        ? "Created and saved the proposed skills doc"
                        : "Created and saved the proposed standing instructions", true);
        // So the model knows on its next turn (or now, if it is working).
        aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, "(With a button in the chat) I created the "
                                                                     + target + " and saved it.");
        return new AiUserActionResult(true, CREATED, created);
    }

    /// @return True for a change to code (a stepping element's, or an open Query's), to a document's documentation,
    /// or to an open Dictionary's words, that the user applies to an editor, unsaved, and can undo.
    private static boolean isCodeChange(final UserActionRecord action) {
        return UserActions.APPLY_CODE_CHANGE.equals(action.action())
               || UserActions.APPLY_QUERY_CHANGE.equals(action.action())
               || UserActions.APPLY_DOCUMENTATION_CHANGE.equals(action.action())
               || isDictionaryChange(action);
    }

    private static boolean isDictionaryChange(final UserActionRecord action) {
        return UserActions.APPLY_DICTIONARY_CHANGE.equals(action.action());
    }

    private static boolean isDocumentationChange(final UserActionRecord action) {
        return UserActions.APPLY_DOCUMENTATION_CHANGE.equals(action.action());
    }

    /// @return The command a code or documentation change is audited as.
    private static String command(final UserActionRecord action, final boolean undo) {
        if (isDocumentationChange(action)) {
            return undo
                    ? UNDO_DOCUMENTATION_COMMAND
                    : APPLY_DOCUMENTATION_COMMAND;
        }
        if (isDictionaryChange(action)) {
            return undo
                    ? UNDO_DICTIONARY_COMMAND
                    : APPLY_DICTIONARY_COMMAND;
        }
        return undo
                ? UNDO_COMMAND
                : APPLY_COMMAND;
    }

    /// @return True if a documentation change was proposed against the documentation as saved (rather than the
    /// tab's text as the user had it, which the browser checks) and that has since been saved with other text, or
    /// can no longer be read.
    private boolean isStaleDocumentation(final UserActionRecord action) {
        final CodeChange change = action.codeChange();
        if (!isDocumentationChange(action) || change.snapshotHash() != null) {
            return false;
        }
        return lookup.savedDocumentation(action.doc())
                .map(saved -> !change.baseHash().equals(sha256(saved)))
                .orElse(true);
    }

    /// @param text Some text.
    /// @return The SHA-256 of its UTF-8 bytes, as hex, as the proposing tools hash the text they proposed against.
    static String sha256(final String text) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static String describeTarget(final UserActionRecord action) {
        if (isDocumentationChange(action)) {
            return "the documentation of " + describeDoc(action);
        }
        if (isDictionaryChange(action)) {
            return "the words of " + describeDoc(action);
        }
        final CodeChange change = action.codeChange();
        if (change == null || change.pipeline() == null) {
            // A Query's, in its own tab.
            return describeDoc(action);
        }
        return describeDoc(action) + " in element '" + change.element() + "' of pipeline '"
               + NullSafe.nonBlankStringElse(NullSafe.get(change.pipeline(), DocRef::getName), "?")
               + "', while stepping";
    }

    private static String lineCounts(final UserActionRecord action) {
        final CodeChange change = action.codeChange();
        if (change == null) {
            return "no lines";
        }
        return "+" + change.added() + " −" + change.removed() + (isDictionaryChange(action)
                ? " words"
                : " lines");
    }

    private AiChatMessage findMessage(final int chatId, final int messageId) {
        return aiDao.getMessagesSince(chatId, messageId - 1).stream()
                .filter(m -> m.getId() == messageId && m.getMessageType() == AiMessageType.TOOL_RESULT)
                .findFirst()
                .orElse(null);
    }

    private AiUserActionResult changeFilter(final int chatId,
                                            final AiChatMessage message,
                                            final ToolResultRecord result,
                                            final UserActionRecord action) {
        final boolean enable = UserActions.ENABLE_PROCESSOR_FILTER.equals(action.action());
        // Enabled (or disabled) by hand in Stroom since: the step is done, so those after it can be taken.
        final Optional<String> already = userActions.alreadyDone(action);
        if (already.isPresent()) {
            return filterAlreadyDone(chatId, message, result, action, already.get());
        }
        final Optional<String> problem = userActions.recheck(action);
        if (problem.isPresent()) {
            update(message, result, action.withStatus(Status.FAILED, problem.get()));
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), problem.get(), false);
            return new AiUserActionResult(false, problem.get(), null);
        }

        // Claim the button first, so a second click (e.g. from another tab) does nothing.
        final String done = (enable
                ? "Enabled"
                : "Disabled") + " processor filter " + action.filterId() + ".";
        final String claimed = update(message, result, action.withStatus(Status.DONE, done));
        if (claimed == null) {
            return new AiUserActionResult(false, "This has already been done.", null);
        }
        try {
            processorFilterService.setEnabled(action.filterId(), enable);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to change processor filter " + action.filterId(), e);
            final String failed = "Unable to " + (enable
                    ? "enable"
                    : "disable") + " processor filter " + action.filterId() + ": " + e.getMessage();
            aiDao.compareAndSetMessageText(message.getId(), claimed,
                    JsonUtil.writeValueAsString(replace(result, action.withStatus(Status.FAILED, failed)), false));
            auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), failed, false);
            return new AiUserActionResult(false, failed, null);
        }
        auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), done, true);
        // So the model knows on its next turn (or now, if it is working).
        final String note = "(With a button in the chat) I " + (enable
                ? "enabled"
                : "disabled") + " processor filter " + action.filterId() + " on pipeline '"
                            + action.doc().getName() + "'.";
        aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, note);
        return new AiUserActionResult(true, done, null);
    }

    // Marks a filter's step done when its filter is already in the state the step would put it in, changed by hand in
    // Stroom; nothing is changed.
    private AiUserActionResult filterAlreadyDone(final int chatId,
                                                 final AiChatMessage message,
                                                 final ToolResultRecord result,
                                                 final UserActionRecord action,
                                                 final String outcome) {
        if (update(message, result, action.withStatus(Status.DONE, outcome)) == null) {
            return new AiUserActionResult(false, "This has already been done.", null);
        }
        auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), outcome, true);
        // So the model knows on its next turn (or now, if it is working).
        aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, "(With a button in the chat) Processor filter "
                + action.filterId() + " on pipeline '" + action.doc().getName() + "' was "
                + (UserActions.ENABLE_PROCESSOR_FILTER.equals(action.action())
                ? "already enabled"
                : "already disabled") + " in Stroom, so I marked that step done.");
        return new AiUserActionResult(true, outcome, null);
    }

    /// Marks an Elasticsearch request shown for the cluster admin to copy as run, when the user clicks its Done.
    /// Stroom never runs the request. A drop (`DELETE <index>` or `DELETE _data_stream/<name>`) is only marked done
    /// once the name stands for nothing on the cluster it is for, looked up as the user; until then it stays
    /// pending, its outcome saying why, which the card shows beside the button. Any other request (an index template
    /// committed or removed) is marked done without a check, as is a drop whose cluster Stroom can't tell.
    private AiUserActionResult requestRun(final int chatId,
                                          final AiChatMessage message,
                                          final ToolResultRecord result,
                                          final UserActionRecord action) {
        final String name = UserActions.droppedName(action.request()).orElse(null);
        final DocRef cluster = action.doc() != null && ElasticClusterDoc.TYPE.equals(action.doc().getType())
                ? action.doc()
                : null;
        final String done;
        if (name == null) {
            done = "Done.";
        } else if (cluster == null) {
            done = "Done (not checked: Stroom can't tell which cluster '" + name + "' is on).";
        } else {
            final String on = " on cluster '" + UserActions.clusterName(cluster) + "'";
            final Presence presence = userActions.presence(cluster, name);
            if (presence.state() == State.PRESENT) {
                return notRunYet(chatId, message, result, action,
                        "'" + name + "' still exists" + on + ": run the request, then click Done again.");
            }
            if (presence.state() != State.ABSENT) {
                return notRunYet(chatId, message, result, action, "Couldn't check that '" + name
                        + "' no longer exists" + on + ": " + NullSafe.nonBlankStringElse(
                                NullSafe.get(presence.message(), String::strip), "no reason given")
                        + ". Click Done again once it can be checked.");
            }
            done = "Done: '" + name + "' no longer exists" + on + ".";
        }
        if (update(message, result, action.withStatus(Status.DONE, done)) == null) {
            return new AiUserActionResult(false, "This has already been done.", null);
        }
        auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), done, true);
        // So the model knows on its next turn (or now, if it is working).
        aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, "(With a button in the chat) I said the "
                + "Elasticsearch request '" + NullSafe.string(action.request()).lines().findFirst().orElse("")
                + "' has been run. " + done);
        return new AiUserActionResult(true, done, null);
    }

    // Keeps a request's button pending, with why it isn't done as its outcome, so the card shows it by the button
    // however often it is drawn again.
    private AiUserActionResult notRunYet(final int chatId,
                                         final AiChatMessage message,
                                         final ToolResultRecord result,
                                         final UserActionRecord action,
                                         final String why) {
        update(message, result, action.withStatus(Status.PENDING, why));
        auditLog.userAction(ToolSession.chat(chatId), action.action(), action.label(), why, false);
        return AiUserActionResult.stillPending(why);
    }

    /// Writes the result with the action changed, if the message has not changed since it was read.
    ///
    /// @return The message's new text, or null if it had changed.
    // Gives back a button claimed for something that then wasn't done: the message as it was, or, if it has changed
    // since it was claimed, the button made pending again in it as it is now.
    private void release(final int chatId,
                         final int messageId,
                         final String actionId,
                         final String claimed,
                         final String original) {
        if (aiDao.compareAndSetMessageText(messageId, claimed, original)) {
            return;
        }
        final AiChatMessage now = findMessage(chatId, messageId);
        final ToolResultRecord result = now == null
                ? null
                : read(now.getMessage());
        final UserActionRecord action = result == null
                ? null
                : find(result, actionId);
        if (action == null || update(now, otherExtractionsPending(result), action.withStatus(Status.PENDING, null))
                              == null) {
            LOGGER.warn("Unable to make user action '{}' of message {} pending again, after it wasn't done", actionId,
                    messageId);
        }
    }

    // Changes each of a card's actions as it now is, writing the card if any changed; read and changed again if the
    // message changed meanwhile, a few times. Gives the message as it then is (null if it isn't a tool result in the
    // chat), and the actions changed in it.
    private CardUpdate updateCard(final int chatId,
                                  final int messageId,
                                  final UnaryOperator<UserActionRecord> change) {
        AiChatMessage message = findMessage(chatId, messageId);
        for (int attempt = 0; attempt < MAX_CARD_UPDATES && message != null; attempt++) {
            final ToolResultRecord result = read(message.getMessage());
            if (result == null) {
                return new CardUpdate(message, List.of());
            }
            ToolResultRecord updated = result;
            final List<UserActionRecord> changed = new ArrayList<>();
            for (final UserActionRecord action : NullSafe.list(result.userActions())) {
                final UserActionRecord after = change.apply(action);
                if (!after.equals(action)) {
                    updated = replace(updated, after);
                    changed.add(after);
                }
            }
            if (changed.isEmpty()) {
                return new CardUpdate(message, List.of());
            }
            final String text = JsonUtil.writeValueAsString(updated, false);
            if (aiDao.compareAndSetMessageText(message.getId(), message.getMessage(), text)) {
                return new CardUpdate(new AiChatMessage(message.getId(), message.getChatId(),
                        message.getCreateTimeMs(), message.getMessageType(), message.getAttachmentId(), text,
                        message.getTurnId(), message.getTokenCount()), List.copyOf(changed));
            }
            message = findMessage(chatId, messageId);
        }
        return new CardUpdate(message, List.of());
    }

    private String update(final AiChatMessage message, final ToolResultRecord result, final UserActionRecord action) {
        final String text = JsonUtil.writeValueAsString(replace(result, action), false);
        return aiDao.compareAndSetMessageText(message.getId(), message.getMessage(), text)
                ? text
                : null;
    }

    // A tool result with the other pending extraction buttons for the same extraction as one being used marked as not
    // needed.
    private static ToolResultRecord otherExtractionsUsed(final ToolResultRecord result,
                                                         final UserActionRecord action) {
        ToolResultRecord marked = result;
        for (final UserActionRecord other : NullSafe.list(result.userActions())) {
            if (!other.id().equals(action.id()) && isExtraction(other) && other.status() == Status.PENDING
                && Objects.equals(other.request(), action.request())) {
                marked = replace(marked, other.withStatus(Status.DONE, OTHER_EXTRACTION_USED));
            }
        }
        return marked;
    }

    // A tool result with the extraction buttons marked as not needed made pending again.
    private static ToolResultRecord otherExtractionsPending(final ToolResultRecord result) {
        ToolResultRecord pending = result;
        for (final UserActionRecord other : NullSafe.list(result.userActions())) {
            if (isExtraction(other) && OTHER_EXTRACTION_USED.equals(other.outcome())) {
                pending = replace(pending, other.withStatus(Status.PENDING, null));
            }
        }
        return pending;
    }

    // Why a step that isn't pending can't be used.
    private static String notPending(final UserActionRecord action) {
        if (action.status() == Status.DISMISSED) {
            return DISMISSED;
        }
        return OTHER_EXTRACTION_USED.equals(action.outcome())
                ? OTHER_EXTRACTION_USED
                : "This has already been done.";
    }

    private static boolean isExtraction(final UserActionRecord action) {
        return UserActions.CREATE_EXTRACTION_PIPELINE.equals(action.action())
               || UserActions.CHANGE_EXTRACTION_PIPELINE.equals(action.action());
    }

    private static ToolResultRecord replace(final ToolResultRecord result, final UserActionRecord action) {
        final List<UserActionRecord> actions = new ArrayList<>();
        for (final UserActionRecord existing : NullSafe.list(result.userActions())) {
            actions.add(existing.id().equals(action.id())
                    ? action
                    : existing);
        }
        return new ToolResultRecord(result.callId(), result.tool(), result.error(), result.text(), result.path(),
                result.chars(), result.durationMs(), actions, result.charts(), result.downloads());
    }

    private static UserActionRecord find(final ToolResultRecord result, final String actionId) {
        return NullSafe.list(result.userActions()).stream()
                .filter(action -> action.id().equals(actionId))
                .findFirst()
                .orElse(null);
    }

    private static ToolResultRecord read(final String json) {
        try {
            return JsonUtil.readValue(json, ToolResultRecord.class);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to read a tool result", e);
            return null;
        }
    }


    // --------------------------------------------------------------------------------


    // A card's message as it is after its actions were changed, and the actions changed.
    private record CardUpdate(AiChatMessage message, List<UserActionRecord> changed) {

    }
}
