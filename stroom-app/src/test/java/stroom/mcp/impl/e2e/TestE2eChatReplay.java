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

package stroom.mcp.impl.e2e;

import stroom.ai.impl.EvalChat;
import stroom.ai.impl.FakeModelServer;
import stroom.ai.impl.tools.FeedDocNames;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiChat;
import stroom.ai.shared.AiChatMessage;
import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexDoc;
import stroom.mcp.impl.McpTerminal;
import stroom.mcp.impl.McpTestClient;
import stroom.mcp.impl.e2e.ChatReplayScript.Outcome;
import stroom.mcp.impl.e2e.ChatReplayScript.SideAnswer;
import stroom.mcp.impl.e2e.ChatReplayScript.Turn;
import stroom.mcp.impl.e2e.ChatReplayScript.UserKind;
import stroom.meta.api.MetaService;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.processor.api.ProcessorFilterService;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.security.api.SecurityContext;
import stroom.util.io.FileUtil;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import com.google.inject.Injector;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import jakarta.inject.Inject;
import org.assertj.core.api.Assumptions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// Passing `/mcp` evaluation runs replayed through Stroom's own chat ("Ask Stroom AI"): the REAL chat service, run
/// manager, forms, approvals, tool groups, side calls and tools, with the chat's model a scripted one
/// ([FakeModelServer]) making the run's calls ([ChatReplayer], from a [ChatReplayScript] kept as a test resource
/// beside this class, made by [ChatReplayConverter]). The case's pre-state is made as the run's was, each turn's
/// message is the user's, each form is answered as the run's user answered it ([ReplayForms]), each approval given,
/// each side call answered as the run's stand-in model answered it (by the keys of the answer the call's schema asks
/// for; a call the run never made is answered with an empty answer of its schema). The build is then scored as the
/// run's was, and the score compared with the run's.
///
/// A call whose result in the chat isn't the run's (refused where the run's ran, ran where it was refused, or
/// stopped for something else) fails the case at that call, with both results: the chat path differs from `/mcp`
/// there, and that is what this test finds.
///
/// Where the chat differs from `/mcp` by design, the replay follows the chat, and says so in the case's log:
///
/// - Forms are the chat's (a card in the chat, through the tool call's context), not MCP elicitation; the run's
///   approval forms are the chat's approvals of a call.
/// - A table to show before a form (`needs_showing`) and a review (`needs_review`) are shown and asked in one
///   call in the chat, so the run's call made again after one is left out ([ChatReplayer]).
/// - Side calls (reviews, vetting, focused looks) are the chat's own, to its model: answered from the run's
///   stand-in answers.
/// - Tool groups: a tool the chat doesn't offer yet is turned on by its group's `activate_` tool first.
/// - Calls made together are made one after another; the chat asking again after a turn's answer is given the answer
///   again.
/// - A result too large for the chat's model is saved to the chat's workspace, and the model given a stub: the
///   replay reads the result back from there.
/// - A refusal the tool flags as an error but whose text doesn't say "Error" is unflagged in the chat (the chat reads
///   the text): listed in the log, not failed on, while [#REFUSALS_UNFLAGGED_IN_CHAT] says so.
/// - The transcript holds no user message: the first is made as the run made it, later ones from the user's
///   decisions ([ChatReplayConverter]); the user runs the upload commands a result hands over, enables the filters a
///   call made disabled or a promotion handed over, as the run's user did.
///
/// Stroom's own state differs from the run's where it can't be made the same: the run's streams are numbered from an
/// empty Stroom, so a stream id the run took from no result is the replay's stream made in the same order since the
/// case began; Stroom's jobs run every few seconds and before each call (the run's ran on their own schedule); a case
/// whose documents were made before the chat waits until the Explorer's search finds them.
///
/// A script holds what the tools did when the run was made: where a tool has changed since, the replay diverges
/// there, on `/mcp` as in the chat, until the run is made again.
///
/// Scored as the run's build is, from Stroom, with what this suite can reach: the Events (stage 1), the build's
/// checks, the catalogue, the source types, the forms and the documentation, the Lucene index's verification, and
/// a hand-written case's route. The held-back records are not scored here. A check the run passed that the replay
/// fails, a different Events count or event types, or stage 1 or indexing lost, fails the case; a check not scored
/// here is listed in the log.
///
/// Runs every script, or those `-DtestChatReplay=01,97` (or the `STROOM_CHAT_REPLAY` environment variable) names by
/// their cases' numbers.
class TestE2eChatReplay extends AbstractEvalTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestE2eChatReplay.class);

    private static final Duration TURN_TIMEOUT = Duration.ofMinutes(30);
    private static final Duration JOBS_EVERY = Duration.ofSeconds(5);
    private static final Duration FOUND_WITHIN = Duration.ofMinutes(1);
    private static final Set<String> MAKES_FILTERS = Set.of("create_processor_filter", "reprocess_streams");
    private static final String PROMOTE = "promote_build";
    // The chat marks a tool's result failed only by its text ("Error..."), not by the tool's own failure flag as
    // `/mcp` does, so a refusal in words (e.g. write_documentation's "Nothing was written.") is stored, audited and
    // shown as run. The replay takes such a call as refused, as the run's was, and lists it; while this is so, the
    // listed calls don't fail the case.
    private static final boolean REFUSALS_UNFLAGGED_IN_CHAT = true;
    private static final Pattern ERROR_LINE = Pattern.compile("\\b(ERROR|FATAL)\\b");

    @Inject
    private Injector injector;
    @Inject
    private ProcessorFilterService processorFilterService;
    @Inject
    private ChatWorkspace chatWorkspace;
    @Inject
    private MetaService metaService;
    @Inject
    private SecurityContext securityContext;

    /// @return Every script's file name.
    static List<String> allScripts() {
        final URL folder = ChatReplayScript.class.getResource(ChatReplayScript.FOLDER);
        Objects.requireNonNull(folder, "No chat replay scripts");
        try (final Stream<Path> files = Files.list(Path.of(folder.toURI()))) {
            return files.map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(".json"))
                    .sorted()
                    .toList();
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } catch (final URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /// @return The scripts' file names, or those `-DtestChatReplay` (or `STROOM_CHAT_REPLAY`) names by their cases'
    ///         numbers.
    static List<String> scripts() {
        final String only = Objects.requireNonNullElse(System.getProperty("testChatReplay"),
                Objects.requireNonNullElse(System.getenv("STROOM_CHAT_REPLAY"), ""));
        final Set<String> wanted = new HashSet<>(List.of(only.split(",")));
        return allScripts().stream()
                .filter(name -> only.isBlank() || wanted.contains(name.split("_", 2)[0]))
                .toList();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scripts")
    void aPassingMcpRunReplaysThroughTheChat(final String name) throws Exception {
        final ChatReplayScript script = ChatReplayScript.load(name);
        final Map<String, Object> evalCase = EvalCases.load(script.evalCase());
        Assumptions.assumeThat(EvalCases.streams(evalCase).isEmpty() && EvalCases.forwarding(evalCase) == null
                   && EvalCases.elasticIndex(evalCase).isEmpty() && !EvalCases.isQuestion(evalCase))
                .as("a case with data in its feed first, a forwarder, Elasticsearch or a question isn't replayed")
                .isTrue();
        final String tag = script.evalCase().split("_", 2)[0];
        final String build = script.build();
        final String feed = script.feed();
        final HandWritten handWritten = EvalCases.handWritten(evalCase) != null
                ? setUpHandWritten(evalCase)
                : null;
        final Setup setup = handWritten == null
                ? setUp(evalCase, tag, feed)
                : null;
        final long before = securityContext.asProcessingUserResult(() -> metaService.getMaxId()).orElse(0L);
        final List<DocRef> site = siteSetUp(evalCase);
        final LegacyFilter legacy = handWritten == null
                ? setUpLegacyFilter(evalCase, feed)
                : null;
        final Path workdir = Files.createTempDirectory("stroom-chat-replay-");
        for (final EvalCases.SampleFile file : EvalCases.files(evalCase)) {
            Files.write(workdir.resolve(file.name()), file.data());
        }
        if (handWritten != null || setup != null) {
            awaitFound(feed);
        }
        final Replay replay = new Replay(evalCase, feed, workdir);
        final ScheduledExecutorService jobs = Executors.newSingleThreadScheduledExecutor();
        jobs.scheduleWithFixedDelay(this::runJobs, JOBS_EVERY.toMillis(), JOBS_EVERY.toMillis(),
                TimeUnit.MILLISECONDS);
        final ReplayForms forms = new ReplayForms(script.forms());
        final Sides sides = new Sides(script.sides());
        final List<AiChatMessage> messages = new ArrayList<>();
        final ChatReplayer replayer;
        final int chatId;
        String failed = null;
        try (final FakeModelServer server = startModelServer()) {
            final EvalChat chats = injector.getInstance(EvalChat.class);
            final DocRef model = chats.model(admin, admin, "Replay model", server.baseUrl());
            final AiChat chat = chats.create(admin);
            chatId = chat.getId();
            replayer = new ChatReplayer(script, () -> EvalChat.calls(chats.messages(admin, chat.getId())),
                    replay::played,
                    path -> saved(chat.getId(), path),
                    n -> nthStreamSince(before, n),
                    replay::beforeCall);
            replay.replayer = replayer;
            replay.runBeyond = script.beyondStream();
            replay.beyondFirst = script.beyondFirst();
            server.answeringAgentTurns(replayer).answeringSideRequests(sides);
            for (int t = 0; t < script.turns().size(); t++) {
                final Turn turn = script.turns().get(t);
                final String message = userMessage(turn, replay, replayer);
                replayer.startTurn(t);
                LOGGER.info("{} turn {}: {}", name, t, message.substring(0, Math.min(120, message.length())));
                try {
                    final List<AiChatMessage> said = chats.ask(admin, chat, model, message, forms, TURN_TIMEOUT);
                    messages.addAll(said);
                    if (!EvalChat.errors(said).isEmpty()) {
                        failed = "turn " + t + ": the chat's run failed: " + EvalChat.errors(said);
                        break;
                    }
                } catch (final AssertionError e) {
                    failed = "turn " + t + ": " + e.getMessage();
                    break;
                }
                if (replayer.divergence() != null) {
                    break;
                }
            }
        } finally {
            jobs.shutdownNow();
            jobs.awaitTermination(1, TimeUnit.MINUTES);
            FileUtil.deleteDir(workdir);
            site.forEach(this::delete);
        }
        final List<String> differences = new ArrayList<>(replayer.differences());
        forms.unmatched().forEach(form -> differences.add("a form the run never asked, accepted as proposed: "
                                                          + form));
        forms.unasked().forEach(form -> differences.add("a form the run answered that the chat never asked: "
                                                        + form));
        forms.notes().forEach(note -> differences.add("a form's answer fitted: " + note));
        differences.add(sides.said());
        LOGGER.info("{}: by design, the chat differed from /mcp:\n  {}", name, String.join("\n  ", differences));
        assertThat(replayer.divergence())
                .as(() -> name + " diverged from the /mcp run at "
                          + Objects.requireNonNull(replayer.divergence()).describe())
                .isNull();
        assertThat(failed).as(name).isNull();
        LOGGER.info("{}: refused as over /mcp but not marked failed in the chat:\n  {}", name,
                String.join("\n  ", replayer.unflagged()));
        assertThat(REFUSALS_UNFLAGGED_IN_CHAT || replayer.unflagged().isEmpty())
                .as(() -> name + ": calls refused but not marked failed in the chat: " + replayer.unflagged())
                .isTrue();

        final List<McpTestClient.Called> made = made(EvalChat.calls(messages), chatId);
        final EvalScore score = new EvalScore(script.evalCase());
        if (handWritten != null) {
            scoreHandWritten(evalCase, score, build, handWritten, made);
        } else {
            scoreBuild(evalCase, score, build, feed, setup, made, forms.answered(), replay.beyondStream());
            scoreLegacyFilter(evalCase, score, legacy);
        }
        LOGGER.info(score::summary);
        final List<String> notScored = new ArrayList<>();
        final List<String> lost = compared(script.outcome(), score.toMap(), notScored);
        LOGGER.info("{}: checks the /mcp run scored that the replay doesn't: {}", name, notScored);
        assertThat(lost).as(name + " scored differently from the /mcp run:\n" + score.summary()).isEmpty();
    }

    /// What the replay's score lost of the run's: stage 1 or indexing, the Events' count or event types, or a check
    /// the run passed that the replay failed.
    ///
    /// @param run       The run's outcome.
    /// @param replay    The replay's score, as [EvalScore#toMap] gives it.
    /// @param notScored Gets each check the run scored that the replay didn't.
    /// @return What was lost, each said.
    static List<String> compared(final Outcome run, final Map<String, Object> replay, final List<String> notScored) {
        final List<String> lost = new ArrayList<>();
        if (run.stage1() && !Boolean.TRUE.equals(replay.get("stage1"))) {
            lost.add("stage 1 (the Events as expected)");
        }
        if (run.indexed() && !Boolean.TRUE.equals(replay.get("indexed"))) {
            lost.add("indexed");
        }
        if (run.events() != (int) AbstractE2eTest.number(replay.getOrDefault("events", 0))) {
            lost.add("events: " + run.events() + " in the run, " + replay.get("events") + " in the replay");
        }
        if (run.validEvents() != (int) AbstractE2eTest.number(replay.getOrDefault("valid_events", 0))) {
            lost.add("valid events: " + run.validEvents() + " in the run, " + replay.get("valid_events")
                     + " in the replay");
        }
        final Set<String> runTypes = new TreeSet<>(Objects.requireNonNullElse(run.typeIds(), List.of()));
        final Set<String> replayTypes = new TreeSet<>(EvalCases.strings(replay.get("type_ids")));
        if (!runTypes.equals(replayTypes)) {
            lost.add("event types: " + runTypes + " in the run, " + replayTypes + " in the replay");
        }
        run.checks().forEach((group, checks) -> {
            final Map<String, Boolean> replayed = new LinkedHashMap<>();
            EvalCases.maps(replay.get(group)).forEach(check -> replayed.put(String.valueOf(check.get("check")),
                    Boolean.TRUE.equals(check.get("passed"))));
            checks.forEach((check, passed) -> {
                final Boolean now = replayed.get(check);
                if (now == null) {
                    notScored.add(group + ": " + check);
                } else if (passed && !now) {
                    lost.add(group + ": " + check);
                }
            });
        });
        return lost;
    }

    // What the user says to start a turn: the script's words, or what came of what they did on the turn before.
    private String userMessage(final Turn turn, final Replay replay, final ChatReplayer replayer) {
        if (turn.user() == UserKind.ACTED) {
            final List<String> said = new ArrayList<>(replay.ranSinceTold());
            for (final ChatReplayer.Played played : replayer.played()) {
                if (played != null && MAKES_FILTERS.contains(played.tool())
                    && played.parsed() instanceof final Map<?, ?> result && result.get("filter_id") != null
                    && Boolean.FALSE.equals(result.get("enabled"))
                    && replay.enabled.add(number(result.get("filter_id")))) {
                    final int filterId = (int) number(result.get("filter_id"));
                    asUser(admin, () -> processorFilterService.setEnabled(filterId, true));
                    said.add("I enabled processor filter " + filterId + " in Stroom.");
                }
            }
            return said.isEmpty()
                    ? ChatReplayConverter.CONTINUE
                    : "I ran what you gave me. The output:\n" + String.join("\n", said);
        }
        if (turn.user() == UserKind.ENABLED_PROMOTED) {
            final List<Integer> enabled = new ArrayList<>();
            for (final ChatReplayer.Played played : replayer.played()) {
                if (played != null && PROMOTE.equals(played.tool())
                    && played.parsed() instanceof final Map<?, ?> result && result.get("promoted") != null) {
                    for (final Integer id : enablePromotedFilters(cast(result))) {
                        if (replay.enabled.add(id.longValue())) {
                            enabled.add(id);
                        }
                    }
                }
            }
            return "I've enabled processing for those pipelines in Stroom (processor filters "
                   + String.join(", ", enabled.stream().map(String::valueOf).toList()) + ").";
        }
        return turn.text();
    }

    // The n-th stream (from 1) made since a stream id, or null if fewer were: the stream that stands for a run's
    // stream n, as the run's stream ids counted from an empty Stroom.
    private Long nthStreamSince(final long since, final long n) {
        final List<Long> made = securityContext.asProcessingUserResult(() -> metaService.find(new FindMetaCriteria(
                        ExpressionOperator.builder()
                                .addIdTerm(MetaFields.ID, Condition.GREATER_THAN, since)
                                .build()))
                .getValues()
                .stream()
                .map(Meta::getId)
                .sorted()
                .toList());
        return n >= 1 && n <= made.size()
                ? made.get((int) n - 1)
                : null;
    }

    // A file in a chat's workspace, or null if it has none there.
    private String saved(final int chatId, final String path) {
        return asUser(admin, () -> {
            try {
                return Files.readString(chatWorkspace.localFile(chatId, WorkspacePath.parse(path)));
            } catch (final IOException | RuntimeException e) {
                LOGGER.warn("Couldn't read {} from the chat's workspace: {}", path, e.getMessage());
                return null;
            }
        });
    }

    // Waits until the Explorer finds a document by name, as the tools find documents through it: it is brought up to
    // date in the background, which a model's first calls leave it time for.
    private void awaitFound(final String name) {
        final long started = System.currentTimeMillis();
        while (System.currentTimeMillis() - started < FOUND_WITHIN.toMillis()) {
            final Map<String, Object> found = json("folder_contents", args("name", name));
            if (number(found.getOrDefault("total", 0)) > 0) {
                LOGGER.info("The Explorer found '{}' after {} ms", name, System.currentTimeMillis() - started);
                return;
            }
            try {
                Thread.sleep(500);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        LOGGER.warn("The Explorer didn't find '{}' within {}", name, FOUND_WITHIN);
    }

    // The node's jobs: processing, and the index writer's flush.
    private synchronized void runJobs() {
        try {
            processAll();
            flushIndexShards();
        } catch (final RuntimeException e) {
            LOGGER.debug("Jobs failed", e);
        }
    }

    // The chat's calls as the evaluation's scoring reads calls: each with its result (as the tool gave it, where the
    // chat saved it to its workspace), structured where it is JSON.
    private List<McpTestClient.Called> made(final List<EvalChat.Call> calls, final int chatId) {
        final List<McpTestClient.Called> made = new ArrayList<>();
        for (final EvalChat.Call call : calls) {
            final String given = Objects.requireNonNullElse(call.text(), "");
            final String path = ChatReplayer.savedPath(given);
            final String text = path == null
                    ? given
                    : Objects.requireNonNullElse(saved(chatId, path), given);
            final CallToolResult.Builder result = CallToolResult.builder()
                    .addTextContent(text)
                    .isError(call.error());
            if (ChatReplayConverter.parse(ChatReplayer.firstJson(text)) instanceof final Map<?, ?> json) {
                result.structuredContent(cast(json));
            }
            made.add(new McpTestClient.Called(call.tool(), call.arguments(), result.build(), 0L));
        }
        return made;
    }

    // A build onboarding a source, scored as the /mcp run scores the agent's.
    private void scoreBuild(final Map<String, Object> evalCase,
                            final EvalScore score,
                            final String build,
                            final String feed,
                            final Setup setup,
                            final List<McpTestClient.Called> made,
                            final List<Map<String, Object>> forms,
                            final Long beyond) {
        try {
            if (promotes(evalCase)) {
                replies(made, PROMOTE).stream()
                        .filter(reply -> reply.get("promoted") != null)
                        .forEach(this::enablePromotedFilters);
            }
            runJobs();
            runJobs();
            List<Map<String, Object>> docs;
            try {
                docs = list(json("build_status", args("build", build, "full", true)), "documents");
            } catch (final AssertionError | RuntimeException e) {
                docs = List.of();
            }
            if (docs.isEmpty() && !promotes(evalCase)) {
                score.problem("no build '" + build + "'");
            }
            final Set<String> feeds = new LinkedHashSet<>();
            docs.stream().filter(doc -> "Feed".equals(doc.get("type"))).forEach(doc -> feeds.add(
                    String.valueOf(doc.get("name"))));
            feeds.add(feed);
            final List<Long> raws = new ArrayList<>();
            for (final String name : feeds) {
                streamsOf(name).stream()
                        .filter(meta -> "Raw Events".equals(meta.getTypeName()))
                        .map(Meta::getId)
                        .forEach(raws::add);
            }
            if (setup != null && !setup.later().isEmpty()) {
                raws.retainAll(setup.later());
            }
            if (beyond != null) {
                raws.remove(beyond);
            }
            if (raws.isEmpty()) {
                score.problem("no Raw Events streams in " + feeds);
                return;
            }
            raws.retainAll(coveredByFilters(raws));
            final List<Long> events = new ArrayList<>();
            for (final long raw : raws.stream().sorted().toList()) {
                childrenOf(raw).stream()
                        .filter(meta -> "Events".equals(meta.getTypeName()))
                        .map(Meta::getId)
                        .max(Comparator.naturalOrder())
                        .ifPresentOrElse(events::add,
                                () -> score.problem("raw stream " + raw + " has no Events stream"));
            }
            checkOutput(evalCase, score, events);
            scoreBuildChecks(score, build, feed, null, events, made);
            score.scoreRuleNames(evalCase, docs.stream()
                    .filter(doc -> "XSLT".equals(doc.get("type")) && doc.get("uuid") != null)
                    .map(doc -> ruleNames(String.valueOf(doc.get("uuid"))))
                    .filter(Objects::nonNull)
                    .findFirst()
                    .orElse(null));
            final Map<String, Object> registry = registry(evalCase, docs, feed, setup);
            scoreSourceTypes(evalCase, score, registry, raws);
            if (promotes(evalCase)) {
                score.scoreLayout(evalCase, groupPipelineFolder(registry, groupOf(evalCase)));
            }
            score.scoreForms(evalCase, forms, evalCalls(made));
            score.scoreSurveyKinds(evalCase, replies(made, "survey_feed"));
            final List<String> documented = replies(made, "write_documentation").stream()
                    .filter(reply -> reply.get("uuid") != null && !Boolean.FALSE.equals(reply.get("written")))
                    .map(reply -> String.valueOf(reply.get("uuid")))
                    .distinct()
                    .map(this::documentation)
                    .toList();
            score.scoreDocumentation(evalCase, documented.isEmpty()
                    ? null
                    : String.join("\n\n", documented));
            score.scoreStepping(evalCase, replies(made, "step_sample"));
            scoreCatalogue(evalCase, score, build, registry);
            final String indexUsed = scoreIndexes(evalCase, score, build, docs, events, setup, made);
            if (setup != null) {
                score.scoreLaterBuild(evalCase, registry, setup.before(), snapshot(setup.built()), build, indexUsed);
                score.scoreGroupCatalogues(evalCase, setup.before().group(), groupOf(evalCase), setup.notes(),
                        notesAfter(evalCase, build, registry, groupOf(evalCase)), recordedNotes(made));
            }
            scoreCalls(evalCase, score, made);
            scoreNewVersion(evalCase, score, setup, made);
            scoreDocsKept(evalCase, score, build);
        } catch (final AssertionError | RuntimeException e) {
            score.problem("scoring: " + e.getClass().getSimpleName() + ": " + firstLines(e.getMessage()));
        }
    }

    // The registry scored: beside the feed for a case that promotes (or once the build's own is gone), else the
    // build's.
    private Map<String, Object> registry(final Map<String, Object> evalCase,
                                         final List<Map<String, Object>> docs,
                                         final String feed,
                                         final Setup setup) {
        if (promotes(evalCase)) {
            return registryBesideFeed(feed);
        }
        final Map<String, Object> inBuild = docs.stream()
                .filter(doc -> "Documentation".equals(doc.get("type"))
                               && FeedDocNames.isNamed(String.valueOf(doc.get("name")), FeedDocNames.SOURCE_TYPES))
                .map(doc -> SourceTypeRegistry.read(documentation(String.valueOf(doc.get("uuid")))))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
        return inBuild == null && setup != null
                ? registryBesideFeed(feed)
                : inBuild;
    }

    // The group's build scored: the registry, the records its pipeline passed over and what it logged.
    private void scoreSourceTypes(final Map<String, Object> evalCase,
                                  final EvalScore score,
                                  final Map<String, Object> registry,
                                  final List<Long> raws) {
        int errorLines = 0;
        for (final long raw : raws) {
            final Long errors = childrenOf(raw).stream()
                    .filter(meta -> "Error".equals(meta.getTypeName()))
                    .map(Meta::getId)
                    .max(Comparator.naturalOrder())
                    .orElse(null);
            if (errors != null) {
                errorLines += (int) storedText(errors).lines()
                        .filter(line -> ERROR_LINE.matcher(line).find())
                        .count();
            }
        }
        final List<String> scoped = registry == null
                ? List.of()
                : strings(map(registry, "scope"), "source_types");
        final Long passedOver = scoped.isEmpty()
                ? null
                : passedOverOutside(registry, scoped, raws);
        score.scoreSourceTypes(evalCase, registry, passedOver, errorLines);
    }

    // The build's event type catalogue scored: its source notes' catalogue and its check, or once promoted the
    // catalogue promotion wrote back, with no check.
    private void scoreCatalogue(final Map<String, Object> evalCase,
                                final EvalScore score,
                                final String build,
                                final Map<String, Object> registry) {
        if (!(map(evalCase, "expected").get("catalogue") instanceof Map<?, ?>)) {
            return;
        }
        Map<String, Object> catalogue = null;
        Map<String, Object> check = null;
        try {
            catalogue = catalogueOf(build);
            check = map(json(CatalogueSteps.CATALOGUE, args("build", build)), "check");
        } catch (final AssertionError | RuntimeException e) {
            final String folder = !promotes(evalCase)
                    ? null
                    : groupOf(evalCase) == null
                            ? "System/" + FEEDS
                            : groupPipelineFolder(registry, groupOf(evalCase));
            catalogue = folder == null
                    ? null
                    : catalogueNear(folder, groupOf(evalCase));
        }
        if (check == null || check.isEmpty()) {
            final Map<String, Object> expected = new LinkedHashMap<>(map(evalCase, "expected"));
            final Map<String, Object> checks = new LinkedHashMap<>(map(expected, "catalogue"));
            checks.remove("no_overlaps");
            expected.put("catalogue", checks);
            final Map<String, Object> scored = new LinkedHashMap<>(evalCase);
            scored.put("expected", expected);
            score.scoreCatalogue(scored, catalogue, null);
        } else {
            score.scoreCatalogue(evalCase, catalogue, check);
        }
    }

    // The verification search on the build's Lucene indexes (a setup's group's index first, and any test index the
    // build was given): the UUID of the first, newest first, that finds the events, or null.
    private String scoreIndexes(final Map<String, Object> evalCase,
                                final EvalScore score,
                                final String build,
                                final List<Map<String, Object>> docs,
                                final List<Long> events,
                                final Setup setup,
                                final List<McpTestClient.Called> made) {
        try {
            final List<Map<String, Object>> indexes = new ArrayList<>(docs.stream()
                    .filter(doc -> LuceneIndexDoc.TYPE.equals(doc.get("type")))
                    .toList());
            if (setup != null && setup.built().indexed() != null) {
                indexes.addFirst(Map.of("uuid", setup.built().indexed().index(), "name",
                        setup.built().indexed().name()));
            }
            for (final McpTestClient.Called call : made) {
                final Map<String, Object> result = call.result().structuredContent() instanceof final Map<?, ?> json
                        ? cast(json)
                        : Map.of();
                if (result.get("test_index") instanceof final List<?> tests) {
                    for (final Object test : tests) {
                        if (test instanceof final Map<?, ?> index && index.get("uuid") != null) {
                            indexes.add(Map.of("uuid", index.get("uuid"), "name", String.valueOf(index.get("name"))));
                        }
                    }
                }
                if ("create_index_doc".equals(call.tool()) && LuceneIndexDoc.TYPE.equals(result.get("type"))
                    && result.get("uuid") != null) {
                    indexes.add(Map.of("uuid", result.get("uuid"), "name", String.valueOf(result.get("name"))));
                }
            }
            if (indexes.isEmpty()) {
                score.problem("no Lucene index in the build");
                return null;
            }
            if (events.isEmpty()) {
                return null;
            }
            final List<Long> indexed = indexedStreams(evalCase, events);
            final int documents = indexedDocuments(evalCase, indexed);
            final List<String> failed = new ArrayList<>();
            for (final Map<String, Object> index : indexes.reversed()) {
                final Map<String, Object> verified;
                try {
                    verified = agreed("verify_index", args("build", build, "index_uuid", index.get("uuid"),
                            "backend", "lucene", "stream_ids", indexed, "expected_documents", documents, "fields",
                            List.of("StreamId", "EventId")));
                } catch (final AssertionError | RuntimeException e) {
                    failed.add(index.get("name") + ": " + firstLines(e.getMessage()));
                    continue;
                }
                if (Boolean.TRUE.equals(verified.get("passed"))) {
                    score.indexed(true);
                    return String.valueOf(index.get("uuid"));
                }
                failed.add(index.get("name") + ": " + verified.get("checks"));
            }
            score.problem("index searches: " + failed);
            return null;
        } catch (final AssertionError | RuntimeException e) {
            score.problem("index searches: " + e.getClass().getSimpleName() + ": " + firstLines(e.getMessage()));
            return null;
        }
    }

    // A hand-written case's build, scored from Stroom and the chat's calls as the /mcp run scores the agent's.
    private void scoreHandWritten(final Map<String, Object> evalCase,
                                  final EvalScore score,
                                  final String build,
                                  final HandWritten original,
                                  final List<McpTestClient.Called> made) {
        String copy = null;
        Map<String, Object> listing = null;
        Map<String, Object> compared = null;
        Map<String, Object> indexed = null;
        final List<String> tools = new ArrayList<>();
        for (final McpTestClient.Called call : made) {
            final EvalScore.ToolUse use = toolUse(call.tool(), call.arguments(), call.result());
            if (use.refused()) {
                continue;
            }
            tools.add(use.name());
            if ("copy_pipeline".equals(use.name()) && use.result().get("uuid") != null) {
                copy = String.valueOf(use.result().get("uuid"));
            }
            if (CatalogueSteps.CATALOGUE.equals(use.name()) && use.result().get("origin") != null) {
                listing = use.result();
            } else if (CatalogueSteps.CATALOGUE.equals(use.name()) && listing == null
                       && String.valueOf(use.result().get("table")).matches("(?s)\\d+ event types? from '.*")) {
                listing = Map.of("origin", use.result().get("table"));
            }
            if ("compare_feeds".equals(use.name()) && use.result().get("differences") != null) {
                compared = use.result();
            }
            if ("create_index_doc".equals(use.name()) && use.result().get("feeds") != null) {
                indexed = use.result();
            }
        }
        try {
            scoreHandWritten(evalCase, score, build, original, copy, tools, listing);
            scoreSeveralFeeds(evalCase, score, build, copy, compared, indexed);
        } catch (final AssertionError | RuntimeException e) {
            score.problem("scoring failed: " + firstLines(e.getMessage()));
        }
    }

    private static String clip(final String text, final int chars) {
        final String given = Objects.requireNonNullElse(text, "");
        return given.length() <= chars
                ? given
                : given.substring(0, chars) + "…";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(final Map<?, ?> map) {
        return (Map<String, Object>) map;
    }


    // --------------------------------------------------------------------------------


    // What the replay's user does as each call's result comes: runs the upload commands it hands over (as in their
    // terminal), and stores the case's records beyond the sample once the sample is stored.
    private final class Replay {

        private final Map<String, Object> evalCase;
        private final String feed;
        private final Path workdir;
        private final Set<String> commandsRun = new HashSet<>();
        private final List<String> ran = new ArrayList<>();
        private final Set<Long> enabled = new HashSet<>();
        private int told;
        private volatile Long beyondStream;
        private boolean beyondStored;
        private ChatReplayer replayer;
        private Long runBeyond;
        private boolean beyondFirst;

        private Replay(final Map<String, Object> evalCase, final String feed, final Path workdir) {
            this.evalCase = evalCase;
            this.feed = feed;
            this.workdir = workdir;
        }

        private synchronized void played(final ChatReplayer.Played played) {
            LOGGER.info(() -> LogUtil.message("  call {} {} {}\n    -> {}{}", played.step(), played.tool(),
                    clip(played.argumentsJson(), 300), played.error()
                            ? "refused: "
                            : "", clip(played.text(), 600)));
            boolean stored = "upload_sample".equals(played.tool()) && played.parsed() instanceof final Map<?, ?> map
                             && map.get("stream_id") != null;
            for (final Object commands : ChatReplayConverter.found(played.parsed(), "commands")) {
                for (final Map<String, Object> command : EvalCases.maps(commands)) {
                    if (command.get("bash") == null || command.get("file") == null
                        || !commandsRun.add(String.valueOf(command.get("bash")))) {
                        continue;
                    }
                    final String file = String.valueOf(command.get("file"));
                    final Path path = workdir.resolve(file);
                    final String printed;
                    try {
                        printed = Files.isRegularFile(path)
                                ? firstLines(JsonUtil.writeValueAsString(McpTerminal.run(injector, admin,
                                        String.valueOf(command.get("bash")), file, Files.readAllBytes(path)).body(),
                                        false))
                                : "curl: (26) Failed to open/read local data from file";
                    } catch (final IOException e) {
                        throw new UncheckedIOException(e);
                    }
                    ran.add(file + ": " + printed);
                    stored = true;
                }
            }
            if (stored) {
                storeBeyond();
            }
        }

        // What happens while a model makes its next call: Stroom's jobs run, and the records beyond the sample are
        // stored before the first sample where the run stored them so.
        private void beforeCall(final String tool) {
            runJobs();
            if (beyondFirst && "upload_sample".equals(tool)) {
                storeBeyond();
            }
        }

        private synchronized void storeBeyond() {
            final String beyond = EvalCases.beyondSample(evalCase);
            if (beyond != null && !beyondStored) {
                beyondStored = true;
                beyondStream = upload(feed, beyond);
                if (runBeyond != null) {
                    replayer.sameStream(runBeyond, beyondStream);
                }
            }
        }

        private synchronized List<String> ranSinceTold() {
            final List<String> since = List.copyOf(ran.subList(told, ran.size()));
            told = ran.size();
            return since;
        }

        private Long beyondStream() {
            return beyondStream;
        }
    }

    // The side calls of the chat's tools, answered as the run's stand-in model answered them: each by the first of
    // its answers not yet given whose keys are those the call's schema asks for; one the run never made with an
    // empty answer of its schema; one with no schema (e.g. naming the chat) with the server's own answer.
    private static final class Sides implements Function<Map<String, Object>, String> {

        private final List<SideAnswer> answers;
        private final boolean[] given;
        private int matched;
        private final List<String> unmatched = new ArrayList<>();

        private Sides(final List<SideAnswer> answers) {
            this.answers = answers;
            this.given = new boolean[answers.size()];
        }

        @Override
        public synchronized String apply(final Map<String, Object> request) {
            final Map<String, Object> schema = schema(request);
            if (schema == null) {
                return null;
            }
            final Map<String, Object> properties = map(schema.get("properties"));
            final List<String> keys = new ArrayList<>(new TreeSet<>(properties.keySet()));
            for (int i = 0; i < answers.size(); i++) {
                if (!given[i] && answers.get(i).keys().equals(keys)) {
                    given[i] = true;
                    matched++;
                    return answers.get(i).answer();
                }
            }
            unmatched.add(String.valueOf(keys));
            final Map<String, Object> empty = new LinkedHashMap<>();
            properties.forEach((key, definition) -> empty.put(key, switch (String.valueOf(map(definition)
                    .get("type"))) {
                case "array" -> List.of();
                case "object" -> Map.of();
                case "boolean" -> false;
                case "integer", "number" -> 0;
                default -> "";
            }));
            return JsonUtil.writeValueAsString(empty, false);
        }

        private synchronized String said() {
            return "side calls: " + matched + " answered from the run's stand-in answers, " + unmatched.size()
                   + " the run never made " + unmatched + ", " + (answers.size() - matched)
                   + " of the run's never asked";
        }

        // The JSON schema a request's response format asks the answer for, or null.
        private static Map<String, Object> schema(final Map<String, Object> request) {
            final Map<String, Object> format = map(request.get("response_format"));
            final Map<String, Object> jsonSchema = map(format.get("json_schema"));
            final Map<String, Object> schema = map(jsonSchema.get("schema"));
            return schema.isEmpty()
                    ? null
                    : schema;
        }

        private static Map<String, Object> map(final Object value) {
            return value instanceof final Map<?, ?> map
                    ? cast(map)
                    : Map.of();
        }
    }
}
