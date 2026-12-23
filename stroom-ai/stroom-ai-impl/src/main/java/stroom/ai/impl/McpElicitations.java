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

import stroom.ai.impl.ElicitationRecord.Status;
import stroom.ai.impl.tools.ShownHeadings;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiChatRun;
import stroom.ai.shared.AiChatRunStatus;
import stroom.ai.shared.AiChatRunStopReason;
import stroom.ai.shared.AiMessageType;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult.Action;
import io.modelcontextprotocol.spec.McpSchema.ErrorCodes;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Handles the forms MCP tools ask users to fill in while they run (MCP elicitation).
///
/// The form is stored as an ELICITATION message, which the user sees as a card with Respond…, and the run waits
/// for the user, so the chat shows as needing them. The tool call keeps its thread while it waits, so the forms
/// waiting on a node are limited, and each expires (S8). The answer goes to the MCP server, never to the model.
/// Only the MCP client can make these cards; nothing the model writes can.
@Singleton
public class McpElicitations {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(McpElicitations.class);
    // A tool result asking for its reviewed call, and that call's review id and argument.
    private static final Pattern NEEDS_REVIEW = Pattern.compile("\"status\"\\s*:\\s*\"needs_review\"");
    private static final Pattern REVIEW_ID = Pattern.compile("\"review_id\"\\s*:\\s*\"([^\"]+)\"");
    private static final String REVIEWED = "reviewed";

    private static final Duration CHECK_INTERVAL = Duration.ofMillis(500);
    /// The longest an answer to questions from Stroom AI's own agent waits for the run that asked them to stop for
    /// them: the form is shown (stored) as the tool call throws, before the run has unwound and stopped.
    static final Duration RUN_STOP_WAIT = Duration.ofSeconds(10);
    private static final Duration RUN_STOP_CHECK = Duration.ofMillis(50);
    // Who asks the questions of Stroom AI's own agent.
    private static final String STROOM_AI = "Stroom AI";
    // The kind of form of a choice of one option (the tools' Consent.choose).
    private static final String CHOICE_KIND = "choice";
    /// The key of an answer's meta that says Stroom's own form was put aside by a message the user sent instead,
    /// its value what they sent (see [#sentInstead]).
    public static final String SENT_INSTEAD = "stroom.ai/sentInstead";

    private final AiDao aiDao;
    private final AiChatRunDao runDao;
    private final AiChatRunManager runManager;
    private final Provider<AiConfig> aiConfigProvider;
    private final AtomicInteger waiting = new AtomicInteger();
    private AnswerLinks answerLinks;
    private Duration runStopWait = RUN_STOP_WAIT;

    @Inject
    McpElicitations(final AiDao aiDao,
                    final AiChatRunDao runDao,
                    final AiChatRunManager runManager,
                    final Provider<AiConfig> aiConfigProvider) {
        this.aiDao = aiDao;
        this.runDao = runDao;
        this.runManager = runManager;
        this.aiConfigProvider = aiConfigProvider;
    }

    /// @param answerLinks Checks the document links a form's message holds.
    @Inject
    void setAnswerLinks(final AnswerLinks answerLinks) {
        this.answerLinks = answerLinks;
    }

    /// @param runStopWait The longest an answer waits for the run that asked to stop for it ([#RUN_STOP_WAIT]).
    void setRunStopWait(final Duration runStopWait) {
        this.runStopWait = runStopWait;
    }

    /// Shows a form from an MCP server to the user, and waits for their answer.
    ///
    /// @param chatId  The chat whose tool call the server is working on.
    /// @param server  The server's name.
    /// @param request The form.
    /// @return The user's answer, or a decline or cancel if too many forms are waiting, the user does not answer in
    /// time, or the run is stopped.
    /// @throws McpError If the form can never be shown (e.g. its message is too long), so that the server is told
    ///                  of an error rather than that the user declined, which they didn't.
    ElicitResult handle(final int chatId, final String server, final ElicitFormRequest request) {
        final String problem = ElicitationSchema.check(request.message(), request.requestedSchema());
        if (problem != null) {
            warn(chatId, "MCP tool server '" + server + "' sent a form that Stroom can't show, as " + problem
                         + ". This is a problem with the MCP server, not something you did. Stroom has told the "
                         + "server so, rather than that you declined. Ask an administrator to report it to whoever "
                         + "looks after the server.");
            throw McpError.builder(ErrorCodes.INVALID_PARAMS)
                    .message("The form can't be shown to the user, as " + problem + " (at most "
                             + ElicitationSchema.MAX_MESSAGE_CHARS + " characters of message, "
                             + ElicitationSchema.MAX_SCHEMA_CHARS + " characters of fields as JSON, "
                             + ElicitationSchema.MAX_FIELDS + " fields). The user has not answered it.")
                    .build();
        }
        return handle(chatId, server, null, request);
    }

    /// Asks the user questions for Stroom AI's own agent (its ask_user tool), as a form shown in the chat.
    ///
    /// Asked in a tool call of the chat's run, the run doesn't wait for the answer: it stops, giving up its thread,
    /// and carries on from the call when the user answers (see [#answer]), however long that takes. The call is then
    /// made again, and given the answer. Asked outside a tool call, it waits, as for a form from an MCP server.
    ///
    /// @param chatId  The chat.
    /// @param tool    The tool asking, which says how the chat shows the form.
    /// @param callId  The id of the tool call asking, or null if it isn't asked in one.
    /// @param message What the questions are for.
    /// @param schema  The questions, as a form.
    /// @return The user's answer, or a decline or cancel if too many forms are waiting (asked outside a tool call),
    /// the user sent a message instead (a cancel that [#sentInstead] reads the message from), or the run was
    /// stopped.
    /// @throws AiChatRunManager.WaitingForUserException if the run is to stop until the user answers.
    /// @throws ToolRefusal if the form can never be shown (e.g. it is too large), with or without a call id.
    public ElicitResult askUser(final int chatId,
                                final String tool,
                                final String callId,
                                final String message,
                                final Map<String, Object> schema) {
        if (callId == null) {
            // A call with no id (some models give none): a form that can never be shown is the tool's fault, as in a
            // call with one, not the user declining it.
            final String problem = ElicitationSchema.check(message, schema);
            if (problem != null) {
                warn(chatId, "A form from " + STROOM_AI + " couldn't be shown, as " + problem + ".");
                throw new ToolRefusal(ElicitationSchema.cannotShow(problem));
            }
            return handle(chatId, STROOM_AI, tool, new ElicitFormRequest(message, schema, null));
        }
        // Asked before the run stopped: the answer, if there is one now.
        final AiChatMessage askedMessage = findForCall(chatId, callId)
                .or(() -> findSameQuestion(chatId, tool, callId, schema)
                        .filter(stale -> !replacedIfPending(stale)))
                .orElse(null);
        final ElicitationRecord asked = NullSafe.get(askedMessage, form -> read(form).orElse(null));
        if (asked != null) {
            return switch (asked.status()) {
                case ACCEPTED -> new ElicitResult(Action.ACCEPT, asked.content());
                case DECLINED -> new ElicitResult(Action.DECLINE, null);
                case CANCELLED, EXPIRED -> new ElicitResult(Action.CANCEL, null);
                case SUPERSEDED -> putAside(chatId, askedMessage.getId());
                case PENDING -> throw waitForAnswers(chatId);
            };
        }
        final String problem = ElicitationSchema.check(message, schema);
        if (problem != null) {
            // The form can never be shown as it is, and asking again would fail the same way. It is the tool's fault,
            // not the user's answer, so the agent is told so, not that the user declined (told "The user made no
            // choice", an agent calls the tool again and again, each time asking the same questions).
            warn(chatId, "A form from " + STROOM_AI + " couldn't be shown, as " + problem + ".");
            throw new ToolRefusal(ElicitationSchema.cannotShow(problem));
        }
        // It waits for as long as the user takes, as nothing is held while it does.
        aiDao.storeMessage(chatId, AiMessageType.ELICITATION, JsonUtil.writeValueAsString(
                new ElicitationRecord(ElicitationRecord.KIND, Status.PENDING, STROOM_AI, tool,
                        withLinks(chatId, message), schema, Long.MAX_VALUE, null, callId), false));
        throw waitForAnswers(chatId);
    }

    /// The call a `needs_review` tool result of the chat's current turn asks for next (the tool again, with
    /// `reviewed=<its review_id>`), while it hasn't been made since: its form asks the user, so nothing else asks them
    /// first (otherwise an agent told to call the tool again with reviewed= may ask the user itself with ask_user, and
    /// then the tool's form asks again). In the chat the build tools' reviews are shown right above their forms in one
    /// call, with no `needs_review` result, so this holds only where such a round remains (e.g. a form that couldn't
    /// be shown, its answer taken from the chat).
    ///
    /// @param chatId The chat.
    /// @return The reviewed call still to make, or empty.
    public Optional<ReviewedCall> reviewedCallPending(final int chatId) {
        return reviewedCallPending(currentTurn(chatId));
    }

    /// As [#reviewedCallPending(int)], for the turn's messages given.
    ///
    /// @param turn The current turn's messages, oldest first.
    /// @return The reviewed call still to make, or empty.
    static Optional<ReviewedCall> reviewedCallPending(final List<AiChatMessage> turn) {
        ReviewedCall pending = null;
        for (final AiChatMessage message : turn) {
            if (message.getMessageType() == AiMessageType.TOOL_RESULT) {
                final ToolResultRecord result = readOrNull(message.getMessage(), ToolResultRecord.class);
                final String text = result == null
                        ? ""
                        : NullSafe.string(result.text());
                final Matcher reviewId = REVIEW_ID.matcher(text);
                if (result != null && NEEDS_REVIEW.matcher(text).find() && reviewId.find()) {
                    pending = new ReviewedCall(result.tool(), reviewId.group(1));
                }
            } else if (pending != null && message.getMessageType() == AiMessageType.TOOL_CALL) {
                final ToolCallRecord call = readOrNull(message.getMessage(), ToolCallRecord.class);
                if (call != null && Objects.equals(pending.tool(), call.tool())
                    && pending.reviewId().equals(reviewedArgument(call.arguments()))) {
                    pending = null;
                }
            }
        }
        return Optional.ofNullable(pending);
    }

    // The reviewed argument of a call's arguments, or null.
    private static String reviewedArgument(final String arguments) {
        try {
            final Object reviewed = JsonUtil.readValue(NullSafe.string(arguments), Map.class).get(REVIEWED);
            return reviewed == null
                    ? null
                    : String.valueOf(reviewed).strip();
        } catch (final RuntimeException e) {
            return null;
        }
    }

    // A stored record, or null where it can't be read.
    private static <T> T readOrNull(final String json, final Class<T> type) {
        try {
            return JsonUtil.readValue(json, type);
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /// Shows the user a table in the chat, as it is, right above the form the tool call asks next (a SHOWN_TABLE
    /// message, which the chat shows as Markdown and never sends to the model, the table as the tool built it, as a
    /// result's table to show is): once for the call, so the call made again with a form's answer, or asking a form
    /// again, doesn't show it twice.
    ///
    /// @param chatId The chat.
    /// @param tool   The tool showing it.
    /// @param id     What tells it apart within the turn ([UserQuestions#formCallId] of the call's id and the
    ///               table's key), or null for a call with no id (shown each time asked: the caller keeps it once).
    /// @param table  The table, as Markdown.
    /// @return True if it was shown now; false if it was shown already in this turn.
    public boolean showTable(final int chatId, final String tool, final String id, final String table) {
        if (id != null && currentTurn(chatId).stream()
                .filter(message -> message.getMessageType() == AiMessageType.SHOWN_TABLE)
                .anyMatch(message -> readShownTable(message).map(record -> id.equals(record.id())).orElse(false))) {
            return false;
        }
        // Headed as every table shown above a form is, whoever showed it.
        aiDao.storeMessage(chatId, AiMessageType.SHOWN_TABLE, JsonUtil.writeValueAsString(
                new ShownTableRecord(ShownTableRecord.KIND, tool, id, ShownHeadings.headed(null, table)), false));
        return true;
    }

    // The message with each document link its tool wrote checked by its UUID; no names are linked by guessing
    // (otherwise the index a form is to create could be linked to the feed of its name). Checked for size before, as
    // the server sent it.
    private String withLinks(final int chatId, final String message) {
        return answerLinks == null
                ? message
                : answerLinks.checkLinks(chatId, message);
    }

    private static AiChatRunManager.WaitingForUserException waitForAnswers(final int chatId) {
        return new AiChatRunManager.WaitingForUserException("Questions in chat " + chatId + " need answers",
                AiChatRunStopReason.NEEDS_ANSWERS);
    }

    private ElicitResult handle(final int chatId,
                                final String server,
                                final String tool,
                                final ElicitFormRequest request) {
        final String problem = ElicitationSchema.check(request.message(), request.requestedSchema());
        if (problem != null) {
            // Only Stroom AI's own ask_user gets here (MCP servers' forms are checked first): declined, as the
            // form can never be shown as it is, and asking again would fail the same way.
            warn(chatId, "A form from " + server + " was declined, as " + problem + ".");
            return new ElicitResult(Action.DECLINE, null);
        }
        final AiConfig config = aiConfigProvider.get();
        if (waiting.incrementAndGet() > config.getMaxElicitationsPerNode()) {
            waiting.decrementAndGet();
            warn(chatId, "A form from MCP tool server '" + server + "' could not be shown, as too many forms "
                         + "are waiting for answers on this Stroom node. You didn't decline it, but Stroom had to "
                         + "answer the server with a decline, so the tool may report that you did not agree. Ask "
                         + "the agent to try again in a few minutes. If this keeps happening, ask an administrator "
                         + "to raise maxElicitationsPerNode.");
            return new ElicitResult(Action.DECLINE, null);
        }
        try {
            // The run that made the tool call: its stop request is kept once it has ended, unlike the chat's.
            final AtomicBoolean stop = runManager.stopFlag(chatId);
            final long expiresMs = System.currentTimeMillis() + config.getElicitationTimeout().toMillis();
            final ElicitationRecord record = new ElicitationRecord(ElicitationRecord.KIND, Status.PENDING, server,
                    tool, withLinks(chatId, request.message()), request.requestedSchema(), expiresMs, null, null);
            // The chat needs the user, but the run keeps its thread, so it is not carried on by anything else. It
            // waits before the form is shown: an answer to the form is only taken while the run waits for it.
            final AiChatRun run = runDao.getActive(chatId).orElse(null);
            final boolean paused = run != null && runDao.compareAndSetStatus(run.getId(),
                    List.of(AiChatRunStatus.RUNNING), AiChatRunStatus.WAITING_FOR_USER,
                    AiChatRunStopReason.NEEDS_INPUT, null);
            try {
                final AiChatMessage message = aiDao.storeMessage(chatId, AiMessageType.ELICITATION,
                        JsonUtil.writeValueAsString(record, false));
                // Only Stroom AI's own tools (which name themselves) are told what the user sent instead: an MCP
                // server is answered as the protocol has it, a cancel.
                return await(chatId, message.getId(), expiresMs, stop, tool != null);
            } finally {
                if (paused) {
                    runDao.compareAndSetStatus(run.getId(), List.of(AiChatRunStatus.WAITING_FOR_USER),
                            AiChatRunStatus.RUNNING, null, null);
                }
            }
        } finally {
            waiting.decrementAndGet();
        }
    }

    /// Answers a form for the user.
    ///
    /// @param chatId    The chat.
    /// @param messageId The ELICITATION message.
    /// @param action    ACCEPT, DECLINE or CANCEL.
    /// @param answer    For ACCEPT, each field's value as text (a choice of several as a JSON list).
    /// @return True if the run stopped to wait for the answer, so is to be carried on now (questions from Stroom AI's
    /// own agent); false if the tool call that asked is waiting for it.
    /// @throws RuntimeException If the form has already been answered or has expired, or the answer does not fit
    ///                          the form.
    boolean answer(final int chatId, final int messageId, final String action, final Map<String, String> answer) {
        final AiChatMessage message = find(chatId, messageId)
                .orElseThrow(() -> new RuntimeException("There is no form " + messageId + " in this chat."));
        final ElicitationRecord record = read(message)
                .orElseThrow(() -> new RuntimeException("Message " + messageId + " is not a form."));
        if (record.status() != Status.PENDING) {
            throw new RuntimeException("This form has already been answered, or is no longer waiting.");
        }
        if (System.currentTimeMillis() > record.expiresMs()) {
            throw new RuntimeException("This form has expired.");
        }
        // The run stopped to wait for questions from Stroom AI's own agent; a form from an MCP server has its tool
        // call waiting for it.
        final boolean parked = record.callId() != null;
        final boolean canAnswer = parked
                ? canCarryOnOnceStopped(chatId, messageId)
                : isWaiting(chatId, AiChatRunStopReason.NEEDS_INPUT);
        // E.g. the node running the tool has stopped, or the user has asked something else since.
        if (!canAnswer) {
            aiDao.compareAndSetMessageText(messageId, message.getMessage(),
                    JsonUtil.writeValueAsString(record.answered(Status.CANCELLED, null), false));
            throw new RuntimeException("The tool that asked is no longer waiting for an answer.");
        }
        final ElicitationRecord answered = switch (NullSafe.string(action)) {
            case "ACCEPT" -> record.answered(Status.ACCEPTED, ElicitationSchema.content(record.schema(), answer));
            case "DECLINE" -> record.answered(Status.DECLINED, null);
            case "CANCEL" -> record.answered(Status.CANCELLED, null);
            default -> throw new IllegalArgumentException("Unknown action '" + action + "'.");
        };
        // Only one answer counts, e.g. if it is answered from two browser tabs at once.
        if (!aiDao.compareAndSetMessageText(messageId, message.getMessage(),
                JsonUtil.writeValueAsString(answered, false))) {
            throw new RuntimeException("This form has already been answered.");
        }
        LOGGER.info(() -> "Form " + messageId + " from '" + record.server() + "' in chatId=" + chatId + ": "
                          + answered.status());
        return parked;
    }

    /// Puts aside the forms in a chat that are waiting for answers, as the user has sent a message instead: the tools
    /// that asked are told they weren't answered (Stroom AI's own, what the user sent: [#sentInstead]; an MCP server,
    /// a cancel), and the run carries on, with the message.
    ///
    /// @param chatId The chat.
    /// @return How many forms were put aside.
    int supersedePending(final int chatId) {
        int count = 0;
        for (final AiChatMessage message : aiDao.getMessagesOfTypes(chatId, Set.of(AiMessageType.ELICITATION))) {
            final ElicitationRecord record = read(message).orElse(null);
            // Only one answer counts, e.g. if the form is answered as the message is sent.
            if (record != null && record.status() == Status.PENDING
                && aiDao.compareAndSetMessageText(message.getId(), message.getMessage(),
                    JsonUtil.writeValueAsString(record.answered(Status.SUPERSEDED, null), false))) {
                LOGGER.debug(() -> "Form " + message.getId() + " in chatId=" + chatId + ": " + Status.SUPERSEDED);
                count++;
            }
        }
        return count;
    }

    /// @return How many forms are waiting for answers on this node.
    int waitingCount() {
        return waiting.get();
    }

    private ElicitResult await(final int chatId,
                               final int messageId,
                               final long expiresMs,
                               final AtomicBoolean stop,
                               final boolean ownTool) {
        while (true) {
            final AiChatMessage message = find(chatId, messageId).orElse(null);
            final ElicitationRecord record = message != null
                    ? read(message).orElse(null)
                    : null;
            if (record == null) {
                // Deleted, e.g. the chat's messages were deleted.
                return new ElicitResult(Action.CANCEL, null);
            }
            switch (record.status()) {
                case ACCEPTED:
                    return new ElicitResult(Action.ACCEPT, record.content());
                case DECLINED:
                    return new ElicitResult(Action.DECLINE, null);
                case CANCELLED:
                case EXPIRED:
                    return new ElicitResult(Action.CANCEL, null);
                case SUPERSEDED:
                    return ownTool
                            ? putAside(chatId, messageId)
                            : new ElicitResult(Action.CANCEL, null);
                default:
                    break;
            }
            // Stopped, including when the run has given up on the tool call and ended.
            final boolean stopped = stop.get();
            if (stopped || System.currentTimeMillis() > expiresMs) {
                final Status status = stopped
                        ? Status.CANCELLED
                        : Status.EXPIRED;
                if (aiDao.compareAndSetMessageText(messageId, message.getMessage(),
                        JsonUtil.writeValueAsString(record.answered(status, null), false))) {
                    LOGGER.debug(() -> "Form " + messageId + " in chatId=" + chatId + ": " + status);
                    return new ElicitResult(Action.CANCEL, null);
                }
                // Answered just now, so look again.
                continue;
            }
            try {
                Thread.sleep(CHECK_INTERVAL.toMillis());
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                return new ElicitResult(Action.CANCEL, null);
            }
        }
    }

    // True if the chat's run is waiting for the user, for the reason given.
    private boolean isWaiting(final int chatId, final AiChatRunStopReason reason) {
        return runDao.getActive(chatId)
                .filter(run -> run.getStatus() == AiChatRunStatus.WAITING_FOR_USER && run.getStopReason() == reason)
                .isPresent();
    }

    // As canCarryOn, waiting a little while the chat's run is still running: the questions are stored as the tool call
    // asking them throws, and the run stops for them only once that has unwound (otherwise a form answered at once is
    // cancelled as "no longer waiting", and the run then waits for an answer it can never be given). A run that goes on
    // running past the wait is another's work: the answer is refused, as before.
    private boolean canCarryOnOnceStopped(final int chatId, final int messageId) {
        final long until = System.currentTimeMillis() + runStopWait.toMillis();
        while (true) {
            // One read of the run for both checks: read twice, it could stop for the answers between them, seen as
            // neither waiting nor running, and the answer refused.
            final Optional<AiChatRun> active = runDao.getActive(chatId);
            if (canCarryOn(active, chatId, messageId)) {
                return true;
            }
            if (!isRunning(active) || System.currentTimeMillis() >= until) {
                return false;
            }
            try {
                Thread.sleep(RUN_STOP_CHECK.toMillis());
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    // True if the chat's run, as read, is running (not waiting for the user, nor ended).
    private static boolean isRunning(final Optional<AiChatRun> active) {
        return active.filter(run -> run.getStatus() == AiChatRunStatus.RUNNING).isPresent();
    }

    // True if the answer to questions a run stopped for can carry the chat on: its run is waiting for them, or has
    // ended (e.g. it was stopped, or the user's session ended) while they are part of the chat's latest question,
    // so a new run can carry on from them.
    private boolean canCarryOn(final Optional<AiChatRun> active, final int chatId, final int messageId) {
        if (active.isPresent()) {
            return active.filter(run -> run.getStatus() == AiChatRunStatus.WAITING_FOR_USER
                                        && run.getStopReason() == AiChatRunStopReason.NEEDS_ANSWERS).isPresent();
        }
        final int latestQuestionId = aiDao.getLatestQuestionId(chatId);
        return latestQuestionId > 0 && messageId > latestQuestionId;
    }

    /// @param result A form's answer, as [#askUser] gives it.
    /// @return What the user sent in the chat instead of answering the form (blank if it can't be found), if they
    /// did: the form was put aside by it, not closed or run out. Empty for any other answer.
    public static Optional<String> sentInstead(final ElicitResult result) {
        return Optional.ofNullable(result)
                .filter(answer -> answer.action() == Action.CANCEL)
                .map(answer -> NullSafe.map(answer.meta()).get(SENT_INSTEAD))
                .map(String::valueOf);
    }

    /// What a tool tells the agent when the user sent a message in the chat instead of answering its form, one
    /// wording for every form of Stroom's own tools: the message comes before the call's result in the agent's
    /// context, so the agent is told to reply to it, not to ask again.
    ///
    /// @param asked     What the form asked, e.g. its question or what it asked the user to agree to.
    /// @param tool      The tool that asked.
    /// @param sent      What the user sent instead ([#sentInstead]), blank if unknown.
    /// @param afterward What the agent does once the user has said what they want, e.g. how the question's answer
    ///                  is given then, or blank for nothing more.
    /// @return What the agent is told.
    public static String sentInsteadText(final String asked,
                                         final String tool,
                                         final String sent,
                                         final String afterward) {
        final String quoted = NullSafe.isBlankString(sent)
                ? " (it is in the chat, just before this)"
                : ": \"" + sent.strip() + "\"";
        return "The user sent a message instead of answering '" + NullSafe.string(asked).strip() + "'" + quoted
               + ". Nothing was done. Reply to their message first. Don't call " + tool + " again until they've "
               + "said what they want." + (NullSafe.isBlankString(afterward)
                ? ""
                : " " + afterward.strip());
    }

    /// A tool's form answered, or the call ended where the user sent a message in the chat instead of answering it: a
    /// tool never carries on as if they had answered (taking a default, or "no"), so the agent reads their message
    /// first. Otherwise activity_timeline might take a put-aside "Classify them all?" as its default and run the full
    /// history for minutes, or compare_activity say "Compared without peers, as the user chose".
    ///
    /// @param result    The form's answer.
    /// @param asked     What the form asked, e.g. its question.
    /// @param tool      The tool that asked.
    /// @param afterward What the agent does once the user has said what they want, or blank for nothing more.
    /// @return The answer, where the user didn't send a message instead.
    /// @throws ToolRefusal saying what the user sent ([#sentInsteadText]), where they did.
    public static ElicitResult unlessSentInstead(final ElicitResult result,
                                                 final String asked,
                                                 final String tool,
                                                 final String afterward) {
        final Optional<String> sent = sentInstead(result);
        if (sent.isPresent()) {
            throw new ToolRefusal(sentInsteadText(asked, tool, sent.get(), afterward));
        }
        return result;
    }

    // A form put aside by a message the user sent instead: a cancel, as for an MCP server, carrying what they sent,
    // the first message sent to the chat's run after the form was shown (AskStroomAIService stores it, then puts
    // the form aside).
    private ElicitResult putAside(final int chatId, final int formId) {
        final String sent = aiDao.getMessagesOfTypes(chatId, Set.of(AiMessageType.STEER_MESSAGE)).stream()
                .filter(message -> message.getId() > formId)
                .min(Comparator.comparingInt(AiChatMessage::getId))
                .map(AiChatMessage::getMessage)
                .orElse("");
        return new ElicitResult(Action.CANCEL, null, Map.of(SENT_INSTEAD, sent));
    }

    // The questions a tool call asked, in a run that stopped to wait for the answers: in the current turn only.
    private Optional<AiChatMessage> findForCall(final int chatId, final String callId) {
        return currentTurn(chatId).stream()
                .filter(message -> message.getMessageType() == AiMessageType.ELICITATION)
                .filter(message -> read(message).map(record -> callId.equals(record.callId())).orElse(false))
                .reduce((first, second) -> second);
    }

    // A form of the same tool call put aside (or still waiting, to be replaced) that asked the same questions under
    // another key: its key is worked out from what it asks, which may hold live counts that changed before the call was
    // made again (e.g. a survey's source type question, a new stream in between). Missed, a fresh form would be shown,
    // and the run stop again rather than replying to the user's message. Only these: an answer is never given to a
    // question that may have changed.
    private Optional<AiChatMessage> findSameQuestion(final int chatId,
                                                     final String tool,
                                                     final String callId,
                                                     final Map<String, Object> schema) {
        final String kind = formKind(callId);
        if (kind == null) {
            return Optional.empty();
        }
        final String toolCallId = UserQuestions.toolCallId(callId);
        final List<String> titles = fieldTitles(schema);
        return currentTurn(chatId).stream()
                .filter(message -> message.getMessageType() == AiMessageType.ELICITATION)
                .filter(message -> read(message)
                        .filter(record -> record.status() == Status.SUPERSEDED
                                          || record.status() == Status.PENDING
                                          || sameChoiceAnswered(kind, record, schema))
                        .filter(record -> record.callId() != null
                                          && toolCallId.equals(UserQuestions.toolCallId(record.callId()))
                                          && kind.equals(formKind(record.callId()))
                                          && Objects.equals(tool, record.tool())
                                          && titles.equals(fieldTitles(record.schema())))
                        .isPresent())
                .reduce((first, second) -> second);
    }

    // True if a form is a choice answered as the one now asked, its options and all: the same form under the key a
    // choice had before its options were part of it, so its answer, given before the change, is found when the call is
    // made again after it. Only a choice: any other form's key holds what its form doesn't show.
    private static boolean sameChoiceAnswered(final String kind,
                                              final ElicitationRecord record,
                                              final Map<String, Object> schema) {
        return CHOICE_KIND.equals(kind)
               && (record.status() == Status.ACCEPTED || record.status() == Status.DECLINED)
               && Objects.equals(schema, record.schema());
    }

    // True if a form of the same question under another key, still waiting, was closed (cancelled) to be replaced
    // by the form now asked, which says it as it is now (its counts, its options): waited on as it was, the user
    // answered the stale form, the call made again found no answer to the new key, and they were asked once more.
    // False for a form put aside by a message, which is answered as one put aside, and where the stale form was
    // answered as it was being closed (the run is then carried on by that answer, and the call made again asks the
    // new form).
    private boolean replacedIfPending(final AiChatMessage stale) {
        final ElicitationRecord record = read(stale).orElse(null);
        if (record == null || record.status() != Status.PENDING) {
            return false;
        }
        final boolean closed = aiDao.compareAndSetMessageText(stale.getId(), stale.getMessage(),
                JsonUtil.writeValueAsString(record.answered(Status.CANCELLED, null), false));
        LOGGER.debug(() -> "Form " + stale.getId() + " replaced by a fresh form of the same question: " + closed);
        return closed;
    }

    // The chat's messages since its latest question (USER_MESSAGE), the turn a call made again belongs to, as
    // McpAgentChat.resumePending reads it; every message where there is none. A form of an earlier turn is never the
    // answer to a call of this one: a provider that numbers its calls per response (call_0, call_1, ...) gives a later
    // turn's call an earlier one's id (an earlier turn's yes to "Delete feed A?" would otherwise be given to the next
    // turn's call, never shown).
    private List<AiChatMessage> currentTurn(final int chatId) {
        final List<AiChatMessage> all = aiDao.getLatestQuestionOnwards(chatId);
        int question = all.size() - 1;
        while (question >= 0 && all.get(question).getMessageType() != AiMessageType.USER_MESSAGE) {
            question--;
        }
        return all.subList(question + 1, all.size());
    }

    // The kind of form a form id names, its key up to the digest (e.g. 'answer' of 'call-1#form:answer-1a2b'), or
    // null where the id names no key.
    private static String formKind(final String callId) {
        final int at = callId.indexOf(UserQuestions.FORM_SEPARATOR);
        if (at < 0) {
            return null;
        }
        final String key = callId.substring(at + UserQuestions.FORM_SEPARATOR.length());
        final int dash = key.lastIndexOf('-');
        return dash <= 0
                ? key
                : key.substring(0, dash);
    }

    // The titles of a form's fields, in order: its questions as the user sees them.
    private static List<String> fieldTitles(final Map<String, Object> schema) {
        if (!(NullSafe.map(schema).get("properties") instanceof final Map<?, ?> properties)) {
            return List.of();
        }
        return properties.values().stream()
                .map(field -> field instanceof final Map<?, ?> map
                        ? String.valueOf(map.get("title"))
                        : "")
                .toList();
    }

    private Optional<AiChatMessage> find(final int chatId, final int messageId) {
        return aiDao.getMessagesSince(chatId, messageId - 1).stream()
                .filter(message -> message.getId() == messageId
                                   && message.getMessageType() == AiMessageType.ELICITATION)
                .findFirst();
    }

    /// @param message An ELICITATION message.
    /// @return The form it holds, if it is one.
    public static Optional<ElicitationRecord> read(final AiChatMessage message) {
        try {
            return Optional.ofNullable(JsonUtil.readValue(message.getMessage(), ElicitationRecord.class))
                    .filter(record -> ElicitationRecord.KIND.equals(record.kind()));
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }

    /// @param message A SHOWN_TABLE message.
    /// @return The table it holds, if it is one.
    public static Optional<ShownTableRecord> readShownTable(final AiChatMessage message) {
        try {
            return Optional.ofNullable(JsonUtil.readValue(message.getMessage(), ShownTableRecord.class))
                    .filter(record -> ShownTableRecord.KIND.equals(record.kind()));
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }

    private void warn(final int chatId, final String text) {
        LOGGER.info(() -> "chatId=" + chatId + ": " + text);
        try {
            aiDao.storeMessage(chatId, AiMessageType.WARNING, text);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to store a warning for chatId=" + chatId, e);
        }
    }

    /// A call a `needs_review` result asks for next.
    ///
    /// @param tool     The tool, as the model saw it.
    /// @param reviewId The review id it is to be given as `reviewed`.
    public record ReviewedCall(String tool, String reviewId) {

    }
}
