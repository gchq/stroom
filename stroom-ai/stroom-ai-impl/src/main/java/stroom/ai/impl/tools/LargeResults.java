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

package stroom.ai.impl.tools;

import stroom.ai.impl.ToolOutputs;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// A tool's result too large for a client outside Stroom to take whole: saved whole to the session's workspace, the
/// result giving its large parts as outlines, and saying where the whole is and how to read a part of it.
///
/// A client such as Claude Code takes about 25,000 tokens of a tool's result and saves a result past some 40,000
/// characters to a file of its own, which the agent can't read through Stroom's tools: it then works blind (seen in
/// the Haiku evals of 2026-11-20: survey_feed results of 52,000 to 109,000 characters, write_documentation's of
/// 73,000 to 88,000, catalogue_event_types's of 61,000 to 93,000). Stroom AI's own chat keeps a large result in its
/// workspace itself, so gets every result whole; so does a session without a workspace, or one the file can't be
/// written to. For the chat, the same outline is made on a copy of a result too large for the chat's model
/// ([#chatOutline]), against the chat's smaller budget ([#CHAT_OUTLINE_CHARS]): the chat gives it to the model in
/// the result's stub, in place of the stub's preview of the result's first lines (seen in chat 183: 60 workspace
/// calls to find a draft's notes and a catalogue check's problems, which the preview didn't reach).
///
/// A tool says, in order, the steps that make its result smaller ([#outline], [#step]), each run only while the
/// result is still past the limit, and the parts the agent must act on, never cut ([#keep]): status, hint, next,
/// problems and refusals, forms and review ids, the documents saved; and the parts its own hint, next and notes name
/// ([#namedInInstructions]). Past its steps, the parts not kept are cut
/// ([#cutTheRest]), each list and long text saying how much more the saved file holds.
public final class LargeResults {

    /// The most characters a result is given whole in to a client outside Stroom.
    public static final int WHOLE_RESULT_CHARS = 40_000;
    /// The key of a result given in outline that says where it is saved whole and how to read it.
    public static final String WHOLE_RESULT = "whole_result";
    /// The folder results too large to give whole are saved in, a folder a tool.
    public static final String FOLDER = "/outputs/";
    /// The most characters of a result's outline Stroom AI's chat gives its model in the stub of a result too large
    /// to give whole ([#chatOutline]).
    public static final int CHAT_OUTLINE_CHARS = 10_000;
    /// The parts of a result that say what the agent must act on (a part within a part by its dotted path), in the
    /// order the stub of a large result in Stroom AI's chat repeats them, each in full but capped. An outline never
    /// cuts them, but for the few that can be long and that the tools outline themselves (notes, warnings,
    /// check.typing, schema_check.warnings). Seen in chat 183: a draft's notes, a catalogue check's problems,
    /// unplaced fields and typing (what an event type could type), and a build's warnings, each fished out of the
    /// saved result with jq, some in four rounds; in chats 184 to 186, a draft's schema check (its problems, what it
    /// couldn't fill and its warnings), read 17 times, and the schema homes every event type of a check has open
    /// (`check.elements_all`, said once for them all); in chat 188, a failed verification's checks (`failed`,
    /// verify_index's checks that didn't pass), read from 130 lines of the saved result.
    public static final List<String> ACT_ON = List.of("error", "refused", "notes", "user_chose", "problems",
            "failed", "unplaced", "check.problems", "check.unplaced", "schema_check.problems", "schema_check.unfilled",
            "applied_by_review", "focused_look", "focused_look.open", "placement_review", "check.elements_all",
            "check.elements_by_detail", "check.objects_all", "check.typing", "warnings", "schema_check.warnings",
            "user_actions", "review_id");
    /// By a result's status, the further parts it says to act on: a `needs_descriptions` round's fields to describe
    /// (write_documentation's, which its hint says to describe; a result's `fields` is otherwise often only an
    /// inventory).
    public static final Map<String, List<String>> ACT_ON_BY_STATUS = Map.of("needs_descriptions", List.of("fields"));

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(LargeResults.class);

    // A workspace read cuts a line past this.
    private static final int LINE_CHARS = AbstractWorkspaceTool.MAX_LINE_CHARS;
    // Room kept for the whole_result note itself.
    private static final int NOTE_ROOM = 1_200;
    // The most times the rest is cut, each by half.
    private static final int MOST_CUTS = 10;
    // Room kept beside a list's first entries for saying how many more there are.
    private static final int MORE_ROOM = 160;
    // Lists are cut to no fewer entries than this, texts to no fewer characters.
    private static final int FEWEST_ENTRIES = 3;
    private static final int FEWEST_CHARS = 300;
    private static final Pattern PLAIN = Pattern.compile("[^A-Za-z0-9._-]");
    // The parts of a result that tell the agent what to do next, read for the parts they name.
    private static final List<String> INSTRUCTIONS = List.of("hint", "next", "notes");
    // A part's key as its instructions name it: lower-case words joined by underscores.
    private static final Pattern PART_NAME = Pattern.compile(
            "(?<![A-Za-z0-9_])[a-z0-9]+(?:_[a-z0-9]+)+(?![A-Za-z0-9_])");
    // Of ACT_ON, those an outline may still cut: they can be long, and the tools that give them outline them (a
    // draft's notes, each to its start; a build's or a draft's schema check's warnings, without their examples).
    private static final Set<String> OUTLINED_ACT_ON = Set.of("check.typing", "notes", "warnings",
            "schema_check.warnings");
    // Always kept: what the agent must act on, and what the user chose (seen in chat 183: told it only in part, the
    // agent asked the user again).
    private static final Set<String> ALWAYS_KEPT = alwaysKept();

    private final String tool;
    private final String key;
    private final List<Step> steps = new ArrayList<>();
    private final Set<String> kept = new LinkedHashSet<>(ALWAYS_KEPT);
    // The parts a tool outlines itself: never kept for being named in its instructions, as their outline is the tool's.
    private final Set<String> outlinedParts = new LinkedHashSet<>();
    // The parts the result's own instructions name, set for each apply ([#namedInInstructions]).
    private Set<String> named = Set.of();
    private boolean cutsTheRest;
    private boolean textsAsLines = true;

    private LargeResults(final String tool, final String key) {
        this.tool = tool;
        this.key = key;
    }

    /// @param tool The tool whose result it is.
    /// @param key  What the result is of (its build, else a stable key such as the feed): its file's name.
    /// @return How a result of the tool is made small enough, its steps still to add.
    public static LargeResults of(final String tool, final String key) {
        return new LargeResults(tool, key);
    }

    /// @param keys The result's parts never cut: those the agent must act on (a part within a part by its dotted
    ///             path, `check.problems`).
    /// @return This.
    public LargeResults keep(final String... keys) {
        kept.addAll(List.of(keys));
        return this;
    }

    /// @param part     A part of the result.
    /// @param outliner Gives the part in outline.
    /// @return This, the part outlined next while the result is past the limit.
    public LargeResults outline(final String part, final Outliner outliner) {
        outlinedParts.add(part);
        steps.add(new Step(part, (result, room) -> {
            final Object value = result.get(part);
            if (value == null) {
                return false;
            }
            final Object outlined = outliner.outline(value, room.forPart(length(value)));
            if (Objects.equals(outlined, value)) {
                return false;
            }
            result.put(part, outlined);
            return true;
        }));
        return this;
    }

    /// @param part What the step changes, said in the result's note.
    /// @param step Changes the result in place.
    /// @return This, the step run next while the result is past the limit.
    public LargeResults step(final String part, final ResultStep step) {
        steps.add(new Step(part, step));
        return this;
    }

    /// @return This, a long text saved whole as one JSON string, not as the list of its lines: for a result whose
    ///         texts are records to give back as they are (fetch_events'), not documents to read a line at a time.
    public LargeResults wholeTexts() {
        textsAsLines = false;
        return this;
    }

    /// @return This, the parts not kept cut next while the result is past the limit (else after the last step).
    public LargeResults cutTheRest() {
        cutsTheRest = true;
        steps.add(new Step(null, this::cut));
        return this;
    }

    /// A part kept ([#keep]) shortened as a last resort, after [#cutTheRest], while the result is still past the
    /// limit: so that a result is not given past it while what it keeps can be shortened (seen in eval case 170 on
    /// Haiku, 2026-12-18: catalogue checks of 51,000 to 60,000 characters whose kept parts alone were past the limit,
    /// which the client gave the agent as a preview of their first 2,000 characters).
    ///
    /// @param path     The part, by its dotted path (`check.unplaced`).
    /// @param outliner Gives the part shortened, keeping what the agent acts on first.
    /// @return This.
    public LargeResults lastResort(final String path, final Outliner outliner) {
        steps.add(new Step(path, (result, room) -> {
            final String[] keys = path.split("\\.");
            Map<String, Object> parent = result;
            for (int i = 0; i < keys.length - 1; i++) {
                if (!(parent.get(keys[i]) instanceof final Map<?, ?> map)) {
                    return false;
                }
                final Map<String, Object> copy = new LinkedHashMap<>();
                map.forEach((k, v) -> copy.put(String.valueOf(k), v));
                parent.put(keys[i], copy);
                parent = copy;
            }
            final String last = keys[keys.length - 1];
            final Object value = parent.get(last);
            if (value == null) {
                return false;
            }
            final Object shortened = outliner.outline(value, room.forPart(length(value)));
            if (Objects.equals(shortened, value)) {
                return false;
            }
            parent.put(last, shortened);
            return true;
        }));
        return this;
    }

    /// @param path The part, a list, by its dotted path (`check.unplaced`), as jq reads it in the saved result.
    /// @return An outliner giving the list's first entries, each whole, so far as they fit the room the part has (the
    ///         first always), then how many more there are and how to read them.
    public static Outliner firstEntries(final String path) {
        return (value, room) -> {
            if (!(value instanceof final List<?> list) || list.size() <= 1) {
                return value;
            }
            final List<Object> shown = new ArrayList<>();
            int used = "[]".length() + MORE_ROOM;
            for (final Object entry : list) {
                final int entryChars = length(entry) + 1;
                if (!shown.isEmpty() && used + entryChars > room.target()) {
                    break;
                }
                shown.add(entry);
                used += entryChars;
            }
            final int more = list.size() - shown.size();
            if (more == 0) {
                return value;
            }
            shown.add("(" + more + " more in the saved file: read them with jq, query='." + path + "["
                      + shown.size() + ":][]', path as whole_result says)");
            return shown;
        };
    }

    /// Gives the result in outline when the caller is a client outside Stroom and the result is past the limit: the
    /// whole saved to `/outputs/<tool>/<key>.json` (one entry a line where lists are long; a long text a line a
    /// list entry), then the steps run in order while it is still past the limit, and `whole_result` saying where
    /// it is saved, what was outlined or cut and how to read a part. Left whole for Stroom AI's own chat, within the
    /// limit, without a workspace, or when the file can't be written.
    ///
    /// @param caller    Who called the tool.
    /// @param workspace The session's workspace, if it has one.
    /// @param result    The tool's result, changed in place.
    /// @param limit     The most characters the result is given whole in.
    /// @return True if the result was given in outline.
    public boolean apply(final ToolCaller caller,
                  final Optional<SessionWorkspace> workspace,
                  final Map<String, Object> result,
                  final int limit) {
        if (!tooLarge(caller, workspace, result, limit)) {
            return false;
        }
        final String path = savedPath(tool, key);
        if (!save(workspace, path, result, textsAsLines)) {
            return false;
        }
        final Map<String, Object> whole = new LinkedHashMap<>(result);
        final int characters = length(result);
        final int target = Math.max(0, limit - NOTE_ROOM);
        // A part named that would take half the room or more is cut as before: kept whole, the result couldn't fit.
        named = namedInInstructions(result).stream()
                .filter(part -> length(result.get(part)) <= target / 2)
                .collect(Collectors.toUnmodifiableSet());
        final List<Step> toRun = new ArrayList<>(steps);
        if (!cutsTheRest) {
            toRun.add(new Step(null, this::cut));
        }
        final Set<String> outlined = new LinkedHashSet<>();
        final Set<String> cut = new LinkedHashSet<>();
        for (final Step step : toRun) {
            if (length(result) <= target) {
                break;
            }
            final Map<String, Object> before = new LinkedHashMap<>(result);
            if (step.change().apply(result, new Room(target, length(result), path)) && step.part() != null) {
                outlined.add(step.part());
            } else if (step.part() == null) {
                before.forEach((part, value) -> {
                    if (!Objects.equals(result.get(part), value) && !outlined.contains(part)) {
                        cut.add(part);
                    }
                });
            }
        }
        final Map<String, Object> said = note(caller, path, characters, limit, whole, outlined, cut, textsAsLines);
        final Map<String, Object> rest = new LinkedHashMap<>(result);
        result.clear();
        result.put(WHOLE_RESULT, said);
        result.putAll(rest);
        return true;
    }

    /// The outline Stroom AI's chat gives its model of a result too large to give whole: the tool's own outline
    /// ([Outline]), made on a copy of the result for [ToolCaller#CHAT_STUB] against [#CHAT_OUTLINE_CHARS]; the
    /// result itself is left whole, for the chat to keep in its workspace. None for any other caller, for a result
    /// the chat gives whole (within [ToolOutputs#MAX_INLINE_CHARS]), for one whose content the user must be shown
    /// as it is (given whole, see [ToolOutputs#mustShowInFull]), or when the outline shortens nothing.
    ///
    /// @param caller  Who called the tool.
    /// @param result  The tool's result, left as it is.
    /// @param outline How the tool outlines a result of its.
    /// @return The outline, or null if there is none.
    public static Map<String, Object> chatOutline(final ToolCaller caller,
                                                  final Map<String, Object> result,
                                                  final Outline outline) {
        if (!caller.isStroomAiChat()
            || ToolOutputs.SHOWN_TO_USER_STATUSES.contains(String.valueOf(result.get("status")))
            || length(result) <= ToolOutputs.MAX_INLINE_CHARS) {
            return null;
        }
        final Map<String, Object> copy = JsonValues.deepCopy(new LinkedHashMap<>(result));
        if (!outline.apply(ToolCaller.CHAT_STUB, copy, CHAT_OUTLINE_CHARS) || copy.equals(result)) {
            return null;
        }
        // Given whole (nothing could be shortened), it is no outline: the stub says what to act on instead.
        final Map<String, Object> note = JsonValues.map(copy.get(WHOLE_RESULT));
        return note != null && !note.containsKey("outlined") && !note.containsKey("cut")
                ? null
                : copy;
    }

    /// Gives a result in outline for the caller, as the tool outlines it: in place, for a client outside Stroom
    /// past [#WHOLE_RESULT_CHARS]; on a copy, for Stroom AI's chat ([#chatOutline]).
    ///
    /// @param caller  Who called the tool.
    /// @param result  The tool's result, changed in place for a client outside Stroom.
    /// @param outline How the tool outlines a result of its.
    /// @return The outline for Stroom AI's chat, or null if there is none.
    public static Map<String, Object> forCaller(final ToolCaller caller,
                                                final Map<String, Object> result,
                                                final Outline outline) {
        outline.apply(caller, result, WHOLE_RESULT_CHARS);
        return chatOutline(caller, result, outline);
    }

    /// @param caller    Who called the tool.
    /// @param workspace The session's workspace, if it has one.
    /// @param result    The tool's result.
    /// @param limit     The most characters it is given whole in.
    /// @return True if the result is past the limit for a caller that takes outlines ([ToolCaller#takesOutlines]),
    /// with a workspace to save it in.
    public static boolean tooLarge(final ToolCaller caller,
                            final Optional<SessionWorkspace> workspace,
                            final Map<String, Object> result,
                            final int limit) {
        return caller.takesOutlines() && workspace.isPresent() && length(result) > limit;
    }

    /// @param tool The tool.
    /// @param key  What the result is of.
    /// @return Where a result of the tool too large to give whole is saved.
    public static String savedPath(final String tool, final String key) {
        return FOLDER + tool + "/" + plain(key) + ".json";
    }

    /// @param candidates What a result may be of, the first that isn't blank chosen (a build, then a name).
    /// @return The first not blank, or null if none is.
    public static String keyOf(final String... candidates) {
        for (final String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate;
            }
        }
        return null;
    }

    /// @param name A name.
    /// @return It as a file name: only letters, digits, '.', '_' and '-' (others become '_'); `result` if blank.
    public static String plain(final String name) {
        return name == null || name.isBlank()
                ? "result"
                : PLAIN.matcher(name).replaceAll("_");
    }

    /// Saves a value to the workspace as [#readable] JSON.
    ///
    /// @param workspace     The session's workspace, if it has one.
    /// @param path          Where.
    /// @param value         What.
    /// @param textsAsLines  True to save a long text of several lines as a list of its lines.
    /// @return True if it was saved; false without a workspace, or when it couldn't be written.
    public static boolean save(final Optional<SessionWorkspace> workspace,
                        final String path,
                        final Object value,
                        final boolean textsAsLines) {
        if (workspace.isEmpty()) {
            return false;
        }
        try {
            workspace.get().write(WorkspacePath.parse(path), readable(value, textsAsLines), null);
            return true;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("A large result wasn't saved to {}: {}", path, e.getMessage()), e);
            return false;
        }
    }

    /// @param value        A JSON value.
    /// @param textsAsLines True to write a text past a line's length with several lines as a list of its lines.
    /// @return It as JSON read a line at a time: a value that fits a line on one line, else (a map, or a list) a
    ///         line a key or entry, so a workspace read (which cuts lines past 2,000 characters) and grep both see
    ///         an entry whole.
    public static String readable(final Object value, final boolean textsAsLines) {
        final StringBuilder sb = new StringBuilder();
        write(sb, value, 0, textsAsLines);
        return sb.append('\n').toString();
    }

    /// @param value A JSON value.
    /// @return Its length as compact JSON.
    public static int length(final Object value) {
        return value == null
                ? "null".length()
                : JsonUtil.writeValueAsString(value, false).length();
    }

    /// @param text A text.
    /// @param max  The most characters to give.
    /// @return The text, cut to the most characters with `...` if longer.
    public static String head(final String text, final int max) {
        return text.length() <= max
                ? text
                : text.substring(0, max) + "...";
    }

    private static void write(final StringBuilder sb, final Object value, final int indent, final boolean lines) {
        final Object v = lines
                ? asLines(value)
                : value;
        // JsonUtil gives null, not "null", for a null value (seen: build_translation_xslt's field_mapping: null).
        final String compact = v == null
                ? "null"
                : JsonUtil.writeValueAsString(v, false);
        if (compact.length() + indent <= LINE_CHARS || !(v instanceof Map<?, ?> || v instanceof List<?>)) {
            sb.append(compact);
            return;
        }
        final String pad = " ".repeat(indent + 2);
        if (v instanceof final Map<?, ?> map) {
            sb.append("{\n");
            int i = 0;
            for (final Map.Entry<?, ?> entry : map.entrySet()) {
                sb.append(pad).append(JsonUtil.writeValueAsString(String.valueOf(entry.getKey()), false))
                        .append(": ");
                write(sb, entry.getValue(), indent + 2, lines);
                sb.append(++i < map.size()
                        ? ",\n"
                        : "\n");
            }
            sb.append(" ".repeat(indent)).append('}');
        } else {
            final List<?> list = (List<?>) v;
            sb.append("[\n");
            for (int i = 0; i < list.size(); i++) {
                sb.append(pad);
                write(sb, list.get(i), indent + 2, lines);
                sb.append(i + 1 < list.size()
                        ? ",\n"
                        : "\n");
            }
            sb.append(" ".repeat(indent)).append(']');
        }
    }

    // A text past a line's length, of several lines (a Markdown table or section), as the list of its lines.
    private static Object asLines(final Object value) {
        return value instanceof final String text && text.length() > LINE_CHARS && text.indexOf('\n') >= 0
                ? text.lines().toList()
                : value;
    }

    // What says what the result is and what comes next, and what the agent must act on but for what may be outlined.
    private static Set<String> alwaysKept() {
        final Set<String> kept = new LinkedHashSet<>(List.of(WHOLE_RESULT, "status", "hint", "next", "ok", "done"));
        ACT_ON.stream()
                .filter(part -> !OUTLINED_ACT_ON.contains(part))
                .forEach(kept::add);
        return Set.copyOf(kept);
    }

    // The parts not kept cut, each by half again until the result fits, from what they were before the first cut.
    private boolean cut(final Map<String, Object> result, final Room room) {
        final Map<String, Object> uncut = new LinkedHashMap<>(result);
        boolean changed = false;
        for (int i = 1; i <= MOST_CUTS && length(result) > room.target(); i++) {
            final double share = Math.pow(0.5, i);
            for (final Map.Entry<String, Object> entry : uncut.entrySet()) {
                if (!kept.contains(entry.getKey()) && !named.contains(entry.getKey())) {
                    final Object cutValue = cutValue(entry.getKey(), entry.getValue(), share);
                    if (!Objects.equals(cutValue, entry.getValue())) {
                        result.put(entry.getKey(), cutValue);
                        changed = true;
                    }
                }
            }
        }
        return changed;
    }

    /// The parts of a result its own instructions (its `hint`, `next` and `notes`) name, by their key as a whole word
    /// with an underscore (`meta_headers`): what the tool tells the agent to act on, so never cut, as the parts a tool
    /// keeps ([#keep]) never are (decided by the user 2026-12-17; seen in chat 236: a draft's note asked the agent to
    /// match each header of `meta_headers`, which the outline cut to 3 of 7). A part the tool outlines itself
    /// ([#outline]) is left to its outline, and one taking half the room or more is cut as before (kept whole, the
    /// result couldn't fit: a build's whole `draft_mapping`, say). A key with no underscore (`fields`, `events`) is
    /// too common a word to tell a part named from plain words.
    ///
    /// @param result The result.
    /// @return The parts named, but those the tool outlines.
    Set<String> namedInInstructions(final Map<String, Object> result) {
        final StringBuilder said = new StringBuilder();
        for (final String part : INSTRUCTIONS) {
            if (result.get(part) != null) {
                said.append(JsonUtil.writeValueAsString(result.get(part), false)).append('\n');
            }
        }
        final Set<String> out = new LinkedHashSet<>();
        final Matcher word = PART_NAME.matcher(said);
        while (word.find()) {
            final String part = word.group();
            if (result.containsKey(part) && !outlinedParts.contains(part) && !INSTRUCTIONS.contains(part)) {
                out.add(part);
            }
        }
        return Set.copyOf(out);
    }

    // A value cut to a share of it: a list to its first entries, then how many more the saved file holds; a long text
    // to its start, then that the rest is in the saved file; a map, each of its values not kept (by their dotted
    // path, `check.problems`).
    private Object cutValue(final String path, final Object value, final double share) {
        if (value instanceof final List<?> list) {
            final int keep = Math.max(FEWEST_ENTRIES, (int) Math.ceil(list.size() * share));
            final List<Object> cut = new ArrayList<>();
            for (final Object entry : list.subList(0, Math.min(keep, list.size()))) {
                cut.add(cutValue(path, entry, share));
            }
            if (keep < list.size()) {
                cut.add("(" + (list.size() - keep) + " more in the saved file: whole_result says where)");
            }
            return cut;
        }
        if (value instanceof final Map<?, ?> map) {
            final Map<String, Object> cut = new LinkedHashMap<>();
            map.forEach((k, v) -> {
                final String at = path + "." + k;
                cut.put(String.valueOf(k), kept.contains(at)
                        ? v
                        : cutValue(at, v, share));
            });
            return cut;
        }
        if (value instanceof final String text) {
            final int keep = Math.max(FEWEST_CHARS, (int) (text.length() * share));
            return keep < text.length()
                    ? text.substring(0, keep) + "... (cut: the rest in the saved file)"
                    : text;
        }
        return value;
    }

    // Where the whole result is, what of it was outlined or cut, and how to read a part. When nothing could be
    // shortened (all of it what the agent acts on), it is given whole, still past the limit: the client then shows
    // only its start, which this note, first, is in, so it says plainly why the result was saved too.
    private static Map<String, Object> note(final ToolCaller caller,
                                            final String path,
                                            final int characters,
                                            final int limit,
                                            final Map<String, Object> whole,
                                            final Set<String> outlined,
                                            final Set<String> cut,
                                            final boolean textsAsLines) {
        final Map<String, Object> said = new LinkedHashMap<>();
        said.put("saved", path);
        said.put("characters", characters);
        if (!outlined.isEmpty()) {
            said.put("outlined", List.copyOf(outlined));
        }
        if (!cut.isEmpty()) {
            said.put("cut", List.copyOf(cut));
        }
        final Set<String> parts = new LinkedHashSet<>(outlined);
        parts.addAll(cut);
        final List<String> textLines = parts.stream()
                .filter(part -> textsAsLines && whole.get(part) instanceof String
                                && asLines(whole.get(part)) instanceof List<?>)
                .toList();
        if (!textLines.isEmpty()) {
            // Saved as a list of their lines: read with raw=true.
            said.put("text_lines", textLines);
        }
        // A client outside Stroom's workspace is its MCP session's, gone with it (seen in eval case 56: in a new
        // session, the agent ran jq on a result an earlier one had saved); the chat's lasts with the chat.
        final String saved = caller.kind() == ToolCaller.Kind.EXTERNAL_CLIENT
                ? path + " (for this session only)"
                : path;
        if (parts.isEmpty()) {
            said.put("read", "This result is past the " + limit + " characters a client outside Stroom takes "
                             + "whole, but nothing in it could be shortened: all of it is what you must act "
                             + "on, so it is given whole here. It is also saved whole at " + saved + ", in case your "
                             + "client shows only its start: read a part with jq (path=" + path + ", query='.<part>'; "
                             + "'.<part>[0:50][]' for a list's first 50 entries), or find a line with grep (path="
                             + path + ").");
            return said;
        }
        final String example = parts.iterator().next();
        final String query = "." + example + (textsAsLines && asLines(whole.get(example)) instanceof List<?>
                ? "[]"
                : "");
        said.put("read", "This result is too large to show whole here, so the parts named are given in outline "
                         + "(or cut, saying how many more): it is saved whole at " + saved + ", a list's entries "
                         + "one a line and a long text a line an entry. Read a part with jq (path=" + path
                         + ", query='" + query + "', raw=true for text lines; '.<part>[0:50][]' for its first 50 "
                         + "entries), or find a line with grep (path=" + path + ") and read around it with "
                         + "read_file. Read only what you need: most of the time the outline is enough.");
        return said;
    }


    // --------------------------------------------------------------------------------


    /// How a tool gives a result of its in outline (e.g. its `outlineIfLarge`).
    @FunctionalInterface
    public interface Outline {

        /// @param caller Who the result is outlined for (it is left whole for a caller that doesn't take outlines).
        /// @param result The result, changed in place.
        /// @param limit  The most characters it is given whole in.
        /// @return True if it was given in outline.
        boolean apply(ToolCaller caller, Map<String, Object> result, int limit);
    }

    /// Gives a part of a result in outline.
    @FunctionalInterface
    public interface Outliner {

        /// @param value The part.
        /// @param room  The room the result has for it.
        /// @return It in outline (or as it is, if it can't be made smaller).
        Object outline(Object value, Room room);
    }

    /// Changes a result in place to make it smaller.
    @FunctionalInterface
    public interface ResultStep {

        /// @param result The result.
        /// @param room   The room it has.
        /// @return True if it changed it.
        boolean apply(Map<String, Object> result, Room room);
    }

    /// The room a result has.
    ///
    /// @param target The most characters the result should take, leaving room for its note.
    /// @param now    The characters it takes now.
    /// @param saved  Where the whole result is saved.
    public record Room(int target, int now, String saved) {

        /// @param partNow The characters a part of the result takes now.
        /// @return The room the part has: the most characters it may take for the result to fit.
        public Room forPart(final int partNow) {
            return new Room(target - (now - partNow), partNow, saved);
        }
    }

    private record Step(String part, ResultStep change) {

    }
}
