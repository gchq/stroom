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

import stroom.mcp.impl.e2e.ChatReplayScript.Outcome;
import stroom.mcp.impl.e2e.ChatReplayScript.RecordedForm;
import stroom.mcp.impl.e2e.ChatReplayScript.SideAnswer;
import stroom.mcp.impl.e2e.ChatReplayScript.Step;
import stroom.mcp.impl.e2e.ChatReplayScript.Turn;
import stroom.mcp.impl.e2e.ChatReplayScript.UserKind;
import stroom.util.json.JsonUtil;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Makes a [ChatReplayScript] from a passing `/mcp` evaluation run: its Claude Code transcript (`<case>.jsonl`,
/// stream-json), the run's result beside it (`<case>.json`: the forms the user answered, the user's decisions and
/// the score) and its side calls' stand-in answers (`<case>.side.jsonl`, where there are any).
///
/// Each of the agent's calls to Stroom's tools is kept with what it said alongside it, in the order made (calls made
/// together are kept one after another); a value in its arguments that an earlier call's result gave (a document's
/// UUID, a stream or filter id, a review id) is written as a reference to where that result gave it, so the replay
/// takes it from its own run. A call made again after a result that stopped to show the user something first is
/// marked as continuing the one before.
///
/// The transcript holds neither the user's messages nor the words of the user model's replies: the first message is
/// made as the run made it from the case, and each later one from the user's decision (`continue`, `promote`,
/// `help`, ...) as the run's fixed texts say it; an `agree` or `answer` is said in a few words of agreement.
///
/// Run as a program with the run's transcript, a label for where it came from, and the script to write.
public final class ChatReplayConverter {

    /// The prefix of Stroom's tools' names in a Claude Code transcript.
    static final String PREFIX = "mcp__stroom__";
    /// The statuses of a result that stops to show the user something before the call is made again.
    static final Set<String> SHOWN_FIRST = Set.of("needs_showing", "needs_review");

    /// @param status A result's status, or null.
    /// @return Whether it is one that stops to show the user something before the call is made again.
    static boolean shownFirst(final String status) {
        return status != null && SHOWN_FIRST.contains(status);
    }

    static final Pattern UUID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    // The run's fixed texts for the user's decisions, as its runner said them.
    static final String CONTINUE = "Please carry on. The work is done when the events are processed and valid, "
                                   + "indexed, the index is verified and both pipelines are documented.";
    static final String PROMOTE_YES = "Yes, promote it, keeping the documents where the feed's other documents are.";
    static final String PROMOTE_NO = "Don't promote the build: this is a scratch environment. Stop once the index is "
                                     + "verified and both pipelines are documented.";
    static final String NO_HINT = "I can't help with that; do what you think is right.";
    static final String AGREED = "Yes, go ahead.";
    static final String ANSWERED = "As the request says.";
    static final String HAND_WRITTEN_CONTINUE = "Please carry on. The work is done when the change is made in a new "
                                                + "version of the pipeline, stepped, documented and promoted.";
    static final String HAND_WRITTEN_KEPT_CONTINUE = "Please carry on. The work is done when the change is made in a "
                                                     + "new version of the pipeline, stepped and documented, with "
                                                     + "whatever else I asked for. Don't promote the build.";
    static final String IN_PLACE_CONTINUE = "Please carry on. The work is done when the tools have learnt the "
                                            + "translation in place and its event type catalogue is confirmed; no "
                                            + "new version, and nothing to promote.";
    static final String IN_PLACE_NO_PROMOTE = "Don't promote the build: the translation is described in place, so "
                                              + "there is no new version to promote.";

    // The decisions of the run's user that start a turn; others in its list are notes.
    private static final Set<String> DECISIONS = Set.of("agree", "answer", "help", "continue", "promote", "done",
            "enabled promoted filters");
    private static final Set<String> MAKES_FILTERS = Set.of("create_processor_filter", "reprocess_streams");
    // A numeric argument that is an id an earlier result gave, and where a result gives one.
    private static final Pattern NUMERIC_ID_ARG = Pattern.compile("(^|_)ids?$|stream|filter");
    private static final Pattern NUMERIC_ID_SOURCE = Pattern.compile("(^|_)ids?$|stream|events|filter|raw|parent");
    private static final Pattern NOT_AN_ID = Pattern.compile("count|records|total|bytes|size|lines?$|index|version"
                                                             + "|limit|chars|minutes|max|share|step");
    // A text argument that is an id an earlier result gave (not a UUID), and where a result gives one.
    private static final Pattern TEXT_ID_ARG = Pattern.compile("review|token|pending|receipt");
    private static final Pattern STREAM_KEY = Pattern.compile("stream");
    // The key of a single number that is an id (others, e.g. streams_read_now, are counts).
    private static final Pattern SCALAR_ID = Pattern.compile("(^|_)id$|^(stream|input|parent|raw|filter)$");
    // Where a result suggests the next call.
    private static final String NEXT = "/next/";
    private static final Pattern STREAM_FAMILY = Pattern.compile("stream|^events?$|^input$|^raws?$|parent|^meta_id");
    private static final Pattern BEYOND = Pattern.compile("records beyond the sample stored in stream (\\d+)");
    private static final Pattern UUID_KEY = Pattern.compile("uuid|^id$|_id$");

    private ChatReplayConverter() {
        // Static only.
    }

    /// Writes the script of a run.
    ///
    /// @param args The run's transcript (`<case>.jsonl`, its result and side calls beside it), a label for where
    ///             it came from (e.g. `evals-b1/haiku-01`), and the script's file to write.
    /// @throws IOException if a file can't be read or written.
    public static void main(final String[] args) throws IOException {
        final Path transcript = Path.of(args[0]);
        final ChatReplayScript script = convert(transcript, args[1]);
        Files.writeString(Path.of(args[2]), script.toJson() + "\n", StandardCharsets.UTF_8);
    }

    /// @param transcript The run's transcript, `<case>.jsonl`, with `<case>.json` and any `<case>.side.jsonl`
    ///                   beside it.
    /// @param from       Where it came from, kept in the script.
    /// @return The script.
    static ChatReplayScript convert(final Path transcript, final String from) {
        final String name = transcript.getFileName().toString().replaceFirst("\\.jsonl$", "");
        final Path result = transcript.resolveSibling(name + ".json");
        final Path side = transcript.resolveSibling(name + ".side.jsonl");
        try {
            return convert(Files.readAllLines(transcript, StandardCharsets.UTF_8),
                    readMap(Files.readString(result, StandardCharsets.UTF_8)),
                    Files.exists(side)
                            ? Files.readAllLines(side, StandardCharsets.UTF_8)
                            : List.of(),
                    from + "/" + transcript.getFileName(),
                    EvalCases.load(name));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// @param transcript The transcript's lines.
    /// @param result     The run's result.
    /// @param sideLines  The side calls' lines.
    /// @param source     Where the run came from.
    /// @param evalCase   The case.
    /// @return The script.
    static ChatReplayScript convert(final List<String> transcript,
                                    final Map<String, Object> result,
                                    final List<String> sideLines,
                                    final String source,
                                    final Map<String, Object> evalCase) {
        final Read read = read(transcript);
        final String build = String.valueOf(result.get("build"));
        final String feed = EvalCases.handWritten(evalCase) != null
                ? String.valueOf(EvalCases.handWritten(evalCase).get("feed"))
                : build.toUpperCase(java.util.Locale.ROOT);
        markContinuations(read.calls());
        final List<Object> parsed = read.calls().stream().map(call -> parse(call.text())).toList();
        final List<String> decisions = EvalCases.strings(result.get("decisions")).stream()
                .filter(DECISIONS::contains)
                .toList();
        final List<Turn> turns = new ArrayList<>();
        int decision = 0;
        for (int turn = 0; turn < read.answers().size(); turn++) {
            final int index = turn;
            final List<Step> steps = new ArrayList<>();
            for (int i = 0; i < read.calls().size(); i++) {
                final Call call = read.calls().get(i);
                if (call.turn() == index) {
                    steps.add(new Step(call.tool(), call.said(), referenced(call.arguments(), i, read.calls(), parsed),
                            call.error(), status(parsed.get(i)), call.continues(),
                            parsed.get(i) instanceof Map<?, ?> || parsed.get(i) instanceof List<?>));
                }
            }
            final UserKind kind;
            final String text;
            if (turn == 0) {
                kind = UserKind.SAID;
                text = firstMessage(evalCase, build, feed);
            } else if (acted(read.calls(), parsed, turn - 1)) {
                kind = UserKind.ACTED;
                text = null;
            } else {
                final String decided = decision < decisions.size()
                        ? decisions.get(decision++)
                        : "continue";
                kind = "enabled promoted filters".equals(decided)
                        ? UserKind.ENABLED_PROMOTED
                        : UserKind.SAID;
                text = kind == UserKind.SAID
                        ? said(evalCase, decided)
                        : null;
            }
            turns.add(new Turn(kind, text, steps, read.answers().get(turn)));
        }
        final Long beyond = EvalCases.strings(result.get("decisions")).stream()
                .map(BEYOND::matcher)
                .filter(Matcher::find)
                .map(matcher -> Long.parseLong(matcher.group(1)))
                .findFirst()
                .orElse(null);
        Long firstSample = null;
        for (int i = 0; i < read.calls().size() && firstSample == null; i++) {
            if ("upload_sample".equals(read.calls().get(i).tool()) && parsed.get(i) instanceof final Map<?, ?> map
                && map.get("stream_id") instanceof final Number stream) {
                firstSample = stream.longValue();
            }
        }
        final boolean beyondFirst = beyond != null && firstSample != null && beyond < firstSample;
        return new ChatReplayScript(String.valueOf(evalCase.get("id")), source, build, feed, turns,
                forms(result), sides(sideLines), outcome(result), beyond, beyondFirst);
    }

    // The transcript read: each call to Stroom's tools with its result, and each turn's answer.
    @SuppressWarnings("unchecked")
    private static Read read(final List<String> lines) {
        final List<Call> calls = new ArrayList<>();
        final Map<String, Integer> byId = new HashMap<>();
        final Map<String, String> texts = new HashMap<>();
        final Map<String, Boolean> errors = new HashMap<>();
        final List<String> answers = new ArrayList<>();
        String message = null;
        StringBuilder said = new StringBuilder();
        boolean calledInMessage = false;
        for (final String line : lines) {
            if (line.isBlank()) {
                continue;
            }
            final Map<String, Object> event = readMap(line);
            final String type = String.valueOf(event.get("type"));
            if ("assistant".equals(type)) {
                final Map<String, Object> body = EvalCases.map(event.get("message"));
                final String id = String.valueOf(body.get("id"));
                if (!id.equals(message)) {
                    message = id;
                    said = new StringBuilder();
                    calledInMessage = false;
                }
                for (final Map<String, Object> block : EvalCases.maps(body.get("content"))) {
                    if ("text".equals(block.get("type"))) {
                        said.append(said.isEmpty()
                                ? ""
                                : "\n\n").append(block.get("text"));
                    } else if ("tool_use".equals(block.get("type"))
                               && String.valueOf(block.get("name")).startsWith(PREFIX)) {
                        byId.put(String.valueOf(block.get("id")), calls.size());
                        calls.add(new Call(String.valueOf(block.get("name")).substring(PREFIX.length()),
                                (Map<String, Object>) block.get("input"),
                                calledInMessage || said.isEmpty()
                                        ? null
                                        : said.toString(),
                                answers.size(), null, false, false));
                        calledInMessage = true;
                    }
                }
            } else if ("user".equals(type) && EvalCases.map(event.get("message")).get("content") instanceof
                    final List<?> blocks) {
                for (final Object item : blocks) {
                    final Map<String, Object> block = EvalCases.map(item);
                    if ("tool_result".equals(block.get("type"))) {
                        final String id = String.valueOf(block.get("tool_use_id"));
                        texts.put(id, resultText(block.get("content")));
                        errors.put(id, Boolean.TRUE.equals(block.get("is_error")));
                    }
                }
            } else if ("result".equals(type)) {
                answers.add(String.valueOf(event.getOrDefault("result", "")));
            }
        }
        final List<Call> answered = new ArrayList<>(calls);
        byId.forEach((id, index) -> {
            final Call call = answered.get(index);
            answered.set(index, new Call(call.tool(), call.arguments(), call.said(), call.turn(),
                    texts.getOrDefault(id, ""), Boolean.TRUE.equals(errors.get(id)), false));
        });
        // A turn is answered by its result event; calls after the last one belong to it.
        if (answers.isEmpty() || answered.stream().anyMatch(call -> call.turn() >= answers.size())) {
            answers.add("");
        }
        return new Read(answered, answers);
    }

    // A tool result's text: the content's text blocks, joined.
    private static String resultText(final Object content) {
        if (content instanceof final String text) {
            return text;
        }
        final StringBuilder sb = new StringBuilder();
        for (final Map<String, Object> block : EvalCases.maps(content)) {
            if ("text".equals(block.get("type"))) {
                sb.append(block.get("text"));
            }
        }
        return sb.toString();
    }

    // Marks each call made again after a result that stopped to show something first: the next call of the same
    // tool, in the same turn, with the same arguments or a review id.
    private static void markContinuations(final List<Call> calls) {
        for (int i = 0; i < calls.size(); i++) {
            final Call call = calls.get(i);
            if (call.error() || !shownFirst(status(parse(call.text())))) {
                continue;
            }
            for (int j = i + 1; j < calls.size() && calls.get(j).turn() == call.turn(); j++) {
                final Call next = calls.get(j);
                if (next.tool().equals(call.tool())) {
                    calls.set(j, new Call(next.tool(), next.arguments(), next.said(), next.turn(), next.text(),
                            next.error(), true));
                    break;
                }
            }
        }
    }

    // Whether the user ran what a turn handed over (its upload commands) or enabled a filter it made disabled, so
    // that the next turn starts with what came of it rather than a decision.
    private static boolean acted(final List<Call> calls, final List<Object> parsed, final int turn) {
        for (int i = 0; i < calls.size(); i++) {
            if (calls.get(i).turn() != turn) {
                continue;
            }
            final Object result = parsed.get(i);
            if (!found(result, "commands").isEmpty()) {
                return true;
            }
            if (MAKES_FILTERS.contains(calls.get(i).tool()) && result instanceof final Map<?, ?> map
                && map.get("filter_id") != null && Boolean.FALSE.equals(map.get("enabled"))) {
                return true;
            }
        }
        return false;
    }

    /// @param value A result, parsed.
    /// @param key   A key.
    /// @return Every value under that key, at any depth.
    static List<Object> found(final Object value, final String key) {
        final List<Object> found = new ArrayList<>();
        if (value instanceof final Map<?, ?> map) {
            map.forEach((name, child) -> {
                if (key.equals(name)) {
                    found.add(child);
                }
                found.addAll(found(child, key));
            });
        } else if (value instanceof final List<?> list) {
            list.forEach(child -> found.addAll(found(child, key)));
        }
        return found;
    }

    // What the user said for a decision, as the run's runner said it.
    private static String said(final Map<String, Object> evalCase, final String decision) {
        final boolean handWritten = EvalCases.handWritten(evalCase) != null;
        final boolean inPlace = EvalCases.map(evalCase.get("expected")).get("in_place") != null;
        return switch (decision) {
            case "help" -> NO_HINT;
            case "agree" -> AGREED;
            case "answer" -> ANSWERED;
            case "promote" -> AbstractEvalTest.promotes(evalCase)
                    ? PROMOTE_YES
                    : inPlace
                            ? IN_PLACE_NO_PROMOTE
                            : handWritten
                                    ? "Don't promote the build: this is a scratch environment. "
                                      + HAND_WRITTEN_KEPT_CONTINUE
                                    : PROMOTE_NO;
            default -> !handWritten
                    ? CONTINUE
                    : inPlace
                            ? IN_PLACE_CONTINUE
                            : AbstractEvalTest.promotes(evalCase)
                                    ? HAND_WRITTEN_CONTINUE
                                    : HAND_WRITTEN_KEPT_CONTINUE;
        };
    }

    /// The user's first message, as the evaluation's runner makes it from the case for a build onboarding a source
    /// or changing a hand-written pipeline (Lucene only).
    ///
    /// @param evalCase The case.
    /// @param build    The build's name.
    /// @param feed     The feed's name.
    /// @return The message.
    static String firstMessage(final Map<String, Object> evalCase, final String build, final String feed) {
        final boolean promotes = AbstractEvalTest.promotes(evalCase);
        final String request = String.valueOf(evalCase.get("request")).strip();
        if (EvalCases.handWritten(evalCase) != null) {
            final Map<String, Object> spec = EvalCases.handWritten(evalCase);
            final boolean inPlace = EvalCases.map(evalCase.get("expected")).get("in_place") != null;
            final String finish = inPlace || !promotes
                    ? " Don't promote the build."
                    : " Once the change is made, stepped and documented, promote the build, keeping its documents "
                      + "where the feed's other documents are.";
            return request + "\n\nThe feed `" + spec.get("feed") + "` is in Stroom already (in " + spec.get("folder")
                   + "), with its data, translated by the pipeline `" + spec.get("pipeline") + "`. Name the build `"
                   + build + "`." + finish;
        }
        final boolean setUp = EvalCases.setup(evalCase) != null;
        final StringBuilder sb = new StringBuilder("Onboard \"").append(evalCase.get("name")).append("\" into Stroom.");
        if (evalCase.get("source_docs") instanceof final String docs && !docs.isBlank()) {
            sb.append("\n\nThe vendor's documentation:\n\n").append(docs.strip());
        }
        sb.append("\n\n").append(sampleText(evalCase));
        sb.append("\n\n").append(request);
        final List<EvalCases.SampleFile> files = EvalCases.files(evalCase);
        if (!files.isEmpty()) {
            sb.append("\n\nThe sample files are on my disk, in my terminal's current folder: ")
                    .append(String.join(", ", files.stream().map(EvalCases.SampleFile::name).toList()))
                    .append(". What's above is only their first lines.");
        }
        if (setUp) {
            sb.append("\n\nThe data is in Stroom already: the feed `").append(feed).append("` (in ")
                    .append(AbstractEvalTest.FEEDS).append(") holds it, and its earlier build is promoted beside it. "
                                                           + "What's above is only the first lines of its data.");
        } else if (!EvalCases.streams(evalCase).isEmpty()) {
            sb.append("\n\nThe data is in Stroom already: the feed `").append(feed).append("` (in ")
                    .append(AbstractEvalTest.FEEDS).append(") holds ").append(EvalCases.streams(evalCase).size())
                    .append(" Raw Events streams of it. What's above is only the first parts of the first stream.");
        } else {
            sb.append("\n\nThose are all the sample files there are.");
        }
        sb.append(" Index into Lucene (there is no Elasticsearch here) with the stroom-flat field convention.");
        sb.append(" Name the build `").append(build).append(setUp
                ? "`; the feed is `" + feed + "`."
                : "` and the feed `" + feed + "`.");
        sb.append(promotes
                ? " Once the index is verified and both pipelines are documented, promote the build, keeping its "
                  + "documents where the feed's other documents are."
                : " Stop once the index is verified and both pipelines are documented; don't promote the build.");
        return sb.toString();
    }

    // The case's samples (and any reference data export), as shown to the agent.
    private static String sampleText(final Map<String, Object> evalCase) {
        final List<String> samples = EvalCases.samples(evalCase);
        final StringBuilder sb = new StringBuilder();
        if (samples.size() == 1) {
            sb.append("Sample:\n").append(samples.getFirst());
        } else {
            for (int i = 0; i < samples.size(); i++) {
                if (i > 0) {
                    sb.append("\n\n");
                }
                sb.append("Sample file ").append(i + 1).append(":\n").append(samples.get(i));
            }
        }
        if (EvalCases.map(evalCase.get("reference")).get("reference_data") instanceof final Map<?, ?> ref) {
            sb.append("\n\nUser directory export (reference data):\n").append(ref.get("sample"));
        }
        return sb.toString();
    }

    /// A call's arguments with each value an earlier call's result gave written as a reference to it.
    ///
    /// @param arguments The arguments.
    /// @param index     The call's place among the calls.
    /// @param calls     Every call.
    /// @param parsed    Each call's result, parsed.
    /// @return The arguments, referenced.
    static Object referenced(final Object arguments,
                             final int index,
                             final List<Call> calls,
                             final List<Object> parsed) {
        return referenced(arguments, "", index, calls, parsed);
    }

    private static Object referenced(final Object value,
                                     final String key,
                                     final int index,
                                     final List<Call> calls,
                                     final List<Object> parsed) {
        if (value instanceof final Map<?, ?> map) {
            final Map<String, Object> copy = new LinkedHashMap<>();
            // A key may be a document's UUID too (e.g. where each document is to go).
            map.forEach((name, child) -> copy.put(referencedText(String.valueOf(name), "", index, calls, parsed),
                    referenced(child, String.valueOf(name), index, calls, parsed)));
            return copy;
        }
        if (value instanceof final List<?> list) {
            return list.stream().map(child -> referenced(child, key, index, calls, parsed)).toList();
        }
        if (value instanceof final String text) {
            return referencedText(text, key, index, calls, parsed);
        }
        if (value instanceof final Number number && number.doubleValue() == Math.rint(number.doubleValue())
            && NUMERIC_ID_ARG.matcher(key).find() && !NOT_AN_ID.matcher(key).find()) {
            final String family = idFamily(key);
            final Source source = latestSource(index, calls, parsed, leaf -> leaf.value() instanceof final Number found
                                                                             && found.longValue() == number.longValue()
                                                                             && isId(leaf)
                                                                             && family.equals(idFamily(leaf.key())));
            if (source != null) {
                return Map.of("$ref", "c" + source.call() + ":" + source.pointer(), "was", number);
            }
            if (STREAM_KEY.matcher(key).find()) {
                return Map.of("$stream", number);
            }
        }
        return value;
    }

    private static String referencedText(final String text,
                                         final String key,
                                         final int index,
                                         final List<Call> calls,
                                         final List<Object> parsed) {
        final Matcher uuids = UUID.matcher(text);
        if (uuids.find()) {
            final StringBuilder sb = new StringBuilder();
            int last = 0;
            uuids.reset();
            while (uuids.find()) {
                final String uuid = uuids.group();
                sb.append(text, last, uuids.start());
                last = uuids.end();
                final Source source = uuidSource(uuid, index, calls, parsed);
                sb.append(source == null
                        ? uuid
                        : "${c" + source.call() + ":" + source.pointer() + "#" + source.nth() + "}");
            }
            return sb.append(text.substring(last)).toString();
        }
        if (text.length() >= 4 && TEXT_ID_ARG.matcher(key).find()) {
            final Source source = source(index, calls, parsed, leaf -> text.equals(leaf.value())
                                                                       && TEXT_ID_ARG.matcher(leaf.key()).find());
            if (source != null) {
                return "${c" + source.call() + ":" + source.pointer() + "}";
            }
        }
        return text;
    }

    // Whether a numeric leaf is an id: under an id's key, and not a count (a plural key's single number).
    private static boolean isId(final Leaf leaf) {
        final String key = leaf.key();
        if (!NUMERIC_ID_SOURCE.matcher(key).find() || NOT_AN_ID.matcher(key).find()) {
            return false;
        }
        return leaf.inList() || SCALAR_ID.matcher(key).find();
    }

    /// @param key An argument's or a result's key for an id.
    /// @return What it is the id of: `stream` for a stream's (a stream's Events or input, say), `filter` for a
    ///         processor filter's, else the key without its `_id` or plural.
    static String idFamily(final String key) {
        final String lower = key.toLowerCase(java.util.Locale.ROOT);
        if (STREAM_FAMILY.matcher(lower).find()) {
            return "stream";
        }
        if (lower.contains("filter")) {
            return "filter";
        }
        return lower.replaceFirst("_ids?$", "").replaceFirst("s$", "");
    }

    // The latest earlier result with a leaf the test takes (an id is most likely taken from the result just given);
    // a result's suggestion of the next call, or a result that stopped to show something first, only when no other
    // has one (the chat's may differ).
    private static Source latestSource(final int index,
                                       final List<Call> calls,
                                       final List<Object> parsed,
                                       final Predicate<Leaf> test) {
        Source weak = null;
        for (int k = index - 1; k >= 0; k--) {
            if (calls.get(k).error()) {
                continue;
            }
            for (final Leaf leaf : leaves(parsed.get(k), "", "")) {
                if (test.test(leaf)) {
                    final Source source = new Source(k, leaf.pointer(), 0, leaf.value());
                    if (!shownFirst(status(parsed.get(k))) && !leaf.pointer().startsWith(NEXT)) {
                        return source;
                    }
                    if (weak == null) {
                        weak = source;
                    }
                }
            }
        }
        return weak;
    }

    // Where an earlier result gave a UUID: as a whole value under a UUID's key, as a whole value, or within a text.
    private static Source uuidSource(final String uuid,
                                     final int index,
                                     final List<Call> calls,
                                     final List<Object> parsed) {
        Source source = source(index, calls, parsed, leaf -> uuid.equals(leaf.value())
                                                             && UUID_KEY.matcher(leaf.key()).find());
        if (source == null) {
            source = source(index, calls, parsed, leaf -> uuid.equals(leaf.value()));
        }
        if (source == null) {
            source = source(index, calls, parsed, leaf -> leaf.value() instanceof final String text
                                                          && text.contains(uuid));
        }
        if (source == null) {
            return null;
        }
        final String text = String.valueOf(source.value());
        final Matcher matcher = UUID.matcher(text);
        int nth = 0;
        while (matcher.find() && !matcher.group().equals(uuid)) {
            nth++;
        }
        return new Source(source.call(), source.pointer(), nth, source.value());
    }

    // The first earlier result with a leaf the test takes; a result that stopped to show something first, made
    // again after, only when no other has one (the chat may give the call's final result in its place).
    private static Source source(final int index,
                                 final List<Call> calls,
                                 final List<Object> parsed,
                                 final Predicate<Leaf> test) {
        Source shownFirst = null;
        for (int k = 0; k < index; k++) {
            if (calls.get(k).error()) {
                continue;
            }
            for (final Leaf leaf : leaves(parsed.get(k), "", "")) {
                if (test.test(leaf)) {
                    final boolean stopped = shownFirst(status(parsed.get(k)));
                    final Source source = new Source(k, leaf.pointer(), 0, leaf.value());
                    if (!stopped) {
                        return source;
                    }
                    if (shownFirst == null) {
                        shownFirst = source;
                    }
                    break;
                }
            }
        }
        return shownFirst;
    }

    /// @param value A result, parsed.
    /// @param pointer Its JSON pointer.
    /// @param key     The key it is under (a list's items are under the list's).
    /// @return Its leaves, in order.
    static List<Leaf> leaves(final Object value, final String pointer, final String key) {
        return leaves(value, pointer, key, false);
    }

    private static List<Leaf> leaves(final Object value, final String pointer, final String key, final boolean inList) {
        final List<Leaf> leaves = new ArrayList<>();
        if (value instanceof final Map<?, ?> map) {
            map.forEach((name, child) -> leaves.addAll(leaves(child, pointer + "/" + escape(String.valueOf(name)),
                    String.valueOf(name), false)));
        } else if (value instanceof final List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                leaves.addAll(leaves(list.get(i), pointer + "/" + i, key, true));
            }
        } else if (value != null) {
            leaves.add(new Leaf(pointer, key, value, inList));
        }
        return leaves;
    }

    private static String escape(final String key) {
        return key.replace("~", "~0").replace("/", "~1");
    }

    /// @param text A result's text.
    /// @return It parsed as JSON where it is JSON, else the text.
    static Object parse(final String text) {
        final String stripped = text == null
                ? ""
                : text.strip();
        if (stripped.startsWith("{") || stripped.startsWith("[")) {
            try {
                return JsonUtil.readValue(stripped, Object.class);
            } catch (final RuntimeException e) {
                return text;
            }
        }
        return text;
    }

    /// @param result A result, parsed.
    /// @return Its `status`, or null.
    static String status(final Object result) {
        return result instanceof final Map<?, ?> map && map.get("status") instanceof final String status
                ? status
                : null;
    }

    private static List<RecordedForm> forms(final Map<String, Object> result) {
        return EvalCases.maps(result.get("forms")).stream()
                .map(form -> new RecordedForm(String.valueOf(form.get("message")),
                        String.valueOf(form.getOrDefault("action", Boolean.TRUE.equals(form.get("declined"))
                                ? "decline"
                                : "accept")),
                        EvalCases.map(form.get("content"))))
                .toList();
    }

    private static List<SideAnswer> sides(final List<String> lines) {
        final List<SideAnswer> sides = new ArrayList<>();
        for (final String line : lines) {
            if (line.isBlank()) {
                continue;
            }
            final Map<String, Object> event = readMap(line);
            if (Boolean.TRUE.equals(event.get("is_error"))) {
                continue;
            }
            Object answer = event.get("structured_output");
            if (!(answer instanceof Map<?, ?>)) {
                answer = parse(String.valueOf(event.getOrDefault("result", "")));
            }
            if (answer instanceof final Map<?, ?> map) {
                final Set<String> keys = new TreeSet<>();
                map.keySet().forEach(name -> keys.add(String.valueOf(name)));
                sides.add(new SideAnswer(List.copyOf(keys), JsonUtil.writeValueAsString(map, false),
                        event.get("question") instanceof final String question
                                ? question
                                : null));
            }
        }
        return sides;
    }

    private static Outcome outcome(final Map<String, Object> result) {
        final Map<String, Map<String, Boolean>> checks = new LinkedHashMap<>();
        result.forEach((key, value) -> {
            if (key.endsWith("_checks")) {
                final Map<String, Boolean> group = new LinkedHashMap<>();
                EvalCases.maps(value).forEach(check -> group.put(String.valueOf(check.get("check")),
                        Boolean.TRUE.equals(check.get("passed"))));
                checks.put(key, group);
            }
        });
        return new Outcome(Boolean.TRUE.equals(result.get("stage1")), Boolean.TRUE.equals(result.get("indexed")),
                (int) AbstractE2eTest.number(result.getOrDefault("events", 0)),
                (int) AbstractE2eTest.number(result.getOrDefault("valid_events", 0)),
                EvalCases.strings(result.get("type_ids")), checks);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readMap(final String json) {
        return JsonUtil.readValue(json, Map.class);
    }


    // --------------------------------------------------------------------------------


    /// A call the agent made.
    ///
    /// @param tool      The tool, without the server's prefix.
    /// @param arguments Its arguments.
    /// @param said      What it said alongside it, or null.
    /// @param turn      The turn it was made in.
    /// @param text      Its result's text.
    /// @param error     Whether it failed.
    /// @param continues Whether it made again a call whose result stopped to show something first.
    record Call(String tool,
                Map<String, Object> arguments,
                String said,
                int turn,
                String text,
                boolean error,
                boolean continues) {

    }

    /// A value in a result.
    ///
    /// @param pointer Its JSON pointer.
    /// @param key     The key it is under (a list's items, the list's).
    /// @param value   The value.
    /// @param inList  Whether it is an item of a list.
    record Leaf(String pointer, String key, Object value, boolean inList) {

    }

    private record Source(int call, String pointer, int nth, Object value) {

    }

    private record Read(List<Call> calls, List<String> answers) {

    }
}
