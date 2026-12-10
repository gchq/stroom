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
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.ToolRunContext;
import stroom.docref.DocRef;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.security.api.SecurityContext;
import stroom.security.api.UserIdentity;
import stroom.task.api.TaskTerminatedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.exception.UnsupportedFeatureException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.json.JsonRawSchema;
import dev.langchain4j.model.chat.request.json.JsonSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import dev.langchain4j.model.output.TokenUsage;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// A chat's side calls ([ModelSideCalls]): to the side-call model where one is set ([AiSideCallsConfig]), else
/// the run's configured model, as step and compaction summaries are ([ModelStreamer#callUnseen]), so a stop is seen
/// while the model answers, and their tokens added to the run's usage, as a summary's are.
///
/// Each call asks for a low reasoning effort where the model doc has a reasoning effort of its own (a model that
/// doesn't reason may refuse the parameter), else for temperature 0; and for the answer's JSON schema where the
/// question has one. A model that refuses the request (an invalid request) is asked again plainly, without the
/// schema or the temperature, and is asked plainly from then on for the node's life (by its model doc).
///
/// Each call runs as the user whose run it is, whichever thread makes it: a tool may make its side calls on worker
/// threads of its own (an activity timeline's characterisation classifies its batches in parallel), which carry no
/// user, and reading the model's API key needs one (seen in chat 195: every batch failed Stroom's security check).
@Singleton
class ChatModelSideCalls implements ModelSideCalls.ForChat {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ChatModelSideCalls.class);

    // The name of an answer's JSON schema, as the response format gives it.
    private static final String SCHEMA_NAME = "answer";
    // The model of a run with no model doc, for the plain requests remembered.
    private static final String NO_DOC = "";

    private final AiService aiService;
    private final ModelStreamer modelStreamer;
    private final Provider<AiChatRunManager> runManagerProvider;
    private final Provider<SecurityContext> securityContextProvider;
    private final Provider<AiConfig> configProvider;
    private final Provider<OpenAIModelStore> modelStoreProvider;
    // The model docs (by uuid) that refused a structured or temperature request: asked plainly for the node's life.
    private final Set<String> plainOnly = ConcurrentHashMap.newKeySet();

    /// @param aiService               Gives a model as one that streams.
    /// @param modelStreamer           Calls the model unseen, as summaries are.
    /// @param runManagerProvider      Adds the calls' tokens to the run's usage.
    /// @param securityContextProvider Runs each call as the run's user.
    /// @param configProvider          The side-call model and reasoning effort.
    /// @param modelStoreProvider      Reads the side-call model's doc.
    @Inject
    ChatModelSideCalls(final AiService aiService,
                       final ModelStreamer modelStreamer,
                       final Provider<AiChatRunManager> runManagerProvider,
                       final Provider<SecurityContext> securityContextProvider,
                       final Provider<AiConfig> configProvider,
                       final Provider<OpenAIModelStore> modelStoreProvider) {
        this.aiService = aiService;
        this.modelStreamer = modelStreamer;
        this.runManagerProvider = runManagerProvider;
        this.securityContextProvider = securityContextProvider;
        this.configProvider = configProvider;
        this.modelStoreProvider = modelStoreProvider;
    }

    @Override
    public ModelSideCalls forRun(final int chatId, final ToolRunContext run) {
        if (run == null || run.getChatModel() == null) {
            return ModelSideCalls.NONE;
        }
        // The run's user, from the tool's own thread: a call made on another thread is made as them.
        final SecurityContext securityContext = securityContextProvider.get();
        final UserIdentity user = securityContext.getUserIdentity();
        final AiSideCallsConfig config = sideCallsConfig();
        final OpenAIModelDoc sideDoc = sideCallModel(config, run.getModelDoc());
        final Target target = sideDoc != null
                ? new Target(null, sideDoc, "the side-call model (" + sideDoc.getName() + ")")
                : new Target(run.getChatModel(), run.getModelDoc(), "the chat's model"
                        + NullSafe.getOrElse(run.getModelDoc(), doc -> " (" + doc.getName() + ")", ""));
        final String effort = config.getReasoningEffort();
        return new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return target.via();
            }

            @Override
            public Answer ask(final Question question) {
                return user == null
                        ? call(chatId, run, target, effort, question)
                        : securityContext.asUserResult(user, () -> call(chatId, run, target, effort, question));
            }
        };
    }

    private AiSideCallsConfig sideCallsConfig() {
        return NullSafe.getOrElseGet(configProvider.get(), AiConfig::getSideCalls, AiSideCallsConfig::new);
    }

    // The side-call model's doc, read as the run's user as a chat's model is (Use is enough); null where none is
    // set, it is the run's own, or it can't be read (the calls then go to the chat's model).
    private OpenAIModelDoc sideCallModel(final AiSideCallsConfig config, final OpenAIModelDoc runDoc) {
        if (!config.hasModel()) {
            return null;
        }
        final DocRef ref = config.getModelRef();
        if (runDoc != null && Objects.equals(runDoc.getUuid(), ref.getUuid())) {
            return null;
        }
        try {
            final DocRef typed = OpenAIModelDoc.TYPE.equals(ref.getType())
                    ? ref
                    : new DocRef(OpenAIModelDoc.TYPE, ref.getUuid(), ref.getName());
            return securityContextProvider.get().useAsReadResult(() -> modelStoreProvider.get().readDocument(typed));
        } catch (final RuntimeException e) {
            LOGGER.info(() -> "The side-call model " + NullSafe.nonBlankStringElse(ref.getName(), ref.getUuid())
                              + " can't be read by the run's user, so side calls go to the chat's model: "
                              + e.getMessage());
            return null;
        }
    }

    private ModelSideCalls.Answer call(final int chatId,
                                       final ToolRunContext run,
                                       final Target target,
                                       final String effort,
                                       final ModelSideCalls.Question question) {
        final OpenAIModelDoc modelDoc = target.modelDoc();
        final String docKey = NullSafe.getOrElse(modelDoc, OpenAIModelDoc::getUuid, NO_DOC);
        final boolean plain = plainOnly.contains(docKey);
        ChatResponse response;
        try {
            response = respond(chatId, run, target, request(question, modelDoc, effort, plain));
        } catch (final TaskTerminatedException e) {
            throw e;
        } catch (final RuntimeException e) {
            if (plain || !refused(e) || !enriched(question, modelDoc, effort)) {
                throw new ModelSideCalls.SideCallException(ChatCompactor.reason(e), e);
            }
            // The model refused the schema or the temperature: asked plainly, and from now on if that is answered.
            LOGGER.debug(() -> "Side call refused by " + target.via() + ", asking plainly: " + e.getMessage());
            try {
                response = respond(chatId, run, target, request(question, modelDoc, effort, true));
            } catch (final TaskTerminatedException e2) {
                throw e2;
            } catch (final RuntimeException e2) {
                throw new ModelSideCalls.SideCallException(ChatCompactor.reason(e2), e2);
            }
            plainOnly.add(docKey);
            LOGGER.info(() -> "Side calls to " + target.via() + " are asked without a response format or "
                              + "temperature from now on: it refused them (" + ChatCompactor.reason(e) + ")");
        }
        final TokenUsage usage = NullSafe.get(response, ChatResponse::tokenUsage);
        final long input = NullSafe.getOrElse(usage, TokenUsage::inputTokenCount, 0);
        final long output = NullSafe.getOrElse(usage, TokenUsage::outputTokenCount, 0);
        if (usage != null) {
            // The tokens count towards the run, as a summary's do.
            runManagerProvider.get().addUsage(chatId, input, output, 0);
        }
        final String text = NullSafe.get(response, ChatResponse::aiMessage, AiMessage::text);
        if (NullSafe.isBlankString(text)) {
            throw new ModelSideCalls.SideCallException("the model gave an empty answer");
        }
        return new ModelSideCalls.Answer(text.strip(), input, output);
    }

    // The target's response to the request: its streaming model where it has a doc, else the run's model.
    private ChatResponse respond(final int chatId,
                                 final ToolRunContext run,
                                 final Target target,
                                 final ChatRequest request) {
        final OpenAIModelDoc modelDoc = target.modelDoc();
        final StreamingChatModel streamingModel = modelDoc != null
                ? aiService.getStreamingChatModel(modelDoc)
                : null;
        final ChatModel chatModel = target.chatModel() != null || streamingModel != null
                ? target.chatModel()
                : aiService.getChatModel(modelDoc);
        return modelStreamer.callUnseen(chatModel, streamingModel, request, chatId, run.getCancelled());
    }

    /// A side call's request: its messages and most tokens; a reasoning effort where the model doc has one of its
    /// own (the configured effort, or none for the doc's own), else temperature 0; and the answer's schema as the
    /// response format. Plain leaves out the temperature and the schema.
    ///
    /// @param question The question.
    /// @param modelDoc The model's doc, or null if not known (taken as one with no reasoning effort).
    /// @param effort   The configured reasoning effort; empty for the doc's own.
    /// @param plain    True to leave out the temperature and the schema.
    /// @return The request.
    static ChatRequest request(final ModelSideCalls.Question question,
                               final OpenAIModelDoc modelDoc,
                               final String effort,
                               final boolean plain) {
        final OpenAiChatRequestParameters.Builder parameters = OpenAiChatRequestParameters.builder()
                .maxOutputTokens(question.maxTokens() > 0
                        ? question.maxTokens()
                        : null);
        if (reasons(modelDoc)) {
            if (NullSafe.isNonBlankString(effort)) {
                parameters.reasoningEffort(effort);
            }
        } else if (!plain) {
            // A reasoning model refuses a temperature, so it is only given where no reasoning effort is set.
            parameters.temperature(0.0);
        }
        if (!plain && NullSafe.isNonBlankString(question.schema())) {
            parameters.responseFormat(ResponseFormat.builder()
                    .type(ResponseFormatType.JSON)
                    .jsonSchema(JsonSchema.builder()
                            .name(SCHEMA_NAME)
                            .rootElement(JsonRawSchema.from(question.schema()))
                            .build())
                    .build());
        }
        return ChatRequest.builder()
                .messages(new SystemMessage(question.system()), new UserMessage(question.user()))
                .parameters(parameters.build())
                .build();
    }

    // True if the request asks for more than a plain one would: a temperature or a schema.
    private static boolean enriched(final ModelSideCalls.Question question,
                                    final OpenAIModelDoc modelDoc,
                                    final String effort) {
        return !request(question, modelDoc, effort, false).parameters()
                .equals(request(question, modelDoc, effort, true).parameters());
    }

    // True if the model has a reasoning effort of its own.
    private static boolean reasons(final OpenAIModelDoc modelDoc) {
        return modelDoc != null && NullSafe.isNonBlankString(modelDoc.getReasoningEffort());
    }

    // True if the failure is the model refusing the request as asked (an HTTP 4xx other than auth, not found, a
    // timeout or a rate limit; or a feature the client won't send), anywhere in its causes.
    private static boolean refused(final Throwable e) {
        Throwable cause = e;
        for (int depth = 0; cause != null && depth < 10; depth++) {
            if (cause instanceof InvalidRequestException || cause instanceof UnsupportedFeatureException) {
                return true;
            }
            cause = cause.getCause() == cause
                    ? null
                    : cause.getCause();
        }
        return false;
    }


    // --------------------------------------------------------------------------------


    // Where a run's side calls go: a chat model (the run's own) or null to build one from the doc, the doc, and what
    // via() says.
    private record Target(ChatModel chatModel, OpenAIModelDoc modelDoc, String via) {

    }
}
