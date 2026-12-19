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
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Placement;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// A review of each drafted event type by a model alone, a side call each: its action element, each field's
/// placement or keeping, and what its meaning implies that nothing writes. Replayed over 24 eval runs' catalogues
/// (2026-12-19) it caught 14 of 14 group changes, 8 of 8 failure reasons and 134 of 146 results left out of the
/// outcome, with about one false flag in 30 right placements. Its confident moves of a field into a typed element are
/// applied for the agent ([SuggestedPlacements], decided by the user 2026-12-19); its other confident findings (a
/// change of action element, what nothing writes) are raised, never blocking.
final class FocusedJudge {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(FocusedJudge.class);

    // The most findings raised in one result, and of one event type: 75 to 80 a call buried the few that mattered
    // (eval arm JUDGE, 2026-12-19).
    private static final int MOST_FINDINGS = 30;
    private static final int MOST_A_TYPE = 4;
    private static final int MOST_REVIEW_TOKENS = 3_000;
    private static final int MOST_MAP_TOKENS = 800;
    private static final String HIGH = "high";
    private static final String DATA = "Data";
    private static final String SEP = " | ";
    private static final Pattern FIELD = Pattern.compile("^(.+?) \\((\\d+/\\d+.*)\\)$");
    private static final Pattern JSON_OBJECT = Pattern.compile("\\{[\\s\\S]*}");
    private static final SideCallCache<Map<?, ?>> JUDGED = new SideCallCache<>();
    private static final SideCallCache<Map<String, Object>> VALUE_MAPS = new SideCallCache<>();
    // By build and event type and field, the fill and example values the check said while the field was open; by
    // build and action element, its children. Kept for the reviews of the fields placed since.
    private static final Map<String, String> EXAMPLES = new ConcurrentHashMap<>();
    private static final Map<String, List<String>> ELEMENTS = new ConcurrentHashMap<>();
    private static final String SYSTEM = "You review how one event type of a log source was mapped into the "
            + "event-logging XML schema, after an agent drafted it. Check: whether the action element (EventDetail's "
            + "child) fits the event; each field's placement (a typed element, or kept as Data with a reason, or not "
            + "decided); and anything the event's meaning implies that nothing writes (e.g. an outcome). Flag only "
            + "what is wrong, with confidence high or medium. Answer with one JSON object and nothing else: "
            + "{\"action_element\": {\"verdict\": \"ok\" or \"change\", \"should_be\": \"...\", \"why\": "
            + "\"...\"}, \"fields\": [{\"field\": \"...\", \"should_be\": \"<path below the action element, or "
            + "Data>\", \"map\": {<value>: <the element's value>} where the element takes set values, \"why\": "
            + "\"...\", \"confidence\": \"high|medium\"}], \"missing\": [{\"path\": \"...\", "
            + "\"how\": \"a field, by a map, or a fixed value\", \"value\": \"<the fixed value, where it is one>\", "
            + "\"why\": \"...\", \"confidence\": \"high|medium\"}]}";
    private static final String OUTCOME_SUCCESS = "Outcome/Success";
    // The outcome elements the schema takes as true when omitted ("If omitted it is assumed that the event was
    // successful and was permitted").
    private static final Set<String> DEFAULT_TRUE = Set.of(OUTCOME_SUCCESS, "Outcome/Permitted");
    // A word saying an event failed, in an event type's name or the values its records are told by.
    private static final Pattern FAILURE_WORD = Pattern.compile("fail|deni|deny|reject|block|error",
            Pattern.CASE_INSENSITIVE);
    private static final String EVENT_DETAIL = "EventDetail";
    private static final String ACTION = "Action";
    private static final String VALUE_MAP_SYSTEM = "You map a log source field's values onto the values an "
            + "event-logging XML schema element takes. Use what the values mean (e.g. Success -> true, Failed -> "
            + "false). Answer with JSON only.";

    private FocusedJudge() {
    }

    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue checked.
    /// @param check     Its check.
    /// @param schema    The build's schema, its action elements said to the review; null where not known.
    /// @return The review's confident findings other than a move already applied: a change of action element (as a
    ///         question), what nothing writes, then moves into typed elements; empty with no model to call or none
    ///         found.
    static Optional<Map<String, Object>> of(final ModelSideCalls sideCalls,
                                            final String build,
                                            final Catalogue catalogue,
                                            final CatalogueCheckResult check,
                                            final EventSchema schema) {
        final List<String> findings = new ArrayList<>();
        judged(sideCalls, build, catalogue, check, schema).forEach((type, verdict) ->
                findings.addAll(findings(type, verdict)));
        if (findings.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("about", "Each drafted event type was reviewed by " + sideCalls.via() + ", one at a time. Its "
                         + "confident findings, to weigh: change what you agree with (placements, kept_as_data, "
                         + "event_detail); a finding you disagree with needs nothing. A change of action element "
                         + "is a question to weigh, not an instruction.");
        out.put("findings", findings.subList(0, Math.min(MOST_FINDINGS, findings.size())));
        return Optional.of(out);
    }

    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue checked.
    /// @param check     Its check.
    /// @param schema    The build's schema, its action elements said to the review; null where not known.
    /// @return By event type, the review's confident moves of a field into a typed element, each `{path, field}`
    ///         (and `map` where it gave one), the path below the action element: none to Data, none where the
    ///         field already goes, and none of a field the agent kept as Data (its own decision, an undo staying
    ///         undone).
    static Map<String, List<Map<String, Object>>> moves(final ModelSideCalls sideCalls,
                                                       final String build,
                                                       final Catalogue catalogue,
                                                       final CatalogueCheckResult check,
                                                       final EventSchema schema) {
        final Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        judged(sideCalls, build, catalogue, check, schema).forEach((type, verdict) -> {
            final Map<String, String> now = placedNow(type);
            for (final Map<?, ?> field : confidentFields(verdict)) {
                final String to = FocusedLooks.pathOf(field.get("should_be"));
                final String name = String.valueOf(field.get("field"));
                if (to.isBlank() || DATA.equalsIgnoreCase(to) || "null".equals(to) || to.equals(now.get(name))
                    || (type.keptAsData() != null && type.keptAsData().containsKey(name))) {
                    continue;
                }
                final Map<String, Object> placement = new LinkedHashMap<>();
                placement.put("path", to);
                placement.put("field", name);
                if (field.get("map") instanceof final Map<?, ?> map && !map.isEmpty()) {
                    // As text, as a placement takes them (a model answers true for "true").
                    final Map<String, String> asText = new LinkedHashMap<>();
                    map.forEach((from, value) -> asText.put(String.valueOf(from), String.valueOf(value)));
                    placement.put("map", asText);
                }
                out.computeIfAbsent(type.typeId(), key -> new ArrayList<>()).add(placement);
            }
        });
        return out;
    }

    /// The review's confident fixed true or false values for elements nothing writes (decided by the user
    /// 2026-12-20; seen in eval case 175: a failed logon's Outcome/Success, which the review said is false, never
    /// written, as only its moves were applied).
    ///
    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue checked.
    /// @param check     Its check.
    /// @param schema    The build's schema, its action elements said to the review; null where not known.
    /// @return By event type, each `{path, value}`, the path below the action element and the value true or false:
    ///         none where a placement already writes the path, nor an outcome where the type gives its own.
    static Map<String, List<Map<String, Object>>> fixedValues(final ModelSideCalls sideCalls,
                                                             final String build,
                                                             final Catalogue catalogue,
                                                             final CatalogueCheckResult check,
                                                             final EventSchema schema) {
        final Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        judged(sideCalls, build, catalogue, check, schema).forEach((type, verdict) -> {
            if (!(verdict.get("missing") instanceof final List<?> missing)) {
                return;
            }
            // Every path a placement writes, fixed values among them (one applied before isn't suggested again).
            final Set<String> written = new LinkedHashSet<>();
            type.placements().forEach(placement -> written.add(String.valueOf(placement.entry().get("path"))));
            if (type.success() != null && !type.success().isBlank()) {
                written.add(OUTCOME_SUCCESS);
            }
            for (final Object item : missing) {
                if (!(item instanceof final Map<?, ?> gap) || !HIGH.equals(gap.get("confidence"))) {
                    continue;
                }
                final String path = outcomePath(FocusedLooks.pathUnder(schema, type.eventDetail(), gap.get("path")));
                final String value = String.valueOf(gap.get("value")).strip().toLowerCase(Locale.ROOT);
                if (path.isBlank() || written.contains(path) || !("true".equals(value) || "false".equals(value))
                    || !outcomeSettled(type, path, value)) {
                    continue;
                }
                written.add(path);
                final Map<String, Object> placement = new LinkedHashMap<>();
                placement.put("path", path);
                placement.put(Placement.VALUE, value);
                out.computeIfAbsent(type.typeId(), key -> new ArrayList<>()).add(placement);
            }
        });
        return out;
    }

    // Whether a fixed outcome is one the type settles (decided by the user 2026-12-20; seen in chat 246: Success=true
    // fixed for Teams messages and mail moves, the schema's own default, which the user had removed): never true, the
    // schema's default when omitted; false only where the type's name, or every way it is told, says it failed.
    // Other true or false elements are as the review gives them.
    static boolean outcomeSettled(final EventType type, final String path, final String value) {
        if (!DEFAULT_TRUE.contains(path)) {
            return true;
        }
        return "false".equals(value) && namesAFailure(type);
    }

    // An outcome given without its Outcome parent ("Permitted", seen in the synthetic placement eval 2026-12-20) read
    // as the outcome; any other path as given.
    private static String outcomePath(final String path) {
        final String underOutcome = "Outcome/" + path;
        return DEFAULT_TRUE.contains(underOutcome)
                ? underOutcome
                : path;
    }

    // The type's name says it failed (Authenticate-LogonFailed), or each way it is told has a condition whose values
    // all do (Operation equals UserLoginFailed): field names aren't read, nor a condition that must not hold.
    private static boolean namesAFailure(final EventType type) {
        if (FAILURE_WORD.matcher(NullSafe.string(type.typeId())).find()) {
            return true;
        }
        return !type.recognisedBy().isEmpty() && type.recognisedBy().stream().allMatch(way -> way.when().stream()
                .anyMatch(FocusedJudge::conditionNamesAFailure));
    }

    private static boolean conditionNamesAFailure(final Condition condition) {
        if (condition.not()) {
            return false;
        }
        final List<String> values = new ArrayList<>();
        NullSafe.consume(condition.equalTo(), values::add);
        NullSafe.forEach(condition.oneOf(), values::add);
        NullSafe.consume(condition.startsWith(), values::add);
        NullSafe.consume(condition.contains(), values::add);
        NullSafe.consume(condition.matches(), values::add);
        return !values.isEmpty() && values.stream().allMatch(value -> FAILURE_WORD.matcher(value).find());
    }

    /// The value map for a field placed in an element that takes set values (decided by the user 2026-12-19: a move
    /// into one with no map gets a side call asking for the map, and is applied only with one).
    ///
    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param typeId    The event type.
    /// @param field     The field.
    /// @param path      Where it is placed, below the action element.
    /// @param takes     What the element takes, e.g. "true or false".
    /// @param values    The field's distinct values in the type's records (one more than
    ///                  [CatalogueCheckResult.Typing#MOST_VALUES] where it holds more), each to be mapped; null where
    ///                  not known (its example then said).
    /// @return `{map, default?}`, the field's values to the element's; empty when the answer gives no map.
    static Optional<Map<String, Object>> valueMap(final ModelSideCalls sideCalls,
                                                  final String build,
                                                  final String typeId,
                                                  final String field,
                                                  final String path,
                                                  final String takes,
                                                  final List<String> values) {
        if (sideCalls == null || !sideCalls.available()) {
            return Optional.empty();
        }
        final String held = values == null || values.isEmpty()
                ? Objects.requireNonNullElse(EXAMPLES.get(build + SEP + typeId + SEP + field), "?")
                : valuesSaid(values);
        final String question = "Event type: " + typeId + "\nField: " + field + " (" + held
                                + ")\nPlaced at: " + path + ", which takes only " + takes + ".\nAnswer with one "
                                + "JSON object and nothing else: {\"map\": {<the field's value>: <the element's "
                                + "value>, ...}, \"default\": <the element's value for any other value of the "
                                + "field>}, or {} if the field's values don't say which.";
        return Optional.ofNullable(VALUE_MAPS.get(sideCalls.via() + "\n" + build + "\n" + question,
                key -> askValueMap(sideCalls, question)));
    }

    // The values said in a value map's question: every one to be mapped, or the first and that there are more (a
    // default then needed).
    private static String valuesSaid(final List<String> values) {
        final List<String> shown = values.subList(0, Math.min(values.size(), CatalogueCheckResult.Typing.MOST_VALUES));
        final String said = shown.stream().map(ToolText::repr).collect(Collectors.joining(", "));
        return values.size() > shown.size()
                ? "its values include " + said + " and more: give a default for the rest"
                : "its values in the records, each to be mapped: " + said;
    }

    /// The schema's action elements (EventDetail's one-of children), one line each: what the schema's documentation
    /// says it is for, its Action values where it has them, then its other children (asked by the user 2026-12-20:
    /// the schema's own words, in place of a list written for event-logging 4, so a forked schema's are right and the
    /// names, documentation and Action values tell the elements apart; a replay of the review on cases 170, 175 and
    /// 176 moved 6 of 8 group membership types' groups to AddGroups/RemoveGroups against 2 of 8 with the old list).
    ///
    /// @param schema The build's schema, or null.
    /// @return The lines, each ending in a newline; empty with no schema.
    static String actionLines(final EventSchema schema) {
        if (schema == null) {
            return "";
        }
        final Element detail;
        try {
            detail = schema.resolve(EVENT_DETAIL).getLast().decl();
        } catch (final IllegalArgumentException e) {
            return "";
        }
        final StringBuilder out = new StringBuilder();
        // The objects most action elements choose one of, said once (eighteen names each time otherwise).
        List<String> commonObjects = null;
        for (final EventSchema.Child action : schema.children(detail)) {
            if (action.choice() == null) {
                continue;
            }
            String actionValues = null;
            final List<String> said = new ArrayList<>();
            final List<String> objects = new ArrayList<>();
            int objectsAt = -1;
            for (final EventSchema.Child child : schema.children(action.decl())) {
                final List<String> values = ACTION.equals(child.name())
                        ? schema.enumeration(child.decl())
                        : null;
                if (values != null && !values.isEmpty()) {
                    actionValues = ACTION + " " + String.join("|", values);
                } else if (child.choice() != null && schema.isObject(child.decl())) {
                    if (objects.isEmpty()) {
                        objectsAt = said.size();
                        said.add("");
                    }
                    objects.add(child.name());
                } else if (!DATA.equals(child.name()) && !"Meta".equals(child.name())) {
                    said.add(child.name());
                }
            }
            if (commonObjects == null && objects.size() > 1) {
                commonObjects = List.copyOf(objects);
                out.append("(an object: one of ").append(String.join(", ", objects)).append(")\n");
            }
            if (objectsAt >= 0) {
                said.set(objectsAt, objects.equals(commonObjects)
                        ? "an object"
                        : "one of " + String.join(", ", objects));
            }
            if (actionValues != null) {
                said.addFirst(actionValues);
            }
            // What the schema says the element is for, in its own words (its documentation's first sentence).
            final String about = schema.describe(List.of(action));
            out.append(action.name());
            if (!about.isBlank()) {
                out.append(" (").append(about.strip()).append(')');
            }
            out.append(": ").append(String.join("; ", said)).append('\n');
        }
        return out.toString();
    }

    // Each event type reviewed, in parallel, one side call a type, the answers kept by model, build and question.
    private static Map<EventType, Map<?, ?>> judged(final ModelSideCalls sideCalls,
                                                    final String build,
                                                    final Catalogue catalogue,
                                                    final CatalogueCheckResult check,
                                                    final EventSchema schema) {
        final Map<EventType, Map<?, ?>> out = new LinkedHashMap<>();
        if (sideCalls == null || !sideCalls.available() || catalogue == null || check == null) {
            return out;
        }
        remember(build, check);
        final String actions = actionLines(schema);
        final Map<EventType, Future<Map<?, ?>>> asked = new LinkedHashMap<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (final EventType type : catalogue.eventTypes()) {
                if (type.drop() || type.eventDetail() == null || asked.size() >= FocusedLooks.MOST_TYPES) {
                    continue;
                }
                final String question = question(build, type, check, actions);
                asked.put(type, pool.submit(() -> JUDGED.get(sideCalls.via() + "\n" + build + "\n" + question,
                        key -> ask(sideCalls, question))));
            }
            asked.forEach((type, future) -> {
                try {
                    final Map<?, ?> verdict = future.get(FocusedLooks.WAIT_SECONDS, TimeUnit.SECONDS);
                    if (verdict != null && !verdict.isEmpty()) {
                        out.put(type, verdict);
                    }
                } catch (final Exception e) {
                    LOGGER.debug("No review of {}: {}", type.typeId(), e.getMessage());
                }
            });
        }
        return out;
    }

    // The fields' fill and examples and the action elements' children, as the checks have said them, kept for the
    // reviews of fields placed since (whose fill and examples the check no longer says).
    private static void remember(final String build, final CatalogueCheckResult check) {
        if (check.typing() == null) {
            return;
        }
        if (EXAMPLES.size() >= SideCallCache.MOST_KEPT) {
            EXAMPLES.clear();
            ELEMENTS.clear();
        }
        check.typing().forEach((typeId, typing) -> {
            final CatalogueCheckResult.DataToAccount toAccount = typing.toAccount();
            if (toAccount == null) {
                return;
            }
            if (toAccount.detail() != null && !toAccount.elements().isEmpty()) {
                ELEMENTS.putIfAbsent(build + SEP + toAccount.detail(), toAccount.elements());
            }
            for (final String line : toAccount.data()) {
                final Matcher matcher = FIELD.matcher(line);
                if (matcher.find()) {
                    EXAMPLES.putIfAbsent(build + SEP + typeId + SEP + matcher.group(1), matcher.group(2));
                }
            }
        });
    }

    private static String question(final String build,
                                   final EventType type,
                                   final CatalogueCheckResult check,
                                   final String actions) {
        final Map<String, String> now = new LinkedHashMap<>();
        final List<String> fixed = new ArrayList<>();
        for (final Placement placement : type.placements()) {
            final Map<String, Object> entry = placement.entry();
            final Object field = entry.get("field");
            final String said = entry.get("path") + (entry.get("map") != null
                    ? " (by a map: " + JsonUtil.writeValueAsString(entry.get("map")) + ")"
                    : "");
            if (field != null) {
                now.put(String.valueOf(field), said);
            } else {
                fixed.add(entry.get("path") + " = " + entry.get("value"));
            }
        }
        final Set<String> fields = new LinkedHashSet<>(now.keySet());
        fields.addAll(Objects.requireNonNullElse(type.keptAsData(), Map.<String, String>of()).keySet());
        final CatalogueCheckResult.Typing typing = check.typing() == null
                ? null
                : check.typing().get(type.typeId());
        if (typing != null && typing.toAccount() != null) {
            for (final String line : typing.toAccount().data()) {
                final Matcher matcher = FIELD.matcher(line);
                fields.add(matcher.find()
                        ? matcher.group(1)
                        : line);
            }
        }
        final StringBuilder out = new StringBuilder();
        out.append("Event type ").append(type.typeId()).append(": ")
                .append(Objects.requireNonNullElse(type.title(), "")).append(". ")
                .append(Objects.requireNonNullElse(type.description(), "")).append('\n');
        out.append("Action element chosen: EventDetail/").append(type.eventDetail());
        if (type.action() != null) {
            out.append(" (Action ").append(type.action()).append(')');
        }
        if (type.success() != null) {
            out.append("; success: ").append(type.success());
        }
        out.append(".\nIts children:\n");
        ELEMENTS.getOrDefault(build + SEP + type.eventDetail(), List.of("(not shown)"))
                .forEach(line -> out.append("- ").append(line).append('\n'));
        if (!actions.isEmpty()) {
            out.append("\nThe action elements there are (each with what the schema says it is for, its Action "
                       + "values and children):\n").append(actions);
        }
        out.append("\nThe actor (EventSource/User), the time and the logging device are written elsewhere for every "
                   + "event.\nFixed values written: ").append(fixed.isEmpty()
                ? "none"
                : String.join("; ", fixed));
        out.append("\nFields (name; how many records hold it and example values; where it goes now):\n");
        for (final String field : fields) {
            final String kept = type.keptAsData() == null
                    ? null
                    : type.keptAsData().get(field);
            final String where;
            if (now.containsKey(field)) {
                where = now.get(field);
            } else if (kept != null) {
                where = "Data, kept because: " + kept;
            } else {
                where = "not decided";
            }
            out.append("- ").append(field).append("; ")
                    .append(EXAMPLES.getOrDefault(build + SEP + type.typeId() + SEP + field, "?"))
                    .append("; now: ").append(where).append('\n');
        }
        return out.toString();
    }

    private static Map<?, ?> ask(final ModelSideCalls sideCalls, final String question) {
        return readJson(sideCalls.ask(new ModelSideCalls.Question(SYSTEM, question, MOST_REVIEW_TOKENS)).text());
    }

    // The map and default the answer gives, as strings; null where it gives no map.
    private static Map<String, Object> askValueMap(final ModelSideCalls sideCalls, final String question) {
        final Map<?, ?> answer;
        try {
            answer = readJson(sideCalls.ask(new ModelSideCalls.Question(VALUE_MAP_SYSTEM, question, MOST_MAP_TOKENS))
                    .text());
        } catch (final RuntimeException e) {
            LOGGER.debug("No value map: {}", e.getMessage());
            return null;
        }
        if (!(answer.get("map") instanceof final Map<?, ?> map) || map.isEmpty()) {
            return null;
        }
        final Map<String, String> values = new LinkedHashMap<>();
        map.forEach((key, value) -> values.put(String.valueOf(key), String.valueOf(value)));
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("map", values);
        if (answer.get("default") != null) {
            out.put("default", String.valueOf(answer.get("default")));
        }
        return out;
    }

    private static Map<?, ?> readJson(final String text) {
        final Matcher matcher = JSON_OBJECT.matcher(text);
        if (!matcher.find()) {
            return Map.of();
        }
        try {
            return JsonUtil.readValue(matcher.group(), Map.class);
        } catch (final RuntimeException e) {
            LOGGER.debug("Unreadable review: {}", e.getMessage());
            return Map.of();
        }
    }

    private static Map<String, String> placedNow(final EventType type) {
        final Map<String, String> now = new LinkedHashMap<>();
        for (final Placement placement : type.placements()) {
            final Object field = placement.entry().get("field");
            if (field != null) {
                now.put(String.valueOf(field), String.valueOf(placement.entry().get("path")));
            }
        }
        return now;
    }

    private static List<Map<?, ?>> confidentFields(final Map<?, ?> verdict) {
        final List<Map<?, ?>> out = new ArrayList<>();
        if (verdict.get("fields") instanceof final List<?> fields) {
            for (final Object item : fields) {
                if (item instanceof final Map<?, ?> field && HIGH.equals(field.get("confidence"))) {
                    out.add(field);
                }
            }
        }
        return out;
    }

    // Only changes: a type's action element first, then what nothing writes, then moves into typed elements; none
    // to Data, none repeating where a field already goes; MOST_A_TYPE a type at most (eval arm JUDGE2, 2026-12-19).
    private static List<String> findings(final EventType type, final Map<?, ?> verdict) {
        final String typeId = type.typeId();
        final Map<String, String> now = placedNow(type);
        final List<String> out = new ArrayList<>();
        if (verdict.get("action_element") instanceof final Map<?, ?> action
            && "change".equals(action.get("verdict"))
            && action.get("should_be") != null
            && !String.valueOf(action.get("should_be")).contains(type.eventDetail())) {
            out.add(typeId + ": is " + action.get("should_be") + " a better action element than "
                    + type.eventDetail() + "? " + action.get("why"));
        }
        if (verdict.get("missing") instanceof final List<?> missing) {
            for (final Object item : missing) {
                if (item instanceof final Map<?, ?> gap && HIGH.equals(gap.get("confidence"))) {
                    out.add(typeId + ": nothing writes " + gap.get("path") + " (" + gap.get("how") + "; "
                            + gap.get("why") + ")");
                }
            }
        }
        for (final Map<?, ?> field : confidentFields(verdict)) {
            final String to = FocusedLooks.pathOf(field.get("should_be"));
            final String name = String.valueOf(field.get("field"));
            if (!to.isBlank() && !DATA.equalsIgnoreCase(to) && !to.equals(now.get(name))) {
                out.add(typeId + ": " + field.get("field") + " -> " + field.get("should_be") + " (" + field.get("why")
                        + ")");
            }
        }
        return out.subList(0, Math.min(MOST_A_TYPE, out.size()));
    }
}
