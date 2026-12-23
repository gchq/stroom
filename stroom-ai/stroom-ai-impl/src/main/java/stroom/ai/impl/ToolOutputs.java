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

import stroom.ai.impl.tools.LargeResults;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Decides when a tool's output is too large to give the model in full, and what to give it instead: a short stub
/// saying how large the output is, where it has been saved in the chat's workspace, and how it starts. The whole
/// output stays in the workspace, so it is not lost and can be read in parts.
///
/// A result the user must be shown exactly as it is before the call is made again (an MCP server's
/// `needs_review`, `needs_confirmation` or `needs_approval` reply, see [#mustShowInFull(String)]) is given to the
/// model in full up to [#MAX_SHOWN_IN_FULL_CHARS]: a stub would leave the model nothing to show. Above that it is
/// stubbed too, and the stub says plainly what the user must be shown and how to get it.
///
/// A JSON result's `next` and `hint`, which say what to do next and which a tool often puts last, are repeated in
/// its stub: the preview, from its start, would not reach them. So are the parts that say what the agent must act
/// on ([LargeResults#ACT_ON]: problems, refusals, notes, warnings, what the user chose), each in full up to
/// [#MAX_ACT_ON_PART_CHARS] (those that are often longer, up to their own [#LONG_PART_CHARS]), all of them up to
/// [#MAX_ACT_ON_CHARS]. Where the tool outlines its large results
/// ([LargeResults#chatOutline]), the stub gives that outline (up to [LargeResults#CHAT_OUTLINE_CHARS]) in place of
/// the preview of the result's first lines.
public final class ToolOutputs {

    /// Outputs longer than this are saved to the workspace and the model is given a stub.
    public static final int MAX_INLINE_CHARS = 4_000;
    /// The most lines of a large output shown in its stub.
    static final int PREVIEW_LINES = 30;
    /// The most characters of a large output shown in its stub.
    static final int PREVIEW_CHARS = 1_500;
    /// The most field names of a large JSON object listed in its stub.
    static final int MAX_LISTED_FIELDS = 30;
    /// The most keys of a nested object, or of an array's first item, listed.
    static final int MAX_LISTED_KEYS = 12;
    /// Results the user must be shown in full (see [#mustShowInFull(String)]) longer than this are stubbed too.
    static final int MAX_SHOWN_IN_FULL_CHARS = 64_000;
    /// The field of an MCP server's result that says what it is, e.g. `needs_review`.
    static final String STATUS_FIELD = "status";
    /// The statuses of results whose content the user must be shown, exactly as it is: a review (e.g. an index template
    /// in `dev_tools`, records in `show_user`, a layout in `layout`), or a confirmation or approval (its `summary` and
    /// `details`), before the agent calls the tool again with the result's id; or content to show with no id to send
    /// back (`needs_showing`, e.g. catalogue_event_types' `table`; otherwise a table of ten proposals saved to the
    /// workspace is retyped by the agent, shortened and restyled), or of a finished call ([#SHOWN_WHEN_DONE_STATUSES]).
    public static final Set<String> SHOWN_TO_USER_STATUSES = Set.of("needs_review", "needs_confirmation",
            "needs_approval", "needs_showing", "promoted");
    /// The statuses of a finished result whose `table` Stroom AI's chat shows the user itself, as it shows a
    /// `needs_showing` result's: promote_build's once the promotion is done (its status saying so, rather than
    /// `needs_showing`, which an agent reads as an approval still open).
    public static final Set<String> SHOWN_WHEN_DONE_STATUSES = Set.of("promoted");
    /// The fields of such a result that are for the agent, not to be shown to the user, in the order looked for.
    static final List<String> ID_FIELDS = List.of("review_id", "confirmation_id", "approval_id");
    static final String HINT_FIELD = "hint";
    /// The field of a result that gives the call to make next.
    static final String NEXT_FIELD = "next";
    /// The most characters of a result's hint repeated in its stub.
    static final int MAX_HINT_CHARS = 2_000;
    /// The most characters of a result's `next` repeated in its stub.
    static final int MAX_NEXT_CHARS = 1_500;
    /// The most characters of each part of a result that says what to act on ([LargeResults#ACT_ON]) repeated in
    /// its stub, but those given more room ([#LONG_PART_CHARS]).
    static final int MAX_ACT_ON_PART_CHARS = 4_000;
    /// The most characters of a result's notes repeated in its stub: a draft's notes are the decisions to take (at
    /// 4,000 characters, a draft's 13 notes can be cut after 11, dropping the one offering a System/Name per source
    /// type).
    static final int MAX_NOTES_CHARS = 8_000;
    /// The most characters of a `needs_descriptions` round's fields to describe repeated in its stub, and so the most a
    /// round's fields come to (write_documentation sizes each round to fit, see its `needsDescriptions`; at 4,000, a
    /// round of 25 fields of 7,000 to 8,000 characters is cut, and the rest read back from the saved result, call after
    /// call).
    public static final int MAX_FIELDS_TO_DESCRIBE_CHARS = 8_000;
    /// The most characters of a catalogue check's typing (`check.typing`, an event type a line) repeated in its stub: a
    /// typical set of event types, each with what it could type (e.g. 7 event types of 1,200 to 1,450 characters each,
    /// once the schema homes every one has open are said once, which 4,000 cut after the first two).
    static final int MAX_TYPING_CHARS = 12_000;
    /// The most characters of a failed verification's checks that didn't pass (verify_index's `failed`, without their
    /// samples) repeated in its stub: room for a verification's ten checks or so all failing (otherwise the failures
    /// are read back from some 130 lines of the saved result).
    static final int MAX_FAILED_CHARS = 8_000;
    /// The parts given more room than [#MAX_ACT_ON_PART_CHARS] in a stub, each with its most characters.
    static final Map<String, Integer> LONG_PART_CHARS = Map.of(
            "notes", MAX_NOTES_CHARS,
            "fields", MAX_FIELDS_TO_DESCRIBE_CHARS,
            "check.typing", MAX_TYPING_CHARS,
            "failed", MAX_FAILED_CHARS);
    /// The most characters of all the parts that say what to act on repeated in a stub: room for a catalogue check's
    /// problems, unplaced elements (4,000 each), the homes its event types share and their typing ([#MAX_TYPING_CHARS])
    /// together, or a draft's notes ([#MAX_NOTES_CHARS]), problems and schema check, as each would otherwise be read
    /// back from the saved result with a call of its own, which costs the same characters and a call more (all three of
    /// a check's read back, round after round). A result has only some of these parts, so most stubs come to far less.
    static final int MAX_ACT_ON_CHARS = 24_000;
    // Less room than this left for the parts to act on, the rest are only named.
    private static final int FEWEST_ACT_ON_CHARS = 200;
    // Numbers are kept as they were written.
    // How a stub ([#stub(String, String, Map)]) says where the result was saved.
    private static final String STUB_START = "The result was too large to show in full (";
    private static final Pattern STUB_PATH = Pattern.compile("so it has been saved to the workspace file (\\S+)\\. ");
    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
            .build();

    /// The fields of a `needs_review` result that Stroom AI's chat shows the user itself, the first it has (as its
    /// client's `AiToolMessages.shown` does): an index template, a table, or Markdown.
    static final List<String> SHOWN_FOR_REVIEW = List.of("dev_tools", "table", "show_user");
    /// What the model is given in place of a table Stroom AI's chat shows the user itself.
    static final String SHOWN_TABLE = "(shown to the user in the chat, as it is: don't repeat, restyle or describe "
                                      + "it)";

    private ToolOutputs() {
        // Static only.
    }

    /// @param output A tool's output.
    /// @return True if it is too large to give the model in full: longer than [#MAX_INLINE_CHARS], or, for a
    /// result the user must be shown in full ([#mustShowInFull(String)]), longer than
    /// [#MAX_SHOWN_IN_FULL_CHARS].
    static boolean isLarge(final String output) {
        if (output == null || output.length() <= MAX_INLINE_CHARS) {
            return false;
        }
        return output.length() > MAX_SHOWN_IN_FULL_CHARS || !mustShowInFull(output);
    }

    /// @param output A tool's output.
    /// @return True if it is a result whose content the user must be shown exactly as it is before the tool is
    /// called again with the result's id: a JSON object whose `status` is one of [#SHOWN_TO_USER_STATUSES]. The
    /// id is bound to exactly what was shown, so a preview of it is no use.
    static boolean mustShowInFull(final String output) {
        if (output == null) {
            return false;
        }
        final JsonNode json = readJson(output);
        return json != null && json.isObject() && isShownToUser(json);
    }

    /// @param turnId        The turn the call was made in.
    /// @param callMessageId The id of the TOOL_CALL message.
    /// @return The workspace path to save the call's output at.
    static String outputPath(final int turnId, final int callMessageId) {
        return "/outputs/turn-" + turnId + "/call-" + callMessageId + ".txt";
    }

    /// @param output A large tool output.
    /// @return The output as it is saved to the workspace. JSON, which tools often give on one line, is indented
    /// with a field or item per line, so that it can be read and searched in parts, as reading or searching a
    /// file is done by line.
    public static String forSaving(final String output) {
        final JsonNode json = readJson(output);
        if (json == null) {
            return output;
        }
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(json);
        } catch (final JsonProcessingException e) {
            return output;
        }
    }

    /// @param output The whole output, as saved (see [#forSaving(String)]).
    /// @param path   Where it has been saved in the workspace.
    /// @return What to give the model instead of the whole output.
    static String stub(final String output, final String path) {
        return stub(output, path, null);
    }

    /// @param output  The whole output, as saved (see [#forSaving(String)]).
    /// @param path    Where it has been saved in the workspace.
    /// @param outline The tool's outline of the output ([LargeResults#chatOutline]), or null if it has none.
    /// @return What to give the model instead of the whole output: what it says to do next and to act on, then the
    /// tool's outline of it, else its first lines. A result the user must be shown as it is gets no outline, nor
    /// the parts to act on: the stub says how to get its content, which must be shown whole.
    public static String stub(final String output, final String path, final Map<String, Object> outline) {
        final String[] lines = output.split("\n", -1);
        final int lineCount = output.endsWith("\n")
                ? lines.length - 1
                : lines.length;
        final StringBuilder preview = new StringBuilder();
        int shown = 0;
        for (int i = 0; i < lineCount && shown < PREVIEW_LINES; i++) {
            if (preview.length() + lines[i].length() > PREVIEW_CHARS) {
                if (shown == 0) {
                    preview.append(lines[i], 0, PREVIEW_CHARS).append("…");
                    shown++;
                }
                break;
            }
            preview.append(lines[i]).append('\n');
            shown++;
        }
        final JsonNode json = readJson(output);
        final boolean object = json != null && json.isObject();
        final boolean shownToUser = object && isShownToUser(json);
        final JsonNode outlined = shownToUser
                ? null
                : toJson(outline);
        return "The result was too large to show in full (" + output.length() + " characters, " + lineCount
               + " lines), so it has been saved to the workspace file " + path + ". "
               + (shownToUser
                ? shownToUserNote(json, path)
                : "")
               + (object
                ? nextSteps(outlined != null
                        ? outlined
                        : json)
                : "")
               + (object && !shownToUser
                ? actOn(json, path)
                : "")
               + (outlined != null
                ? outlineSection(json, outlined, path)
                : "It starts with these " + shown + " line(s):\n\n" + preview.toString().stripTrailing())
               + "\n\n" + jsonShape(json)
               + "If you need more of it, read it from the workspace file with the workspace tools, if you "
               + "have them.";
    }

    /// @param text What the model was given for a tool's output.
    /// @return The workspace file the whole output was saved to, if the text is a stub
    /// ([#stub(String, String, Map)]).
    static Optional<String> savedPath(final String text) {
        if (text == null || !text.startsWith(STUB_START)) {
            return Optional.empty();
        }
        final Matcher matcher = STUB_PATH.matcher(text);
        return matcher.find()
                ? Optional.of(matcher.group(1))
                : Optional.empty();
    }

    // The parts of the result that say what to act on, each in full but capped, so that they need not be read from the
    // workspace (otherwise a chat can take some 60 workspace calls, most to find a draft's notes and a catalogue
    // check's problems).
    private static String actOn(final JsonNode json, final String path) {
        final List<String> parts = actOnParts(json);
        if (parts.isEmpty()) {
            return "";
        }
        final StringBuilder sb = new StringBuilder("What it says to act on, in full (").append(budgets(parts))
                .append("):\n");
        final int start = sb.length();
        final List<String> notShown = new ArrayList<>();
        for (final String part : parts) {
            final int room = Math.min(LONG_PART_CHARS.getOrDefault(part, MAX_ACT_ON_PART_CHARS),
                    MAX_ACT_ON_CHARS - (sb.length() - start));
            if (room < FEWEST_ACT_ON_CHARS) {
                notShown.add(part);
            } else {
                sb.append(part).append(":\n").append(partText(at(json, part), part, path, room)).append('\n');
            }
        }
        if (!notShown.isEmpty()) {
            sb.append("(Also to act on, not shown here for room: ").append(String.join(", ", notShown))
                    .append(". Read them from ").append(path).append(" with the jq tool, e.g. query `.")
                    .append(notShown.getFirst()).append("`.)\n");
        }
        return sb.append('\n').toString();
    }

    // Each part's most characters, as the stub says them: those of the parts given more room first.
    private static String budgets(final List<String> parts) {
        final List<String> said = new ArrayList<>();
        parts.stream()
                .filter(LONG_PART_CHARS::containsKey)
                .forEach(part -> said.add(part + " up to " + LONG_PART_CHARS.get(part) + " characters"));
        said.add((said.isEmpty()
                ? "each part"
                : "each other part") + " up to " + MAX_ACT_ON_PART_CHARS + (said.isEmpty()
                ? " characters"
                : ""));
        return String.join(", ", said);
    }

    // The parts to act on the result has (not empty), in the order they are given.
    private static List<String> actOnParts(final JsonNode json) {
        final List<String> parts = new ArrayList<>(LargeResults.ACT_ON);
        parts.addAll(LargeResults.ACT_ON_BY_STATUS.getOrDefault(json.path(STATUS_FIELD).asText(), List.of()));
        return parts.stream()
                .filter(part -> hasContent(at(json, part)))
                .toList();
    }

    private static boolean hasContent(final JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return false;
        }
        if (value.isBoolean()) {
            return value.asBoolean();
        }
        if (value.isTextual()) {
            return !value.asText().isBlank();
        }
        return !value.isContainerNode() || !value.isEmpty();
    }

    // The value at a dotted path, or null.
    private static JsonNode at(final JsonNode json, final String path) {
        JsonNode value = json;
        for (final String key : path.split("\\.")) {
            if (value == null || !value.isObject()) {
                return null;
            }
            value = value.get(key);
        }
        return value;
    }

    // A part as text within its room: a list an entry a line, an object a key a line, so far as they fit, then how
    // many more and how to read them; a long text cut, saying where the rest is.
    private static String partText(final JsonNode value, final String part, final String path, final int room) {
        if (!value.isContainerNode()) {
            final String text = plain(value);
            return text.length() <= room
                    ? text
                    : text.substring(0, room) + "… (cut: the rest is in " + path + ", jq query `." + part
                      + "` with raw true)";
        }
        final List<String> lines = new ArrayList<>();
        if (value.isArray()) {
            value.forEach(item -> lines.add("- " + plain(item)));
        } else {
            value.properties().forEach(entry -> lines.add("- " + entry.getKey() + ": " + plain(entry.getValue())));
        }
        final StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (final String line : lines) {
            if (sb.length() + line.length() + 1 > room) {
                if (shown == 0) {
                    sb.append(line, 0, Math.max(0, room - 1)).append("…\n");
                    shown++;
                }
                break;
            }
            sb.append(line).append('\n');
            shown++;
        }
        if (shown < lines.size()) {
            sb.append("… ").append(lines.size() - shown).append(" more: read them from ").append(path)
                    .append(" with the jq tool, query `.").append(part).append(value.isArray()
                            ? "[" + shown + ":]"
                            : " | to_entries[" + shown + ":]")
                    .append("`\n");
        }
        return sb.toString().stripTrailing();
    }

    // A text as it is, anything else as compact JSON.
    private static String plain(final JsonNode value) {
        return value.isTextual()
                ? value.asText()
                : value.toString();
    }

    // The tool's outline, in place of the result's first lines, without what is said above it (next, hint and the
    // parts to act on), cut to its budget a line at a time.
    private static String outlineSection(final JsonNode json, final JsonNode outline, final String path) {
        final ObjectNode rest = outline.deepCopy();
        rest.remove(List.of(NEXT_FIELD, HINT_FIELD));
        for (final String part : actOnParts(json)) {
            final int dot = part.lastIndexOf('.');
            final JsonNode parent = dot < 0
                    ? rest
                    : at(rest, part.substring(0, dot));
            if (parent instanceof final ObjectNode parentObject) {
                parentObject.remove(part.substring(dot + 1));
            }
        }
        final String[] lines = LargeResults.readable(MAPPER.convertValue(rest, Map.class), false).split("\n");
        final StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (final String line : lines) {
            if (sb.length() + line.length() + 1 > LargeResults.CHAT_OUTLINE_CHARS) {
                if (shown == 0) {
                    sb.append(line, 0, LargeResults.CHAT_OUTLINE_CHARS).append('…');
                }
                sb.append("\n… (the outline is cut here, at ").append(LargeResults.CHAT_OUTLINE_CHARS)
                        .append(" characters: the rest of the result is in ").append(path).append(')');
                break;
            }
            sb.append(line).append('\n');
            shown++;
        }
        return "The tool's outline of it, in place of its first lines (what is said above is left out of it; its "
               + LargeResults.WHOLE_RESULT + " says which parts are outlined or cut, and where the tool saved the "
               + "result too, a list's entries a line; the whole is also in " + path + "):\n\n"
               + sb.toString().stripTrailing();
    }

    // A tool's outline as JSON, or null if there is none.
    private static JsonNode toJson(final Map<String, Object> outline) {
        if (outline == null || outline.isEmpty()) {
            return null;
        }
        try {
            final JsonNode json = MAPPER.valueToTree(outline);
            return json != null && json.isObject()
                    ? json
                    : null;
        } catch (final IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean isShownToUser(final JsonNode json) {
        final JsonNode status = json.get(STATUS_FIELD);
        return status != null && status.isTextual() && SHOWN_TO_USER_STATUSES.contains(status.asText());
    }

    // Says that the user must be shown the result's content, what of it, and how to get it, so that the stub is not
    // taken for the content, or the content written out from the preview.
    private static String shownToUserNote(final JsonNode json, final String path) {
        final String status = json.get(STATUS_FIELD).asText();
        final List<String> shownFields = new ArrayList<>();
        json.fieldNames().forEachRemaining(field -> {
            if (!STATUS_FIELD.equals(field) && !HINT_FIELD.equals(field) && !ID_FIELDS.contains(field)) {
                shownFields.add(field);
            }
        });
        final String example = shownFields.isEmpty()
                ? "."
                : "." + shownFields.getFirst();
        final StringBuilder sb = new StringBuilder()
                .append("IMPORTANT: this is a ").append(status).append(" result. The user must be shown ")
                .append(shownFields.isEmpty()
                        ? "its content"
                        : "its " + String.join(", ", shownFields))
                .append(" exactly as it is before you go on, and it is too large (over ")
                .append(MAX_SHOWN_IN_FULL_CHARS)
                .append(" characters) to give you here, so do not write it out from the lines below. Get it from ")
                .append(path)
                .append(" with the jq tool (e.g. query `").append(example)
                .append("` with raw true and out set to a file in /outputs/), read that file in parts with the ")
                .append("read_file tool, and show it to the user exactly as it is; if it is too long to show in the ")
                .append("chat, tell the user plainly that it is to be reviewed and is in the workspace file ")
                .append(path)
                .append(", and ask them to read it there. ");
        for (final String idField : ID_FIELDS) {
            final JsonNode id = json.get(idField);
            if (id != null && id.isTextual()) {
                sb.append("Only once they have seen it, call again as its hint says, with its ").append(idField)
                        .append(" '").append(id.asText()).append("'. ");
                break;
            }
        }
        return sb.append("\n\n").toString();
    }

    // The result's next call and hint, which the preview may not reach (a large draft's next, its last field, can be
    // cut from the stub, and the agent then asks the user what to do instead of doing it).
    private static String nextSteps(final JsonNode json) {
        final JsonNode next = json.get(NEXT_FIELD);
        final JsonNode hint = json.get(HINT_FIELD);
        final boolean hasNext = next != null && !next.isNull();
        final boolean hasHint = hint != null && hint.isTextual();
        if (!hasNext && !hasHint) {
            return "";
        }
        final StringBuilder sb = new StringBuilder("The result says what to do next, which the lines below may not "
                                                   + "reach. ");
        if (hasNext) {
            sb.append("Its next: ").append(capped(next.isTextual()
                    ? next.asText()
                    : next.toString(), MAX_NEXT_CHARS)).append(' ');
        }
        if (hasHint) {
            sb.append("Its hint: ").append(capped(hint.asText(), MAX_HINT_CHARS)).append(' ');
        }
        return sb.append("\n\n").toString();
    }

    private static String capped(final String text, final int maxChars) {
        return text.length() > maxChars
                ? text.substring(0, maxChars) + "…"
                : text;
    }

    // Says what JSON holds at its top level, so the parts needed can be picked out without reading it all.
    private static String jsonShape(final JsonNode json) {
        if (json == null) {
            return "";
        }
        if (json.isArray()) {
            return "It is " + shapeOf(json) + ". Pick out the parts you need with the jq tool, e.g. `.[0]`, or "
                   + "`length`.\n\n";
        }
        final List<String> fields = new ArrayList<>();
        json.fieldNames().forEachRemaining(fields::add);
        final String example = fields.isEmpty()
                ? "keys"
                : "." + fields.getLast();
        return "It is " + shapeOf(json) + ". Pick out the parts you need with the jq tool, e.g. `" + example
               + "`.\n\n";
    }

    /// @param json A JSON value.
    /// @return What it holds: an array's length and its first item's keys, or an object's fields, each with what
    /// it holds (an object's keys, an array's length and its first item's keys). Without it, the agent guesses `.name`
    /// where the items' key is `field`, and an array's key that isn't there, a jq call each.
    public static String shapeOf(final JsonNode json) {
        if (json == null || json.isValueNode()) {
            return "a single " + (json == null
                    ? "null"
                    : json.getNodeType().toString().toLowerCase(Locale.ROOT)) + " value";
        }
        if (json.isArray()) {
            return "a JSON array of " + json.size() + " items" + itemShape(json);
        }
        final List<String> fields = new ArrayList<>();
        json.fieldNames().forEachRemaining(fields::add);
        final List<String> described = new ArrayList<>();
        for (final String field : fields.subList(0, Math.min(fields.size(), MAX_LISTED_FIELDS))) {
            described.add(field + shape(json.get(field)));
        }
        return "a JSON object with the fields " + String.join(", ", described)
               + (fields.size() > MAX_LISTED_FIELDS
                ? " and " + (fields.size() - MAX_LISTED_FIELDS) + " more"
                : "");
    }

    // What a field holds, in brackets: an object's keys, an array's length and its first item's keys; nothing for
    // a single value.
    private static String shape(final JsonNode value) {
        if (value == null || value.isValueNode()) {
            return "";
        }
        if (value.isObject()) {
            return " (object: " + keys(value) + ")";
        }
        return " (" + value.size() + " items" + itemShape(value) + ")";
    }

    // An array's items' keys, from its first item, when it is an object.
    private static String itemShape(final JsonNode array) {
        return !array.isEmpty() && array.get(0).isObject()
                ? ", each an object with " + keys(array.get(0))
                : "";
    }

    private static String keys(final JsonNode object) {
        final List<String> keys = new ArrayList<>();
        object.fieldNames().forEachRemaining(keys::add);
        return String.join(", ", keys.subList(0, Math.min(keys.size(), MAX_LISTED_KEYS)))
               + (keys.size() > MAX_LISTED_KEYS
                ? " and " + (keys.size() - MAX_LISTED_KEYS) + " more"
                : "");
    }

    // The output read as a JSON object or array, or null if it is something else.
    /// A result as the model is given it in Stroom AI's chat: what the chat shows the user itself replaced by
    /// [#SHOWN_TABLE], the `table` of a `needs_showing` result or a finished one ([#SHOWN_WHEN_DONE_STATUSES]), and
    /// of a `needs_review` one its index template
    /// (`dev_tools`), `table` or `show_user`. Otherwise the agent retypes the table the chat has just shown, and says
    /// it showed "all 33 kinds" when it showed ten; and, told to print an index template (or a review's table and
    /// show_user) and call again without waiting, it calls again, and the form asks the user to confirm a template
    /// never shown. Any other result as it is.
    ///
    /// @param output A tool's output, as stored.
    /// @return It for the model.
    static String forModel(final String output) {
        if (output == null || !(output.contains("\"needs_showing\"") || output.contains("\"needs_review\"")
                                 || SHOWN_WHEN_DONE_STATUSES.stream().anyMatch(done -> output.contains("\"" + done
                                                                                                       + "\"")))) {
            return output;
        }
        final JsonNode json = readJson(output);
        if (json == null || !json.isObject()) {
            return output;
        }
        final String status = json.path(STATUS_FIELD).asText();
        final List<String> shown = "needs_showing".equals(status) || SHOWN_WHEN_DONE_STATUSES.contains(status)
                ? List.of("table")
                : "needs_review".equals(status)
                        ? SHOWN_FOR_REVIEW
                        : List.of();
        // The first the result has, as the chat shows only that.
        final String field = shown.stream()
                .filter(name -> json.path(name).isTextual() && !json.path(name).asText().isBlank())
                .findFirst()
                .orElse(null);
        if (field == null) {
            return output;
        }
        ((ObjectNode) json).put(field, SHOWN_TABLE);
        try {
            return MAPPER.writeValueAsString(json);
        } catch (final JsonProcessingException e) {
            return output;
        }
    }

    private static JsonNode readJson(final String output) {
        final String trimmed = output.strip();
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            return null;
        }
        try {
            final JsonNode json = MAPPER.readTree(trimmed);
            return json != null && json.isContainerNode()
                    ? json
                    : null;
        } catch (final JsonProcessingException e) {
            return null;
        }
    }
}
