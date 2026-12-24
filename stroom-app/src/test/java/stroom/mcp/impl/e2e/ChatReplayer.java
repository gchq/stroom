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
import stroom.ai.impl.FakeModelServer.Reply;
import stroom.mcp.impl.e2e.ChatReplayScript.Step;
import stroom.mcp.impl.e2e.ChatReplayScript.Turn;
import stroom.util.json.JsonUtil;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Plays the agent of a [ChatReplayScript] as the chat's model: each agent turn of the chat answered with the
/// script's next call (its references to earlier results taken from the replay's own results), or the turn's
/// answer once its calls are made. Each call's result is checked against the run's: a call that failed where the
/// run's didn't (or the other way round), or that stopped for something else, is a divergence, and the replay
/// stops there.
///
/// Where the chat works differently from `/mcp` by design, the replay follows the chat:
///
/// - A result that stopped to show the user something first (`needs_showing`, `needs_review`): the chat shows it
///   and asks its form in the same call, so the run's next call of that tool, made again, is left out when the
///   chat's result didn't stop (made again with the same arguments, the user's answer or confirm aside); references
///   to it take the chat's result.
/// - Tool groups: a tool the chat doesn't offer yet is turned on first, by its group's `activate_` tool, as a model
///   reading the offered tools would; a call the chat didn't run because its group was off is made again.
/// - Calls the run's agent made together are made one after another.
/// - The chat may ask the model again once a turn has answered (an answer that only said what it would do next): it
///   is given the turn's answer again.
final class ChatReplayer implements Function<Map<String, Object>, Reply> {

    // A reference to an earlier result inside a text.
    private static final Pattern TEXT_REF = Pattern.compile("\\$\\{c(\\d+):([^#}]*)(?:#(\\d+))?}");
    private static final Pattern REF = Pattern.compile("c(\\d+):(.*)");
    private static final String ACTIVATE = "activate_";
    // How the chat says a result too large to give the model whole was saved to its workspace.
    private static final String SAVED = "The result was too large to show in full (";
    private static final Pattern SAVED_PATH = Pattern.compile("so it has been saved to the workspace file (\\S+)\\. ");
    // Arguments carrying the user's answer to a call made again (or the agent's go-ahead), not a change to what was
    // shown.
    private static final Set<String> ANSWER_ARGUMENTS = Set.of("user_answer", "answered", "confirm");

    private final ChatReplayScript script;
    private final List<Step> steps;
    private final Supplier<List<EvalChat.Call>> chatCalls;
    private final Consumer<Played> onResult;
    private final Function<String, String> saved;
    private final Function<Long, Long> nthStream;
    private final Consumer<String> beforeCall;
    // The replay's stream ids by the run's, as learnt.
    private final Map<Long, Long> streams = new HashMap<>();
    private final Played[] played;
    private final List<String> differences = new ArrayList<>();
    // The tools whose call the chat showed and asked in one, where the run's stopped first: the run's later calls of
    // the tool in the turn may find what they ask for done already.
    private final Set<String> askedInOne = new HashSet<>();
    private Set<Integer> inWords = Set.of();
    private int turn = -1;
    private int next;
    private int turnEnd;
    private int seenCalls;
    // The step sent, waiting for its result; and whether what was sent was its group's activation.
    private Step sent;
    private int sentIndex = -1;
    private boolean activating;
    private String where = "the chat";
    private Divergence divergence;

    /// @param script    The script.
    /// @param chatCalls The chat's calls so far, with their results.
    /// @param onResult  Told of each call's result as it is played: what the run's user did on seeing it (ran the
    ///                  commands it handed over, say).
    /// @param saved      A file in the chat's workspace, by its path: where the chat saved a result too large to give
    ///                   its model whole.
    /// @param nthStream  The replay's n-th stream made since the case began, for a run's stream no reference gives.
    /// @param beforeCall Given each call's tool before it is made: what happens in the time a model takes to make it
    ///                   (Stroom's jobs run, say).
    ChatReplayer(final ChatReplayScript script,
                 final Supplier<List<EvalChat.Call>> chatCalls,
                 final Consumer<Played> onResult,
                 final Function<String, String> saved,
                 final Function<Long, Long> nthStream,
                 final Consumer<String> beforeCall) {
        this.script = script;
        this.steps = script.steps();
        this.chatCalls = chatCalls;
        this.onResult = onResult;
        this.saved = saved;
        this.nthStream = nthStream;
        this.beforeCall = beforeCall;
        this.played = new Played[steps.size()];
    }

    /// Starts a turn: the agent turns after this play its calls.
    ///
    /// @param index The turn.
    synchronized void startTurn(final int index) {
        int first = 0;
        for (int i = 0; i < index; i++) {
            first += script.turns().get(i).steps().size();
        }
        turn = index;
        next = first;
        turnEnd = first + script.turns().get(index).steps().size();
        seenCalls = chatCalls.get().size();
        sent = null;
        sentIndex = -1;
        activating = false;
        askedInOne.clear();
    }

    /// Notes which of the replay's streams stands for one of the run's.
    ///
    /// @param run    The stream's id in the run.
    /// @param replay Its id in the replay.
    synchronized void sameStream(final long run, final long replay) {
        streams.put(run, replay);
    }

    // A status by which a result waits for something more (descriptions, the user) before it is done.
    private static boolean waits(final String status) {
        return status != null && status.startsWith("needs_");
    }

    /// @return The first divergence, or null if there has been none.
    synchronized Divergence divergence() {
        return divergence;
    }

    /// Names where the calls are made, for the divergences: `the chat` unless said otherwise.
    ///
    /// @param where Where, e.g. `/mcp on this code`.
    /// @return This replayer.
    ChatReplayer over(final String where) {
        this.where = where;
        return this;
    }

    /// @return What the chat did differently from `/mcp` by design, as the replay met it.
    synchronized List<String> differences() {
        return List.copyOf(differences);
    }

    /// @return Each call's result as played (a call left out has the result of the call it continued), or null
    ///         where it wasn't reached.
    synchronized List<Played> played() {
        return Arrays.asList(played.clone());
    }

    @Override
    public synchronized Reply apply(final Map<String, Object> request) {
        if (divergence != null) {
            return Reply.answered("The replay stopped at call " + divergence.call() + ".");
        }
        if (sent != null) {
            final Reply again = takeResult();
            if (again != null || divergence != null) {
                return again != null
                        ? again
                        : Reply.answered("The replay stopped at call " + divergence.call() + ".");
            }
        } else if (next >= turnEnd && turn >= 0) {
            differences.add("turn " + turn + ": the chat asked the model again after its answer");
            return answer();
        }
        return nextCall(request);
    }

    // Takes the result of the call sent; a reply to make now where the call is to be made again, else null.
    private Reply takeResult() {
        final List<EvalChat.Call> calls = chatCalls.get();
        if (calls.size() <= seenCalls) {
            diverge(sentIndex, sent, where + " ran no call for it");
            return null;
        }
        seenCalls = calls.size();
        final EvalChat.Call call = calls.getLast();
        if (activating) {
            activating = false;
            differences.add("call " + sentIndex + ": " + sent.tool() + "'s tool group turned on first");
            return send(sentIndex, sent);
        }
        final String text = Objects.requireNonNullElse(call.text(), "");
        if (text.startsWith("Not run: '" + sent.tool() + "' is one of the")) {
            differences.add("call " + sentIndex + ": " + sent.tool() + " not run until its tool group was on");
            return send(sentIndex, sent);
        }
        final Object parsed = ChatReplayConverter.parse(firstJson(whole(text)));
        final Played result = new Played(sentIndex, sent.tool(), call.argumentsJson(), text, call.error(), parsed);
        played[sentIndex] = result;
        final String status = ChatReplayConverter.status(parsed);
        final boolean stoppedInRun = ChatReplayConverter.shownFirst(sent.status());
        final boolean json = parsed instanceof Map<?, ?> || parsed instanceof List<?>;
        if (!sent.error() && sent.json() && !call.error() && !json) {
            if (!inWords.contains(sentIndex)) {
                diverge(sentIndex, sent, where + " answered in words where the run's call gave a result");
                return null;
            }
            differences.add("call " + sentIndex + ": " + sent.tool() + " answered in words, its tool's text beside "
                            + "the structured content the run's client was given");
        }
        if (sent.error() != call.error() || (!sent.error() && !stoppedInRun
                                                       && !Objects.equals(sent.status(), status)
                                                       && (sent.status() != null || waits(status)))) {
            if (!call.error() && askedInOne.contains(sent.tool())) {
                differences.add("call " + sentIndex + ": " + sent.tool() + " " + (sent.error()
                        ? "refused"
                        : "with status " + sent.status()) + " over /mcp, status " + status + " in the chat, which "
                                + "had shown and asked it in one call before");
            } else {
                diverge(sentIndex, sent, call.error()
                        ? where + " refused it"
                        : sent.error()
                                ? where + " ran it, where the run's was refused"
                                : where + "'s result has status " + status);
                return null;
            }
        }
        if (stoppedInRun && !ChatReplayConverter.shownFirst(status) && !call.error()) {
            askedInOne.add(sent.tool());
        }
        if (!sent.error() && !stoppedInRun && Objects.equals(sent.status(), status)) {
            askedInOne.remove(sent.tool());
        }
        onResult.accept(result);
        sent = null;
        next = sentIndex + 1;
        return null;
    }

    // The next call of the turn, or its answer once they are all made.
    private Reply nextCall(final Map<String, Object> request) {
        while (next < turnEnd) {
            final Step step = steps.get(next);
            final Played before = next > 0
                    ? played[next - 1]
                    : null;
            if (step.continues() && before != null
                && !Objects.equals(steps.get(next - 1).status(), ChatReplayConverter.status(before.parsed()))
                && repeats(steps.get(next - 1).arguments(), step.arguments())) {
                // Shown and asked in the call before, in the chat, and this call repeats it.
                differences.add("call " + next + ": " + step.tool() + " not made again: the chat's call before "
                                + "showed and asked in one call");
                played[next] = before;
                next++;
                continue;
            }
            break;
        }
        if (next >= turnEnd) {
            return answer();
        }
        final Step step = steps.get(next);
        final List<String> offered = offered(request);
        if (!offered.isEmpty() && !offered.contains(step.tool())) {
            final String activation = activation(request, step.tool());
            if (activation != null) {
                sent = step;
                sentIndex = next;
                activating = true;
                return Reply.called(activation, "{}");
            }
        }
        return send(next, step);
    }

    /// @param before The arguments of the run's call before, as recorded.
    /// @param again  The arguments of the run's call that made it again, as recorded.
    /// @return Whether the call made again repeats the call before: the same arguments, a reference to a result
    ///         taken as the value it stood for and the user's answer either carries set aside. A call made again with
    ///         other arguments (changes the agent made to what it showed) is the agent's own call, not a repeat.
    static boolean repeats(final Object before, final Object again) {
        return Objects.equals(asCompared(before), asCompared(again));
    }

    // Arguments as compared for a repeat: each reference its recorded value, without the user's answer.
    private static Object asCompared(final Object value) {
        if (value instanceof final Map<?, ?> map) {
            if (map.containsKey("$ref") && map.containsKey("was")) {
                return asCompared(map.get("was"));
            }
            final Map<Object, Object> copy = new LinkedHashMap<>();
            map.forEach((key, child) -> {
                if (!ANSWER_ARGUMENTS.contains(String.valueOf(key))) {
                    copy.put(key, asCompared(child));
                }
            });
            return copy;
        }
        if (value instanceof final List<?> list) {
            return list.stream().map(ChatReplayer::asCompared).toList();
        }
        return value;
    }

    /// @param calls The script's calls whose tool, on this code, gives words as its text beside the structured
    ///              content the run's client was given (as /mcp found them).
    /// @return This replayer, taking words from those calls as their result, not as a divergence.
    ChatReplayer inWordsAt(final Set<Integer> calls) {
        this.inWords = Set.copyOf(calls);
        return this;
    }

    /// @return The script's call being made, or the last one made.
    int sending() {
        return sentIndex;
    }

    // A result as the tool gave it: one the chat saved to its workspace, being too large for its model, read back.
    private String whole(final String text) {
        final String path = savedPath(text);
        if (path == null) {
            return text;
        }
        differences.add("call " + sentIndex + ": its result, too large for the chat's model, was saved to " + path);
        return Objects.requireNonNullElse(saved.apply(path), text);
    }

    /// @param text A tool's result as the chat's model was given it.
    /// @return Where in the chat's workspace the result was saved, being too large to give the model whole; null if
    ///         it was given whole.
    static String savedPath(final String text) {
        if (text == null || !text.startsWith(SAVED)) {
            return null;
        }
        final Matcher matcher = SAVED_PATH.matcher(text);
        return matcher.find()
                ? matcher.group(1)
                : null;
    }

    private Reply send(final int index, final Step step) {
        final Object arguments;
        try {
            arguments = resolved(step.arguments());
        } catch (final Unresolved e) {
            diverge(index, step, e.getMessage());
            return Reply.answered("The replay stopped at call " + index + ".");
        }
        sent = step;
        sentIndex = index;
        beforeCall.accept(step.tool());
        final String json = JsonUtil.writeValueAsString(arguments, false);
        return step.said() == null
                ? Reply.called(step.tool(), json)
                : Reply.calledSaying(step.said(), step.tool(), json);
    }

    private Reply answer() {
        final String answer = script.turns().get(turn).answer();
        return Reply.answered(answer == null || answer.isBlank()
                ? "Done."
                : answer);
    }

    private void diverge(final int index, final Step step, final String what) {
        final Played got = played[index];
        final List<EvalChat.Call> calls = chatCalls.get();
        final EvalChat.Call last = calls.isEmpty()
                ? null
                : calls.getLast();
        divergence = new Divergence(index, turn, step.tool(), JsonUtil.writeValueAsString(step.arguments(), false),
                (step.error()
                        ? "refused"
                        : "ran") + (step.status() == null
                        ? ""
                        : ", status " + step.status()),
                what, got != null
                        ? got.text()
                        : last == null
                                ? null
                                : last.text());
    }

    /// Resolves the references to earlier results in a script's arguments.
    ///
    /// @param value The arguments, or a part of them.
    /// @return It with each reference resolved.
    Object resolved(final Object value) {
        if (value instanceof final Map<?, ?> map) {
            if (map.get("$ref") instanceof final String ref) {
                final Matcher matcher = REF.matcher(ref);
                if (!matcher.matches()) {
                    throw new Unresolved("not a reference: " + ref);
                }
                final Object found;
                try {
                    found = at(Integer.parseInt(matcher.group(1)), matcher.group(2));
                } catch (final Unresolved e) {
                    // A stream's id the chat's result gives elsewhere, or not yet: the replay's stream for the run's.
                    if (map.get("was") instanceof final Number was && streams.containsKey(was.longValue())) {
                        differences.add("the run's stream " + was + " taken as the replay's " + streams.get(
                                was.longValue()) + " (" + e.getMessage() + ")");
                        return streams.get(was.longValue());
                    }
                    throw e;
                }
                if (map.get("was") instanceof final Number was && found instanceof final Number now) {
                    streams.putIfAbsent(was.longValue(), now.longValue());
                }
                return found;
            }
            if (map.size() == 1 && map.get("$stream") instanceof final Number run) {
                final Long known = streams.get(run.longValue());
                if (known != null) {
                    return known;
                }
                final Long nth = nthStream.apply(run.longValue());
                if (nth == null) {
                    throw new Unresolved("it names the run's stream " + run + ", which the replay has no stream for");
                }
                differences.add("the run's stream " + run + " taken as the replay's " + nth + ", the same in order");
                streams.put(run.longValue(), nth);
                return nth;
            }
            final Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, child) -> copy.put(String.valueOf(resolved(String.valueOf(key))), resolved(child)));
            return copy;
        }
        if (value instanceof final List<?> list) {
            return list.stream().map(this::resolved).toList();
        }
        if (value instanceof final String text && text.contains("${c")) {
            final Matcher matcher = TEXT_REF.matcher(text);
            final StringBuilder sb = new StringBuilder();
            while (matcher.find()) {
                final Object found = at(Integer.parseInt(matcher.group(1)), matcher.group(2));
                final String replacement;
                if (matcher.group(3) == null) {
                    replacement = found instanceof final Number number
                                  && number.doubleValue() == Math.rint(number.doubleValue())
                            ? String.valueOf(number.longValue())
                            : String.valueOf(found);
                } else {
                    replacement = nthUuid(String.valueOf(found), Integer.parseInt(matcher.group(3)), matcher.group());
                }
                matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            }
            matcher.appendTail(sb);
            return sb.toString();
        }
        return value;
    }

    // The value at a pointer in a call's result, as the replay played it.
    private Object at(final int call, final String pointer) {
        final Played result = call < played.length
                ? played[call]
                : null;
        if (result == null) {
            throw new Unresolved("it refers to call " + call + "'s result, which the replay has none of");
        }
        Object value = result.parsed();
        if (!pointer.isEmpty()) {
            for (final String part : pointer.substring(1).split("/", -1)) {
                final String key = part.replace("~1", "/").replace("~0", "~");
                if (value instanceof final Map<?, ?> map && map.containsKey(key)) {
                    value = map.get(key);
                } else if (value instanceof final List<?> list && key.matches("\\d+")
                           && Integer.parseInt(key) < list.size()) {
                    value = list.get(Integer.parseInt(key));
                } else {
                    throw new Unresolved("it refers to " + pointer + " in call " + call + " (" + result.tool()
                                         + ")'s result, which the chat's result hasn't got");
                }
            }
        }
        if (value == null) {
            throw new Unresolved("it refers to " + pointer + " in call " + call + "'s result, which is null");
        }
        return value;
    }

    private static String nthUuid(final String text, final int nth, final String ref) {
        final Matcher matcher = ChatReplayConverter.UUID.matcher(text);
        int seen = 0;
        while (matcher.find()) {
            if (seen++ == nth) {
                return matcher.group();
            }
        }
        throw new Unresolved("it refers to UUID " + nth + " of " + ref + ", and the chat's result has " + seen
                             + ": " + text.substring(0, Math.min(300, text.length())));
    }

    // The names of the tools a request offers.
    private static List<String> offered(final Map<String, Object> request) {
        final List<String> names = new ArrayList<>();
        for (final Map<String, Object> tool : EvalCases.maps(request.get("tools"))) {
            final Object name = EvalCases.map(tool.get("function")).get("name");
            if (name != null) {
                names.add(String.valueOf(name));
            }
        }
        return names;
    }

    // The activation tool offered whose group holds a tool, or null.
    private static String activation(final Map<String, Object> request, final String tool) {
        final Pattern named = Pattern.compile("(?<![\\w])" + Pattern.quote(tool) + "(?![\\w])");
        for (final Map<String, Object> offered : EvalCases.maps(request.get("tools"))) {
            final Map<String, Object> function = EvalCases.map(offered.get("function"));
            final String name = String.valueOf(function.get("name"));
            if (name.startsWith(ACTIVATE) && named.matcher(String.valueOf(function.get("description"))).find()) {
                return name;
            }
        }
        return null;
    }

    /// @param text A tool's result as the model was given it.
    /// @return Its first JSON object or array where it starts with one (anything the chat added after it, e.g. a
    ///         reminder, left out), else the text.
    static String firstJson(final String text) {
        final String stripped = text.strip();
        if (!stripped.startsWith("{") && !stripped.startsWith("[")) {
            return text;
        }
        int depth = 0;
        boolean quoted = false;
        for (int i = 0; i < stripped.length(); i++) {
            final char c = stripped.charAt(i);
            if (quoted) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    quoted = false;
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
                if (depth == 0) {
                    return stripped.substring(0, i + 1);
                }
            }
        }
        return text;
    }


    // --------------------------------------------------------------------------------


    /// A call as the replay played it.
    ///
    /// @param step          Its place in the script.
    /// @param tool          The tool.
    /// @param argumentsJson Its arguments, as the chat made it.
    /// @param text          Its result, as the model was given it.
    /// @param error         Whether it failed.
    /// @param parsed        Its result, parsed as JSON where it is JSON.
    record Played(int step, String tool, String argumentsJson, String text, boolean error, Object parsed) {

    }

    /// Where the replay left the run: a call whose result in the chat isn't the run's.
    ///
    /// @param call      The call's number in the script (from 0, over every turn).
    /// @param turn      Its turn.
    /// @param tool      The tool.
    /// @param arguments Its arguments, as the script has them.
    /// @param run       What the run's call did.
    /// @param chat      What the chat's did differently.
    /// @param result    The chat's result, if it gave one.
    record Divergence(int call, int turn, String tool, String arguments, String run, String chat, String result) {

        /// @return The divergence, to read.
        String describe() {
            return "call " + call + " (turn " + turn + ", " + tool + "): the /mcp run's call " + run + "; " + chat
                   + "\n  arguments: " + arguments.substring(0, Math.min(1_500, arguments.length()))
                   + "\n  the replay's result: " + (result == null
                    ? "none"
                    : result.substring(0, Math.min(4_000, result.length())));
        }
    }

    // A reference the replay's results can't resolve.
    private static final class Unresolved extends RuntimeException {

        private Unresolved(final String message) {
            super(message, null, false, false);
        }
    }
}
