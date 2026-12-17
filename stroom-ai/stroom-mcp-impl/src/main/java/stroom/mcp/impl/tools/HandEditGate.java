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

import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.generation.CodeDiff;
import stroom.ai.impl.tools.generation.HandEdits;
import stroom.ai.impl.tools.generation.XsltReader;
import stroom.ai.impl.tools.generation.XsltReading;
import stroom.ai.impl.tools.validation.XsltVersionHistory;
import stroom.pipeline.shared.XsltDoc;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// Keeps an edit made by hand in Stroom's editor since the tools saved an XSLT: new code that undoes it is refused,
/// saying what it changed, so it can be carried into the mapping or plan; where the agent's change changes a field the
/// edit changed too, the user decides whether to keep their edit or use the proposed field.
@Singleton
class HandEditGate {

    /// The action the questions are asked for.
    static final String ACTION = "hand_edit";
    /// Keep the user's edit of a field.
    static final String KEEP = "Keep my hand edit";
    /// Use the field the change proposes.
    static final String OVERWRITE = "Use the proposed field";
    /// Overwrite the XSLT with the change, every hand edit dropped.
    static final String OVERWRITE_ALL = "Overwrite the XSLT with the change";
    /// Decide field by field.
    static final String PER_FIELD = "Decide field by field";
    /// How each kind of kept mapping or plan takes a hand edit.
    static final Map<String, String> CARRY = Map.of(
            KeptMapping.TRANSLATION, "carry it into the mapping: rebuild_mapping uuid='{uuid}' stream_ids=<the "
                                     + "sample streams> reads it from the XSLT, proven on the sample (or "
                                     + "build_translation_xslt changes=)",
            "index", "carry it into the index plan: a field the edit added as a field of index_plan (its name, type, "
                     + "and source: the XPath it reads, from the Event), one it removed left out, a source it changed "
                     + "changed",
            "cef", "carry it into the CEF plan (overrides), as the edit made it");
    /// The most answers remembered: the least recently used are forgotten first.
    static final int MAX_REMEMBERED = 10_000;
    /// The most clashing fields the first question names; the rest are counted (seen: a wide mapping, every field
    /// named, made a question too long for a form).
    static final int MAX_NAMED = 5;
    /// The most characters of a hand edit, or a field's definition, a question quotes.
    static final int MAX_QUOTED = 150;

    private final KeptCode keptCode;
    private final Consent consent;
    private final Map<String, Map<String, String>> remembered = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(final Map.Entry<String, Map<String, String>> eldest) {
                    return size() > MAX_REMEMBERED;
                }
            });

    /// @param keptCode What the XSLT's kept mapping or plan generates now.
    /// @param consent  Asks the user about fields both changed.
    @Inject
    HandEditGate(final KeptCode keptCode, final Consent consent) {
        this.keptCode = keptCode;
        this.consent = consent;
    }

    /// @param kind A kind of kept mapping or plan, or null.
    /// @param uuid The XSLT's UUID.
    /// @return How to carry a hand edit into it.
    static String carry(final String kind, final String uuid) {
        return CARRY.getOrDefault(NullSafe.string(kind), "write code that keeps it").replace("{uuid}",
                NullSafe.string(uuid));
    }

    /// Whether new code may be saved over the XSLT as it is now.
    ///
    /// @param call    The call, whose id tells its forms apart.
    /// @param context The call's context.
    /// @param doc     The XSLT as it is now.
    /// @param code    The new code.
    /// @param kind    The kind of mapping or plan the new code is from, or null: to tell which of its fields the
    ///                agent's change touches that the edit touched too, which the user decides.
    /// @param payload That mapping or plan, or null.
    /// @param choices The user's answers from a `needs_guidance` reply (`*` or a field: `keep`, `overwrite` or
    ///                `per_field`), or null.
    /// @return Empty when the new code keeps the edit (or there was none), or the user said to overwrite what it
    /// undoes; otherwise the question to return.
    /// @throws ToolRefusal saying what to carry, when the new code undoes the edit.
    Optional<Map<String, Object>> check(final ToolCall call,
                                        final ToolCallContext context,
                                        final XsltDoc doc,
                                        final String code,
                                        final String kind,
                                        final Map<String, Object> payload,
                                        final Map<String, String> choices) {
        final String current = NullSafe.string(doc.getData());
        if (!Optional.of(false).equals(XsltVersionHistory.untouched(doc.getDescription(), current))) {
            // As the tools saved it, or saved before they recorded what (no edit to tell).
            return Optional.empty();
        }
        final Optional<KeptMapping.Kept> kept = KeptMapping.readMapping(doc.getDescription());
        final String base = kept.flatMap(keptCode::keptCode).orElse(null);
        final List<HandEdits.Undone> items = HandEdits.undone(base, current, code);
        if (items.isEmpty()) {
            return Optional.empty();
        }
        final String by = NullSafe.isNonBlankString(doc.getUpdateUser())
                ? " (by " + doc.getUpdateUser() + ")"
                : "";
        final Map<String, HandEdits.Collision> clashes = kept.isPresent() && kept.get().kind().equals(kind)
                ? HandEdits.collisions(kind, kept.get().payload(), payload, items)
                : Map.of();
        final Map<String, String> decided = remembered(context.session(), doc.getUuid(), current);
        NullSafe.map(choices).forEach((label, choice) -> {
            if (clashes.containsKey(label) || "*".equals(label)) {
                decided.put(label, choice);
            }
        });
        // One question first (asked for by the user): overwrite the XSLT with the change, every hand edit dropped,
        // or decide field by field. Answered per field already, it isn't asked.
        String upfront = null;
        if (!clashes.isEmpty() && !decided.containsKey("*")
            && !copied(decided).keySet().containsAll(clashes.keySet())) {
            upfront = upfrontQuestion(doc, by, items, clashes);
            final Optional<String> chosen = consent.choose(call, context.formTitled("Hand-edited XSLT"), ACTION,
                    shownFirst(call, context, upfrontDetail(doc, by, items, clashes), upfrontShort(doc, by, clashes),
                            upfront),
                    List.of(OVERWRITE_ALL, PER_FIELD), "XSLT '" + doc.getName() + "', edited by hand: overwrite it, "
                                                       + "or decide field by field?");
            if (chosen.isPresent()) {
                decided.put("*", OVERWRITE_ALL.equals(chosen.get())
                        ? "overwrite"
                        : "per_field");
                upfront = null;
            }
        }
        if ("overwrite".equals(decided.get("*"))) {
            return Optional.empty();
        }
        final List<Map<String, Object>> asked = new ArrayList<>();
        for (final Map.Entry<String, HandEdits.Collision> clash : clashes.entrySet()) {
            final String label = clash.getKey();
            if (decided.containsKey(label)) {
                continue;
            }
            final String question = fieldQuestion(doc, by, label, clash.getValue());
            // Unanswered up front (no form): the per-field questions go to the agent with it, for one round in the
            // chat.
            final Optional<String> chosen = upfront != null
                    ? Optional.empty()
                    : consent.choose(call, context.formTitled("Hand-edited XSLT"), ACTION, shownFirst(call, context,
                            fieldDetail(doc, by, label, clash.getValue()), fieldShort(doc, label), question),
                            List.of(KEEP,
                            OVERWRITE),
                            label + ", edited by hand: keep your edit, or use the proposed one?");
            if (chosen.isEmpty()) {
                final Map<String, Object> options = new LinkedHashMap<>();
                options.put("keep", KEEP);
                options.put("overwrite", OVERWRITE);
                final Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("field", label);
                entry.put("question", question);
                entry.put("options", options);
                asked.add(entry);
            } else {
                decided.put(label, KEEP.equals(chosen.get())
                        ? "keep"
                        : "overwrite");
            }
        }
        if (!asked.isEmpty()) {
            return Optional.of(guidance(upfront, asked));
        }
        final List<String> overwritten = copied(decided).entrySet().stream()
                .filter(entry -> "overwrite".equals(entry.getValue()) && clashes.containsKey(entry.getKey()))
                .map(Map.Entry::getKey)
                .toList();
        final List<HandEdits.Undone> left = items.stream()
                .filter(item -> overwritten.stream().noneMatch(label -> clashes.get(label).undone().contains(item)))
                .toList();
        if (left.isEmpty()) {
            return Optional.empty();
        }
        throw new ToolRefusal(refusal(doc, by, kept.orElse(null), base, current, left, decided, clashes));
    }

    private static String upfrontQuestion(final XsltDoc doc,
                                          final String by,
                                          final List<HandEdits.Undone> items,
                                          final Map<String, HandEdits.Collision> clashes) {
        final Set<String> all = new HashSet<>();
        items.forEach(item -> all.add(item.toString()));
        clashes.values().forEach(clash -> clash.undone().forEach(item -> all.remove(item.toString())));
        final int others = all.size();
        return "XSLT '" + doc.getName() + "' was edited by hand in Stroom" + by + ", and the agent's change changes "
               + clashes.size() + " field" + plural(clashes.size()) + " the edit changed too: "
               + named(List.copyOf(clashes.keySet()))
               + (others > 0
                ? " (the edit changed " + others + " other thing" + plural(others) + " as well)"
                : "")
               + ". Overwrite the XSLT with the change, dropping your hand edits, or decide field by field?";
    }

    // A form's message: short in Stroom AI's chat, its detail (the edits and the values) shown right above it
    // (decided by the user 2026-12-17: form wording short, supporting detail in the chat before the form); the long
    // one elsewhere.
    private static String shownFirst(final ToolCall call,
                                     final ToolCallContext context,
                                     final String detail,
                                     final String shortQuestion,
                                     final String longQuestion) {
        return ShownAgain.asking(call, context, null, null, null, detail, 0L, "", shortQuestion, longQuestion)
                .message();
    }

    /// @param doc     The XSLT.
    /// @param by      Who edited it, as ` (by user)`, or empty.
    /// @param clashes The fields both the hand edit and the change change.
    /// @return The short upfront question, the fields shown above it ([#upfrontDetail]).
    static String upfrontShort(final XsltDoc doc, final String by, final Map<String, HandEdits.Collision> clashes) {
        return "XSLT '" + doc.getName() + "' was edited by hand in Stroom" + by + ", and the proposed change changes "
               + clashes.size() + " field" + plural(clashes.size()) + " the edit changed too (listed above). "
               + "Overwrite your hand edits, or decide field by field?";
    }

    /// @param doc     The XSLT.
    /// @param by      Who edited it, as ` (by user)`, or empty.
    /// @param items   What the hand edit changed.
    /// @param clashes The fields both the hand edit and the change change.
    /// @return What the upfront question is about, shown before it: each field and its edits, and how many other
    /// things the edit changed.
    static String upfrontDetail(final XsltDoc doc,
                                final String by,
                                final List<HandEdits.Undone> items,
                                final Map<String, HandEdits.Collision> clashes) {
        final Set<String> all = new HashSet<>();
        items.forEach(item -> all.add(item.toString()));
        clashes.values().forEach(clash -> clash.undone().forEach(item -> all.remove(item.toString())));
        final StringBuilder sb = new StringBuilder("Fields of XSLT '" + doc.getName() + "' edited by hand in Stroom"
                                                   + by + " that the proposed change changes too:\n");
        clashes.forEach((label, clash) -> sb.append("\n- ").append(label).append(": ").append(edits(clash.undone())));
        if (!all.isEmpty()) {
            sb.append("\n\nThe edit changed ").append(all.size()).append(" other thing").append(plural(all.size()))
                    .append(" as well.");
        }
        return sb.toString();
    }

    /// @param doc   The XSLT.
    /// @param label The field.
    /// @return The short question asked of a field, its edits and the values shown above it ([#fieldDetail]).
    static String fieldShort(final XsltDoc doc, final String label) {
        return "XSLT '" + doc.getName() + "', field " + label + ": edited by hand, and the proposed change differs "
               + "(shown above). Keep your hand edit, or use the proposed field?";
    }

    /// @param doc   The XSLT.
    /// @param by    Who edited it, as ` (by user)`, or empty.
    /// @param label The field.
    /// @param clash What the hand edit and the change do to it.
    /// @return What the field's question is about, shown before it: the edits, the value proposed and the plan's.
    static String fieldDetail(final XsltDoc doc,
                              final String by,
                              final String label,
                              final HandEdits.Collision clash) {
        final String old = oneLine(clash.had());
        final String proposed = oneLine(clash.proposes());
        return "XSLT '" + doc.getName() + "', field " + label + ", edited by hand in Stroom" + by + ":\n\n"
               + "- Your edit: " + edits(clash.undone()) + "\n"
               + "- Proposed: " + (NullSafe.isNonEmptyString(proposed)
                ? proposed
                : "the field removed")
               + (NullSafe.isNonEmptyString(old) && NullSafe.isNonEmptyString(proposed)
                ? "\n- The plan had: " + old
                : "");
    }

    // What a hand edit did, each part on one line, joined.
    private static String edits(final List<HandEdits.Undone> undone) {
        final List<String> edits = new ArrayList<>();
        for (final HandEdits.Undone item : undone) {
            edits.add((item.again()
                    ? "took out"
                    : "added") + " " + oneLine(item.item()));
        }
        return String.join("; ", edits);
    }

    // Some code on one line; null for null.
    private static String oneLine(final String text) {
        return text == null
                ? null
                : text.replaceAll("\\s+", " ").strip();
    }

    private static String fieldQuestion(final XsltDoc doc,
                                        final String by,
                                        final String label,
                                        final HandEdits.Collision clash) {
        final List<String> edits = new ArrayList<>();
        for (final HandEdits.Undone item : clash.undone().subList(0, Math.min(3, clash.undone().size()))) {
            edits.add((item.again()
                    ? "took out"
                    : "added") + " " + quoted(item.item()));
        }
        final String old = quoted(clash.had());
        final String proposed = quoted(clash.proposes());
        return "XSLT '" + doc.getName() + "', field " + label + ": you edited it by hand in Stroom" + by + ", which "
               + String.join("; ", edits) + ". The agent's change "
               + (NullSafe.isNonEmptyString(proposed)
                ? "proposes " + proposed
                : "removes it")
               + (NullSafe.isNonEmptyString(old) && NullSafe.isNonEmptyString(proposed)
                ? " (the plan had " + old + ")"
                : "")
               + ". Keep your hand edit, or use the proposed field?";
    }

    private static Map<String, Object> guidance(final String upfront, final List<Map<String, Object>> asked) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "needs_guidance");
        result.put("saved", null);
        if (upfront != null) {
            final Map<String, Object> options = new LinkedHashMap<>();
            options.put("overwrite", OVERWRITE_ALL);
            options.put("per_field", PER_FIELD);
            final Map<String, Object> question = new LinkedHashMap<>();
            question.put("question", upfront);
            question.put("options", options);
            result.put("hand_edit", question);
        }
        result.put("hand_edit_collisions", asked);
        result.put("hint", "Not saved: the user edited these fields by hand since the server saved the XSLT, and your "
                           + "change changes them too. " + (upfront != null
                ? "Ask the user the hand_edit question first, exactly, offering both options. To overwrite: call "
                  + "again with the same arguments and hand_edit_choices={'*': 'overwrite'}. Field by field: ask "
                  + "each of the hand_edit_collisions questions too, "
                : "Ask the user each question exactly, offering both options, ")
                           + "then call again with the same arguments and hand_edit_choices={field: 'keep' or "
                           + "'overwrite'}. Don't choose for them.");
        return result;
    }

    private static String refusal(final XsltDoc doc,
                                  final String by,
                                  final KeptMapping.Kept kept,
                                  final String base,
                                  final String current,
                                  final List<HandEdits.Undone> left,
                                  final Map<String, String> decided,
                                  final Map<String, HandEdits.Collision> clashes) {
        final List<String> unexpressible = kept != null && KeptMapping.TRANSLATION.equals(kept.kind())
                ? unexpressible(current)
                : List.of();
        // An edit no mapping can hold (seen: an xsl:iterate making users distinct by login name): carrying it into
        // the mapping, as asked otherwise, can't be done, so the choices left are said instead.
        final String carry = unexpressible.isEmpty()
                ? carry(kept == null
                        ? null
                        : kept.kind(), doc.getUuid())
                : "say that the edit uses what no mapping can hold (" + String.join("; ",
                        unexpressible.subList(0, Math.min(3, unexpressible.size()))) + "), so it can't be carried "
                  + "into the mapping: the choice is the user's, to keep the XSLT as it is (and make no generated "
                  + "change to it), or to drop the edit with this change";
        final List<String> keptFields = copied(decided).entrySet().stream()
                .filter(entry -> "keep".equals(entry.getValue()) && clashes.containsKey(entry.getKey()))
                .map(Map.Entry::getKey)
                .toList();
        final String shown = kept != null && NullSafe.isNonEmptyString(base)
                ? " What the edit changed (- what its " + (KeptMapping.TRANSLATION.equals(kept.kind())
                ? "mapping"
                : kept.kind() + " plan") + " generates, + the XSLT): " + String.join(" | ",
                CodeDiff.diff(base, current)) + "."
                : "";
        final String one = keptFields.size() == 1
                ? "it"
                : "them";
        final String keeps = keptFields.isEmpty()
                ? ""
                : " The user keeps their edit of " + String.join(", ", keptFields) + ": leave your change to " + one
                  + " out, and make " + one + " as the edit has " + one + ".";
        final List<String> said = left.subList(0, Math.min(8, left.size())).stream()
                .map(HandEdits.Undone::toString)
                .toList();
        return "Not saved: XSLT '" + doc.getName() + "' was edited by hand since the server saved it" + by + ", and "
               + "this code undoes the edit: it " + String.join("; ", said) + "." + shown + keeps + " Tell the user, "
               + "and " + carry + "; then save again. Only if the user says to drop their edit: "
               + "discard_hand_edit=true.";
    }

    // What in the XSLT's events the reader can't read back, so no mapping can hold: a construct the generator
    // doesn't write (xsl:iterate, say). None when it can't be read at all (another layout), which carrying says.
    static List<String> unexpressible(final String code) {
        try {
            final XsltReading reading = XsltReader.read(code);
            return reading.rules().stream()
                    .flatMap(rule -> rule.lost().stream())
                    .distinct()
                    .toList();
        } catch (final RuntimeException e) {
            return List.of();
        }
    }

    // The user's answers for this XSLT as it is now, kept for the session: asked once, however many calls.
    private Map<String, String> remembered(final ToolSession session, final String uuid, final String current) {
        final String key = (session == null
                ? "-"
                : session.kind() + ":" + session.id()) + "\n" + uuid + "\n"
                           + XsltCode.sha256(current).substring(0, 16);
        return remembered.computeIfAbsent(key, ignored -> Collections.synchronizedMap(new LinkedHashMap<>()));
    }

    /// @param decided The user's answers for an XSLT (a synchronised map another call may change at once).
    /// @return A copy, taken under the map's lock, to iterate: iterating it unlocked could fail or miss an answer.
    static Map<String, String> copied(final Map<String, String> decided) {
        synchronized (decided) {
            return new LinkedHashMap<>(decided);
        }
    }

    /// @param labels The clashing fields.
    /// @return The first few ([#MAX_NAMED]) by name, and how many others.
    static String named(final List<String> labels) {
        final String first = String.join(", ", labels.subList(0, Math.min(MAX_NAMED, labels.size())));
        final int others = labels.size() - MAX_NAMED;
        return others > 0
                ? first + " and " + others + " other" + plural(others)
                : first;
    }

    /// @param text Some code, or a field's definition, or null.
    /// @return It on one line, cut short ([#MAX_QUOTED]), as a question quotes it; null for null.
    static String quoted(final String text) {
        return text == null
                ? null
                : Consent.heading(text.replaceAll("\\s+", " "), MAX_QUOTED);
    }

    private static String plural(final int count) {
        return count > 1
                ? "s"
                : "";
    }
}
