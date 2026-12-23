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
import stroom.ai.api.OpenAIModelStore;
import stroom.ai.api.TableSource;
import stroom.ai.api.TableSummaryProgressListener;
import stroom.ai.api.TableSummaryRequest;
import stroom.ai.impl.ChatCompactor.CompactionMode;
import stroom.ai.impl.downloads.DownloadOffers;
import stroom.ai.impl.memory.AiMemoryService;
import stroom.ai.impl.memory.MemoryChange.ApprovalStatus;
import stroom.ai.impl.memory.MemoryPath;
import stroom.ai.impl.tools.ChatToolCallContexts;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.skills.SkillCatalogue;
import stroom.ai.impl.tools.skills.SkillDoc;
import stroom.ai.impl.tools.skills.SkillInvocations;
import stroom.ai.impl.tools.time.ChatBrowserZones;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.workspace.TableProfiler;
import stroom.ai.impl.workspace.WorkspaceFileUnavailableException;
import stroom.ai.impl.workspace.WorkspaceStore;
import stroom.ai.shared.AiAgentMode;
import stroom.ai.shared.AiAttachmentDataPage;
import stroom.ai.shared.AiAttachmentStatus;
import stroom.ai.shared.AiAttachmentType;
import stroom.ai.shared.AiChat;
import stroom.ai.shared.AiChatAttachment;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiChatPollRequest;
import stroom.ai.shared.AiChatPollResponse;
import stroom.ai.shared.AiChatRun;
import stroom.ai.shared.AiChatRunStatus;
import stroom.ai.shared.AiChatRunStopReason;
import stroom.ai.shared.AiChatSearchHit;
import stroom.ai.shared.AiChatStatusResponse;
import stroom.ai.shared.AiContextUsage;
import stroom.ai.shared.AiMcpPrompt;
import stroom.ai.shared.AiMcpPromptArgument;
import stroom.ai.shared.AiMcpPromptText;
import stroom.ai.shared.AiMemory;
import stroom.ai.shared.AiMemoryListResponse;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AiSkill;
import stroom.ai.shared.AiTabSnapshot;
import stroom.ai.shared.AiToolApprovalsResponse;
import stroom.ai.shared.AnswerAiApprovalRequest;
import stroom.ai.shared.AnswerAiElicitationRequest;
import stroom.ai.shared.AskStroomAiConfig;
import stroom.ai.shared.AskStroomAiContext;
import stroom.ai.shared.AskStroomAiRequest;
import stroom.ai.shared.AskStroomAiResponse;
import stroom.ai.shared.CompactAiChatRequest;
import stroom.ai.shared.DashboardTableContext;
import stroom.ai.shared.DeleteAiMemoryRequest;
import stroom.ai.shared.DocumentReferenceContext;
import stroom.ai.shared.DownloadChatHistoryRequest;
import stroom.ai.shared.EditAiMessageRequest;
import stroom.ai.shared.FindAiChatHistoryCriteria;
import stroom.ai.shared.GeneralTableContext;
import stroom.ai.shared.GetAiMcpPromptRequest;
import stroom.ai.shared.GetAttachmentDataRequest;
import stroom.ai.shared.QueryTableContext;
import stroom.ai.shared.SaveAiMemoryRequest;
import stroom.ai.shared.SetAiApproveEverythingRequest;
import stroom.ai.shared.SuggestAiPromptsRequest;
import stroom.ai.shared.TableAnalysisConfig;
import stroom.ai.shared.UndoAiCompactionRequest;
import stroom.ai.shared.UndoAiMemoryChangeRequest;
import stroom.config.global.api.GlobalConfig;
import stroom.dashboard.impl.DashboardService;
import stroom.dashboard.shared.DashboardSearchRequest;
import stroom.dashboard.shared.Search;
import stroom.docref.DocRef;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.query.api.SearchRequestSource;
import stroom.query.impl.QueryService;
import stroom.query.shared.QuerySearchRequest;
import stroom.resource.api.ResourceStore;
import stroom.security.api.SecurityContext;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskContextFactory;
import stroom.task.api.TaskTerminatedException;
import stroom.util.concurrent.ThreadUtil;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.servlet.HttpServletRequestHolder;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResourceGeneration;
import stroom.util.shared.ResourceKey;
import stroom.util.shared.ResultPage;
import stroom.util.shared.UserRef;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import org.jooq.exception.DataAccessException;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Answers "Ask Stroom AI" questions. Each question is answered by an agent run (see {@link AiChatRunManager}),
 * which is stopped through the run manager.
 */
@Singleton
public class AskStroomAIService {

    static final int MAX_CHAT_STATUSES = 100;
    // The most messages a poll may ask to watch.
    static final int MAX_WATCHED_MESSAGES = 20;
    // Told to the model when its run starts again with the chat compacted, as the conversation had grown too large
    // for the context window to carry on.
    static final String RESUMED_AFTER_OVERFLOW_NOTE = "[The context window filled up while you worked, so the chat "
                                                      + "has been compacted and you are carrying on. The tool calls "
                                                      + "above are the steps you have taken on this question so "
                                                      + "far; their results may be shortened (a removed one names "
                                                      + "the workspace file that holds it). Carry on with the task "
                                                      + "from where you were: don't start again, and don't stop to sum "
                                                      + "up what you have done.]";
    // The messages the client may watch, as the server changes them in place: forms, which are cancelled if the run
    // stops, and what the user sent to steer a run, which becomes sent once the run picks it up (or a question of its
    // own if the run had finished).
    static final Set<AiMessageType> WATCHABLE_MESSAGE_TYPES = Set.of(AiMessageType.ELICITATION,
            AiMessageType.QUEUED_STEER_MESSAGE, AiMessageType.SEND_NOW_STEER_MESSAGE, AiMessageType.STEER_MESSAGE,
            AiMessageType.USER_MESSAGE);
    // Searching chats: the shortest text searched for (shorter matches too much to be useful), and the most chats
    // returned.
    static final int MIN_SEARCH_CHARS = 2;
    static final int MAX_SEARCH_HITS = 50;
    // How much of a matching question is shown around the match.
    static final int SNIPPET_CHARS_BEFORE = 60;
    static final int SNIPPET_CHARS = 240;
    // How much of each table batch prompt the chat so far may take when the model's context window is not known.
    static final int DEFAULT_CONVERSATION_CONTEXT_TOKENS = 2_000;
    static final String NOTHING_TO_COMPACT = "There is nothing to compact yet: the latest turns are always kept "
                                             + "in full.";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AskStroomAIService.class);

    /**
     * Returned by processQuestion when it is stopped before any answer was produced. Not stored as an
     * answer, as the run's status says that it was stopped.
     */
    static final String CANCELLED_MESSAGE = "Analysis was cancelled before a response was produced.";

    /**
     * How long an edit waits for the chat's run to stop.
     */
    static final Duration STOP_WAIT = Duration.ofSeconds(30);
    /// The longest a question waits for a compaction started while its chat was idle. A summary is one model call,
    /// so this is ample, and well within the time a proxy in front of Stroom would let the request take.
    static final Duration IDLE_COMPACTION_WAIT = Duration.ofMinutes(2);
    /// How many times a question is tried while idle compactions keep starting as it arrives.
    static final int MAX_IDLE_COMPACTION_ATTEMPTS = 3;
    static final String IDLE_COMPACTION_TIMED_OUT = "This chat is still being compacted, which Stroom AI started "
                                                    + "while the chat was idle, and it has not finished in time. "
                                                    + "Your message has not been sent. Send it again shortly, or "
                                                    + "stop the compaction and then send it.";
    private static final Duration STOP_POLL_INTERVAL = Duration.ofMillis(200);
    // Messages that are updated in place while a question is worked on, so are reported as they stand by every
    // poll rather than as new messages.
    private static final Set<AiMessageType> TRANSIENT_MESSAGE_TYPES = EnumSet.of(AiMessageType.WORKING,
            AiMessageType.STREAMING_ANSWER, AiMessageType.STREAMING_THINKING);

    /**
     * Polling interval (ms) when waiting for attachments.
     */
    private static final long ATTACHMENT_POLL_INTERVAL_MS = 1_000;

    private final AiService aiService;
    private final AiAttachmentFileStore attachmentFileStore;
    private final DashboardService dashboardService;
    private final QueryService queryService;
    private final OpenAIModelStore openAIModelStore;
    private final ResourceStore resourceStore;
    private final ExecutorProvider executorProvider;
    private final Provider<AskStroomAiConfig> defaultConfigProvider;
    private final Provider<GlobalConfig> globalConfigProvider;
    private final Provider<TableAnalysisConfig> tableAnalysisConfigProvider;
    private final TaskContextFactory taskContextFactory;
    private final HttpServletRequestHolder requestHolder;
    private ChatBrowserZones chatBrowserZones;
    private ChatToolCallContexts chatToolCallContexts;
    private final TableSummariserImpl tableSummariser;
    private final McpToolServerFactory mcpToolServerFactory;
    private final McpClientCache mcpClientCache;
    private final AiChatRunManager runManager;
    private final AiChatRunDao runDao;
    private final WorkspaceStore workspaceStore;
    private final AiWorkspaceDao workspaceDao;
    private final ContextAssembler contextAssembler;
    private final Provider<McpElicitations> mcpElicitationsProvider;
    private final ContextUsageTracker usageTracker;
    private final ChatCompactor chatCompactor;
    private final AiMemoryService memoryService;
    private final ChatTitler chatTitler;
    private final FollowUpSuggester followUpSuggester;
    private final AiBackgroundTasks backgroundTasks;
    private final ToolApprovalService toolApprovalService;
    private final AiAuditLog auditLog;
    private final AiDao aiDao;
    private final Provider<AiConfig> aiConfigProvider;
    private final SecurityContext securityContext;
    private Duration stopWait = STOP_WAIT;
    private Duration idleCompactionWait = IDLE_COMPACTION_WAIT;
    // Null where it isn't injected (in tests), and answers are stored as written.
    private AnswerLinks answerLinks;
    // The skills the user can read, for the chat's slash commands; null if not bound.
    private SkillCatalogue skillCatalogue;
    private final McpAgentChat mcpAgentChat;
    private final DocumentReferences documentReferences;
    private final TableDownloader tableDownloader;
    private final TabSnapshots tabSnapshots;

    @Inject
    public AskStroomAIService(final AiService aiService,
                              final AiAttachmentFileStore attachmentFileStore,
                              final DashboardService dashboardService,
                              final QueryService queryService,
                              final OpenAIModelStore openAIModelStore,
                              final ResourceStore resourceStore,
                              final ExecutorProvider executorProvider,
                              final Provider<AskStroomAiConfig> defaultConfigProvider,
                              final Provider<GlobalConfig> globalConfigProvider,
                              final Provider<TableAnalysisConfig> tableAnalysisConfigProvider,
                              final TaskContextFactory taskContextFactory,
                              final TableSummariserImpl tableSummariser,
                              final McpToolServerFactory mcpToolServerFactory,
                              final McpClientCache mcpClientCache,
                              final McpAgentChat mcpAgentChat,
                              final AiChatRunManager runManager,
                              final AiChatRunDao runDao,
                              final WorkspaceStore workspaceStore,
                              final AiWorkspaceDao workspaceDao,
                              final ContextAssembler contextAssembler,
                              final ContextUsageTracker usageTracker,
                              final ChatCompactor chatCompactor,
                              final AiMemoryService memoryService,
                              final ToolApprovalService toolApprovalService,
                              final AiAuditLog auditLog,
                              final AiDao aiDao,
                              final Provider<AiConfig> aiConfigProvider,
                              final SecurityContext securityContext,
                              final Provider<McpElicitations> mcpElicitationsProvider,
                              final ChatTitler chatTitler,
                              final FollowUpSuggester followUpSuggester,
                              final AiBackgroundTasks backgroundTasks,
                              final DocumentReferences documentReferences,
                              final TableDownloader tableDownloader,
                              final TabSnapshots tabSnapshots,
                              final HttpServletRequestHolder requestHolder) {
        this.requestHolder = requestHolder;
        this.chatTitler = chatTitler;
        this.tableDownloader = tableDownloader;
        this.tabSnapshots = tabSnapshots;
        this.documentReferences = documentReferences;
        this.backgroundTasks = backgroundTasks;
        this.followUpSuggester = followUpSuggester;
        this.aiService = aiService;
        this.mcpElicitationsProvider = mcpElicitationsProvider;
        this.attachmentFileStore = attachmentFileStore;
        this.dashboardService = dashboardService;
        this.queryService = queryService;
        this.openAIModelStore = openAIModelStore;
        this.resourceStore = resourceStore;
        this.executorProvider = executorProvider;
        this.defaultConfigProvider = defaultConfigProvider;
        this.globalConfigProvider = globalConfigProvider;
        this.tableAnalysisConfigProvider = tableAnalysisConfigProvider;
        this.taskContextFactory = taskContextFactory;
        this.tableSummariser = tableSummariser;
        this.mcpToolServerFactory = mcpToolServerFactory;
        this.mcpClientCache = mcpClientCache;
        this.runManager = runManager;
        this.runDao = runDao;
        this.workspaceStore = workspaceStore;
        this.workspaceDao = workspaceDao;
        this.contextAssembler = contextAssembler;
        this.usageTracker = usageTracker;
        this.chatCompactor = chatCompactor;
        this.memoryService = memoryService;
        this.toolApprovalService = toolApprovalService;
        this.auditLog = auditLog;
        this.aiDao = aiDao;
        this.aiConfigProvider = aiConfigProvider;
        this.securityContext = securityContext;
        this.mcpAgentChat = mcpAgentChat;
        // A message the user sends as the chat's run stops for them is their reply to what it stopped for.
        runManager.onStoppedForUser(this::takeUpSentAsItStopped);
    }

    /**
     * Main entry point for AI requests. Operates in two stages:
     * <ol>
     *   <li>If a context (table data source) is present, create an attachment and start downloading.</li>
     *   <li>If a message is present, process the question (waiting for any in-flight attachments).</li>
     * </ol>
     */
    public AskStroomAiResponse askStroomAi(final AskStroomAiRequest request) {
        final AiChat aiChat = request.getAiChat();
        final Integer chatId = NullSafe.get(aiChat, AiChat::getId);
        aiService.verifyOwnership(chatId);
        recordBrowserZone(chatId, request);

        LOGGER.debug(() -> "askStroomAi: chatId=" + chatId
                           + " hasContext=" + (request.getContext() != null)
                           + " hasMessage=" + (request.getMessage() != null));

        // The mode is kept with the chat, so that a run carried on later (e.g. once the user has approved a tool
        // call) works in it too.
        if (request.getMode() != null && chatId != null) {
            aiDao.setAgentMode(chatId, request.getMode());
        }

        // Stage 1: If context is present, create an attachment (and start async download if needed).
        if (request.getContext() != null) {
            try {
                createAttachment(chatId, request.getContext(), request.getConfig());
                LOGGER.debug(() -> "Attachment created for chatId=" + chatId
                                   + " contextType=" + request.getContext().getClass().getSimpleName());
            } catch (final RuntimeException e) {
                LOGGER.debug(e::getMessage, e);
                aiService.storeMessage(chatId, AiMessageType.ERROR, e.getMessage());
            }
        }

        // Stage 2: If a user message is present, start a run to answer it in the background. The client
        // follows its progress by polling, so the request returns straight away. A message sent while a run is
        // working steers that run instead.
        boolean resendTab = false;
        if (request.getMessage() != null) {
            // What the user sees in their attached tab is kept now, as the user, and recorded on the question, or on
            // the message that steers the run (the tab may have changed since the question, e.g. by applying a
            // change the run proposed, and later proposals must be made against it as it is now).
            final TabSnapshots.Stored tab = storeTabSnapshot(chatId, request.getTabSnapshot());
            resendTab = tab.resend();
            if (!askOrSteer(chatId, request, tab)) {
                // The user pressed Stop while the message waited for an idle compaction, so it was not sent. The
                // client gives it back to them to send again.
                return new AskStroomAiResponse(null, resendTab, true);
            }
        }

        // The answer (if there is a question) is delivered by polling.
        return new AskStroomAiResponse(null, resendTab);
    }

    /// Keeps what the user sees in their attached tab, sent with a question or a message that steers a run. A tab
    /// that can't be kept is left out, and the message is sent without it.
    private TabSnapshots.Stored storeTabSnapshot(final int chatId, final AiTabSnapshot snapshot) {
        if (tabSnapshots == null || snapshot == null) {
            return TabSnapshots.Stored.NONE;
        }
        try {
            return tabSnapshots.store(chatId, snapshot);
        } catch (final RuntimeException e) {
            LOGGER.warn(() -> "Unable to keep the attached tab for chat " + chatId + ": " + e.getMessage(), e);
            return TabSnapshots.Stored.NONE;
        }
    }

    /**
     * Edits one of the user's earlier questions, or asks it again unchanged. The question and everything after
     * it are removed from the chat and the new text is answered in a new run, with the tab the user attached as it is
     * now (they may have switched to the tab they meant). A run that is working on the chat is stopped first.
     *
     * @param request The chat, config, question and new text (null to ask it again unchanged).
     * @return An empty response; the answer is delivered by polling.
     */
    public AskStroomAiResponse editMessage(final EditAiMessageRequest request) {
        final Integer chatId = NullSafe.get(request.getAiChat(), AiChat::getId);
        aiService.verifyOwnership(chatId);
        // As for a new question (otherwise an edited and resent question sends no zone, so in a chat with none
        // recorded on this node, e.g. one not asked here since the node started, the tools' Local would be UTC).
        recordBrowserZone(chatId, request.getLocalZoneId());
        final List<AiChatMessage> messages = aiService.getMessages(chatId);
        final AiChatMessage question = messages.stream()
                .filter(msg -> msg.getId() == request.getMessageId())
                .filter(msg -> msg.getMessageType() == AiMessageType.USER_MESSAGE)
                .findFirst()
                .orElseThrow(() -> new RuntimeException("Only your own questions in this chat can be edited."));
        final String newText = NullSafe.nonBlankStringElse(request.getMessage(), question.getMessage());
        // Kept now, as the user, as for a new question.
        final TabSnapshots.Stored tab = storeTabSnapshot(chatId, request.getTabSnapshot());

        stopAndWait(chatId, AiChatRunStopReason.EDITED);

        // Only what is there now is removed: anything added once the new run has started belongs to it. Tables and
        // documents attached since the user's last message (e.g. while editing this one) haven't been sent yet, so
        // are sent with the edited question rather than removed with what it replaces.
        final int lastSentId = messages.stream()
                .filter(AskStroomAIService::sendsAttachments)
                .mapToInt(AiChatMessage::getId)
                .max()
                .orElse(0);
        final List<AiChatMessage> toRemove = messages.stream()
                .filter(msg -> msg.getId() >= question.getId())
                .filter(msg -> msg.getMessageType() != AiMessageType.ATTACHMENT || msg.getId() < lastSentId)
                .toList();
        // The lists pasted in the question as it was are saved again from the text as it is now, so none is
        // duplicated or left holding values the user took out.
        final List<Integer> pastedBefore = pastedListsOf(messages, question);
        final AskStroomAiRequest edited = new AskStroomAiRequest(request.getAiChat(), request.getConfig(), null,
                newText);
        // The removal is done by the new run, so that nothing else can start in the chat while it happens.
        runManager.start(chatId, run -> {
            removeMessages(toRemove);
            pastedBefore.forEach(attachmentId -> deleteAttachment(chatId, attachmentId));
            chatCompactor.onTurnChanged(chatId, question.getTurnId());
            savePastedLists(chatId, newText);
            aiService.storeMessage(chatId, AiMessageType.USER_MESSAGE, tab.snapshotId(), newText);
            chatTitler.nameFromQuestion(chatId, newText);
            answerQuestion(chatId, edited);
        });
        return new AskStroomAiResponse(null, tab.resend());
    }

    /**
     * Compacts a chat now, in a run of its own: earlier turns are replaced, in what the model sees, by their
     * digests and a summary written by the model. The latest turns are kept in full, and nothing is deleted.
     *
     * @param request The chat, the config giving the model, and what the summary should focus on.
     * @return An empty response; the result appears in the chat.
     * @throws AiChatRunManager.AiChatBusyException if the chat is busy.
     */
    public AskStroomAiResponse compactChat(final CompactAiChatRequest request) {
        final Integer chatId = NullSafe.get(request.getAiChat(), AiChat::getId);
        aiService.verifyOwnership(chatId);
        final OpenAIModelDoc modelDoc = getModelDocForCompaction(request.getConfig(), chatId);
        final ChatModel chatModel = modelDoc != null
                ? getChatModel(modelDoc)
                : null;
        runManager.start(chatId, run -> {
            if (!chatCompactor.compactNow(chatId, modelDoc, chatModel, request.getInstructions(),
                    runManager.stopFlag(chatId)::get)) {
                aiService.storeMessage(chatId, AiMessageType.WARNING, NOTHING_TO_COMPACT);
            }
        });
        return new AskStroomAiResponse(null);
    }

    /**
     * Answers something the agent asked the user's approval for.
     *
     * @param request The chat, the request being answered, and the answer.
     * @return True if what was asked for has been done.
     */
    public Boolean answerApproval(final AnswerAiApprovalRequest request) {
        final Integer chatId = NullSafe.get(request.getAiChat(), AiChat::getId);
        aiService.verifyOwnership(chatId);
        final AiChatMessage message = aiService.getMessages(chatId).stream()
                .filter(m -> m.getId() == request.getMessageId()
                             && m.getMessageType() == AiMessageType.APPROVAL_REQUEST)
                .findFirst()
                .orElseThrow(() -> new RuntimeException("There is no request for approval "
                                                        + request.getMessageId() + " in this chat."));
        if (ToolApprovalService.read(message).isPresent()) {
            final ToolApprovalRequest.Status status = toolApprovalService.answer(chatId, message, request);
            if (status == ToolApprovalRequest.Status.ANSWERED) {
                carryOn(chatId);
            }
            return status != ToolApprovalRequest.Status.EXPIRED;
        }
        return memoryService.answerApproval(chatId, request.getMessageId(), request.isApproved())
               == ApprovalStatus.APPROVED;
    }

    /**
     * @param config The user's settings, for the model whose MCP servers to ask.
     * @return The prompts the model's MCP servers offer, as slash commands. Servers that can't be reached are left
     * out.
     */
    public List<AiMcpPrompt> listMcpPrompts(final AskStroomAiConfig config) {
        final OpenAIModelDoc modelDoc = getModelDoc(config);
        try (final McpToolset toolset = mcpToolServerFactory.createToolset(modelDoc)) {
            return McpPrompts.commands(toolset.prompts());
        }
    }

    /**
     * @return An MCP server's prompt, filled in, for the user to check before sending it. It is never sent to the
     * model without the user sending it.
     */
    public AiMcpPromptText getMcpPrompt(final GetAiMcpPromptRequest request) {
        final OpenAIModelDoc modelDoc = getModelDoc(request.getConfig());
        try (final McpToolset toolset = mcpToolServerFactory.createToolset(modelDoc)) {
            return new AiMcpPromptText(toolset.getPrompt(request.getServer(), request.getName(),
                    request.getArguments()));
        }
    }

    /**
     * Answers a form an MCP tool asked the user to fill in.
     */
    public Boolean answerElicitation(final AnswerAiElicitationRequest request) {
        final int chatId = NullSafe.getOrElse(request.getAiChat(), AiChat::getId, 0);
        aiService.verifyOwnership(chatId);
        // Questions from Stroom AI's own agent stopped the run to wait for the answer, so it carries on now.
        if (mcpElicitationsProvider.get().answer(chatId, request.getMessageId(), request.getAction(),
                request.getAnswer())) {
            carryOn(chatId);
        }
        return true;
    }

    /**
     * @param chatId The chat.
     * @return The memory the chat can see, and the changes the agent has made to memory in it.
     */
    public AiMemoryListResponse listMemory(final int chatId) {
        aiService.verifyOwnership(chatId);
        return new AiMemoryListResponse(memoryService.listAll(chatId), memoryService.listChanges(chatId));
    }

    /**
     * Saves a piece of memory the user has written or edited.
     */
    public AiMemory saveMemory(final SaveAiMemoryRequest request) {
        final int chatId = NullSafe.getOrElse(request.getAiChat(), AiChat::getId, 0);
        aiService.verifyOwnership(chatId);
        return memoryService.saveByUser(chatId, request.getPath(), request.getContent(), request.getVersion());
    }

    /**
     * Deletes a piece of memory, or all memory in a folder.
     */
    public Boolean deleteMemory(final DeleteAiMemoryRequest request) {
        final int chatId = NullSafe.getOrElse(request.getAiChat(), AiChat::getId, 0);
        aiService.verifyOwnership(chatId);
        memoryService.deleteByUser(chatId, request.getPath(), request.getVersion());
        return true;
    }

    /**
     * Undoes a change the agent made to memory.
     */
    public Boolean undoMemoryChange(final UndoAiMemoryChangeRequest request) {
        final int chatId = NullSafe.getOrElse(request.getAiChat(), AiChat::getId, 0);
        aiService.verifyOwnership(chatId);
        memoryService.undoChange(chatId, request.getMessageId());
        return true;
    }

    /**
     * @param chatId The chat.
     * @return The decisions the user has made about tools in the chat, and whether 'approve everything' is on.
     */
    public AiToolApprovalsResponse listToolApprovals(final int chatId) {
        aiService.verifyOwnership(chatId);
        return new AiToolApprovalsResponse(toolApprovalService.list(chatId), aiDao.isApproveEverything(chatId),
                NullSafe.getOrElse(aiConfigProvider.get(), AiConfig::isAllowApproveEverything, false));
    }

    /**
     * Removes a decision the user made about a tool in a chat.
     */
    public Boolean removeToolApproval(final int chatId, final int approvalId) {
        aiService.verifyOwnership(chatId);
        return toolApprovalService.remove(chatId, approvalId);
    }

    /**
     * Removes every decision the user made about tools in a chat.
     */
    public Boolean resetToolApprovals(final int chatId) {
        aiService.verifyOwnership(chatId);
        toolApprovalService.reset(chatId);
        return true;
    }

    /**
     * Sets how the agent works in a chat. It applies from the next question, and to a run carried on later.
     */
    public void setAgentMode(final int chatId, final AiAgentMode mode) {
        aiService.verifyOwnership(chatId);
        aiDao.setAgentMode(chatId, Objects.requireNonNullElse(mode, AiAgentMode.AGENT));
    }

    /**
     * Turns 'approve everything' on or off for a chat. It can only be turned on if an administrator allows it.
     *
     * @param request The chat, and whether to turn it on.
     * @return True once done.
     */
    public Boolean setApproveEverything(final SetAiApproveEverythingRequest request) {
        final Integer chatId = NullSafe.get(request.getAiChat(), AiChat::getId);
        aiService.verifyOwnership(chatId);
        if (request.isEnabled()
            && !NullSafe.getOrElse(aiConfigProvider.get(), AiConfig::isAllowApproveEverything, false)) {
            throw new RuntimeException("An administrator has not allowed 'approve everything'.");
        }
        aiDao.setApproveEverything(chatId, request.isEnabled());
        return true;
    }

    /**
     * Carries on answering the chat's latest question, e.g. once the user has answered a request to approve tool
     * calls: in the run that is waiting for them, or in a new run if that run has stopped.
     */
    private void carryOn(final int chatId) {
        final AskStroomAiRequest request = continuingRequest(chatId);
        try {
            runManager.continueRun(chatId, run -> answerQuestion(chatId, request));
        } catch (final AiChatRunManager.AiChatBusyException e) {
            if (runDao.getActive(chatId).isPresent()) {
                throw e;
            }
            runManager.start(chatId, run -> answerQuestion(chatId, request));
        }
    }

    /**
     * @return A request to carry on answering the chat's latest question with the model it was being answered with.
     */
    private AskStroomAiRequest continuingRequest(final int chatId) {
        final AiChat chat = aiService.getChat(chatId);
        final String question = aiService.getMessages(chatId).reversed().stream()
                .filter(m -> m.getMessageType() == AiMessageType.USER_MESSAGE)
                .map(AiChatMessage::getMessage)
                .findFirst()
                .orElseThrow(() -> new RuntimeException("There is no question to carry on with in this chat."));
        final String modelUuid = aiDao.getUsage(chatId).modelDocUuid();
        final AskStroomAiConfig defaultConfig = defaultConfigProvider.get();
        final AskStroomAiConfig config = modelUuid == null || defaultConfig == null
                ? defaultConfig
                : defaultConfig.copy().modelRef(new DocRef(OpenAIModelDoc.TYPE, modelUuid)).build();
        return new AskStroomAiRequest(chat, config, null, question);
    }

    /**
     * @return The model to write a compaction's summary with. Separate so tests need no model.
     */
    OpenAIModelDoc getModelDocForCompaction(final AskStroomAiConfig config, final Integer chatId) {
        return getModelDoc(config, chatId);
    }

    /**
     * Undoes a chat's latest compaction that is in use, so the model sees the turns it covered as an earlier
     * compaction left them (or in full). If the chat is still too large, the next question compacts it again.
     *
     * @param request The chat, and the compaction to undo.
     * @return True once undone.
     * @throws AiChatRunManager.AiChatBusyException if the chat is busy.
     */
    public AiContextUsage undoCompaction(final UndoAiCompactionRequest request) {
        final Integer chatId = NullSafe.get(request.getAiChat(), AiChat::getId);
        aiService.verifyOwnership(chatId);
        if (runDao.getActive(chatId).isPresent()) {
            throw new AiChatRunManager.AiChatBusyException(chatId);
        }
        final AiChatMessage latest = ChatCompactor.currentCompactionMessage(aiService.getMessages(chatId))
                .orElse(null);
        if (latest == null || latest.getId() != request.getMessageId()) {
            throw new RuntimeException("Only the latest compaction of a chat can be undone.");
        }
        aiService.deleteMessage(latest.getId());
        return contextAssembler.estimateUsage(chatId);
    }

    /// @param skillCatalogue The skills the user can read.
    @Inject
    void setSkillCatalogue(final SkillCatalogue skillCatalogue) {
        this.skillCatalogue = skillCatalogue;
    }

    /// @return The skills the user can read, as the chat's slash commands (`/skill:<name>`) that run them by name,
    /// each with its parameters: a default is said in its description.
    public List<AiSkill> listSkills() {
        if (skillCatalogue == null) {
            return List.of();
        }
        return skillCatalogue.readable(List.of()).stream()
                .map(listed -> new AiSkill(listed.skill().name(), listed.folderPath(),
                        SkillInvocations.PREFIX + SkillDoc.slug(listed.skill().name()),
                        listed.skill().description(),
                        listed.skill().parameters().stream()
                                .map(parameter -> new AiMcpPromptArgument(parameter.name(),
                                        parameter.description() + (parameter.defaultValue() == null
                                                ? ""
                                                : " (default " + parameter.defaultValue() + ")"),
                                        parameter.required()))
                                .toList()))
                .toList();
    }

    /// @param answerLinks Links the documents and streams answers mention.
    @Inject
    void setAnswerLinks(final AnswerLinks answerLinks) {
        this.answerLinks = answerLinks;
    }

    /// @param chatToolCallContexts Gives the zone the chat's download shows times in. Optional: a module of the
    ///                             chat alone (e.g. in a test) may not have it, so its times are in UTC.
    @com.google.inject.Inject(optional = true)
    void setChatToolCallContexts(final ChatToolCallContexts chatToolCallContexts) {
        this.chatToolCallContexts = chatToolCallContexts;
    }

    /// @param chatBrowserZones The time zone of the browser each chat was last asked from.
    @Inject
    void setChatBrowserZones(final ChatBrowserZones chatBrowserZones) {
        this.chatBrowserZones = chatBrowserZones;
    }

    // The zone of the browser the chat is asked from, for the tools' 'local' time zone.
    private void recordBrowserZone(final Integer chatId, final AskStroomAiRequest request) {
        recordBrowserZone(chatId, request.getLocalZoneId());
    }

    // As above, given the zone the client sent.
    private void recordBrowserZone(final Integer chatId, final String localZoneId) {
        if (chatBrowserZones != null) {
            chatBrowserZones.record(chatId, localZoneId);
        }
    }

    // The answer with the documents and streams it mentions linked, if they can be.
    private String withLinks(final int chatId, final String answer) {
        return answerLinks == null
                ? answer
                : answerLinks.link(chatId, answer);
    }

    /**
     * Sets how long an edit waits for the chat's run to stop. For testing.
     */
    void setStopWait(final Duration stopWait) {
        this.stopWait = stopWait;
    }

    /// Sets how long a question waits for a compaction started while its chat was idle. For testing.
    ///
    /// @param idleCompactionWait The longest a question waits.
    void setIdleCompactionWait(final Duration idleCompactionWait) {
        this.idleCompactionWait = idleCompactionWait;
    }

    // Steers the chat's run with the message, or starts a run to answer it. A compaction started while the chat was
    // idle is not a run the message can steer, and a question can't start while it works: it is waited for, then
    // the question is asked as usual. The job may start one at any moment (e.g. between the wait and the steer, or
    // between the steer finding no run and the start), so it is tried again, a few times, within one overall wait.
    // One Stop pressed while the message waits stops the compaction and drops the message: it is neither stored nor
    // asked. Returns true if the message was sent (steered a run or started one), false if it was dropped.
    private boolean askOrSteer(final int chatId, final AskStroomAiRequest request, final TabSnapshots.Stored tab) {
        final long deadlineMs = System.currentTimeMillis() + idleCompactionWait.toMillis();
        for (int attempt = 1; ; attempt++) {
            if (waitForIdleCompaction(chatId, deadlineMs) == IdleCompactionWait.STOPPED_BY_USER) {
                LOGGER.debug(() -> "The user stopped the idle compaction of chat " + chatId
                                   + " that a message waited for, so the message is not sent");
                return false;
            }
            final Steered steered = steer(chatId, request.getMessage(), tab.snapshotId());
            if (steered == Steered.STEERED) {
                return true;
            }
            if (steered == Steered.NO_RUN) {
                try {
                    runManager.start(chatId, run -> {
                        savePastedLists(chatId, request.getMessage());
                        aiService.storeMessage(chatId, AiMessageType.USER_MESSAGE, tab.snapshotId(),
                                request.getMessage());
                        chatTitler.nameFromQuestion(chatId, request.getMessage());
                        answerQuestion(chatId, request);
                    });
                    return true;
                } catch (final AiChatRunManager.AiChatBusyException e) {
                    // Any other run keeps today's behaviour.
                    if (runDao.getActiveIdleCompaction(chatId).isEmpty()) {
                        throw e;
                    }
                }
            }
            LOGGER.debug("An idle compaction started as the question arrived, so it waits for it");
            if (attempt >= MAX_IDLE_COMPACTION_ATTEMPTS) {
                throw new AiChatRunManager.AiChatBusyException(chatId, IDLE_COMPACTION_TIMED_OUT);
            }
        }
    }

    /// Waits for the chat's compaction started while it was idle, if it has one working, so that a question asked
    /// meanwhile is asked once it has finished (or been stopped) rather than failing as busy or being left to steer
    /// a run that answers nothing. Package-private for testing.
    ///
    /// If the user stops the compaction while the question waits, the one Stop is for both: the wait ends as soon
    /// as the stop is recorded, without waiting for the compaction to wind down, and says so, so that the question
    /// is not asked. The stop is seen in the run's status and stop reason in the database, so it is seen whichever
    /// node the Stop, the compaction and this wait are on. A compaction the user had already stopped before the
    /// question arrived is only waited for, and the question is asked once it has stopped.
    ///
    /// @param chatId     The chat.
    /// @param deadlineMs The latest time to wait until.
    /// @return [IdleCompactionWait#STOPPED_BY_USER] if the user stopped the compaction while the question waited,
    /// otherwise [IdleCompactionWait#ASK] (including when there was nothing to wait for).
    /// @throws AiChatRunManager.AiChatBusyException If the compaction has not finished by the deadline.
    IdleCompactionWait waitForIdleCompaction(final int chatId, final long deadlineMs) {
        final AiChatRun idleRun = runDao.getActiveIdleCompaction(chatId).orElse(null);
        if (idleRun == null) {
            return IdleCompactionWait.ASK;
        }
        LOGGER.debug(() -> "A question in chat " + chatId + " waits for idle compaction run " + idleRun.getId());
        // A Stop pressed before the question was sent was for the compaction alone.
        final boolean stoppedBeforeTheQuestion = isStoppedByUser(idleRun);
        while (true) {
            final AiChatRun current = runDao.get(idleRun.getId()).orElse(null);
            if (!stoppedBeforeTheQuestion && isStoppedByUser(current)) {
                return IdleCompactionWait.STOPPED_BY_USER;
            }
            if (current == null || !current.isActive()) {
                return IdleCompactionWait.ASK;
            }
            if (System.currentTimeMillis() > deadlineMs) {
                throw new AiChatRunManager.AiChatBusyException(chatId, IDLE_COMPACTION_TIMED_OUT);
            }
            ThreadUtil.sleepIgnoringInterrupts(STOP_POLL_INTERVAL.toMillis());
        }
    }

    // True if the user has asked the run to stop (it may still be stopping), e.g. by pressing Stop.
    private static boolean isStoppedByUser(final AiChatRun run) {
        return run != null
               && run.getStopReason() == AiChatRunStopReason.USER
               && (run.getStatus() == AiChatRunStatus.STOPPING || run.getStatus() == AiChatRunStatus.STOPPED);
    }

    /// Compacts a chat that has been left idle, ahead of its user's return, if it is over the idle threshold (see
    /// [ChatCompactor#compactWhileIdle]). It is measured here, cheaply; only a chat over the threshold gets a run, in
    /// which it is compacted with the model the chat was last answered with (or the default). Must be called as the
    /// chat's owner, whom the run runs as.
    ///
    /// @param idleChat The chat, as found idle.
    /// @return What was done.
    public IdleCompactionResult compactWhileIdle(final AiDao.IdleChat idleChat) {
        final int chatId = idleChat.chatId();
        final OpenAIModelDoc modelDoc;
        try {
            modelDoc = getModelDocForCompaction(null, chatId);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "No model to compact idle chat " + chatId + " with: " + e.getMessage(), e);
            return IdleCompactionResult.CANNOT_COMPACT;
        }
        if (!chatCompactor.isOverIdleThreshold(chatId, modelDoc)) {
            return IdleCompactionResult.UNDER_THRESHOLD;
        }
        final ChatModel chatModel = getChatModel(modelDoc);
        final Optional<AiChatRun> run = runManager.startIdleCompaction(chatId, started -> {
            // The chat may have changed since it was found idle, e.g. a question asked, or compacted by a run on
            // another node that found it too.
            final int lastMessageId = aiDao.getLatestMessageId(chatId);
            if (lastMessageId != idleChat.lastMessageId()) {
                LOGGER.debug(() -> "Idle chat " + chatId + " has changed since it was found, so is not compacted");
                return;
            }
            chatCompactor.compactWhileIdle(chatId, modelDoc, chatModel, runManager.stopFlag(chatId)::get);
        });
        return run.isPresent()
                ? IdleCompactionResult.STARTED
                : IdleCompactionResult.BUSY;
    }

    /**
     * Stops the chat's active run, if it has one, and waits for it to stop.
     *
     * @throws AiChatRunManager.AiChatBusyException if it does not stop in time.
     */
    private void stopAndWait(final int chatId, final AiChatRunStopReason reason) {
        if (runDao.getActive(chatId).isEmpty()) {
            return;
        }
        runManager.stop(chatId, reason);
        final long deadline = System.currentTimeMillis() + stopWait.toMillis();
        while (runDao.getActive(chatId).isPresent()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AiChatRunManager.AiChatBusyException(chatId);
            }
            ThreadUtil.sleepIgnoringInterrupts(STOP_POLL_INTERVAL.toMillis());
        }
    }

    private void removeMessages(final List<AiChatMessage> messages) {
        for (final AiChatMessage message : messages.reversed()) {
            if (isAttachmentMessage(message)) {
                deleteAttachment(message.getChatId(), message.getAttachmentId());
            } else {
                aiService.deleteMessage(message.getId());
            }
        }
    }

    // True if the message is one the user sent, which takes with it the tables and documents attached before it.
    private static boolean sendsAttachments(final AiChatMessage message) {
        return message.getMessageType() == AiMessageType.USER_MESSAGE
               || message.getMessageType() == AiMessageType.STEER_MESSAGE
               || message.getMessageType().isQueuedSteer();
    }

    /// @return True if the message is the one an attachment belongs to, so goes with it. A question, or a message
    /// that steers a run, refers to the snapshot of the tab it was sent with, which other messages may share, so the
    /// snapshot is kept when the message is removed (it goes with the chat, or once its retention ends).
    static boolean isAttachmentMessage(final AiChatMessage message) {
        return message.getAttachmentId() != null
               && message.getMessageType() != AiMessageType.USER_MESSAGE
               && message.getMessageType() != AiMessageType.STEER_MESSAGE
               && !message.getMessageType().isQueuedSteer();
    }

    /**
     * Deletes an attachment (with the message that refers to it), its profile, and their local files.
     */
    private void deleteAttachment(final int chatId, final int attachmentId) {
        workspaceDao.findFile(chatId, profilePath(attachmentId)).ifPresent(profileId -> {
            aiService.deleteAttachment(profileId);
            attachmentFileStore.deleteAttachmentFile(profileId);
        });
        aiService.deleteAttachment(attachmentId);
        attachmentFileStore.deleteAttachmentFile(attachmentId);
    }

    /**
     * If the chat has a run working on a question, stores the message for the run to pick up at its next safe
     * point, with the snapshot of the tab the user attached sent with it.
     *
     * @return Whether the message was given to a run, there is no run to give it to, or the chat's run is a
     * compaction started while it was idle, which the message must wait for.
     */
    private Steered steer(final int chatId, final String message, final Integer snapshotId) {
        final AiChatRun active = runDao.getActive(chatId).orElse(null);
        if (active == null || active.getStatus() == AiChatRunStatus.STOPPING) {
            return Steered.NO_RUN;
        }
        if (runDao.getActiveIdleCompaction(chatId).isPresent()) {
            // It answers no question and picks up no messages, so the question waits for it.
            return Steered.IDLE_COMPACTION;
        }
        if (active.getStatus() == AiChatRunStatus.WAITING_FOR_USER
            && active.getStopReason() == AiChatRunStopReason.NEEDS_INPUT) {
            // A tool is waiting for the user to fill in a form, holding the run's thread. A message sent instead
            // puts the form aside, so the tool is told it wasn't answered, and the run carries on with the message.
            savePastedLists(chatId, message);
            aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, snapshotId, message);
            mcpElicitationsProvider.get().supersedePending(chatId);
            return Steered.STEERED;
        }
        if (active.getStatus() == AiChatRunStatus.WAITING_FOR_USER) {
            savePastedLists(chatId, message);
            aiService.storeMessage(chatId, AiMessageType.STEER_MESSAGE, snapshotId, message);
            sentInstead(chatId, message);
            return Steered.STEERED;
        }
        // Queued until the run's current step finishes, unless the user sends it now. Its lists are saved first,
        // so the run picks them up before it.
        final List<Integer> pasted = savePastedLists(chatId, message);
        final AiChatMessage steerMessage = aiService.storeMessage(chatId, AiMessageType.QUEUED_STEER_MESSAGE,
                snapshotId, message);
        final AiChatRun now = runDao.getActive(chatId).orElse(null);
        if (now == null) {
            // The run finished as the message arrived, so it will not see it. Ask it as a question instead (which
            // saves its lists again).
            aiService.deleteMessage(steerMessage.getId());
            pasted.forEach(attachmentId -> deleteAttachment(chatId, attachmentId));
            return Steered.NO_RUN;
        }
        if (runDao.getActiveIdleCompaction(chatId).isPresent()) {
            // The run finished as the message arrived, and an idle compaction started in its place, which would
            // never pick the message up. The question waits for it instead.
            aiService.deleteMessage(steerMessage.getId());
            pasted.forEach(attachmentId -> deleteAttachment(chatId, attachmentId));
            return Steered.IDLE_COMPACTION;
        }
        if (now.getStatus() == AiChatRunStatus.WAITING_FOR_USER) {
            // The run stopped for the user as the message arrived, so will not read it: it is taken up here, unless the
            // run took it up as it stopped. Otherwise a message typed just after a form was shown, as the run that
            // showed it was still stopping, would be left unread, the form unanswered, and the chat would wait for
            // ever.
            takeUpSentAsItStopped(chatId);
        }
        LOGGER.debug(() -> "Steering run " + active.getId() + " of chat " + chatId);
        return Steered.STEERED;
    }

    // A message sent instead of answering what the chat's run stopped for: a request for approval has its calls
    // denied, with the message as the reason, and questions are put aside; the run carries on with the message.
    private void sentInstead(final int chatId, final String message) {
        toolApprovalService.pending(chatId).ifPresent(pending ->
                toolApprovalService.denyAll(pending, "The user sent a message instead: " + message));
        mcpElicitationsProvider.get().supersedePending(chatId);
        carryOn(chatId);
    }

    /// Takes up what the user sent to steer the chat's run that it never read, as it stopped to wait for them
    /// (the run tells this once it has stopped, and a message stored as it stopped is checked here too, so one
    /// sent at any moment is taken up, once). Each message is marked sent, as the run would have marked it. The
    /// first sent after what the run stopped for (its form or request for approval) was shown is the user's reply
    /// to it, as a message sent once the run has stopped is: the run carries on with it. One sent before that is
    /// left for the run to read when it carries on, as it was. Package-private for testing.
    ///
    /// @param chatId The chat.
    void takeUpSentAsItStopped(final int chatId) {
        final AiChatRun active = runDao.getActive(chatId).orElse(null);
        // A tool waiting for a form to be filled in holds the run's thread, which reads the message itself.
        if (active == null
            || active.getStatus() != AiChatRunStatus.WAITING_FOR_USER
            || active.getStopReason() == AiChatRunStopReason.NEEDS_INPUT) {
            return;
        }
        final List<AiChatMessage> messages = aiService.getMessages(chatId);
        final int askedId = messages.stream()
                .filter(message -> message.getMessageType() == AiMessageType.ELICITATION
                                   || message.getMessageType() == AiMessageType.APPROVAL_REQUEST)
                .mapToInt(AiChatMessage::getId)
                .max()
                .orElse(0);
        String reply = null;
        for (final AiChatMessage message : messages) {
            // Marked sent once only, so taken up here or by the run, not both.
            if (message.getMessageType().isQueuedSteer()
                && aiService.changeMessageType(chatId, message.getId(), AiChatRunManager.QUEUED_STEERS,
                    AiMessageType.STEER_MESSAGE)
                && message.getId() > askedId
                && reply == null) {
                reply = message.getMessage();
            }
        }
        if (reply == null) {
            return;
        }
        LOGGER.debug(() -> "Taking up a message sent as the run of chat " + chatId + " stopped for the user");
        try {
            sentInstead(chatId, reply);
        } catch (final AiChatRunManager.AiChatBusyException e) {
            // Carried on already, by a later message taken up the other way, which reads this one too.
            LOGGER.debug(() -> "The run of chat " + chatId + " was carried on already");
        }
    }

    /// Sends a message the user sent to steer the chat's run now, rather than when the run's current step finishes:
    /// the run gives up waiting for a tool from an MCP server, and skips the rest of the step's tool calls, to pick
    /// it up.
    ///
    /// @param chatId    The chat.
    /// @param messageId The queued message.
    /// @return True if it will be sent now, false if it is no longer waiting (e.g. the run has picked it up).
    public boolean sendSteerNow(final int chatId, final int messageId) {
        aiService.verifyOwnership(chatId);
        return aiService.changeMessageType(chatId, messageId, Set.of(AiMessageType.QUEUED_STEER_MESSAGE),
                AiMessageType.SEND_NOW_STEER_MESSAGE);
    }

    /**
     * Resumes a chat whose last run stopped before finishing (stopped, interrupted or failed), by answering its
     * last question again in a new run. The model is told that an earlier attempt did not finish and that
     * anything it did may already have happened.
     *
     * @param request The chat and config. Any message or context in the request is ignored.
     * @return An empty response; the answer is delivered by polling.
     */
    public AskStroomAiResponse resumeRun(final AskStroomAiRequest request) {
        final Integer chatId = NullSafe.get(request.getAiChat(), AiChat::getId);
        aiService.verifyOwnership(chatId);
        recordBrowserZone(chatId, request);
        // An idle compaction stopped by the user answered no question, so is not what is resumed.
        final AiChatRun previous = runDao.getLatestShown(chatId).orElse(null);
        if (!AiChatRunManager.isResumable(previous)) {
            throw new RuntimeException("There is nothing to resume in this chat.");
        }
        final List<AiChatMessage> messages = aiService.getMessages(chatId);
        final AiChatMessage question = messages.reversed().stream()
                .filter(msg -> msg.getMessageType() == AiMessageType.USER_MESSAGE)
                .findFirst()
                .orElseThrow(() -> new RuntimeException("There is no question to resume in this chat."));

        final AskStroomAiRequest resumed = new AskStroomAiRequest(
                request.getAiChat(), request.getConfig(), null, resumeNote(previous) + question.getMessage());
        runManager.start(chatId, run -> answerQuestion(chatId, resumed));
        return new AskStroomAiResponse(null);
    }

    /**
     * @return A note to put before a question that is being answered again, saying why the earlier attempt
     * did not finish.
     */
    static String resumeNote(final AiChatRun previous) {
        final String how = previous.getStopReason() != null
                ? previous.getStopReason().getDisplayValue().toLowerCase()
                : previous.getStatus().getDisplayValue().toLowerCase();
        return "(An earlier attempt to answer this did not finish: " + how + ". Anything it did, such as changes "
               + "made with tools, may already have happened, so check the current state before repeating an "
               + "action.)\n\n";
    }

    /**
     * Works out the answer to the question in the request and stores it, or the error, in the chat.
     */
    private void answerQuestion(final int chatId, final AskStroomAiRequest request) {
        // The last message of the answer (or error), so anything the user sends after it can be found.
        int answeredUpTo = 0;
        try {
            String responseText = processQuestion(request);

            if (responseText != null && !CANCELLED_MESSAGE.equals(responseText)) {
                responseText = withLinks(chatId, responseText);
                answeredUpTo = aiService.storeMessage(chatId, AiMessageType.AI_RESPONSE, responseText).getId();
                auditLog.answer(ToolSession.chat(chatId), request.getMessage(), responseText,
                        runManager.isUnattended(chatId));
                chatCompactor.writeDigest(chatId);
                final ChatModel model = getChatModel(getModelDoc(request.getConfig(), chatId));
                // Keep the chat's name up to date with what it is about, now it has been answered.
                chatTitler.retitleIfDue(chatId, model);
                // Last, so the run ends as soon as they are offered.
                followUpSuggester.suggest(chatId, model);
                final String rt = responseText;
                LOGGER.debug(() -> "Response stored for chatId=" + chatId
                                   + " responseLength=" + rt.length());
            }
        } catch (final TaskTerminatedException | AiChatRunManager.WaitingForUserException e) {
            throw e;
        } catch (final RuntimeException e) {
            answeredUpTo = answerFailure(chatId, request, answeredUpTo, e);
        }
        if (answeredUpTo > 0) {
            answerLateMessages(chatId, request, answeredUpTo);
        }
    }

    /// Puts a failure answering a question in the chat, as an error, and says whether the turn is answered.
    /// A turn left unanswered fails the run, which can then be resumed with its steps kept (otherwise a model timeout
    /// would lose the turn's steps on Retry).
    ///
    /// @param chatId       The chat.
    /// @param request      The question's request.
    /// @param answeredUpTo The id of the answer, if it was stored before the failure (writing the digest, say),
    ///                     else 0.
    /// @param e            The failure.
    /// @return The id of the message the turn is answered up to, for late messages to be answered after: the
    /// error's when the answer was stored before it, else 0 (any late messages are answered here).
    /// @throws AiChatRunManager.ModelFailedException When the turn is left unanswered and nothing came after it.
    int answerFailure(final int chatId,
                      final AskStroomAiRequest request,
                      final int answeredUpTo,
                      final RuntimeException e) {
        LOGGER.debug(e::getMessage, e);
        final boolean timedOut = isTimeoutError(e);
        final String errorText = timedOut
                ? "The AI model took too long to respond and the request "
                  + "timed out. This can happen with complex questions, large "
                  + "context, or reasoning models. You can increase the timeout "
                  + "in the OpenAI Model document's HTTP Client Configuration "
                  + "settings (timeout field)."
                : usageLimitSaid(chatId, e);
        final int errorId = aiService.storeMessage(chatId, AiMessageType.ERROR, errorText).getId();
        if (answeredUpTo > 0) {
            // The answer was stored before the failure: the turn is answered, so the run isn't failed, and late
            // messages are answered after it as usual.
            return errorId;
        }
        if (!answerLateMessages(chatId, request, errorId)) {
            // The turn is left unanswered. The run fails, so it can be resumed with the steps taken so far kept,
            // rather than only asked again from scratch.
            throw new AiChatRunManager.ModelFailedException(
                    NullSafe.nonBlankStringElse(e.getMessage(), e.toString()),
                    timedOut
                            ? AiChatRunStopReason.MODEL_TIMED_OUT
                            : AiChatRunStopReason.ANSWER_FAILED);
        }
        return 0;
    }

    // The failure's message; for an API usage limit reached, said first in plain words with the checks the turn's tools
    // skipped because of it (otherwise only the agent's own prose said them, if it got to say anything).
    private String usageLimitSaid(final int chatId, final RuntimeException e) {
        if (!UsageLimits.reached(e)) {
            return e.getMessage();
        }
        List<String> skipped = List.of();
        try {
            final List<AiChatMessage> all = NullSafe.list(aiDao.getLatestQuestionOnwards(chatId));
            int question = all.size() - 1;
            while (question >= 0 && all.get(question).getMessageType() != AiMessageType.USER_MESSAGE) {
                question--;
            }
            skipped = UsageLimits.skippedChecks(all.subList(question + 1, all.size()).stream()
                    .filter(message -> message.getMessageType() == AiMessageType.TOOL_RESULT)
                    .map(AiChatMessage::getMessage)
                    .toList());
        } catch (final RuntimeException readFailure) {
            LOGGER.debug(() -> "The turn's skipped checks couldn't be read: " + readFailure.getMessage(), readFailure);
        }
        return UsageLimits.said(e.getMessage(), skipped);
    }

    /**
     * Answers anything the user sent after the answer was given but while the run was still finishing (e.g.
     * naming the chat). It was taken as steering the run, which no longer reads it, so it becomes the next
     * question instead, answered in this run. It is changed in place, so the chat shows it once.
     *
     * @return True if there were any to answer.
     */
    private boolean answerLateMessages(final int chatId, final AskStroomAiRequest request, final int answeredUpTo) {
        final List<AiChatMessage> late = aiService.getMessagesSince(chatId, answeredUpTo).stream()
                .filter(message -> message.getMessageType() == AiMessageType.STEER_MESSAGE
                                   || message.getMessageType().isQueuedSteer())
                .toList();
        if (late.isEmpty()) {
            return false;
        }
        // Suggestions for the last answer no longer apply.
        aiService.getMessagesSince(chatId, answeredUpTo).stream()
                .filter(message -> message.getMessageType() == AiMessageType.SUGGESTIONS)
                .forEach(message -> aiService.deleteMessage(message.getId()));
        final String question = late.stream()
                .map(AiChatMessage::getMessage)
                .collect(Collectors.joining("\n\n"));
        LOGGER.debug(() -> "Answering " + late.size() + " message(s) sent as chatId=" + chatId + " was finishing");
        aiService.askAsQuestion(late.getFirst().getId(), question);
        late.stream().skip(1).forEach(message -> aiService.deleteMessage(message.getId()));
        answerQuestion(chatId, new AskStroomAiRequest(request.getAiChat(), request.getConfig(), null, question));
        return true;
    }

    // ---------------------------------------------------------------------
    // Attachment lifecycle
    // ---------------------------------------------------------------------

    /**
     * Creates an attachment record and starts downloading the data.
     * For GeneralTableContext, data is already on the server so we convert synchronously.
     * For Dashboard/Query contexts, we submit an async download task.
     */
    private void createAttachment(final int chatId,
                                  final AskStroomAiContext context,
                                  final AskStroomAiConfig config) {
        if (context instanceof final DocumentReferenceContext documentReferenceContext) {
            // References to documents, which have nothing to download.
            documentReferences.attach(chatId, documentReferenceContext);
            return;
        }
        final AiAttachmentType attachmentType = switch (context) {
            case final DashboardTableContext dashboardTableContext -> AiAttachmentType.DASHBOARD;
            case final QueryTableContext queryTableContext -> AiAttachmentType.QUERY;
            case final GeneralTableContext generalTableContext -> AiAttachmentType.GENERAL;
            default -> throw new IllegalStateException("Unsupported context type: " + context.getClass().getName());
        };

        LOGGER.debug(() -> "createAttachment: chatId=" + chatId
                           + " type=" + attachmentType
                           + " description='" + context.getDescription() + "'");

        final String contextJson = JsonUtil.writeValueAsString(context);
        final AiChatAttachment attachment = aiService.createAttachment(chatId, attachmentType, contextJson);

        // Store an ATTACHMENT message in the chat history linking to this attachment.
        aiService.storeMessage(chatId, AiMessageType.ATTACHMENT, attachment.getId(),
                context.getDescription());

        if (context instanceof final GeneralTableContext generalTableContext) {
            // Synchronous — data is already in memory, just convert to markdown.
            processGeneralAttachment(attachment.getId(), chatId, generalTableContext,
                    getTableAnalysisConfig(config).getMaxTotalRows());
        } else {
            // Async download for Dashboard/Query contexts.
            submitAsyncDownload(attachment.getId(), chatId, context, config);
        }
    }

    /**
     * @return True if the attachment can still be used. If it has expired, or the user no longer has access to
     * the data it came from, its content is removed and the model is told it has gone.
     */
    private boolean isAvailable(final AiChatAttachment attachment) {
        try {
            workspaceStore.checkAvailable(attachment.getId());
            return true;
        } catch (final WorkspaceFileUnavailableException e) {
            LOGGER.debug(e::getMessage);
            return false;
        }
    }

    /// @param context      An attached table.
    /// @param queryService Finds the data source a StroomQL query reads.
    /// @return The UUID of the document whose data an attached table holds, so the user's access to it can be
    /// checked again whenever the table is used: the data source of a dashboard table, or the data source a query
    /// table's StroomQL reads. If a query's data source can't be found, its Query document instead, which is then
    /// checked for View.
    static String sourceDocUuid(final AskStroomAiContext context, final QueryService queryService) {
        return switch (context) {
            case final DashboardTableContext dashboard -> NullSafe.get(dashboard.getSearchRequest(),
                    DashboardSearchRequest::getSearch, Search::getDataSourceRef, DocRef::getUuid);
            case final QueryTableContext query -> {
                final String dataSourceUuid = queryDataSourceUuid(query, queryService);
                yield dataSourceUuid != null
                        ? dataSourceUuid
                        : NullSafe.get(query.getSearchRequest(), QuerySearchRequest::getSearchRequestSource,
                                SearchRequestSource::getOwnerDocRef, DocRef::getUuid);
            }
            default -> null;
        };
    }

    // The UUID of the data source a query table's StroomQL reads, or null if it can't be found.
    private static String queryDataSourceUuid(final QueryTableContext query, final QueryService queryService) {
        final String queryText = NullSafe.get(query.getSearchRequest(), QuerySearchRequest::getQuery);
        if (queryService == null || NullSafe.isBlankString(queryText)) {
            return null;
        }
        try {
            return queryService.getReferencedDataSource(queryText)
                    .map(DocRef::getUuid)
                    .orElse(null);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to find the data source of a query table: " + e.getMessage(), e);
            return null;
        }
    }

    /// Saves each long list pasted in a question ([PastedLists]) as a table attachment, as a table the user attaches
    /// is saved (with its profile), before the question, so the model can join with it rather than copy its values
    /// into a query. Every row is kept: the whole list is in the question too. A list that can't be saved is left in
    /// the question as it is.
    ///
    /// @param chatId  The chat.
    /// @param message The question, or a message that steers a run.
    /// @return The attachments saved, in order.
    List<Integer> savePastedLists(final int chatId, final String message) {
        final List<Integer> saved = new ArrayList<>();
        final List<PastedLists.PastedList> lists = PastedLists.find(message);
        for (int i = 0; i < lists.size(); i++) {
            final PastedLists.PastedList list = lists.get(i);
            final String description = PastedLists.DESCRIPTION + " " + (i + 1) + " from the message below";
            try {
                // The rows are kept in the attachment's file, not in its context.
                final AiChatAttachment attachment = aiService.createAttachment(chatId, AiAttachmentType.GENERAL,
                        JsonUtil.writeValueAsString(new GeneralTableContext(description, list.columns(), null)));
                aiService.storeMessage(chatId, AiMessageType.ATTACHMENT, attachment.getId(), description);
                saved.add(attachment.getId());
                processGeneralAttachment(attachment.getId(), chatId, new GeneralTableContext(description,
                        list.columns(), list.rows()), Integer.MAX_VALUE);
            } catch (final RuntimeException e) {
                LOGGER.warn(() -> "Unable to save a list pasted in chat " + chatId + ": " + e.getMessage(), e);
            }
        }
        return saved;
    }

    /// @param messages The chat's messages, in order.
    /// @param sent     A question, or a message that steered a run, among them.
    /// @return The attachments of the lists pasted in it ([#savePastedLists]): those saved after the message the
    /// user sent before it, as the model is given them.
    static List<Integer> pastedListsOf(final List<AiChatMessage> messages, final AiChatMessage sent) {
        final List<Integer> pasted = new ArrayList<>();
        final int index = messages.indexOf(sent);
        for (int i = index - 1; i >= 0; i--) {
            final AiChatMessage message = messages.get(i);
            if (sendsAttachments(message)) {
                break;
            }
            if (message.getMessageType() == AiMessageType.ATTACHMENT && message.getAttachmentId() != null
                && NullSafe.string(message.getMessage()).startsWith(PastedLists.DESCRIPTION)) {
                pasted.add(message.getAttachmentId());
            }
        }
        return pasted.reversed();
    }

    /**
     * Converts GeneralTableContext (in-memory table data) directly to a markdown file
     * in the attachment file store and marks the attachment as READY.
     */
    private void processGeneralAttachment(final int attachmentId,
                                          final int chatId,
                                          final GeneralTableContext generalTableContext,
                                          final int maxRows) {
        LOGGER.debug(() -> "processGeneralAttachment: attachmentId=" + attachmentId
                           + " cols=" + generalTableContext.getColumns().size()
                           + " rows=" + generalTableContext.getRows().size());
        try {
            aiService.updateAttachmentStatus(attachmentId, AiAttachmentStatus.DOWNLOADING,
                    null, null, null, false);

            final Path mdFile = attachmentFileStore.createAttachmentFile(attachmentId);
            final int[] rowCountHolder = {0};
            LOGGER.logDurationIfDebugEnabled(() -> {
                try (final BufferedWriter writer = Files.newBufferedWriter(mdFile)) {
                    // Write markdown header
                    final List<String> columns = generalTableContext.getColumns();
                    writer.write(columns.stream()
                            .map(col -> "| " + escapeMarkdownCell(col) + " ")
                            .collect(Collectors.joining()));
                    writer.write("|\n");
                    // Write separator row
                    writer.write(columns.stream()
                            .map(val -> "| --- ")
                            .collect(Collectors.joining()));
                    writer.write("|\n");
                    // Write rows
                    for (final List<String> rowValues : generalTableContext.getRows()) {
                        if (rowCountHolder[0] >= maxRows) {
                            break;
                        }
                        writer.write(rowValues.stream()
                                .map(val -> "| " + escapeMarkdownCell(val) + " ")
                                .collect(Collectors.joining()));
                        writer.write("|\n");
                        rowCountHolder[0]++;
                    }
                } catch (final IOException e) {
                    throw new UncheckedIOException(e);
                }
            }, () -> "processGeneralAttachment attachmentId=" + attachmentId
                     + " rows=" + rowCountHolder[0]);
            final int rowCount = rowCountHolder[0];
            final boolean truncated = rowCount < generalTableContext.getRows().size();

            final String description = generalTableContext.getDescription()
                                       + " (" + rowCount + " rows, "
                                       + generalTableContext.getColumns().size() + " cols"
                                       + (truncated
                    ? ", truncated to limit"
                    : "") + ")";
            storeAttachment(chatId, attachmentId, mdFile, description, null);
            aiService.updateAttachmentStatus(attachmentId, AiAttachmentStatus.READY,
                    rowCount, description, null, truncated);
        } catch (final Exception e) {
            LOGGER.debug(e::getMessage, e);
            aiService.updateAttachmentStatus(attachmentId, AiAttachmentStatus.ERROR,
                    null, null, e.getMessage(), false);
            attachmentFileStore.deleteAttachmentFile(attachmentId);
        }
    }

    /**
     * Stores an attachment's table in the chat's workspace, so it can be read on any node, along with a profile of
     * it made in code. Done before the attachment is marked as ready.
     */
    private void storeAttachment(final int chatId,
                                 final int attachmentId,
                                 final Path tableFile,
                                 final String description,
                                 final String sourceDocUuid) {
        workspaceStore.persist(attachmentId, attachmentPath(attachmentId), tableFile);
        workspaceStore.setRetention(attachmentId, sourceDocUuid);
        try (final Reader reader = Files.newBufferedReader(tableFile, StandardCharsets.UTF_8)) {
            final String profile = TableProfiler.profile(reader, description);
            final int profileId = workspaceStore.createFile(chatId, AiAttachmentType.WORKSPACE_FILE,
                    profilePath(attachmentId), null, profile);
            workspaceStore.setRetention(profileId, sourceDocUuid);
        } catch (final IOException | RuntimeException e) {
            // The table is still usable without its profile.
            LOGGER.warn(() -> "Unable to profile attachment " + attachmentId + ": " + e.getMessage(), e);
        }
    }

    /**
     * @return The path of an attached table in its chat's workspace.
     */
    static String attachmentPath(final int attachmentId) {
        return "/attachments/" + attachmentId + ".md";
    }

    /**
     * @return The path of the profile of an attached table in its chat's workspace.
     */
    static String profilePath(final int attachmentId) {
        return "/attachments/" + attachmentId + ".profile.md";
    }

    /**
     * Submits an async task to download table data from a Dashboard or Query search
     * and save the markdown to the attachment file store.
     */
    private void submitAsyncDownload(final int attachmentId,
                                     final int chatId,
                                     final AskStroomAiContext context,
                                     final AskStroomAiConfig config) {
        final Runnable runnable = taskContextFactory.context(
                "Download search results for AI analysis",
                taskContext -> {
                    // The download serves no HTTP request, though its thread may have inherited a finished one (see
                    // AiChatRunManager), which its search would fail on.
                    requestHolder.set(null);
                    // Stopping the chat stops the download.
                    backgroundTasks.started(chatId, taskContext);
                    try {
                        info(taskContext, () -> "Async download started: attachmentId=" + attachmentId
                                                + " chatId=" + chatId
                                                + " contextType=" + context.getClass().getSimpleName());
                        aiService.updateAttachmentStatus(attachmentId, AiAttachmentStatus.DOWNLOADING,
                                null, null, null, false);

                        final TableAnalysisConfig tableAnalysisConfig = getTableAnalysisConfig(config);
                        final int maxRows = tableAnalysisConfig.getMaxTotalRows();
                        final Path targetFile = attachmentFileStore.createAttachmentFile(attachmentId);
                        final TableDownloader.Downloaded downloaded = LOGGER.logDurationIfDebugEnabled(
                                () -> tableDownloader.download(context, maxRows, targetFile),
                                result -> "Download completed for attachmentId=" + attachmentId);
                        final boolean truncated = downloaded.truncated();
                        final long reportedRowCount = downloaded.rows();
                        final int colCount = downloaded.columns();

                        final String description = context.getDescription()
                                                   + " (" + reportedRowCount + " rows, " + colCount + " cols"
                                                   + (truncated
                                ? ", truncated to limit"
                                : "") + ")";

                        info(taskContext, () -> "Async download finished: attachmentId=" + attachmentId
                                                + " rows=" + reportedRowCount + " cols=" + colCount
                                                + " truncated=" + truncated);
                        storeAttachment(chatId, attachmentId, targetFile, description,
                                sourceDocUuid(context, queryService));
                        aiService.updateAttachmentStatus(attachmentId, AiAttachmentStatus.READY,
                                (int) reportedRowCount, description, null, truncated);
                    } catch (final Exception e) {
                        LOGGER.debug(e::getMessage, e);
                        aiService.updateAttachmentStatus(attachmentId, AiAttachmentStatus.ERROR,
                                null, null, taskContext.isTerminated()
                                        ? "Stopped before it finished downloading"
                                        : e.getMessage(), false);
                        attachmentFileStore.deleteAttachmentFile(attachmentId);
                    } finally {
                        backgroundTasks.ended(chatId, taskContext);
                    }
                });
        executorProvider.get().execute(runnable);
    }

    private void info(final TaskContext taskContext, final Supplier<String> message) {
        taskContext.info(message);
        LOGGER.debug(message);
    }

    // ---------------------------------------------------------------------
    // Question processing
    // ---------------------------------------------------------------------

    /**
     * Core question processing. Creates a single WORKING message that is updated in place
     * as processing progresses, then deleted when complete. Waits for any in-flight
     * attachments, then:
     * <ol>
     *     <li>Assembles the chat, compacting earlier turns if it is getting too large, and runs the agent loop,
     *     which makes the conversation smaller itself if the model says it is too large, and carries on.</li>
     *     <li>If that can't make it small enough, compacts the chat as far as it will go and runs the loop again,
     *     telling the model to carry on from the steps it had taken.</li>
     *     <li>If it still overflows, falls back to batch processing of the attachments, if there are any.</li>
     * </ol>
     */
    private String processQuestion(final AskStroomAiRequest request) {
        final Integer chatId = NullSafe.get(request.getAiChat(), AiChat::getId);
        if (chatId == null) {
            throw new RuntimeException("Cannot process question without a chat");
        }

        LOGGER.debug(() -> "processQuestion: chatId=" + chatId);

        final AskStroomAiConfig config = request.getConfig();
        final OpenAIModelDoc modelDoc = getModelDoc(config, chatId);
        final ChatModel chatModel = getChatModel(modelDoc);
        final int maxContextTokens = modelDoc.getMaxContextWindowTokens();
        final boolean debugEnabled = isDebugDetailEnabled(config, defaultConfigProvider.get());

        // Clear anything left behind by a previous question that did not get to clean up after
        // itself, or the chat would look like it was working forever.
        aiService.deleteWorkingMessages(chatId);

        // Create a single WORKING message that will be updated in place.
        final AiChatMessage workingMsg = aiService.storeMessage(
                chatId, AiMessageType.WORKING, "Working...");
        final int workingMessageId = workingMsg.getId();

        // Registered for the whole question rather than just for batch analysis, so that a stop issued
        // while waiting for attachments, or between retries, is seen at all.
        final AtomicBoolean cancelled = runManager.stopFlag(chatId);

        // A model with tools turned off (e.g. one that cannot call tools) gets a plain chat.
        try (final McpToolset toolset = modelDoc.isToolsEnabled()
                ? mcpToolServerFactory.createToolset(modelDoc, chatId)
                : McpToolset.EMPTY) {
            if (!toolset.isEmpty()) {
                LOGGER.debug(() -> "processQuestion: MCP tool servers active for chatId=" + chatId);
            }
            // Servers that could not be reached are left out, and the user is told why.
            toolset.getWarnings().forEach(warning ->
                    aiService.storeMessage(chatId, AiMessageType.WARNING, warning));

            // Wait for any DOWNLOADING attachments to become READY.
            LOGGER.logDurationIfDebugEnabled(
                    () -> waitForAttachments(chatId, workingMessageId),
                    () -> "waitForAttachments chatId=" + chatId);

            // Check for READY attachments.
            final List<AiChatAttachment> attachments = aiService.getAttachmentsByChatId(chatId);
            final List<AiChatAttachment> readyAttachments = attachments.stream()
                    .filter(a -> a.getStatus() == AiAttachmentStatus.READY)
                    .filter(a -> a.getAttachmentType() == null || a.getAttachmentType().isTableContext())
                    .filter(this::isAvailable)
                    .toList();

            LOGGER.debug(() -> "processQuestion: chatId=" + chatId
                               + " readyAttachments=" + readyAttachments.size());

            // With the documents attached as references, which the model is given a note about.
            final Map<Integer, AiChatAttachment> attachmentMap = Stream.concat(readyAttachments.stream(),
                            attachments.stream()
                                    .filter(a -> a.getAttachmentType() != null
                                                 && a.getAttachmentType().isReference())
                                    .filter(a -> a.getStatus() == AiAttachmentStatus.READY))
                    .collect(Collectors.toMap(AiChatAttachment::getId, a -> a));
            final ContextBudget budget = chatCompactor.budget(modelDoc);

            // Accumulate debug detail across all attempts.
            final StringBuilder debugLog = debugEnabled
                    ? new StringBuilder()
                    : null;

            // If the model says the request is too large, compact the chat as far as it will go and try once
            // more.
            for (int attempt = 1; ; attempt++) {
                if (cancelled.get()) {
                    LOGGER.info(() -> "processQuestion: cancelled before attempt for chatId=" + chatId);
                    return CANCELLED_MESSAGE;
                }

                final int currentAttempt = attempt;
                // Anything the user has sent to steer the run so far is part of the turn, so is assembled with it,
                // and messages they send after this are for the run to pick up. Worked out for each attempt, so a
                // message the turn already holds isn't picked up again.
                aiService.changeMessageTypes(chatId, AiChatRunManager.QUEUED_STEERS, AiMessageType.STEER_MESSAGE);
                final int steerAfterMessageId = aiDao.getLatestMessageId(chatId);
                final List<ChatMessage> messages = new ArrayList<>(chatCompactor.assemble(
                        request, chatId, attachmentMap, modelDoc, chatModel,
                        attempt == 1
                                ? CompactionMode.AUTO
                                : CompactionMode.FORCE,
                        null,
                        cancelled::get));
                if (attempt > 1) {
                    // Without this, the model sees its steps so far and tends to sum them up and stop.
                    messages.add(UserMessage.from(RESUMED_AFTER_OVERFLOW_NOTE));
                }

                LOGGER.debug(() -> "processQuestion: attempt " + currentAttempt
                                   + " messages=" + messages.size()
                                   + " chatId=" + chatId);

                // Proactive check: if the context window size is configured and we
                // have attachments, estimate the total token count. If it exceeds
                // the context window, go straight to batch processing to avoid a
                // wasteful round-trip that will fail.
                if (maxContextTokens > 0 && !readyAttachments.isEmpty() && currentAttempt == 1) {
                    final int estimatedTokens = estimateTokenCount(messages);
                    if (estimatedTokens > maxContextTokens) {
                        LOGGER.info(() -> "Estimated " + estimatedTokens
                                          + " tokens exceeds context window of " + maxContextTokens
                                          + " for chatId=" + chatId
                                          + ", going directly to batch processing");
                        if (debugLog != null) {
                            debugLog.append("### Proactive Overflow Detection\n\n")
                                    .append("Estimated tokens: ").append(estimatedTokens)
                                    .append(", context window: ").append(maxContextTokens)
                                    .append("\n\n---\n\n");
                        }
                        final String result = analyseWithAttachments(request, chatModel, maxContextTokens,
                                readyAttachments, chatId, workingMessageId, debugLog);
                        if (debugLog != null) {
                            storeDebugDetail(chatId, debugLog.toString());
                        }
                        return result;
                    }
                }

                try {
                    final ChatResponse chatResponse = processUnified(
                            chatModel, modelDoc, chatId, messages, currentAttempt, toolset, workingMessageId,
                            cancelled, debugLog, steerAfterMessageId, budget);
                    final String responseText = chatResponse.aiMessage().text();

                    // Capture successful attempt.
                    if (debugLog != null) {
                        debugLog.append("### Attempt ")
                                .append(currentAttempt)
                                .append(" (")
                                .append(messages.size())
                                .append(" messages) — SUCCESS\n\n")
                                .append(formatMessagesAsDebugDetail(messages, responseText));
                        storeDebugDetail(chatId, debugLog.toString());
                    }

                    return responseText;

                } catch (final Exception e) {
                    // A terminated task, or a stop flipped mid-call, is a deliberate stop rather
                    // than a failure. processUnified throws TaskTerminatedException when the task
                    // is terminated before the model call; treat both the same friendly way as a
                    // stop caught between attempts, rather than surfacing a raw error to the user.
                    if (e instanceof TaskTerminatedException || cancelled.get()) {
                        LOGGER.info(() -> "processQuestion: terminated/cancelled for chatId=" + chatId);
                        return CANCELLED_MESSAGE;
                    }

                    if (!ChatCompactor.isContextOverflowError(e)) {
                        throw e;
                    }

                    // Capture failed attempt.
                    if (debugLog != null) {
                        debugLog.append("### Attempt ")
                                .append(currentAttempt)
                                .append(" (")
                                .append(messages.size())
                                .append(" messages) — OVERFLOW\n\n")
                                .append("**The model said:** ")
                                .append(NullSafe.nonBlankStringElse(e.getMessage(), e.getClass().getSimpleName()))
                                .append("\n\nThe messages the attempt started with (its steps are above):\n\n")
                                .append(formatMessagesAsDebugDetail(messages, null))
                                .append("\n---\n\n");
                    }

                    if (currentAttempt >= 2) {
                        // Compacted as far as it will go - fall back to batch if there are attachments.
                        if (!readyAttachments.isEmpty()) {
                            LOGGER.info(() -> "Context overflow after compacting chatId=" + chatId
                                              + ", falling back to batch processing");
                            final String result = analyseWithAttachments(request, chatModel, maxContextTokens,
                                    readyAttachments, chatId, workingMessageId,
                                    debugLog);
                            if (debugLog != null) {
                                storeDebugDetail(chatId, debugLog.toString());
                            }
                            return result;
                        }
                        // No attachments and still overflowing. There is no partial answer to give
                        // here - nothing has been produced yet - so at least say what was tried.
                        throw new RuntimeException(
                                "The question is too large for the model's context window, even with the earlier "
                                + "messages compacted. Try a shorter question, start a new chat, or raise "
                                + "'Max Context Window Tokens' on the model document. "
                                + "The model said: " + e.getMessage(), e);
                    }
                    LOGGER.info(() -> "Context overflow for chatId=" + chatId + ", compacting and retrying");
                }
            }
        } finally {
            // Always clean up the WORKING message when processing is done.
            try {
                aiService.deleteMessage(workingMessageId);
            } catch (final Exception e) {
                LOGGER.debug(() -> "Failed to delete working message " + workingMessageId, e);
            }
        }
    }

    /**
     * Selects the stored messages that are sent to the model as conversation history: questions, answers and
     * attachments, up to and including the last question (the one being answered). ERROR rows are left out, as
     * the model would read them as its own earlier replies. Anything after the last question (e.g. a partial
     * answer from an attempt that was stopped) is left out too, so the question can be answered again.
     *
     * @param history All the messages in the chat, in order.
     * @return The messages to send, in the same order.
     */
    static List<AiChatMessage> selectHistoryForModel(final List<AiChatMessage> history) {
        return ContextAssembler.selectHistoryForModel(history);
    }


    /**
     * Sends the pre-built message list to the LLM and returns the full ChatResponse
     * so callers can access both the response text and any thinking/reasoning content.
     * <p>
     * Runs via {@link McpAgentChat}: the model is offered the built-in tools plus any MCP tools/resources
     * from its configured tool servers, tool calls are executed and fed back, and the loop repeats until
     * the model answers without calling a tool, the iteration cap is hit, or the task is stopped. With no
     * tools it is a single plain call.
     */
    private ChatResponse processUnified(final ChatModel chatModel,
                                        final OpenAIModelDoc modelDoc,
                                        final int chatId,
                                        final List<ChatMessage> messages,
                                        final int attempt,
                                        final McpToolset toolset,
                                        final int workingMessageId,
                                        final AtomicBoolean cancelled,
                                        final StringBuilder debugLog,
                                        final int steerAfterMessageId,
                                        final ContextBudget budget) {
        return taskContextFactory.contextResult(
                "AI data analysis",
                taskContext -> {
                    taskContext.info(() -> "Chat Id: " + chatId);

                    if (taskContext.isTerminated()) {
                        throw new TaskTerminatedException();
                    }

                    LOGGER.debug(() -> "processUnified: sending " + messages.size()
                                       + " messages to LLM for chatId=" + chatId
                                       + " (attempt " + attempt + ")");

                    // The agent loop offers the built-in tools plus any MCP tools; with no tools at all
                    // it degrades to a single plain call.
                    return mcpAgentChat.chat(chatModel, modelDoc, chatId, messages, toolset,
                            workingMessageId, cancelled, taskContext, attempt, debugLog, steerAfterMessageId,
                            budget);
                }).get();
    }

    /**
     * Performs parallel batch analysis over all READY attachments, reading markdown data
     * from the attachment file store. Each batch is submitted to the LLM concurrently.
     * Results are merged in a single pass. Used as a fallback when the unified
     * single-call approach exceeds the model's context window.
     */
    private String analyseWithAttachments(final AskStroomAiRequest request,
                                          final ChatModel chatModel,
                                          final int contextWindowTokens,
                                          final List<AiChatAttachment> attachments,
                                          final int chatId,
                                          final int workingMessageId,
                                          final StringBuilder debugLog) {
        return taskContextFactory.contextResult(
                "Batched AI data analysis",
                taskContext -> analyseWithAttachments(taskContext,
                        request, chatModel, contextWindowTokens, attachments, chatId, workingMessageId,
                        debugLog)).get();
    }

    private String analyseWithAttachments(final TaskContext taskContext,
                                          final AskStroomAiRequest request,
                                          final ChatModel chatModel,
                                          final int contextWindowTokens,
                                          final List<AiChatAttachment> attachments,
                                          final int chatId,
                                          final int workingMessageId,
                                          final StringBuilder debugLog) {
        // Shares the run's stop flag, so a stop issued before batch analysis started is not lost.
        final AtomicBoolean cancelled = runManager.stopFlag(chatId);

        // Either signal means stop: the explicit user stop, or the task being terminated.
        final BooleanSupplier stopRequested = () -> cancelled.get() || taskContext.isTerminated();

        info(taskContext, () -> "Reading attachments");

        final List<TableSource> sources = attachments
                .stream()
                .map(attachment -> new TableSource(
                        NullSafe.nonBlankStringElse(attachment.getDescription(), "Attachment " + attachment.getId()),
                        workspaceStore.localFile(attachment.getId()),
                        attachment.isTruncated()))
                .toList();

        final TableSummaryRequest summaryRequest = TableSummaryRequest
                .builder()
                .sources(sources)
                .chatModel(chatModel)
                .config(getTableAnalysisConfig(request.getConfig()))
                .query(request.getMessage())
                .context(contextAssembler.conversationContext(chatId,
                        conversationContextTokens(contextWindowTokens)))
                .contextWindowTokens(contextWindowTokens)
                .cancelled(stopRequested)
                .progressListener(new TableSummaryProgressListener() {
                    @Override
                    public void onBatchesBuilt(final int batchCount, final int sourceCount) {
                        final String message = "Analysing " + batchCount + " batch(es) across "
                                               + sourceCount + " attachment(s)...";
                        info(taskContext, () -> message);
                        aiService.updateMessageText(workingMessageId, message);
                    }

                    @Override
                    public void onBatchStarted(final int batchNumber, final int batchCount) {
                        final String message = "Analysing batch " + batchNumber + " of " + batchCount + "...";
                        info(taskContext, () -> message);
                        aiService.updateMessageText(workingMessageId, message);
                    }

                    @Override
                    public void onCancelledAwaitingBatches() {
                        aiService.updateMessageText(workingMessageId,
                                "Cancelled - waiting briefly for batches already in progress...");
                    }

                    @Override
                    public void onCancelledBeforeMerge(final int summaryCount) {
                        aiService.updateMessageText(workingMessageId,
                                "Cancelled - summarising the " + summaryCount
                                + " batch(es) completed so far...");
                    }
                })
                .build();

        // Batching is this caller's fallback rather than its normal path, so only this caller has cause
        // to explain it. Everything else the reader needs to know is added by the summariser.
        final AnswerNotes notes = new AnswerNotes()
                .add("The attached data was too large to analyse in a single call, so it was "
                     + "processed in batches, which may not capture cross-row patterns or "
                     + "cross-table comparisons as well");

        // The chat shows whatever came back, summary or not, as that is the answer to the question.
        return tableSummariser
                .summarise(summaryRequest, notes, debugLog, this::formatMessagesAsDebugDetail)
                .text();
    }

    /**
     * Formats a list of ChatMessages and the LLM response into a readable
     * markdown string suitable for storage as a DEBUG_DETAIL message.
     * Table data in user messages is truncated to keep the detail manageable.
     */
    private String formatMessagesAsDebugDetail(final List<ChatMessage> messages,
                                               final String responseText) {
        final int MAX_TABLE_LINES = 20;
        final StringBuilder sb = new StringBuilder();

        for (final ChatMessage msg : messages) {
            if (msg instanceof final SystemMessage systemMessage) {
                sb
                        .append("**System Prompt:**\n> ")
                        .append(systemMessage.text().replace("\n", "\n> "))
                        .append("\n\n");
            } else if (msg instanceof final UserMessage userMessage) {
                final String text = userMessage.singleText();
                // Truncate table data for readability.
                final String displayText = truncateTableData(text, MAX_TABLE_LINES);
                sb
                        .append("**User:**\n")
                        .append(displayText)
                        .append("\n\n");
            } else if (msg instanceof final AiMessage aiMessage) {
                sb
                        .append("**Assistant:**\n")
                        .append(aiMessage.text())
                        .append("\n\n");
            }
        }

        if (responseText != null) {
            sb
                    .append("**Response:**\n")
                    .append(responseText)
                    .append("\n\n");
        } else {
            sb
                    .append("*(No response — context overflow)*\n\n");
        }

        return sb.toString();
    }

    /**
     * Truncates markdown table data in a message to the given number of data rows.
     * Preserves the header and separator rows, then shows up to maxLines data rows
     * with a note about truncation.
     */
    private String truncateTableData(final String text,
                                     final int maxLines) {
        // Only truncate if text contains a Markdown table (pipe-delimited lines).
        if (!text.contains("| ---")) {
            return text;
        }

        final String[] lines = text.split("\n");
        final StringBuilder result = new StringBuilder();
        boolean inTable = false;
        int dataRowCount = 0;
        boolean truncated = false;

        for (final String line : lines) {
            if (line.startsWith("|")) {
                if (!inTable) {
                    inTable = true;
                    dataRowCount = 0;
                    result
                            .append(line)
                            .append('\n');
                    continue;
                }
                // Separator row (| --- | --- |).
                if (line.contains("---")) {
                    result
                            .append(line)
                            .append('\n');
                    continue;
                }
                // Data row.
                dataRowCount++;
                if (dataRowCount <= maxLines) {
                    result
                            .append(line)
                            .append('\n');
                } else if (!truncated) {
                    truncated = true;
                    result
                            .append("| *... (remaining rows truncated for display)* |\n");
                }
            } else {
                inTable = false;
                dataRowCount = 0;
                result
                        .append(line)
                        .append('\n');
            }
        }

        return result.toString();
    }

    /**
     * Stores a DEBUG_DETAIL message in the chat history.
     */
    /// @param config        The user's own settings, sent with the question, or null.
    /// @param defaultConfig The default settings, or null.
    /// @return True if a question's request detail is to be kept in the chat: as the user's settings say, else as
    /// the default does.
    static boolean isDebugDetailEnabled(final AskStroomAiConfig config, final AskStroomAiConfig defaultConfig) {
        return NullSafe.getOrElse(
                config != null
                        ? config
                        : defaultConfig,
                AskStroomAiConfig::isEnableDebugDetail,
                AskStroomAiConfig.DEFAULT_ENABLE_DEBUG_DETAIL);
    }

    private void storeDebugDetail(final int chatId, final String debugDetail) {
        try {
            aiService.storeMessage(chatId, AiMessageType.DEBUG_DETAIL, debugDetail);
        } catch (final Exception e) {
            LOGGER.warn(() -> "Failed to store debug detail for chatId=" + chatId, e);
        }
    }

    /**
     * Checks if the exception (or its cause chain) is a socket timeout error,
     * indicating the AI model took too long to respond.
     */
    private boolean isTimeoutError(final Exception e) {
        Throwable current = e;
        while (current != null) {
            if (current instanceof SocketTimeoutException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * Estimates the total token count for a list of chat messages using a simple
     * character-based approximation (~4 characters per token).
     */
    private int estimateTokenCount(final List<ChatMessage> messages) {
        int totalChars = 0;
        for (final ChatMessage message : messages) {
            totalChars += message.toString().length();
        }
        return totalChars / 4;
    }

    /**
     * Waits for any DOWNLOADING attachments to become READY (or ERROR).
     * Polls with a configurable interval and respects the overall timeout.
     * Updates the existing WORKING message in place to give the user progress feedback.
     */
    private void waitForAttachments(final int chatId, final int workingMessageId) {
        final long timeoutMs = NullSafe.getOrElse(
                defaultConfigProvider.get(),
                AskStroomAiConfig::getAttachmentDownloadTimeoutMs,
                AskStroomAiConfig.DEFAULT_ATTACHMENT_DOWNLOAD_TIMEOUT_MS);
        final long deadline = System.currentTimeMillis() + timeoutMs;

        LOGGER.debug(() -> "waitForAttachments: chatId=" + chatId + " timeoutMs=" + timeoutMs);

        final AtomicBoolean cancelled = runManager.stopFlag(chatId);

        while (System.currentTimeMillis() < deadline) {
            // Respect cancellation — exit immediately if the user has cancelled.
            if (cancelled != null && cancelled.get()) {
                return;
            }

            final List<AiChatAttachment> attachments = aiService.getAttachmentsByChatId(chatId);
            final boolean anyDownloading = attachments.stream()
                    .anyMatch(a -> a.getStatus() == AiAttachmentStatus.PENDING
                                   || a.getStatus() == AiAttachmentStatus.DOWNLOADING);

            if (!anyDownloading) {
                LOGGER.debug(() -> "waitForAttachments: chatId=" + chatId + " all attachments ready");
                return;
            }

            LOGGER.trace(() -> "waitForAttachments: chatId=" + chatId
                               + " still waiting, statuses=" + attachments.stream()
                                       .map(a -> a.getId() + ":" + a.getStatus())
                                       .collect(java.util.stream.Collectors.joining(",")));

            aiService.updateMessageText(workingMessageId,
                    "Waiting for table data download...");

            try {
                Thread.sleep(ATTACHMENT_POLL_INTERVAL_MS);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("Interrupted while waiting for attachments", e);
            }
        }

        // Timed out — log a warning but continue (the question will use whatever is READY).
        LOGGER.warn(() -> "Timed out waiting for attachment downloads for chat " + chatId);
        aiService.updateMessageText(workingMessageId,
                "Attachment download timed out, proceeding with available data");
    }

    /// @param contextWindowTokens The model's context window, or 0 if not known.
    /// @return How much of each batch's prompt the chat so far may take: a tenth of the context window, or
    /// [#DEFAULT_CONVERSATION_CONTEXT_TOKENS] if the window is not known, as it is sent with every batch.
    static int conversationContextTokens(final int contextWindowTokens) {
        return contextWindowTokens > 0
                ? Math.max(500, contextWindowTokens / 10)
                : DEFAULT_CONVERSATION_CONTEXT_TOKENS;
    }

    /**
     * @return The user's chosen model, or the default model if they have not chosen one, or the one they chose
     * no longer exists (e.g. their settings were saved before a model was set up, or the model was deleted).
     */
    /// The model a chat's question is answered with: the one the request names (the user's own choice), else the
    /// one the chat has used, else the default. So a change to the default model reaches the user's next new chat
    /// and doesn't switch a chat part-way through (a model switch mid-chat could have undesirable results).
    ///
    /// @param config The user's settings, naming their own model or none.
    /// @param chatId The chat, or null for none.
    /// @return The model.
    OpenAIModelDoc getModelDoc(final AskStroomAiConfig config, final Integer chatId) {
        if (NullSafe.get(config, AskStroomAiConfig::getModelRef) == null && chatId != null) {
            final String used = NullSafe.get(aiDao.getUsage(chatId), AiDao.ChatUsage::modelDocUuid);
            final OpenAIModelDoc usedDoc = used == null
                    ? null
                    : readModel(new DocRef(OpenAIModelDoc.TYPE, used));
            if (usedDoc != null) {
                return usedDoc;
            }
        }
        return getModelDoc(config);
    }

    /// The model a chat has been answered with, which its later questions use unless the user names another, for
    /// the chat's model picker to show.
    ///
    /// @param chatId The user's own chat.
    /// @return The model, or null for a chat not yet answered or whose model can no longer be read.
    public DocRef getChatModel(final int chatId) {
        aiService.verifyOwnership(chatId);
        final String used = NullSafe.get(aiDao.getUsage(chatId), AiDao.ChatUsage::modelDocUuid);
        final OpenAIModelDoc usedDoc = used == null
                ? null
                : readModel(new DocRef(OpenAIModelDoc.TYPE, used));
        return NullSafe.get(usedDoc, OpenAIModelDoc::asDocRef);
    }

    OpenAIModelDoc getModelDoc(final AskStroomAiConfig config) {
        final DocRef chosen = NullSafe.get(config, AskStroomAiConfig::getModelRef);
        final OpenAIModelDoc chosenDoc = readModel(chosen);
        if (chosenDoc != null) {
            return chosenDoc;
        }
        final DocRef defaultRef = NullSafe.get(getDefaultConfig(), AskStroomAiConfig::getModelRef);
        final OpenAIModelDoc defaultDoc = readModel(defaultRef);
        if (defaultDoc != null) {
            if (chosen != null) {
                LOGGER.info(() -> "AI model " + chosen + " cannot be found, so using the default model "
                                  + defaultRef);
            }
            return defaultDoc;
        }
        throw new RuntimeException(chosen != null
                ? "The AI model '" + NullSafe.nonBlankStringElse(chosen.getName(), chosen.getUuid())
                  + "' cannot be found, and no default model is set. Choose a model in the chat's "
                  + "Settings, or ask an administrator to set a default model."
                : "No AI model is set. Choose a model in the chat's Settings, or ask an administrator to set "
                  + "a default model.");
    }

    // The model, or null if there is no reference or it does not refer to a model that exists.
    private OpenAIModelDoc readModel(final DocRef docRef) {
        if (docRef == null || !OpenAIModelDoc.TYPE.equals(docRef.getType())) {
            return null;
        }
        try {
            // The user only needs Use on the model doc (and on any credential it has), as upstream's gh-5992.
            return securityContext.useAsReadResult(() -> openAIModelStore.readDocument(docRef));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to read AI model " + docRef + ": " + e.getMessage(), e);
            return null;
        }
    }

    private ChatModel getChatModel(final OpenAIModelDoc openAIModelDoc) {
        // Note that the stub ChatModel for offline testing is applied by AiService.getChatModel().
        LOGGER.debug(() -> "getChatModel: modelId='" + openAIModelDoc.getModelId()
                           + "' docRef=" + openAIModelDoc.getUuid());
        return aiService.getChatModel(openAIModelDoc);
    }

    // The table analysis settings apply to everyone, so any a user's own settings hold (saved before they were
    // made admin-only) are ignored.
    private TableAnalysisConfig getTableAnalysisConfig(final AskStroomAiConfig ignored) {
        return Objects.requireNonNullElseGet(tableAnalysisConfigProvider.get(), TableAnalysisConfig::new);
    }


    /**
     * Escapes a cell value for safe inclusion in a markdown table.
     * Replaces pipe characters that would break the table structure.
     */
    private String escapeMarkdownCell(final String value) {
        if (value == null) {
            return "";
        }
        return value.replace("|", "\\|").replace("\n", " ");
    }

    // ---------------------------------------------------------------------
    // Cancellation methods
    // ---------------------------------------------------------------------


    /**
     * Stops everything working for a chat: its run, with any tool call it is waiting on (see
     * {@link AiChatRunManager#stop}), and its tasks on this node, e.g. downloading search results attached to it.
     *
     * @param chatId The chat.
     * @return True if anything was stopped.
     */
    public boolean cancelProcessing(final int chatId) {
        aiService.verifyOwnership(chatId);
        final boolean runStopped = runManager.stop(chatId, AiChatRunStopReason.USER);
        final int tasksTerminated = backgroundTasks.terminate(chatId);
        return runStopped || tasksTerminated > 0;
    }


    // ---------------------------------------------------------------------
    // Chat management methods
    // ---------------------------------------------------------------------

    public AiChat createChat() {
        return aiService.createChat();
    }

    public ResultPage<AiChat> listChats(final FindAiChatHistoryCriteria criteria) {
        return aiService.listChats(criteria);
    }

    public AiChat getChat(final int chatId) {
        return aiService.getChat(chatId);
    }

    /// Deletes a chat and everything in it. A run still working on the chat is stopped first, as it would
    /// otherwise carry on writing to the chat as it is deleted.
    ///
    /// @param chatId The chat.
    public void deleteChat(final int chatId) {
        aiService.verifyOwnership(chatId);
        stopAndWait(chatId, AiChatRunStopReason.USER);

        // Get attachment IDs before deleting the chat records.
        final List<AiChatAttachment> attachments = aiService.getAttachmentsByChatId(chatId);
        final List<Integer> attachmentIds = attachments.stream()
                .map(AiChatAttachment::getId)
                .toList();

        LOGGER.debug(() -> "deleteChat: chatId=" + chatId + " attachments=" + attachmentIds.size());

        aiService.deleteChat(chatId); // CASCADE deletes DB records
        mcpClientCache.evictChat(chatId);
        usageTracker.forget(chatId);
        attachmentFileStore.deleteAttachmentFiles(attachmentIds); // cleanup attachment files
    }

    /**
     * Deletes all the user's chats, as {@link #deleteChat} does each one. The user's own memory is kept. A chat
     * whose run doesn't stop in time is left, as with deleting one chat.
     *
     * @return How many chats were deleted.
     */
    public int deleteAllChats() {
        final String userUuid = NullSafe.get(securityContext.getUserRef(), UserRef::getUuid);
        if (userUuid == null) {
            return 0;
        }
        int deleted = 0;
        for (final int chatId : aiDao.getChatIds(userUuid)) {
            try {
                deleteChat(chatId);
                deleted++;
            } catch (final AiChatRunManager.AiChatBusyException e) {
                LOGGER.info(() -> "deleteAllChats: chat " + chatId + " is busy, so it has been left");
            }
        }
        return deleted;
    }

    public void deleteMessage(final int chatId, final int messageId) {
        aiService.verifyOwnership(chatId);

        // Look up the message to check for an associated attachment.
        final List<AiChatMessage> messages = aiService.getMessages(chatId);
        final AiChatMessage targetMessage = messages.stream()
                .filter(m -> m.getId() == messageId)
                .findFirst()
                .orElseThrow(() -> new RuntimeException(
                        "Message " + messageId + " not found in chat " + chatId));

        // If this is an ATTACHMENT message, delete the attachment record + file.
        if (isAttachmentMessage(targetMessage)) {
            deleteAttachment(chatId, targetMessage.getAttachmentId());
        } else {
            // Simple message deletion.
            aiService.deleteMessage(messageId);
        }
        // The turn's digest, and any compaction covering it, no longer match it.
        chatCompactor.onTurnChanged(chatId, targetMessage.getTurnId());
    }

    public void deleteAllMessages(final int chatId) {
        aiService.verifyOwnership(chatId);

        // Get attachment IDs for filesystem cleanup.
        final List<AiChatAttachment> attachments = aiService.getAttachmentsByChatId(chatId);
        final List<Integer> attachmentIds = attachments.stream()
                .map(AiChatAttachment::getId)
                .toList();

        // Delete all messages and attachments in a single transaction.
        aiService.deleteAllChatMessagesAndAttachments(chatId);

        // Clean up attachment files on disk.
        attachmentFileStore.deleteAttachmentFiles(attachmentIds);
    }

    /**
     * Searches the user's chats by their titles and the user's questions in them, ignoring case.
     *
     * @param text What to look for. Text shorter than {@link #MIN_SEARCH_CHARS} finds nothing.
     * @return The chats found, most recently active first, each with part of the latest matching question.
     */
    /// Suggests what the user might ask about what they have just attached to a chat, given the conversation so
    /// far, with the chat's model.
    ///
    /// @param request The chat, its settings, its attachments not yet sent and the attached tab.
    /// @return Up to three suggestions, or none.
    public List<String> suggestPrompts(final SuggestAiPromptsRequest request) {
        final Integer chatId = NullSafe.get(request, SuggestAiPromptsRequest::getAiChat, AiChat::getId);
        if (chatId == null) {
            return List.of();
        }
        aiService.verifyOwnership(chatId);
        final ChatModel model;
        try {
            model = getChatModel(getModelDoc(request.getConfig(), chatId));
        } catch (final RuntimeException e) {
            // E.g. no model is set up: suggestions are a nicety, so the chat offers its own.
            LOGGER.debug(() -> "No model to suggest prompts for chatId=" + chatId, e);
            return List.of();
        }
        return followUpSuggester.suggestForAttached(chatId, model, request.getAttachmentIds(), request.getTab());
    }

    public List<AiChatSearchHit> searchChats(final String text) {
        final String userUuid = NullSafe.get(securityContext.getUserRef(), UserRef::getUuid);
        final String trimmed = NullSafe.string(text).strip();
        if (userUuid == null || trimmed.length() < MIN_SEARCH_CHARS) {
            return List.of();
        }
        return aiDao.searchChats(userUuid, trimmed, MAX_SEARCH_HITS).stream()
                .map(match -> new AiChatSearchHit(match.chatId(), match.title(), match.updateTimeMs(),
                        snippet(match.question(), trimmed)))
                .toList();
    }

    /**
     * @param question A question that contains the text, or null.
     * @param text     The text searched for.
     * @return Part of the question around the first match, on one line, with "…" where it was cut, or null if
     * there is no question.
     */
    static String snippet(final String question, final String text) {
        if (question == null) {
            return null;
        }
        final String oneLine = question.replaceAll("\\s+", " ").strip();
        final int at = Math.max(0, oneLine.toLowerCase(Locale.ROOT).indexOf(text.toLowerCase(Locale.ROOT)));
        int start = Math.max(0, at - SNIPPET_CHARS_BEFORE);
        // Start at a word, unless that would lose the match.
        if (start > 0) {
            final int space = oneLine.indexOf(' ', start);
            if (space >= 0 && space < at) {
                start = space + 1;
            }
        }
        final int end = Math.min(oneLine.length(), start + SNIPPET_CHARS);
        return (start > 0
                ? "…"
                : "")
               + oneLine.substring(start, end)
               + (end < oneLine.length()
                ? "…"
                : "");
    }

    /**
     * Clears a chat so it starts afresh: its messages, attached data and workspace files, and its memory, are
     * deleted, any run is stopped first, and its title goes back to the default so the next question names it.
     * The chat itself, its mode and its tool approvals are kept, as is the user's own memory.
     *
     * @throws AiChatRunManager.AiChatBusyException If the chat's run doesn't stop in time.
     */
    public void clearChat(final int chatId) {
        aiService.verifyOwnership(chatId);
        stopAndWait(chatId, AiChatRunStopReason.USER);
        final List<Integer> attachmentIds = aiService.getAttachmentsByChatId(chatId).stream()
                .map(AiChatAttachment::getId)
                .toList();
        aiService.deleteAllChatMessagesAndAttachments(chatId);
        attachmentFileStore.deleteAttachmentFiles(attachmentIds);
        memoryService.deleteByUser(chatId, MemoryPath.CHAT_PREFIX, null);
        runDao.deleteByChat(chatId);
        usageTracker.forget(chatId);
        aiDao.resetChatTitle(chatId);
    }

    public void updateChatTitle(final int chatId, final String title) {
        aiService.updateChatTitle(chatId, title);
    }

    public List<AiChatMessage> getMessages(final int chatId) {
        return aiService.getMessages(chatId);
    }

    public AiChatPollResponse pollMessages(final int chatId, final AiChatPollRequest request) {
        aiService.verifyOwnership(chatId);
        // A browser checking on the chat means the user is still here.
        runManager.recordPresence(chatId);
        final List<AiChatAttachment> attachments = aiService.getAttachmentsByChatId(chatId);

        // The WORKING message is updated in place as processing advances, so it is reported as it
        // stands rather than as one of the new messages - once the client had seen it, it would never
        // be sent again, and its progress would never be seen.
        final AiChatMessage workingMessage = aiService.getWorkingMessage(chatId).orElse(null);
        // The run is read before the messages. A run stores what it asks the user, or its answer, before it
        // waits for the user or ends, so a run seen waiting or ended comes with those messages. Read the other way
        // round, a form stored between the two reads would be missed, and the client, seeing the run waiting for
        // the user, would stop polling without ever showing it.
        // The conversation is complete when no run is active and all attachments have finished
        // downloading.
        // An idle compaction that has ended isn't shown: stopped, it would offer to resume a question it never
        // answered.
        AiChatRun run = runDao.getLatestShown(chatId).orElse(null);
        if (run != null && run.isActive() && !runDao.interruptStale(
                System.currentTimeMillis() - AiChatRunManager.STALE_AFTER.toMillis()).isEmpty()) {
            // The node working on a run has stopped, possibly this chat's.
            aiService.deleteWorkingMessages(chatId);
            run = runDao.getLatestShown(chatId).orElse(null);
        }

        // Like the WORKING message, the answer and reasoning being streamed are reported as they stand, not as new
        // messages.
        final List<AiChatMessage> newMessages = aiService
                .getMessagesSince(chatId, request.getLastSeenMessageId())
                .stream()
                .filter(msg -> !TRANSIENT_MESSAGE_TYPES.contains(msg.getMessageType()))
                .toList();

        final boolean runActive = run != null && run.isActive();
        final boolean attachmentsComplete = attachments.stream()
                .noneMatch(a -> a.getStatus() == AiAttachmentStatus.PENDING
                                || a.getStatus() == AiAttachmentStatus.DOWNLOADING);
        final boolean complete = !runActive && attachmentsComplete;
        // The context usage only changes when there are new messages or a run is working.
        final AiContextUsage contextUsage = !newMessages.isEmpty() || runActive || request.getLastSeenMessageId() == 0
                ? contextAssembler.estimateUsage(chatId)
                : null;
        // The user has now seen the chat's messages, if it is being shown.
        if (request.isMarkRead()) {
            final int lastSeen = newMessages.stream()
                    .mapToInt(AiChatMessage::getId)
                    .max()
                    .orElse(request.getLastSeenMessageId());
            try {
                aiDao.markRead(chatId, lastSeen);
            } catch (final DataAccessException e) {
                // Marked again on the next poll, so not worth failing this one for (e.g. rolled back in a deadlock).
                LOGGER.debug(() -> LogUtil.message(
                        "Couldn't mark chatId={} read up to messageId={}: {}", chatId, lastSeen, e.getMessage()), e);
            }
        }
        final List<AiChatMessage> streamingMessages = runActive
                ? aiService.getStreamingMessages(chatId)
                : List.of();
        return new AiChatPollResponse(newMessages, attachments, workingMessage, complete, run, contextUsage,
                streamingMessages, watchedMessages(chatId, request.getWatchedMessageIds()),
                NullSafe.getOrElse(aiConfigProvider.get(), AiConfig::isShareActiveTab, true));
    }

    /// @return The given messages, as they now stand (e.g. a form cancelled when the run was stopped, or a steering
    /// message the run has picked up), or null if none were asked for.
    private List<AiChatMessage> watchedMessages(final int chatId, final List<Integer> messageIds) {
        if (NullSafe.isEmptyCollection(messageIds)) {
            return null;
        }
        final Set<Integer> wanted = messageIds.stream()
                .filter(Objects::nonNull)
                .limit(MAX_WATCHED_MESSAGES)
                .collect(Collectors.toSet());
        // Only the messages watched are read: those stored since the first of them may be most of a long run's
        // tool results, read again on every poll.
        return aiDao.getMessagesById(chatId, wanted).stream()
                .filter(message -> WATCHABLE_MESSAGE_TYPES.contains(message.getMessageType()))
                .toList();
    }

    /**
     * @param sinceVersion The version of the statuses the client last had, or 0.
     * @return The statuses of the user's chats, or none if nothing has changed since that version.
     */
    public AiChatStatusResponse getChatStatuses(final long sinceVersion) {
        final String userUuid = NullSafe.get(securityContext.getUserRef(), UserRef::getUuid);
        if (userUuid == null) {
            return new AiChatStatusResponse(0L, List.of());
        }
        final long version = aiDao.getStatusVersion(userUuid);
        if (version == sinceVersion) {
            return new AiChatStatusResponse(version, null);
        }
        return new AiChatStatusResponse(version, aiDao.getChatStatuses(userUuid, MAX_CHAT_STATUSES));
    }

    /**
     * Marks everything in all the user's chats as read, clearing their unread marks.
     *
     * @return How many chats had something unread.
     */
    public int markAllChatsRead() {
        final String userUuid = NullSafe.get(securityContext.getUserRef(), UserRef::getUuid);
        return userUuid == null
                ? 0
                : aiDao.markAllRead(userUuid);
    }

    // ---------------------------------------------------------------------
    // Config methods
    // ---------------------------------------------------------------------

    public AskStroomAiConfig getDefaultConfig() {
        return defaultConfigProvider.get();
    }

    public Boolean setDefaultAskStroomAIConfig(final AskStroomAiConfig config) {
        // Table analysis settings are only ever the defaults, so may be left out.
        if (config.getTableAnalysis() != null) {
            setDefaultTableAnalysisConfig(config.getTableAnalysis());
        }

        final AskStroomAiConfig currentConfig = getDefaultConfig();
        globalConfigProvider.get().setDocRef(currentConfig,
                AskStroomAiConfig.PROP_NAME_MODEL_REF,
                config.getModelRef());
        globalConfigProvider.get().setString(currentConfig,
                AskStroomAiConfig.PROP_NAME_DOCK_TYPE,
                config.getDockType().toString());
        globalConfigProvider.get().setString(currentConfig,
                AskStroomAiConfig.PROP_NAME_DOCK_LOCATION,
                config.getDockLocation().toString());
        globalConfigProvider.get().setString(currentConfig,
                AskStroomAiConfig.PROP_NAME_CHAT_SYSTEM_PROMPT,
                config.getChatSystemPrompt());
        globalConfigProvider.get().setString(currentConfig,
                AskStroomAiConfig.PROP_NAME_HISTORY_SUMMARY_PROMPT,
                config.getHistorySummaryPrompt());
        globalConfigProvider.get().setInt(currentConfig,
                AskStroomAiConfig.PROP_NAME_MAX_HISTORY_SAFETY_CAP_MESSAGES,
                config.getMaxHistorySafetyCapMessages());
        globalConfigProvider.get().setString(currentConfig,
                AskStroomAiConfig.PROP_NAME_ATTACHMENT_DOWNLOAD_TIMEOUT_MS,
                String.valueOf(config.getAttachmentDownloadTimeoutMs()));
        globalConfigProvider.get().setString(currentConfig,
                AskStroomAiConfig.PROP_NAME_ENABLE_DEBUG_DETAIL,
                String.valueOf(config.isEnableDebugDetail()));
        globalConfigProvider.get().setString(currentConfig,
                AskStroomAiConfig.PROP_NAME_SHOW_TOOL_CALLS,
                String.valueOf(config.isShowToolCalls()));
        globalConfigProvider.get().setString(currentConfig,
                AskStroomAiConfig.PROP_NAME_SHOW_REASONING,
                String.valueOf(config.isShowReasoning()));
        globalConfigProvider.get().setString(currentConfig,
                AskStroomAiConfig.PROP_NAME_BROWSER_NOTIFICATIONS,
                String.valueOf(config.isBrowserNotifications()));
        return true;
    }

    /**
     * Sets the table analysis settings, which apply to everyone. Needs permission to manage properties, which
     * changing a property checks.
     */
    public Boolean setTableAnalysisConfig(final TableAnalysisConfig config) {
        setDefaultTableAnalysisConfig(Objects.requireNonNull(config, "No table analysis config supplied"));
        return true;
    }

    private void setDefaultTableAnalysisConfig(final TableAnalysisConfig config) {
        final TableAnalysisConfig defaultTableAnalysisConfig = tableAnalysisConfigProvider.get();
        globalConfigProvider.get().setInt(defaultTableAnalysisConfig,
                TableAnalysisConfig.PROP_NAME_MAX_ROWS_WITHOUT_TOOLS,
                config.getMaxRowsWithoutTools());
        globalConfigProvider.get().setInt(defaultTableAnalysisConfig,
                TableAnalysisConfig.PROP_NAME_MAXIMUM_BATCH_SIZE,
                config.getMaxRowsPerBatch());
        globalConfigProvider.get().setInt(defaultTableAnalysisConfig,
                TableAnalysisConfig.PROP_NAME_MAXIMUM_TABLE_INPUT_ROWS,
                config.getMaxTotalRows());
        globalConfigProvider.get().setInt(defaultTableAnalysisConfig,
                TableAnalysisConfig.PROP_NAME_MAX_PARALLEL_BATCHES,
                config.getMaxParallelBatches());
        globalConfigProvider.get().setString(defaultTableAnalysisConfig,
                TableAnalysisConfig.PROP_NAME_TABLE_QUERY_SYSTEM_PROMPT,
                config.getTableQuerySystemPrompt());
        globalConfigProvider.get().setString(defaultTableAnalysisConfig,
                TableAnalysisConfig.PROP_NAME_TABLE_QUERY_USER_PROMPT,
                config.getTableQueryUserPrompt());
        globalConfigProvider.get().setString(defaultTableAnalysisConfig,
                TableAnalysisConfig.PROP_NAME_MULTI_SUMMARY_MERGE_PROMPT,
                config.getMultiSummaryMergePrompt());
    }

    // ---------------------------------------------------------------------
    // Attachment data viewing
    // ---------------------------------------------------------------------

    private static String activityLabel(final AiChatMessage msg) {
        return switch (msg.getMessageType()) {
            case THINKING -> "**AI (thinking)**";
            case TOOL_CALL -> "**AI (tool call)**";
            case TOOL_RESULT -> "**Tool result**";
            default -> "**Memory update**";
        };
    }

    /**
     * Reads the markdown attachment file for the given attachment ID,
     * parses the header row and a page of data rows, and returns them.
     */
    public AiAttachmentDataPage getAttachmentData(final GetAttachmentDataRequest request) {
        final int chatId = request.getChatId();
        final int attachmentId = request.getAttachmentId();
        aiService.verifyOwnership(chatId);

        // Verify the attachment belongs to this chat.
        final AiChatAttachment attachment = aiService.getAttachment(attachmentId)
                .orElseThrow(() -> new RuntimeException(
                        "Attachment " + attachmentId + " not found"));
        if (attachment.getChatId() != chatId) {
            throw new RuntimeException(
                    "Attachment " + attachmentId + " does not belong to chat " + chatId);
        }

        final Path mdFile = workspaceStore.localFile(attachmentId);
        if (!Files.exists(mdFile)) {
            return new AiAttachmentDataPage(
                    Collections.emptyList(), Collections.emptyList(), 0, 0);
        }

        final int offset = NullSafe.getOrElse(
                request.getPageRequest(), PageRequest::getOffset, 0);
        final int length = NullSafe.getOrElse(
                request.getPageRequest(), PageRequest::getLength, PageRequest.DEFAULT_PAGE_LENGTH);

        try (final BufferedReader reader = Files.newBufferedReader(mdFile, StandardCharsets.UTF_8)) {
            // Line 1: header row  "| Col1 | Col2 | Col3 |"
            final String headerLine = reader.readLine();
            if (headerLine == null) {
                return new AiAttachmentDataPage(
                        Collections.emptyList(), Collections.emptyList(), 0, 0);
            }
            final List<String> headers = parseMarkdownRow(headerLine);

            // Line 2: separator row "| --- | --- | --- |"
            reader.readLine();

            // Read through data rows, counting total and collecting the requested page.
            final List<List<String>> pageRows = new ArrayList<>();
            int totalRowCount = 0;
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    if (totalRowCount >= offset && totalRowCount < offset + length) {
                        pageRows.add(parseMarkdownRow(line));
                    }
                    totalRowCount++;
                }
            }

            return new AiAttachmentDataPage(headers, pageRows, totalRowCount, offset);
        } catch (final IOException e) {
            throw new UncheckedIOException(
                    "Failed to read attachment file for ID " + attachmentId, e);
        }
    }

    /**
     * Parse a single markdown table row into a list of cell values.
     * Input: "| val1 | val2 | val3 |"
     * Output: ["val1", "val2", "val3"]
     */
    private List<String> parseMarkdownRow(final String line) {
        final List<String> cells = new ArrayList<>();
        // Split on unescaped pipe characters.
        final String[] parts = line.split("(?<!\\\\)\\|", -1);
        for (final String part : parts) {
            final String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                // Unescape any escaped pipes.
                cells.add(trimmed.replace("\\|", "|"));
            }
        }
        return cells;
    }

    // ---------------------------------------------------------------------
    // Chat history download
    // ---------------------------------------------------------------------

    /// Writes the chat as a Markdown file to download: its questions and answers, its forms with their answers, and
    /// as the request asks, the data attached to it, the model's activity (reasoning, tool calls and their results)
    /// and its debug detail (each question's request detail and each summary of earlier steps). Only the chat's owner
    /// may download it.
    ///
    /// @param request The chat, and what to include.
    /// @return The file to download.
    public ResourceGeneration downloadChatHistory(final DownloadChatHistoryRequest request) {
        final int chatId = request.getChatId();
        aiService.verifyOwnership(chatId);

        final boolean includeDataContexts = request.isIncludeDataContexts();
        final boolean includeDebugDetail = request.isIncludeDebugDetail();
        // Debug detail is read with the activity it is detail of.
        final boolean includeActivity = request.isIncludeActivity() || includeDebugDetail;

        final AiChat chat = aiService.getChat(chatId);
        final List<AiChatMessage> messages = aiService.getMessages(chatId);

        LOGGER.debug(() -> "downloadChatHistory: chatId=" + chatId
                           + " includeDataContexts=" + includeDataContexts
                           + " includeDebugDetail=" + includeDebugDetail
                           + " messageCount=" + messages.size());

        final String title = chat != null && chat.getTitle() != null
                ? chat.getTitle()
                : "chat-" + chatId;
        // In the user's Stroom time zone preference, as the chat shows times, each time with its zone.
        final ToolTimeZone zone = chatToolCallContexts == null
                ? ToolTimeZone.UTC
                : chatToolCallContexts.timeZone(chatId);
        final DateTimeFormatter msgFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss '" + zone.id() + "'",
                Locale.ROOT);
        final String timestamp = zone.format(msgFmt, Instant.now());

        final String filename = sanitiseFilename(title) + ".md";
        final ResourceKey key = resourceStore.createTempFile(filename);
        final Path file = resourceStore.getTempFile(key);
        try (final BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            writer.write("# ");
            writer.write(title);
            writer.write("\n\n_Downloaded: ");
            writer.write(timestamp);
            writer.write("_\n\n---\n\n");

            // The charts the chat drew at the markers in its answers, so a download holds them too.
            final Map<String, String> charts = AiActivityExport.charts(messages);
            // The files offered for download, as a plain list of their names where each offer was shown.
            final Map<String, List<String>> downloads = DownloadOffers.namesById(messages);
            for (final AiChatMessage msg : messages) {
                final String label;
                switch (msg.getMessageType()) {
                    case USER_MESSAGE:
                        label = "**You**";
                        break;
                    case STEER_MESSAGE:
                        label = "**You (while it was working)**";
                        break;
                    case AI_RESPONSE:
                    case INTERIM_RESPONSE:
                    case SHOWN_TABLE:
                        label = "**AI**";
                        break;
                    case ERROR:
                        label = "**Error**";
                        break;
                    case WARNING:
                        label = "**Warning**";
                        break;
                    case ELICITATION:
                        label = "**Form**";
                        break;
                    case THINKING:
                    case TOOL_CALL:
                    case TOOL_RESULT:
                    case MEMORY_UPDATE:
                        if (!includeActivity) {
                            continue;
                        }
                        label = activityLabel(msg);
                        break;
                    case ATTACHMENT:
                        if (!includeDataContexts || msg.getAttachmentId() == null) {
                            continue;
                        }
                        label = "**Data Context**";
                        break;
                    case DEBUG_DETAIL:
                        // A question's request detail, or a summary of earlier steps, as stored.
                        if (!includeDebugDetail) {
                            continue;
                        }
                        label = "**Request detail**";
                        break;
                    default:
                        // WORKING, DASHBOARD_DATA, QUERY_DATA, TABLE_DATA and the rest are always omitted (the
                        // actual table data lives in the attachment file store).
                        continue;
                }

                final String ts = zone.format(msgFmt, Instant.ofEpochMilli(msg.getCreateTimeMs()));
                writer.write(label);
                writer.write(" _(");
                writer.write(ts);
                writer.write(")_\n\n");

                if (msg.getMessageType() == AiMessageType.ATTACHMENT) {
                    // Stream the markdown from the attachment file store as a Markdown table.
                    writeAttachmentAsMarkdownTable(writer, msg.getAttachmentId(), msg.getMessage());
                } else {
                    final String body;
                    if (msg.getMessageType() == AiMessageType.ELICITATION) {
                        body = AiFormExport.body(msg.getMessage());
                    } else if (msg.getMessageType() == AiMessageType.SHOWN_TABLE) {
                        // The table a tool showed above its form, as the chat shows it.
                        body = McpElicitations.readShownTable(msg).map(ShownTableRecord::table).orElse("");
                    } else if (AiActivityExport.isActivity(msg.getMessageType())) {
                        body = AiActivityExport.body(msg);
                    } else if (msg.getMessageType() == AiMessageType.AI_RESPONSE
                               || msg.getMessageType() == AiMessageType.INTERIM_RESPONSE) {
                        body = AiActivityExport.answer(msg.getMessage(), charts, downloads);
                    } else {
                        body = NullSafe.string(msg.getMessage());
                    }
                    writer.write(body);
                    writer.newLine();
                }
                writer.newLine();
                writer.write("---\n\n");
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        LOGGER.debug(() -> {
            try {
                return "downloadChatHistory: wrote " + filename
                       + " (" + Files.size(file) + " bytes)";
            } catch (final IOException e) {
                return "downloadChatHistory: wrote " + filename;
            }
        });
        return new ResourceGeneration(key, new ArrayList<>());
    }

    /**
     * Reads the markdown attachment file for the given attachment ID and writes it as a
     * Markdown table directly to the supplied writer. If the file is not found or
     * cannot be read, a fallback description line is written instead.
     */
    private void writeAttachmentAsMarkdownTable(final BufferedWriter writer,
                                                final int attachmentId,
                                                final String description) throws IOException {
        // A document attached as a reference holds no data of its own.
        final boolean reference = aiService.getAttachment(attachmentId)
                .map(AiChatAttachment::getAttachmentType)
                .filter(AiAttachmentType::isReference)
                .isPresent();
        if (reference) {
            writer.write("_Referenced document: ");
            writer.write(NullSafe.string(description));
            writer.write("_\n");
            return;
        }
        final Path mdFile = workspaceStore.localFile(attachmentId);
        if (!Files.exists(mdFile)) {
            LOGGER.debug(() -> "writeAttachmentAsMarkdownTable: file not found for attachmentId="
                               + attachmentId + " (may have been cleaned up)");
            writer.write("_Data not available (attachment ");
            writer.write(String.valueOf(attachmentId));
            writer.write(" may have been cleaned up)_\n");
            return;
        }
        if (description != null && !description.isBlank()) {
            writer.write("_");
            writer.write(description);
            writer.write("_\n\n");
        }
        try (final BufferedReader reader = Files.newBufferedReader(mdFile, StandardCharsets.UTF_8)) {
            // File is already in markdown format — stream it directly.
            String line;
            while ((line = reader.readLine()) != null) {
                writer.write(line);
                writer.newLine();
            }
        }
    }

    private static String sanitiseFilename(final String name) {
        if (name == null || name.isBlank()) {
            return "chat-history";
        }
        // Replace characters that are illegal in common filesystems with underscores.
        return name.replaceAll("[^a-zA-Z0-9._\\-]", "_").replaceAll("_+", "_");
    }

    // What became of a message sent to steer the chat's run.
    private enum Steered {
        // Given to the run.
        STEERED,
        // There is no run to give it to, so it is asked as a question.
        NO_RUN,
        // The run is a compaction started while the chat was idle, which it waits for.
        IDLE_COMPACTION
    }

    /// What a question that waited for a compaction started while its chat was idle is to do (see
    /// [#waitForIdleCompaction(int, long)]).
    enum IdleCompactionWait {
        /// Be asked: there was no compaction, or it has ended (or had been stopped before the question arrived).
        ASK,
        /// Not be sent: the user pressed Stop while it waited, which stops the compaction and drops the question.
        STOPPED_BY_USER
    }

    /// What [#compactWhileIdle] did with an idle chat.
    public enum IdleCompactionResult {
        /// A run was started to compact it.
        STARTED,
        /// It is under the idle threshold (or its model's context window is not known), so needs no compaction.
        UNDER_THRESHOLD,
        /// It cannot be compacted: there is no model to compact it with, or its owner can no longer use Stroom.
        CANNOT_COMPACT,
        /// It has an active run, or no run slot is free, so it may be tried again later.
        BUSY
    }
}
