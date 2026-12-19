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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.generation.DataNaming;
import stroom.ai.impl.tools.sample.JsonFieldNames;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/// Whether a top-level JSON object only wraps the source's own fields (decided by the user 2026-12-07): the user's to
/// say, never the model's. Where the draft finds one object holding most of the records' fields
/// ([DraftMapping#WRAPPER_CANDIDATE]), in a build with forms it first shows a table of some of its keys named both
/// ways ([#showing], the draft stopping there), then asks the user in a short form on the next call ([#ask]), in
/// plain words (decided by the user 2026-12-07); in Stroom AI's chat the table is shown in the chat and the form asked
/// in the same call (decided by the user 2026-12-16); the answer is kept in the build's record
/// ([BuildRecords#rememberDraftChoice], as the old/new list sides are), so a redraft doesn't ask again, not even one
/// with `user_changed=true` (seen in chat 214: a redraft for the System Names asked it again). Yes keeps the object in
/// the mapping's `wrapper_fields`, its keys' Data named from below it. Without forms, or a build, the draft's note
/// tells the agent to ask, and to send `wrapper_fields` with `changes=` on a yes.
final class WrapperChoice {

    /// The build record's draft choice holding the answers: each object's name to whether it only wraps.
    static final String CHOICE = "wrapper_fields";

    /// The build record's draft choice marking the table shown: its digest, when, and the call that asked its form.
    static final String SHOWN = "wrapper_shown";
    static final String NEEDS_SHOWING = "needs_showing";
    private static final String STATUS = "status";
    private static final String TABLE = "table";
    private static final String HINT = "hint";
    private static final String DIGEST = "digest";
    private static final String AT = "at";
    private static final String ASKED_BY = "asked_by";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(WrapperChoice.class);

    private WrapperChoice() {
        // Static only.
    }

    /// @param records The build records, or null.
    /// @param build   The build, or null.
    /// @return The answers kept for the build, by the object: whether it only wraps the source's own fields; none
    /// without a build (or a record that can't be read).
    static Map<String, Boolean> kept(final BuildRecords records, final String build) {
        final Map<String, Boolean> out = new LinkedHashMap<>();
        if (records == null || NullSafe.isBlankString(build)) {
            return out;
        }
        try {
            records.draftChoice(build, CHOICE).ifPresent(choice -> JsonValues.mapOrEmpty(choice).forEach(
                    (object, wraps) -> {
                        if (wraps instanceof final Boolean answer) {
                            out.put(object, answer);
                        }
                    }));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s {}: {}", build, CHOICE, e.getMessage()));
        }
        return out;
    }

    /// @param kept   The answers kept for the build ([#kept]).
    /// @param latest The build's latest mapping, or null: its wrapper_fields (sent with `changes=` where the user
    ///               answered the agent) count as answered yes.
    /// @return The objects to draft as wrappers.
    static List<String> wrappers(final Map<String, Boolean> kept, final Map<String, Object> latest) {
        final Set<String> out = new LinkedHashSet<>();
        kept.forEach((object, wraps) -> {
            if (wraps) {
                out.add(object);
            }
        });
        if (latest != null) {
            JsonValues.strings(latest.get(DataNaming.WRAPPER_FIELDS)).stream()
                    .filter(object -> !Boolean.FALSE.equals(kept.get(object)))
                    .forEach(out::add);
        }
        return List.copyOf(out);
    }

    /// The table of the chain's keys named with each choice, for the agent to show before the form asks (decided by
    /// the user 2026-12-07): in a build with forms, a draft that finds a chain the user hasn't answered of stops there,
    /// returning the table (`needs_showing`); the next draft call asks the form, if it starts within
    /// [ShownAgain#SHOWN_FRESH_MS] of the table being shown (or is the call that asked it, made again with the
    /// answer). A later call shows the table again, saying why ([ShownAgain#why]). Nothing in Stroom AI's chat, which
    /// shows the table itself right above the form, in the same call ([#ask]).
    ///
    /// @param call      The call.
    /// @param context   Its context.
    /// @param action    The tool asking.
    /// @param records   The build records.
    /// @param build     The build, or null (nothing shown).
    /// @param result    The draft's result, its [DraftMapping#WRAPPER_CANDIDATE].
    /// @param answered  The objects answered already for the build (not asked again).
    /// @param startedMs When the call started, before its own work, in epoch milliseconds.
    /// @return The result showing the table, marked as shown now; empty where the form may be asked now, or
    /// nothing is to be asked.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Optional<Map<String, Object>> showing(final ToolCall call,
                                                 final ToolCallContext context,
                                                 final String action,
                                                 final BuildRecords records,
                                                 final String build,
                                                 final Map<String, Object> result,
                                                 final Set<String> answered,
                                                 final long startedMs) {
        final Map<String, Object> candidate = JsonValues.mapOrEmpty(result.get(DraftMapping.WRAPPER_CANDIDATE));
        if (!asks(context, build, candidate, answered) || context.userQuestions().canShow()) {
            return Optional.empty();
        }
        final String table = table(candidate);
        final String digest = digest(build, table);
        final Map<String, Object> mark = shownMark(records, build, digest);
        if (mark != null && (Objects.equals(call.id(), mark.get(ASKED_BY))
                             || (mark.get(AT) instanceof final Number at
                                 && ShownAgain.fresh(at.longValue(), startedMs)))) {
            return Optional.empty();
        }
        final String again = action + " again with the same arguments";
        final String why = mark != null && mark.get(AT) instanceof final Number at
                ? ShownAgain.late(at.longValue(), startedMs)
                        .map(elapsed -> ShownAgain.why(elapsed, ShownAgain.SHOWN_FRESH_MS, again))
                        .orElse("")
                : "";
        final String form = again + ": a short form asks the user " + (chain(candidate).size() == 1
                ? "whether " + shown(candidate, 0) + " only wraps"
                : "which of " + String.join(", ", shownChain(candidate)) + " only wrap") + " the source's own fields. "
                            + "The draft stops here, as its Data names depend on the answer; the next call drafts "
                            + "with it.";
        final Map<String, Object> showing = new LinkedHashMap<>();
        showing.put(STATUS, NEEDS_SHOWING);
        showing.put(TABLE, table);
        showing.put(HINT, why + "Show the table to the user in your reply, as it is, whole (Markdown: don't shorten, "
                          + "restyle or summarise it), then, in the same turn and without waiting for a reply (the "
                          + "form is what asks the user), call " + form);
        final Map<String, Object> next = new LinkedHashMap<>();
        next.put("tool", action);
        next.put("arguments", JsonValues.mapOrEmpty(AbstractBuiltInTool.argsMap(call)));
        next.put("then", "asks the user in a short form");
        showing.put("next", next);
        // Marked as shown as late as can be, right before the result goes back: the form follows if the next call
        // starts within SHOWN_FRESH_MS of it.
        remember(records, build, SHOWN, mark(digest, System.currentTimeMillis(), null));
        return Optional.of(showing);
    }

    /// Asks the user, in a build with forms, which objects of the chain the draft found only wrap the source's own
    /// fields (whether the one object does, for a chain of one), the answer kept for the build. Asked only once its
    /// table is in view: in Stroom AI's chat, shown there now, right above the form; elsewhere, [#showing] gave
    /// nothing to show.
    ///
    /// @param call     The call.
    /// @param context  Its context.
    /// @param consent  Asks the user.
    /// @param action   The tool asking.
    /// @param records  The build records.
    /// @param build    The build, or null (nothing asked).
    /// @param result   The draft's result, its [DraftMapping#WRAPPER_CANDIDATE].
    /// @param answered The objects answered already for the build (not asked again).
    /// @return Each object of the chain, outermost first, and whether the user said it only wraps; empty where
    /// nothing was asked or answered.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Optional<Map<String, Boolean>> ask(final ToolCall call,
                                              final ToolCallContext context,
                                              final Consent consent,
                                              final String action,
                                              final BuildRecords records,
                                              final String build,
                                              final Map<String, Object> result,
                                              final Set<String> answered) {
        final Map<String, Object> candidate = JsonValues.mapOrEmpty(result.get(DraftMapping.WRAPPER_CANDIDATE));
        if (!asks(context, build, candidate, answered)) {
            return Optional.empty();
        }
        final String table = table(candidate);
        if (!ShownAgain.shownInChat(call, context.formTitled("Wrapper field"), table)) {
            // The call asking, kept with the table's mark: made again with the answer, however long the user takes,
            // the table is in view for it still.
            final String digest = digest(build, table);
            final Map<String, Object> mark = shownMark(records, build, digest);
            if (mark != null && call.id() != null && !call.id().equals(mark.get(ASKED_BY))) {
                remember(records, build, SHOWN, mark(digest, ((Number) mark.get(AT)).longValue(), call.id()));
            }
        }
        // The message refers to the table; the short prompt is the answer's heading, so neither is cut off.
        final List<String> options = options(candidate);
        final Optional<String> chosen = consent.choose(call, context.formTitled("Wrapper field"), action,
                question(candidate), options,
                prompt(candidate));
        if (chosen.isEmpty()) {
            return Optional.empty();
        }
        // The options run from the whole chain wrapping down to none: the chosen one's wrappers are the chain's
        // first so many.
        final List<String> chain = chain(candidate);
        final int wrapping = chain.size() - options.indexOf(chosen.get());
        final Map<String, Boolean> said = new LinkedHashMap<>();
        for (int i = 0; i < chain.size(); i++) {
            said.put(chain.get(i), i < wrapping);
        }
        final Map<String, Boolean> all = kept(records, build);
        all.putAll(said);
        remember(records, build, CHOICE, new LinkedHashMap<>(all));
        return Optional.of(said);
    }

    /// Says, in the draft's notes, an object the draft found that the user hasn't answered of (no form here, or no
    /// build): the agent asks, and sends wrapper_fields with `changes=` on a yes.
    ///
    /// @param result   The draft's result, its [DraftMapping#WRAPPER_CANDIDATE].
    /// @param answered The objects answered for the build.
    static void noted(final Map<String, Object> result, final Set<String> answered) {
        final Map<String, Object> candidate = JsonValues.mapOrEmpty(result.get(DraftMapping.WRAPPER_CANDIDATE));
        final List<String> chain = chain(candidate);
        if (!chain.isEmpty() && chain.stream().noneMatch(answered::contains)) {
            note(result, candidate);
        }
    }

    /// @param candidate The draft's [DraftMapping#WRAPPER_CANDIDATE].
    /// @return The form's message, in plain words for the user, short: the outermost object's share of the fields,
    /// the rest (each inner object's share, what the answer changes and why it matters) in the table before it
    /// (decided by the user 2026-12-17: form wording short, supporting detail in the chat before the form).
    static String question(final Map<String, Object> candidate) {
        final String held = "The field " + shown(candidate, 0) + " contains " + candidate.get("holds") + " of the "
                            + "records' " + candidate.get("fields") + " fields";
        final List<String> inner = shownChain(candidate);
        return held + (inner.size() == 1
                ? ""
                : ", some inside " + joined(inner.subList(1, inner.size()))) + ". The names each answer gives are "
                                                                              + "shown above.";
    }

    // What the table says above its rows: each inner object's share of the fields, how the answer names them, and
    // why it matters.
    private static String tableSaid(final Map<String, Object> candidate) {
        final String object = shown(candidate, 0);
        final String why = " These names also become the index's field names, so they are hard to change once the "
                           + "feed is promoted.";
        final List<String> chain = chain(candidate);
        if (chain.size() == 1) {
            return "If " + object + " only wraps the source's own fields, its fields' Data elements are named "
                   + "without " + object + "." + why;
        }
        final List<Object> holds = JsonValues.listOrEmpty(candidate.get("chain_holds"));
        final List<String> inside = new ArrayList<>();
        for (int i = 1; i < chain.size(); i++) {
            inside.add(shown(candidate, i) + " inside " + shown(candidate, i - 1) + " contains " + (i < holds.size()
                    ? holds.get(i)
                    : "some"));
        }
        final String others = inside.size() == 1
                ? inside.getFirst()
                : String.join(", ", inside.subList(0, inside.size() - 1)) + ", and " + inside.getLast();
        return capitalised(others) + ". Fields inside a wrapper you choose are named without it." + why;
    }

    private static String capitalised(final String text) {
        return text.isEmpty()
                ? text
                : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /// @param candidate The draft's [DraftMapping#WRAPPER_CANDIDATE].
    /// @return The table shown in the chat before the form: a heading line, then each example field named with
    /// each choice (for one object, with and without it).
    static String table(final Map<String, Object> candidate) {
        final String object = shown(candidate, 0);
        final StringBuilder out = new StringBuilder()
                .append("Data element names for the fields inside ").append(object).append(":\n\n")
                .append(tableSaid(candidate)).append("\n\n");
        final List<String> chain = chain(candidate);
        final List<String> shown = shownChain(candidate);
        // Decided by the user 2026-12-07: the columns in the order of the form's options, the whole chain left out
        // first, then one wrapper fewer each, then the name that follows the original path.
        out.append("| Field |");
        for (int wrapping = chain.size(); wrapping >= 1; wrapping--) {
            out.append(" Name without ").append(joined(shown.subList(0, wrapping))).append(" |");
        }
        out.append(" Follows original |\n|---|").append("---|".repeat(chain.size() + 1)).append("\n");
        for (final Map<String, Object> example : JsonValues.maps(candidate.get("examples"))) {
            final List<String> names = names(example, chain.size());
            out.append("| ").append(CatalogueTables.cell(String.valueOf(example.get("field")))).append(" |");
            names.forEach(name -> out.append(" ").append(CatalogueTables.cell(name)).append(" |"));
            out.append("\n");
        }
        return out.toString().stripTrailing();
    }

    /// @param candidate The draft's [DraftMapping#WRAPPER_CANDIDATE].
    /// @return The form's short prompt, its answer's heading.
    static String prompt(final Map<String, Object> candidate) {
        return chain(candidate).size() == 1
                ? prompt(String.valueOf(candidate.get("object")))
                : "Which of these only wrap the source's own fields?";
    }

    /// @param candidate The draft's [DraftMapping#WRAPPER_CANDIDATE].
    /// @return The form's options: for one object, yes or no; for a chain, from the whole chain wrapping down to
    /// the outermost only, then neither (an inner object only wraps inside the ones around it).
    static List<String> options(final Map<String, Object> candidate) {
        final List<String> chain = chain(candidate);
        if (chain.size() == 1) {
            final String object = chain.getFirst();
            return List.of(yes(object), no(object));
        }
        final List<String> shown = shownChain(candidate);
        final List<String> out = new ArrayList<>();
        for (int wrapping = chain.size(); wrapping >= 1; wrapping--) {
            out.add(wrapping == chain.size()
                    ? joined(shown)
                    : joined(shown.subList(0, wrapping)) + " only");
        }
        out.add("Neither");
        return List.copyOf(out);
    }

    /// @param object The object.
    /// @return The form's short prompt, its answer's heading.
    static String prompt(final String object) {
        return "Does the field " + ToolText.repr(object) + " only wrap the source's own fields?";
    }

    /// @param object The object.
    /// @return The answer naming the object's keys from below it.
    static String yes(final String object) {
        return "Yes, name them without " + ToolText.repr(object);
    }

    /// @param object The object.
    /// @return The answer keeping the object in its keys' Names.
    static String no(final String object) {
        return "No, keep " + ToolText.repr(object) + " in their names";
    }

    // Whether the user is asked of the candidate: an object not answered for the build, in a build with forms.
    private static boolean asks(final ToolCallContext context,
                                final String build,
                                final Map<String, Object> candidate,
                                final Set<String> answered) {
        final List<String> chain = chain(candidate);
        return !chain.isEmpty() && chain.stream().noneMatch(answered::contains) && NullSafe.isNonBlankString(build)
               && context.userQuestions().canAsk();
    }

    // The chain's objects, outermost first: the one object where the draft gave no chain.
    private static List<String> chain(final Map<String, Object> candidate) {
        final List<String> chain = JsonValues.strings(candidate.get("chain"));
        if (!chain.isEmpty()) {
            return chain;
        }
        return candidate.get("object") instanceof final String object && !object.isEmpty()
                ? List.of(object)
                : List.of();
    }

    // An object of the chain as the user is shown it: the outermost by its path, those inside by their own key.
    private static String shown(final Map<String, Object> candidate, final int index) {
        final String path = chain(candidate).get(index);
        return ToolText.repr(index == 0
                ? path
                : JsonFieldNames.keys(path).getLast());
    }

    private static List<String> shownChain(final Map<String, Object> candidate) {
        final List<String> out = new ArrayList<>();
        for (int i = 0; i < chain(candidate).size(); i++) {
            out.add(shown(candidate, i));
        }
        return out;
    }

    // "a", "a and b", "a, b and c".
    private static String joined(final List<String> items) {
        return items.size() < 2
                ? String.join("", items)
                : String.join(", ", items.subList(0, items.size() - 1)) + " and " + items.getLast();
    }

    // An example's Names, one per choice and as now last; a draft's example with only below and whole gives those.
    private static List<String> names(final Map<String, Object> example, final int chained) {
        final List<String> names = JsonValues.strings(example.get("names"));
        return names.size() == chained + 1
                ? names
                : List.of(String.valueOf(example.get("below")), String.valueOf(example.get("whole")));
    }

    // The table's digest: the same build and table are the same showing.
    private static String digest(final String build, final String table) {
        return Consent.reviewId(build + "\n" + table);
    }

    // The build's mark of the table shown, where it is this table's; else null.
    private static Map<String, Object> shownMark(final BuildRecords records, final String build, final String digest) {
        try {
            final Map<String, Object> mark = records.draftChoice(build, SHOWN).map(JsonValues::mapOrEmpty)
                    .orElse(Map.of());
            return digest.equals(mark.get(DIGEST)) && mark.get(AT) instanceof Number
                    ? mark
                    : null;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s {}: {}", build, SHOWN, e.getMessage()));
            return null;
        }
    }

    private static Map<String, Object> mark(final String digest, final long at, final String askedBy) {
        final Map<String, Object> mark = new LinkedHashMap<>();
        mark.put(DIGEST, digest);
        mark.put(AT, at);
        if (askedBy != null) {
            mark.put(ASKED_BY, askedBy);
        }
        return mark;
    }

    private static void remember(final BuildRecords records, final String build, final String key, final Object value) {
        try {
            records.rememberDraftChoice(build, key, value);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't keep {} in build {}'s record: {}", key, build,
                    e.getMessage()), e);
        }
    }

    // The agent asks the user (no form here): on a yes, wrapper_fields sent with changes= renames the Data.
    private static void note(final Map<String, Object> result, final Map<String, Object> candidate) {
        final String object = candidate.get("object") instanceof final String name
                ? name
                : "";
        final List<Object> notes = new ArrayList<>(NullSafe.list((List<?>) result.get("notes")));
        final List<String> chain = chain(candidate);
        if (chain.size() == 1) {
            notes.add(said(candidate) + " Ask the user if it only wraps the source's own fields; if so, send "
                      + "wrapper_fields: [" + ToolText.repr(object) + "] in changes=, and its keys' Data are named "
                      + "from below it: " + examples(candidate) + ".");
        } else {
            notes.add(chainSaid(candidate) + " Ask the user which of them only wrap the source's own fields: "
                      + String.join(", ", options(candidate)) + " (one inside wraps only inside those around it). "
                      + "Send the ones they choose, outermost first, as wrapper_fields in changes= (all: "
                      + chain.stream().map(ToolText::repr).toList() + "; none: send nothing), and their keys' Data "
                      + "are named from below the innermost chosen: " + chainExamples(candidate) + ".");
        }
        result.put("notes", notes);
    }

    // Each object of the chain and the fields it holds, by its path, for the agent.
    private static String chainSaid(final Map<String, Object> candidate) {
        final List<String> chain = chain(candidate);
        final List<Object> holds = JsonValues.listOrEmpty(candidate.get("chain_holds"));
        final List<String> each = new ArrayList<>();
        for (int i = 0; i < chain.size(); i++) {
            each.add(ToolText.repr(chain.get(i)) + " " + (i < holds.size()
                    ? holds.get(i)
                    : "some"));
        }
        return "A chain of objects, each inside the one before, holds most of the records' " + candidate.get("fields")
               + " fields: " + String.join(", ", each) + ".";
    }

    // Each example named with each choice, for the agent: "a as A (choice), B (choice) rather than C".
    private static String chainExamples(final Map<String, Object> candidate) {
        final List<String> options = options(candidate);
        final int chained = chain(candidate).size();
        final List<String> said = new ArrayList<>();
        for (final Map<String, Object> example : JsonValues.maps(candidate.get("examples"))) {
            final List<String> names = names(example, chained);
            if (names.size() != chained + 1) {
                continue;
            }
            final List<String> named = new ArrayList<>();
            for (int i = 0; i < chained; i++) {
                named.add(names.get(i) + " (" + options.get(i) + ")");
            }
            said.add(example.get("field") + " as " + String.join(" or ", named) + " rather than " + names.getLast());
        }
        return String.join("; ", said);
    }

    private static String said(final Map<String, Object> candidate) {
        return ToolText.repr(String.valueOf(candidate.get("object"))) + " holds " + candidate.get("holds")
               + " of the records' " + candidate.get("fields") + " fields.";
    }

    private static String examples(final Map<String, Object> candidate) {
        final List<String> said = new ArrayList<>();
        for (final Map<String, Object> example : JsonValues.maps(candidate.get("examples"))) {
            said.add(example.get("field") + " as " + example.get("below") + " rather than " + example.get("whole"));
        }
        return String.join(", ", said);
    }
}
