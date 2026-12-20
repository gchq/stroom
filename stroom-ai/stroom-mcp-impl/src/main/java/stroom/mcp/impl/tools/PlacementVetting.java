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

import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The review's vetting of the focused look's placements before they are applied (decided by the user 2026-12-20):
/// each kept, put to the user to check, or rejected. Measured on 82 placements of chat 246's records, judged with
/// their maps and values: placed with no vetting, 26 were doubtful or wrong; asked plainly, Haiku stopped 9 to 13 of
/// the 21 the judge was sure of (three runs), losing 0 or 1 of 44 right ones, the rest of those it doubted put to
/// the user. The review's own pass, asked for moves, had raised none of them.
final class PlacementVetting {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(PlacementVetting.class);

    static final String SYSTEM = "You vet placements of a log source's fields into the GCHQ event-logging XML "
                                 + "schema: Event/EventDetail with one action element whose children say who acted, "
                                 + "on what, and the outcome; paths are below the action element. Another model "
                                 + "proposed these placements. For each, decide: \"keep\" where the field's values "
                                 + "are clearly what that element means for this event; \"check\" where it is "
                                 + "plausible but doubtful, for the user to confirm; \"reject\" where the element "
                                 + "means something else (a rejected field stays as Data, which loses nothing). "
                                 + "Answer with a JSON array and nothing else: [{\"id\": <id>, \"verdict\": "
                                 + "\"keep\"|\"check\"|\"reject\", \"reason\": <at most 20 words>}].";
    // The most placements one side call is asked about; more are asked in parallel calls.
    private static final int MOST_A_CALL = 25;
    private static final int MOST_ANSWER_TOKENS = 3_000;
    private static final int MOST_VALUES_SAID = 4;
    private static final int MOST_VALUE_CHARS = 120;
    private static final Pattern JSON_ARRAY = Pattern.compile("\\[[\\s\\S]*]");
    private static final SideCallCache<List<Map<String, Object>>> ASKED = new SideCallCache<>();

    private PlacementVetting() {
        // Static only.
    }

    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue the placements are for.
    /// @param check     Its check, for each field's values.
    /// @param proposed  By event type, the placements to vet, each `{path, field}` (and `map`).
    /// @return By event type, then path, the verdict on each placement answered; a placement with no verdict (an
    ///         unreadable or failed answer) is left out, and is applied as it was before vetting.
    static Map<String, Map<String, Verdict>> vetted(final ModelSideCalls sideCalls,
                                                    final String build,
                                                    final Catalogue catalogue,
                                                    final CatalogueCheckResult check,
                                                    final Map<String, List<Map<String, Object>>> proposed) {
        final Map<String, Map<String, Verdict>> out = new LinkedHashMap<>();
        if (sideCalls == null || !sideCalls.available() || proposed.isEmpty()) {
            return out;
        }
        final List<Asked> all = new ArrayList<>();
        proposed.forEach((typeId, placements) -> placements.forEach(placement ->
                all.add(new Asked(all.size() + 1, typeId, placement))));
        final List<List<Asked>> calls = new ArrayList<>();
        for (int from = 0; from < all.size(); from += MOST_A_CALL) {
            calls.add(all.subList(from, Math.min(all.size(), from + MOST_A_CALL)));
        }
        final List<Future<List<Map<String, Object>>>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (final List<Asked> one : calls) {
                final String question = question(one, catalogue, check);
                futures.add(pool.submit(() -> ASKED.get(sideCalls.via() + "\n" + build + "\n" + SYSTEM + "\n"
                                                        + question, key -> ask(sideCalls, question))));
            }
            for (int index = 0; index < calls.size(); index++) {
                try {
                    read(futures.get(index).get(FocusedLooks.WAIT_SECONDS, TimeUnit.SECONDS), calls.get(index),
                            out);
                } catch (final Exception e) {
                    LOGGER.debug("No vetting of {} placements: {}", calls.get(index).size(), e.getMessage());
                }
            }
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
                final List<String> values = values(check, typeId, SuggestedPlacements.fieldOf(one.placement()));
                if (!values.isEmpty()) {
                    out.append("; values: ").append(String.join(", ", values));
                }
                out.append('\n');
            }
            out.append('\n');
        });
        return out.toString().stripTrailing();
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

    private static List<Map<String, Object>> ask(final ModelSideCalls sideCalls, final String question) {
        final String text = sideCalls.ask(new ModelSideCalls.Question(SYSTEM, question, MOST_ANSWER_TOKENS)).text();
        final Matcher matcher = JSON_ARRAY.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        try {
            final List<?> answer = JsonUtil.readValue(matcher.group(), List.class);
            final List<Map<String, Object>> out = new ArrayList<>();
            for (final Object item : answer) {
                if (item instanceof final Map<?, ?> verdict) {
                    final Map<String, Object> copied = new LinkedHashMap<>();
                    verdict.forEach((key, value) -> copied.put(String.valueOf(key), value));
                    out.add(copied);
                }
            }
            return out;
        } catch (final RuntimeException e) {
            LOGGER.debug("Unreadable vetting: {}", e.getMessage());
            return null;
        }
    }

    // The verdicts answered, by event type and path; an id not asked, or a verdict not known, left out.
    private static void read(final List<Map<String, Object>> answer,
                             final List<Asked> asked,
                             final Map<String, Map<String, Verdict>> out) {
        if (answer == null) {
            return;
        }
        final Map<String, Asked> byId = new LinkedHashMap<>();
        asked.forEach(one -> byId.put(String.valueOf(one.id()), one));
        for (final Map<String, Object> item : answer) {
            final Asked one = byId.get(String.valueOf(item.get("id")).replaceAll("\\.0$", ""));
            final Kind kind = one == null
                    ? null
                    : Kind.of(item.get("verdict"));
            final Verdict verdict = kind == null
                    ? null
                    : new Verdict(kind, reason(item));
            if (verdict != null) {
                out.computeIfAbsent(one.typeId(), key -> new LinkedHashMap<>()).put(
                        String.valueOf(one.placement().get("path")), verdict);
            }
        }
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
