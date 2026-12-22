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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Placement;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

/// The review's vetting of the focused look's placements before they are applied: each kept, put to the user to
/// check, or rejected. Placed with no vetting, about a third of placements are doubtful or wrong, and the review's own
/// pass, asked for moves, raises none of them; asked plainly, a model stops about half of the clearly wrong ones while
/// losing almost none of the right ones, the rest of those it doubts put to the user.
final class PlacementVetting {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(PlacementVetting.class);

    static final String SYSTEM = "You vet placements of a log source's fields into the GCHQ event-logging XML "
                                 + "schema: Event/EventDetail with one action element whose children say who acted, "
                                 + "on what, and the outcome; paths are below the action element. Another model "
                                 + "proposed these placements. For each, decide: \"keep\" where the field's values "
                                 + "are clearly what that element means for this event; \"check\" where it is "
                                 + "plausible but doubtful, for the user to confirm; \"reject\" where the element "
                                 + "means something else (a rejected field stays as Data, which loses nothing). "
                                 + "Answer with one JSON object and nothing else, a verdict for every id: "
                                 + "{\"verdicts\": [{\"id\": <id>, \"verdict\": \"keep\"|\"check\"|\"reject\", "
                                 + "\"reason\": <at most 20 words>}]}. " + FocusedLooks.GROUP_MEMBERSHIP;
    /// The JSON schema of the answer [#SYSTEM] asks for.
    static final String SCHEMA = "{\"type\": \"object\", \"properties\": {\"verdicts\": {\"type\": \"array\", "
                                 + "\"items\": {\"type\": \"object\", \"properties\": {\"id\": {\"type\": "
                                 + "\"integer\"}, \"verdict\": {\"type\": \"string\", \"enum\": [\"keep\", "
                                 + "\"check\", \"reject\"]}, \"reason\": {\"type\": \"string\"}}, \"required\": "
                                 + "[\"id\", \"verdict\", \"reason\"], \"additionalProperties\": false}}}, "
                                 + "\"required\": [\"verdicts\"], \"additionalProperties\": false}";
    // What becomes of a placement given no verdict.
    private static final String HELD_BACK = "held back, not applied, except one that alone fills an element the "
                                            + "schema requires (applied, and put to the user to check).";
    // The most placements one side call is asked about; more are asked in parallel calls.
    private static final int MOST_A_CALL = 25;
    private static final int MOST_ANSWER_TOKENS = 3_000;
    private static final int MOST_VALUES_SAID = 4;
    private static final int MOST_VALUE_CHARS = 120;
    private static final SideCallCache<List<Map<String, Object>>> ASKED = new SideCallCache<>();

    private PlacementVetting() {
        // Static only.
    }

    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue the placements are for.
    /// @param check     Its check, for each field's values.
    /// @param proposed  By event type, the placements to vet, each `{path, field}` (and `map`).
    /// @return By event type, then path, the verdict on each placement answered; a placement with no verdict is
    ///         left out, and is not vetted.
    static Map<String, Map<String, Verdict>> vetted(final ModelSideCalls sideCalls,
                                                    final String build,
                                                    final Catalogue catalogue,
                                                    final CatalogueCheckResult check,
                                                    final Map<String, List<Map<String, Object>>> proposed) {
        return vetted(sideCalls, build, catalogue, check, proposed, new SideCallRun());
    }

    /// As [#vetted(ModelSideCalls, String, Catalogue, CatalogueCheckResult, Map)], within a tool call's side calls.
    ///
    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue the placements are for.
    /// @param check     Its check, for each field's values.
    /// @param proposed  By event type, the placements to vet, each `{path, field}` (and `map`).
    /// @param run       The tool call's side calls, where the placements given no verdict are counted: a call that
    ///                  couldn't be had, or an answer that left a placement out, gave an id not asked about or a
    ///                  verdict other than keep, check or reject.
    /// @return By event type, then path, the verdict on each placement answered; a placement with no verdict is
    ///         left out, and is not vetted (never taken as kept).
    static Map<String, Map<String, Verdict>> vetted(final ModelSideCalls sideCalls,
                                                    final String build,
                                                    final Catalogue catalogue,
                                                    final CatalogueCheckResult check,
                                                    final Map<String, List<Map<String, Object>>> proposed,
                                                    final SideCallRun run) {
        final Map<String, Map<String, Verdict>> out = new LinkedHashMap<>();
        if (sideCalls == null || !sideCalls.available() || proposed.isEmpty()) {
            return out;
        }
        final List<Asked> all = new ArrayList<>();
        proposed.forEach((typeId, placements) -> placements.forEach(placement ->
                all.add(new Asked(all.size() + 1, typeId, placement))));
        final Map<List<Asked>, Callable<List<Map<String, Object>>>> asks = new LinkedHashMap<>();
        for (int from = 0; from < all.size(); from += MOST_A_CALL) {
            final List<Asked> one = all.subList(from, Math.min(all.size(), from + MOST_A_CALL));
            final String question = question(one, catalogue, check);
            final Set<String> ids = one.stream().map(asked -> String.valueOf(asked.id())).collect(Collectors.toSet());
            // An answer giving a verdict on only some of its placements is used, never kept: the rest are asked
            // again next time rather than left unvetted for good.
            asks.put(one, () -> ASKED.get(sideCalls.via() + "\n" + build + "\n" + SYSTEM + "\n" + question,
                    key -> ask(sideCalls, question),
                    answer -> answered(answer, one).size() == ids.size()));
        }
        int failed = 0;
        int unanswered = 0;
        final List<String> why = new ArrayList<>();
        for (final Map.Entry<List<Asked>, SideCallRun.Answered<List<Map<String, Object>>>> entry
                : run.await(asks).entrySet()) {
            final List<Asked> asked = entry.getKey();
            if (entry.getValue().value() == null) {
                LOGGER.debug("No vetting of {} placements: {}", asked.size(), entry.getValue().failure());
                failed += asked.size();
                why.add(Objects.requireNonNullElse(entry.getValue().failure(), "no answer"));
                continue;
            }
            final Map<Asked, Verdict> answered = answered(entry.getValue().value(), asked);
            unanswered += asked.size() - answered.size();
            answered.forEach((one, verdict) -> out.computeIfAbsent(one.typeId(), key -> new LinkedHashMap<>())
                    .put(String.valueOf(one.placement().get("path")), verdict));
        }
        if (failed > 0) {
            run.note("The vetting couldn't be had for " + failed + " placement(s) (" + String.join("; ",
                    why.stream().distinct().toList()) + "): " + HELD_BACK);
        }
        if (unanswered > 0) {
            run.note("The vetting's answer gave no verdict on " + unanswered + " placement(s) (left out, an id not "
                     + "asked about, or a verdict other than keep, check or reject): " + HELD_BACK);
        }
        return out;
    }

    private static String reason(final Map<String, Object> item) {
        final Object reason = item.get("reason");
        return reason == null
                ? ""
                : String.valueOf(reason).strip();
    }

    // Each placement asked about under its event type, with its field's values as the check read them.
    static String question(final List<Asked> asked, final Catalogue catalogue, final CatalogueCheckResult check) {
        final Map<String, List<Asked>> byType = new LinkedHashMap<>();
        asked.forEach(one -> byType.computeIfAbsent(one.typeId(), key -> new ArrayList<>()).add(one));
        final StringBuilder out = new StringBuilder();
        byType.forEach((typeId, placements) -> {
            final EventType type = catalogue == null
                    ? null
                    : catalogue.eventType(typeId);
            out.append("Event type ").append(typeId);
            if (type != null) {
                out.append(" (action element ").append(type.eventDetail());
                if (type.title() != null) {
                    out.append("; ").append(type.title());
                }
                if (type.description() != null) {
                    out.append(": ").append(type.description());
                }
                out.append(')');
            }
            out.append(":\n");
            for (final Asked one : placements) {
                out.append("id ").append(one.id()).append(": ").append(one.placement().containsKey("value")
                        ? "fixed value " + one.placement().get("value") + " -> " + one.placement().get("path")
                        : "field " + SuggestedPlacements.said(one.placement()));
                if (one.placement().get("map") != null) {
                    out.append(" by the map ").append(JsonUtil.writeValueAsString(one.placement().get("map"), false));
                }
                final List<String> values = valuesOf(check, typeId, one.placement());
                if (!values.isEmpty()) {
                    out.append("; values: ").append(String.join(", ", values));
                }
                out.append('\n');
            }
            out.append('\n');
        });
        return out.toString().stripTrailing();
    }

    // A pair's own values (its list's run each pair's name and value together), a group's by each key it maps (its
    // array's run each item's keys together), else its field's or list's.
    private static List<String> valuesOf(final CatalogueCheckResult check,
                                         final String typeId,
                                         final Map<String, Object> placement) {
        if (placement.get(Placement.FOR_EACH) instanceof final Map<?, ?> forEach) {
            final List<String> byKey = new ArrayList<>();
            for (final Map<String, Object> field : JsonValues.maps(placement.get(Placement.FIELDS))) {
                final String key = ToolText.str(field.get(Placement.FIELD));
                final List<String> own = key == null
                        ? List.of()
                        : values(check, typeId, CatalogueCheckResult.Typing.itemKey(forEach.get("array"), key));
                if (!own.isEmpty()) {
                    byKey.add(key + ": " + String.join(", ", own));
                }
            }
            if (!byKey.isEmpty()) {
                return List.of(String.join("; ", byKey));
            }
        }
        if (placement.get(Placement.PAIR) instanceof final Map<?, ?> pair) {
            final List<String> own = values(check, typeId,
                    CatalogueCheckResult.Typing.pairKey(pair.get("list"), pair.get("name")));
            if (!own.isEmpty()) {
                return own;
            }
        }
        return values(check, typeId, SuggestedPlacements.fieldOf(placement));
    }

    private static List<String> values(final CatalogueCheckResult check, final String typeId, final String field) {
        final CatalogueCheckResult.Typing typing = check == null || check.typing() == null
                ? null
                : check.typing().get(typeId);
        if (typing == null || field == null) {
            return List.of();
        }
        final List<String> held = typing.values().get(field);
        if (held != null && !held.isEmpty()) {
            return held.stream().limit(MOST_VALUES_SAID).map(PlacementVetting::quoted).toList();
        }
        if (typing.toAccount() == null) {
            return List.of();
        }
        // A list: what its items hold (their keys, or its pairs' names), as the look was told it.
        final Optional<String> list = typing.toAccount().arrays().stream()
                .filter(line -> line.startsWith(field + ": "))
                .map(line -> line.substring(field.length() + 2).split(" — ", 2)[0])
                .findFirst();
        if (list.isPresent()) {
            return List.of(list.get());
        }
        // A field the check keeps no values of: its line as the look was told it (its count and an example).
        return typing.toAccount().data().stream()
                .filter(line -> line.startsWith(field + " ("))
                .map(line -> line.substring(field.length()).strip())
                .limit(1)
                .toList();
    }

    private static String quoted(final String value) {
        final String cut = value.length() > MOST_VALUE_CHARS
                ? value.substring(0, MOST_VALUE_CHARS) + "..."
                : value;
        return "'" + cut + "'";
    }

    // The verdicts: an answer that can't be read is asked once more, then a SideCallException (never kept).
    private static List<Map<String, Object>> ask(final ModelSideCalls sideCalls, final String question) {
        return sideCalls.askReadable(new ModelSideCalls.Question(SYSTEM, question, MOST_ANSWER_TOKENS, SCHEMA),
                PlacementVetting::read);
    }

    /// @param text The vetting's answer: `{"verdicts": [...]}`, or the list alone (as a model may answer without a
    ///             schema).
    /// @return Its verdicts, each an object; null where it can't be read.
    static List<Map<String, Object>> read(final String text) {
        final Map<String, Object> answer = SideCallJson.object(text);
        final List<?> verdicts = answer != null && answer.get("verdicts") instanceof final List<?> list
                ? list
                : SideCallJson.array(text);
        if (verdicts == null) {
            return null;
        }
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final Object item : verdicts) {
            if (item instanceof final Map<?, ?> verdict) {
                final Map<String, Object> copied = new LinkedHashMap<>();
                verdict.forEach((key, value) -> copied.put(String.valueOf(key), value));
                out.add(copied);
            }
        }
        return out;
    }

    // The verdict on each placement asked about that the answer gives one (its first, where it gives several): an id
    // not asked about, or a verdict not known, is none.
    private static Map<Asked, Verdict> answered(final List<Map<String, Object>> answer, final List<Asked> asked) {
        final Map<String, Asked> byId = new LinkedHashMap<>();
        asked.forEach(one -> byId.put(String.valueOf(one.id()), one));
        final Map<Asked, Verdict> out = new LinkedHashMap<>();
        for (final Map<String, Object> item : answer) {
            final Asked one = byId.get(String.valueOf(item.get("id")).strip().replaceAll("\\.0$", ""));
            final Kind kind = one == null
                    ? null
                    : Kind.of(item.get("verdict"));
            if (kind != null) {
                out.putIfAbsent(one, new Verdict(kind, reason(item)));
            }
        }
        return out;
    }


    // --------------------------------------------------------------------------------


    /// What the vetting decided of a placement.
    enum Kind {
        /// Applied.
        KEEP,
        /// Put to the user to check, not applied unless they keep it.
        CHECK,
        /// Not applied, said to the agent.
        REJECT;

        static Kind of(final Object said) {
            if (said == null) {
                return null;
            }
            for (final Kind kind : values()) {
                if (kind.name().equalsIgnoreCase(String.valueOf(said).strip())) {
                    return kind;
                }
            }
            return null;
        }

        String said() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /// A verdict on one placement.
    ///
    /// @param kind   Keep, check or reject.
    /// @param reason Why, in the side call's words.
    record Verdict(Kind kind, String reason) {

    }

    /// A placement asked about, by the id the question gives it.
    ///
    /// @param id        Its id in the question.
    /// @param typeId    Its event type.
    /// @param placement The placement.
    record Asked(int id, String typeId, Map<String, Object> placement) {

    }
}
