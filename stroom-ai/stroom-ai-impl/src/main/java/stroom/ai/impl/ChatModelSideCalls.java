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
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.AuthenticationException;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.InternalServerException;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.exception.ModelNotFoundException;
import dev.langchain4j.exception.RateLimitException;
import dev.langchain4j.exception.TimeoutException;
import dev.langchain4j.exception.UnresolvedModelServerException;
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
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/// A chat's side calls ([ModelSideCalls]): to the side-call model where one is set ([AiSideCallsConfig]), else
/// the run's configured model, as step and compaction summaries are ([ModelStreamer#callUnseen]), so a stop is seen
/// while the model answers, and their tokens added to the run's usage, as a summary's are.
///
/// Each call asks for a low reasoning effort where the model doc has a reasoning effort of its own (a model that
/// doesn't reason may refuse the parameter), else for temperature 0; and for the answer's JSON schema where the
/// question has one. A model that refuses the request (an invalid request) is asked again without the temperature,
/// keeping the schema, then plainly, without the schema too; what it refused is left out from then on, for the
/// node's life (by its model doc). An answer
/// cut off at its most tokens is asked once more with twice the room, and is a [ModelSideCalls.SideCallException]
/// if cut off again (a cut-off answer would otherwise read as none); one cut off with no cap of its own (the
/// model's own limit) is one at once.
///
/// A side-call model that is unavailable (not reachable, not loaded, paused, failing, or no answer to its first
/// call within [#FIRST_ANSWER]) is passed over for [#DOWN_FOR], the calls going to the chat's model meanwhile and
/// [ModelSideCalls#via] saying why (a local model on vLLM isn't always loaded, and a paid endpoint isn't always
/// running; otherwise each such side call fails silently, after up to four minutes).
///
/// Each call runs as the user whose run it is, whichever thread makes it: a tool may make its side calls on worker
/// threads of its own (an activity timeline's characterisation classifies its batches in parallel), which carry no
/// user, and reading the model's API key needs one (otherwise every batch fails Stroom's security check).
@Singleton
class ChatModelSideCalls implements ModelSideCalls.ForChat {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ChatModelSideCalls.class);

    // The name of an answer's JSON schema, as the response format gives it.
    private static final String SCHEMA_NAME = "answer";
    // The model of a run with no model doc, for the plain requests remembered.
    private static final String NO_DOC = "";
    /// How long a side-call model not known to answer has to give its first answer.
    static final Duration FIRST_ANSWER = Duration.ofSeconds(60);
    /// How long a side-call model found unavailable is passed over.
    static final Duration DOWN_FOR = Duration.ofMinutes(5);
    // How long a side-call model that answered is known to answer.
    private static final Duration ANSWERS_FOR = Duration.ofMinutes(10);

    private final AiService aiService;
    private final ModelStreamer modelStreamer;
    private final Provider<AiChatRunManager> runManagerProvider;
    private final Provider<SecurityContext> securityContextProvider;
    private final Provider<AiConfig> configProvider;
    private final Provider<OpenAIModelStore> modelStoreProvider;
    // The model docs (by uuid) that refused a temperature: asked without one for the node's life.
    private final Set<String> noTemperature = ConcurrentHashMap.newKeySet();
    // The model docs (by uuid) that refused a schema too: asked plainly for the node's life.
    private final Set<String> noSchema = ConcurrentHashMap.newKeySet();
    // The side-call model docs (by uuid) found unavailable: until when they are passed over, and why.
    private final Map<String, Down> down = new ConcurrentHashMap<>();
    // The side-call model docs (by uuid) that answered: when they last did.
    private final Map<String, Long> answeredAt = new ConcurrentHashMap<>();
    private final LongSupplier nowMs;
    private final Duration firstAnswer;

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
        this(aiService, modelStreamer, runManagerProvider, securityContextProvider, configProvider,
                modelStoreProvider, System::currentTimeMillis, FIRST_ANSWER);
    }

    // For tests: the clock, and how long a first answer may take.
    ChatModelSideCalls(final AiService aiService,
                       final ModelStreamer modelStreamer,
                       final Provider<AiChatRunManager> runManagerProvider,
                       final Provider<SecurityContext> securityContextProvider,
                       final Provider<AiConfig> configProvider,
                       final Provider<OpenAIModelStore> modelStoreProvider,
                       final LongSupplier nowMs,
                       final Duration firstAnswer) {
        this.nowMs = nowMs;
        this.firstAnswer = firstAnswer;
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
        final Target chat = new Target(run.getChatModel(), run.getModelDoc(), "the chat's model"
                + NullSafe.getOrElse(run.getModelDoc(), doc -> " (" + doc.getName() + ")", ""));
        final String downWhy = sideDoc == null
                ? null
                : downWhy(sideDoc);
        final AtomicReference<Target> target = new AtomicReference<>(sideDoc == null
                ? chat
                : downWhy != null
                        ? passedOver(chat, sideDoc, downWhy)
                        : new Target(null, sideDoc, "the side-call model (" + sideDoc.getName() + ")"));
        final String effort = config.getReasoningEffort();
        // Why the run's side calls are refused for an API usage limit, once one is: the rest fail at once, rather
        // than each asking again (refused again until access is back).
        final AtomicReference<String> limited = new AtomicReference<>();
        return new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return target.get().via();
            }

            @Override
            public Answer ask(final Question question) {
                final String limitedWhy = limited.get();
                if (limitedWhy != null) {
                    throw new ModelSideCalls.SideCallException(limitedWhy);
                }
                try {
                    return askNow(question);
                } catch (final ModelSideCalls.SideCallException e) {
                    if (UsageLimits.reached(e)) {
                        limited.compareAndSet(null, e.getMessage());
                    }
                    throw e;
                }
            }

            private Answer askNow(final Question question) {
                final Target now = target.get();
                if (sideDoc == null || now.modelDoc() != sideDoc) {
                    return asUser(securityContext, user,
                            () -> call(chatId, run, now, effort, question, run.getCancelled()));
                }
                try {
                    // The first answer's timer needs no user: with none, the call on its thread is made as it
                    // would be on this one.
                    final Answer answer = answersNow(sideDoc)
                            ? asUser(securityContext, user,
                                    () -> call(chatId, run, now, effort, question, run.getCancelled()))
                            : withinFirstAnswer(run.getCancelled(), stop -> asUser(securityContext, user,
                                    () -> call(chatId, run, now, effort, question, stop)));
                    answeredAt.put(sideDoc.getUuid(), nowMs.getAsLong());
                    return answer;
                } catch (final ModelSideCalls.SideCallException e) {
                    if (!unavailable(e)) {
                        throw e;
                    }
                    passOver(sideDoc, e.getMessage());
                    final Target instead = passedOver(chat, sideDoc, e.getMessage());
                    target.set(instead);
                    return asUser(securityContext, user,
                            () -> call(chatId, run, instead, effort, question, run.getCancelled()));
                }
            }
        };
    }

    private static ModelSideCalls.Answer asUser(final SecurityContext securityContext,
                                                final UserIdentity user,
                                                final Supplier<ModelSideCalls.Answer> call) {
        return user == null
                ? call.get()
                : securityContext.asUserResult(user, call);
    }

    // The answer, given up on as unavailable if not had within the first answer's time (e.g. a paused paid
    // endpoint, which may take minutes to start). The call given up on is told to stop (its stop is the run's, or
    // its being given up on), rather than running on to its own timeout with its tokens counted.
    private ModelSideCalls.Answer withinFirstAnswer(final BooleanSupplier runStop,
                                                    final Function<BooleanSupplier, ModelSideCalls.Answer> call) {
        final AtomicBoolean givenUp = new AtomicBoolean();
        final BooleanSupplier stop = () -> givenUp.get() || runStop.getAsBoolean();
        final CompletableFuture<ModelSideCalls.Answer> future = new CompletableFuture<>();
        final Thread thread = Thread.ofVirtual().name("ai-side-call-first").start(() -> {
            try {
                future.complete(call.apply(stop));
            } catch (final RuntimeException e) {
                future.completeExceptionally(e);
            }
        });
        try {
            return future.get(firstAnswer.toMillis(), TimeUnit.MILLISECONDS);
        } catch (final java.util.concurrent.TimeoutException e) {
            givenUp.set(true);
            thread.interrupt();
            throw new ModelSideCalls.SideCallException("no answer within " + firstAnswer.toSeconds() + " seconds",
                    e);
        } catch (final ExecutionException e) {
            if (e.getCause() instanceof final RuntimeException runtime) {
                throw runtime;
            }
            throw new ModelSideCalls.SideCallException(String.valueOf(e.getCause()), e.getCause());
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TaskTerminatedException();
        }
    }

    // Why the side-call model is passed over now; null where it isn't.
    private String downWhy(final OpenAIModelDoc sideDoc) {
        final Down known = down.get(sideDoc.getUuid());
        if (known == null) {
            return null;
        }
        if (known.untilMs() <= nowMs.getAsLong()) {
            down.remove(sideDoc.getUuid(), known);
            return null;
        }
        return known.why();
    }

    private boolean answersNow(final OpenAIModelDoc sideDoc) {
        final Long at = answeredAt.get(sideDoc.getUuid());
        return at != null && nowMs.getAsLong() - at < ANSWERS_FOR.toMillis();
    }

    private void passOver(final OpenAIModelDoc sideDoc, final String why) {
        down.put(sideDoc.getUuid(), new Down(nowMs.getAsLong() + DOWN_FOR.toMillis(), why));
        answeredAt.remove(sideDoc.getUuid());
        LOGGER.info(() -> LogUtil.message("The side-call model {} is unavailable ({}): side calls go to each chat's "
                                          + "own model for {}", sideDoc.getName(), why, DOWN_FOR));
    }

    private static Target passedOver(final Target chat, final OpenAIModelDoc sideDoc, final String why) {
        return new Target(chat.chatModel(), chat.modelDoc(), chat.via() + ", as the side-call model ("
                                                             + sideDoc.getName() + ") is unavailable: " + why);
    }

    /// @param e A side call's failure.
    /// @return True where the model couldn't be had (not reachable, not loaded, failing, limited, not allowed, or
    ///         no answer in time), rather than refusing or misreading this question.
    static boolean unavailable(final Throwable e) {
        Throwable cause = e;
        if (UsageLimits.reached(e)) {
            return true;
        }
        for (int depth = 0; cause != null && depth < 10; depth++) {
            if (cause instanceof ModelNotFoundException || cause instanceof InternalServerException
                || cause instanceof TimeoutException || cause instanceof RateLimitException
                || cause instanceof UnresolvedModelServerException || cause instanceof AuthenticationException
                || cause instanceof ConnectException || cause instanceof UnknownHostException
                || cause instanceof HttpTimeoutException || cause instanceof java.util.concurrent.TimeoutException
                || (cause instanceof final HttpException http
                    && (http.statusCode() == 404 || http.statusCode() >= 500))) {
                return true;
            }
            cause = cause.getCause() == cause
                    ? null
                    : cause.getCause();
        }
        return false;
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
                                       final ModelSideCalls.Question question,
                                       final BooleanSupplier stop) {
        ChatResponse response = asked(chatId, target, effort, question, stop);
        if (cutOff(response) && question.maxTokens() <= 0) {
            // No cap to raise, so it can't be asked with more room; a cut-off answer would read as a whole one.
            addUsage(chatId, response);
            LOGGER.warn(() -> "Side call to " + target.via() + " cut off with no cap of its own: its answer is not "
                              + "used");
            throw new ModelSideCalls.SideCallException("the model's answer was cut off");
        }
        if (cutOff(response)) {
            // A reasoning model's hidden reasoning counts against the answer's tokens: asked once more with twice
            // the room, rather than the cut-off answer reading as none.
            addUsage(chatId, response);
            final ModelSideCalls.Question again = question.withTwiceTheRoom();
            LOGGER.debug(() -> "Side call to " + target.via() + " cut off at " + question.maxTokens()
                               + " tokens, asking again with " + again.maxTokens());
            response = asked(chatId, target, effort, again, stop);
            if (cutOff(response)) {
                addUsage(chatId, response);
                LOGGER.warn(() -> "Side call to " + target.via() + " cut off at " + again.maxTokens()
                                  + " tokens twice: its answer is not used");
                throw new ModelSideCalls.SideCallException("the model's answer was cut off at " + again.maxTokens()
                                                           + " tokens");
            }
        }
        final TokenUsage usage = NullSafe.get(response, ChatResponse::tokenUsage);
        final long input = NullSafe.getOrElse(usage, TokenUsage::inputTokenCount, 0);
        final long output = NullSafe.getOrElse(usage, TokenUsage::outputTokenCount, 0);
        addUsage(chatId, response);
        final String text = NullSafe.get(response, ChatResponse::aiMessage, AiMessage::text);
        if (NullSafe.isBlankString(text)) {
            throw new ModelSideCalls.SideCallException("the model gave an empty answer");
        }
        return new ModelSideCalls.Answer(text.strip(), input, output);
    }

    // The model's response to the question. Where the model refuses it (an invalid request), it is asked again
    // without the temperature, keeping the schema (a model may refuse only the temperature), then plainly, without
    // the schema too; what it refused is left out of its side calls from then on, for the node's life.
    private ChatResponse asked(final int chatId,
                               final Target target,
                               final String effort,
                               final ModelSideCalls.Question question,
                               final BooleanSupplier stop) {
        final OpenAIModelDoc modelDoc = target.modelDoc();
        final String docKey = NullSafe.getOrElse(modelDoc, OpenAIModelDoc::getUuid, NO_DOC);
        final boolean temperature = !noTemperature.contains(docKey);
        final boolean schema = !noSchema.contains(docKey);
        final ChatRequest first = request(question, modelDoc, effort, temperature, schema);
        RuntimeException refusal;
        try {
            return respond(chatId, target, first, stop);
        } catch (final TaskTerminatedException e) {
            throw e;
        } catch (final RuntimeException e) {
            if (!refused(e)) {
                throw new ModelSideCalls.SideCallException(ChatCompactor.reason(e), e);
            }
            refusal = e;
        }
        final ChatRequest withoutTemperature = request(question, modelDoc, effort, false, schema);
        if (!withoutTemperature.parameters().equals(first.parameters())) {
            try {
                final ChatResponse response = respond(chatId, target, withoutTemperature, stop);
                left(noTemperature, docKey, target, "a temperature", refusal);
                return response;
            } catch (final TaskTerminatedException e) {
                throw e;
            } catch (final RuntimeException e) {
                if (!refused(e)) {
                    throw new ModelSideCalls.SideCallException(ChatCompactor.reason(e), e);
                }
                refusal = e;
            }
        }
        final ChatRequest plain = request(question, modelDoc, effort, false, false);
        if (plain.parameters().equals(withoutTemperature.parameters())) {
            throw new ModelSideCalls.SideCallException(ChatCompactor.reason(refusal), refusal);
        }
        final ChatResponse response;
        try {
            response = respond(chatId, target, plain, stop);
        } catch (final TaskTerminatedException e) {
            throw e;
        } catch (final RuntimeException e) {
            throw new ModelSideCalls.SideCallException(ChatCompactor.reason(e), e);
        }
        if (!withoutTemperature.parameters().equals(first.parameters())) {
            noTemperature.add(docKey);
        }
        left(noSchema, docKey, target, "a response format", refusal);
        return response;
    }

    // What the model refused, left out of its side calls from now on.
    private static void left(final Set<String> leftOut,
                             final String docKey,
                             final Target target,
                             final String what,
                             final RuntimeException refusal) {
        if (leftOut.add(docKey)) {
            LOGGER.info(() -> "Side calls to " + target.via() + " are asked without " + what + " from now on: "
                              + "it refused it (" + ChatCompactor.reason(refusal) + ")");
        }
    }

    // The response's tokens counted towards the run, as a summary's are.
    private void addUsage(final int chatId, final ChatResponse response) {
        final TokenUsage usage = NullSafe.get(response, ChatResponse::tokenUsage);
        if (usage != null) {
            runManagerProvider.get().addUsage(chatId,
                    NullSafe.getOrElse(usage, TokenUsage::inputTokenCount, 0),
                    NullSafe.getOrElse(usage, TokenUsage::outputTokenCount, 0),
                    0);
        }
    }

    // True if the answer stopped at its most tokens.
    private static boolean cutOff(final ChatResponse response) {
        return NullSafe.get(response, ChatResponse::finishReason) == FinishReason.LENGTH;
    }

    // The target's response to the request: its streaming model where it has a doc, else the run's model.
    private ChatResponse respond(final int chatId,
                                 final Target target,
                                 final ChatRequest request,
                                 final BooleanSupplier stop) {
        final OpenAIModelDoc modelDoc = target.modelDoc();
        final StreamingChatModel streamingModel = modelDoc != null
                ? aiService.getStreamingChatModel(modelDoc)
                : null;
        final ChatModel chatModel = target.chatModel() != null || streamingModel != null
                ? target.chatModel()
                : aiService.getChatModel(modelDoc);
        return modelStreamer.callUnseen(chatModel, streamingModel, request, chatId, stop);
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
        return request(question, modelDoc, effort, !plain, !plain);
    }

    // The request with or without the temperature (where one would be given) and the schema (where it has one).
    private static ChatRequest request(final ModelSideCalls.Question question,
                                       final OpenAIModelDoc modelDoc,
                                       final String effort,
                                       final boolean temperature,
                                       final boolean schema) {
        final OpenAiChatRequestParameters.Builder parameters = OpenAiChatRequestParameters.builder()
                .maxOutputTokens(question.maxTokens() > 0
                        ? question.maxTokens()
                        : null);
        if (reasons(modelDoc)) {
            if (NullSafe.isNonBlankString(effort)) {
                parameters.reasoningEffort(effort);
            }
        } else if (temperature) {
            // A reasoning model refuses a temperature, so it is only given where no reasoning effort is set.
            parameters.temperature(0.0);
        }
        if (schema && NullSafe.isNonBlankString(question.schema())) {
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

    // True if the model has a reasoning effort of its own.
    private static boolean reasons(final OpenAIModelDoc modelDoc) {
        return modelDoc != null && NullSafe.isNonBlankString(modelDoc.getReasoningEffort());
    }

    // True if the failure is the model refusing the request as asked (an HTTP 4xx other than auth, not found, a
    // timeout or a rate limit; or a feature the client won't send), anywhere in its causes.
    private static boolean refused(final Throwable e) {
        if (UsageLimits.reached(e)) {
            // Asked again, without the temperature or the schema, it is refused again until access is back.
            return false;
        }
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

    // A side-call model found unavailable: passed over until then, and why.
    private record Down(long untilMs, String why) {

    }
}
