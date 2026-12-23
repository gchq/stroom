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

import stroom.util.json.JsonUtil;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// A passing `/mcp` evaluation run, kept small enough to replay through Stroom's own chat ([TestE2eChatReplay]):
/// what the user said each turn, each call the agent made (its tool, what it said alongside it, its arguments with
/// the ids an earlier call's result gave written as references to that result, and whether it failed or stopped
/// for something), the agent's answer ending each turn, the forms the user answered, the answers the run's side
/// calls were given, and how the run was scored. No tool result is kept: the replay takes ids from its own run's
/// results. Made from a run's transcript by [ChatReplayConverter].
///
/// An argument's reference to an earlier call's result is written in place of the value:
///
/// - `${c<k>:<pointer>#<n>}` inside a string: the n-th UUID (from 0) in the text at the JSON pointer of the
///   result of call k (the script's calls numbered from 0 over every turn); an empty pointer is the whole result.
/// - `${c<k>:<pointer>}` inside a string: the whole value at the pointer, as text.
/// - `{"$ref": "c<k>:<pointer>", "was": <n>}` in place of a value: the value at the pointer, as it is (a number);
///   `was` is the run's value, so the replay learns which of its ids stands for the run's.
/// - `{"$stream": <n>}` in place of a stream's id no earlier result gave (one the user's upload made, say): the
///   replay's stream that stands for the run's stream n (learnt from the references, or the n-th stream made since
///   the case began, as the run's ids count from an empty Stroom).
///
/// @param evalCase The evaluation case's id, e.g. `01_csv_vpn`.
/// @param source   Which run it was made from: its transcript's file name and the batch it was in.
/// @param build    The build's name, as the run's user gave it.
/// @param feed     The feed's name, as the run's user gave it.
/// @param turns    The conversation, a turn per message of the user's.
/// @param forms    The forms the run's user answered, in order.
/// @param sides    The answers the run's side calls were given (a stand-in model's), in order.
/// @param outcome  How the run was scored.
/// @param beyondStream The stream the run stored the case's records beyond the sample in, by its id in the run; null
///                     if it stored none.
/// @param beyondFirst  Whether the run stored them before its first sample (an earlier run's way), not after.
public record ChatReplayScript(String evalCase,
                               String source,
                               String build,
                               String feed,
                               List<Turn> turns,
                               List<RecordedForm> forms,
                               List<SideAnswer> sides,
                               Outcome outcome,
                               Long beyondStream,
                               boolean beyondFirst) {

    /// The folder of the scripts, beside this class's test resources.
    static final String FOLDER = "chat-replay/";

    /// Copies the lists; null is none.
    public ChatReplayScript {
        turns = turns == null
                ? List.of()
                : List.copyOf(turns);
        forms = forms == null
                ? List.of()
                : List.copyOf(forms);
        sides = sides == null
                ? List.of()
                : List.copyOf(sides);
    }

    /// Reads a script kept as a test resource.
    ///
    /// @param name The script's file name, e.g. `01_csv_vpn.json`.
    /// @return The script.
    static ChatReplayScript load(final String name) {
        try (final InputStream in = ChatReplayScript.class.getResourceAsStream(FOLDER + name)) {
            Objects.requireNonNull(in, () -> "No chat replay script " + name);
            return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// @param json A script as JSON.
    /// @return The script.
    static ChatReplayScript parse(final String json) {
        return JsonUtil.readValue(json, ChatReplayScript.class);
    }

    /// @return The script as JSON, laid out to read.
    String toJson() {
        return JsonUtil.writeValueAsString(this, true);
    }

    /// @return Every call of the script, in order, over every turn.
    List<Step> steps() {
        return turns.stream().flatMap(turn -> turn.steps().stream()).toList();
    }


    // --------------------------------------------------------------------------------


    /// A turn: the user's message, the agent's calls, then its answer.
    ///
    /// @param user   What the user did to start the turn.
    /// @param text   What the user said, for [UserKind#SAID]; null otherwise.
    /// @param steps  The agent's calls, in order.
    /// @param answer The agent's answer ending the turn.
    public record Turn(UserKind user, String text, List<Step> steps, String answer) {

        /// Copies the list; null is none.
        public Turn {
            steps = steps == null
                    ? List.of()
                    : List.copyOf(steps);
        }
    }

    /// What the user did to start a turn.
    public enum UserKind {
        /// Said the text given.
        SAID,
        /// Ran what the agent's last turn handed over (its upload commands) and enabled the filters it made
        /// disabled, and said what came of it: worked out from the replay's own results.
        ACTED,
        /// Enabled, in Stroom, the filters a promotion handed over, and said so: worked out from the replay's own
        /// results.
        ENABLED_PROMOTED
    }

    /// A call the agent made.
    ///
    /// @param tool      The tool, without the MCP server's prefix.
    /// @param said      What the agent said alongside it, or null.
    /// @param arguments Its arguments, with references to earlier results ([ChatReplayScript]).
    /// @param error     Whether the call failed (a refusal) in the run.
    /// @param status    Its result's `status`, if it gave one.
    /// @param continues True if it made again the call before it, whose result stopped to show the user something
    ///                  first (`needs_showing`, `needs_review`): the chat shows it and asks in the same call, so
    ///                  this call is made only where the chat's result stopped as the run's did.
    /// @param json      Whether its result in the run was JSON (a tool's result), not words (a refusal, say).
    public record Step(String tool,
                       String said,
                       Object arguments,
                       boolean error,
                       String status,
                       boolean continues,
                       boolean json) {

    }

    /// A form the run's user answered.
    ///
    /// @param message What it said.
    /// @param action  `accept` or `decline`.
    /// @param content The answer's fields, for an accepted form.
    public record RecordedForm(String message, String action, Map<String, Object> content) {

    }

    /// A side call's answer in the run.
    ///
    /// @param keys     The answer's top-level keys, sorted: what tells which side call it answered.
    /// @param answer   The answer, as JSON.
    /// @param question The question it answered (the side call's message, not its instructions), or null where the
    ///                 run didn't keep it.
    public record SideAnswer(List<String> keys, String answer, String question) {

    }

    /// How the run was scored.
    ///
    /// @param stage1     Its Events as the case expects.
    /// @param indexed    Its index found them.
    /// @param events     How many events.
    /// @param validEvents How many of them were valid.
    /// @param typeIds    The event types written.
    /// @param checks     Each check scored, by its group (e.g. `generic_checks`), and whether it passed.
    public record Outcome(boolean stage1,
                          boolean indexed,
                          int events,
                          int validEvents,
                          List<String> typeIds,
                          Map<String, Map<String, Boolean>> checks) {

    }
}
