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
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// A review of each drafted event type by a model alone, a side call each: its action element, each field's placement
/// or keeping, and what its meaning implies that nothing writes. It catches nearly every group change, failure reason
/// and result left out of the outcome, with about one false flag in 30 right placements. Its confident moves of a field
/// into a typed element are applied for the agent ([SuggestedPlacements]); its other confident findings (a change of
/// action element, what nothing writes) are raised, never blocking.
final class FocusedJudge {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(FocusedJudge.class);

    // The most findings raised in one result, and of one event type: 75 to 80 a call bury the few that matter.
    private static final int MOST_FINDINGS = 30;
    private static final int MOST_A_TYPE = 4;
    private static final int MOST_REVIEW_TOKENS = 3_000;
    private static final int MOST_MAP_TOKENS = 800;
    private static final String HIGH = "high";
    private static final String DATA = "Data";
    private static final String SEP = " | ";
    private static final Pattern FIELD = Pattern.compile("^(.+?) \\((\\d+/\\d+.*)\\)$");
    private static final String MAP = "map";
    private static final String FIELDS = "fields";
    private static final String MISSING = "missing";
    private static final String ACTION_ELEMENT = "action_element";
    private static final String STRING = "{\"type\": \"string\"}";
    private static final String CONFIDENCE = "{\"type\": \"string\", \"enum\": [\"high\", \"medium\"]}";
    /// What the run calls the review where it couldn't be had.
    static final String REVIEW = "The review";
    private static final SideCallCache<Map<?, ?>> JUDGED = new SideCallCache<>();
    private static final SideCallCache<Map<String, Object>> VALUE_MAPS = new SideCallCache<>();
    // By build and event type and field, the fill and example values the check said while the field was open; by
    // build and action element, its children. Kept for the reviews of the fields placed since.
    private static final Map<String, String> EXAMPLES = new ConcurrentHashMap<>();
    private static final Map<String, List<String>> ELEMENTS = new ConcurrentHashMap<>();
    /// What the review is asked to do, and how to answer.
    static final String SYSTEM = "You review how one event type of a log source was mapped into the "
            + "event-logging XML schema, after an agent drafted it. Check: whether the action element (EventDetail's "
            + "child) fits the event; each field's placement (a typed element, or kept as Data with a reason, or not "
            + "decided); and anything the event's meaning implies that nothing writes (e.g. an outcome). Flag only "
            + "what is wrong, with confidence high or medium. Answer with one JSON object and nothing else: "
            + "{\"action_element\": {\"verdict\": \"ok\" or \"change\", \"should_be\": \"<the action element it "
            + "should be, or \"\" where ok>\", \"why\": \"...\"}, \"fields\": [{\"field\": \"...\", "
            + "\"should_be\": \"<path below the action element, or Data>\", \"map\": [{\"value\": <the field's "
            + "value>, \"to\": <the element's value>}, ...] where the element takes set values, else [], \"why\": "
            + "\"...\", \"confidence\": \"high|medium\"}], \"missing\": [{\"path\": \"...\", "
            + "\"how\": \"a field, by a map, or a fixed value\", \"value\": \"<the fixed value, where it is one, "
            + "else \"\">\", \"why\": \"...\", \"confidence\": \"high|medium\"}]}, fields and missing [] "
            + "where nothing is flagged. " + FocusedLooks.GROUP_MEMBERSHIP;
    /// The JSON schema of the answer [#SYSTEM] asks for: fixed keys throughout, a strict schema having no keys of
    /// the model's own choosing (a map is rows of a value and what it maps to).
    static final String SCHEMA = "{\"type\": \"object\", \"properties\": {"
            + "\"action_element\": " + objectOf("\"verdict\": {\"type\": \"string\", \"enum\": [\"ok\", \"change\"]}, "
                                            + "\"should_be\": " + STRING + ", \"why\": " + STRING,
            "\"verdict\", \"should_be\", \"why\"") + ", "
            + "\"fields\": {\"type\": \"array\", \"items\": " + objectOf("\"field\": " + STRING + ", \"should_be\": "
                                                                   + STRING + ", \"map\": "
                                                                   + SideCallJson.rowsSchema("value", "to")
                                                                   + ", \"why\": " + STRING + ", \"confidence\": "
                                                                   + CONFIDENCE,
            "\"field\", \"should_be\", \"map\", \"why\", \"confidence\"") + "}, "
            + "\"missing\": {\"type\": \"array\", \"items\": " + objectOf("\"path\": " + STRING + ", \"how\": "
                                                                    + STRING + ", \"value\": " + STRING
                                                                    + ", \"why\": " + STRING + ", \"confidence\": "
                                                                    + CONFIDENCE,
            "\"path\", \"how\", \"value\", \"why\", \"confidence\"") + "}"
            + "}, \"required\": [\"action_element\", \"fields\", \"missing\"], \"additionalProperties\": false}";
    private static final String OUTCOME_SUCCESS = "Outcome/Success";
    // The outcome elements the schema takes as true when omitted ("If omitted it is assumed that the event was
    // successful and was permitted").
    private static final Set<String> DEFAULT_TRUE = Set.of(OUTCOME_SUCCESS, "Outcome/Permitted");
    // A word saying an event failed, in an event type's name or the values its records are told by.
    private static final Pattern FAILURE_WORD = Pattern.compile("fail|deni|deny|reject|block|error",
            Pattern.CASE_INSENSITIVE);
    private static final String EVENT_DETAIL = "EventDetail";
    private static final String ACTION = "Action";
    private static final Pattern ELEMENT_NAME = Pattern.compile("^[A-Za-z][A-Za-z0-9_/]*");
    private static final String VALUE_MAP_SYSTEM = "You map a log source field's values onto the values an "
            + "event-logging XML schema element takes. Use what the values mean (e.g. Success -> true, Failed -> "
            + "false). Answer with JSON only.";
    /// The JSON schema of a value map's answer.
    static final String VALUE_MAP_SCHEMA = "{\"type\": \"object\", \"properties\": {\"map\": "
            + SideCallJson.rowsSchema("value", "to") + ", \"default\": " + STRING
            + "}, \"required\": [\"map\", \"default\"], \"additionalProperties\": false}";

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
        return of(sideCalls, build, catalogue, check, schema, new SideCallRun());
    }

    /// As [#of(ModelSideCalls, String, Catalogue, CatalogueCheckResult, EventSchema)], within a tool call's side
    /// calls.
    ///
    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue checked.
    /// @param check     Its check.
    /// @param schema    The build's schema; null where not known.
    /// @param run       The tool call's side calls: a type whose review couldn't be had is recorded there, and isn't
    ///                  asked again in the call.
    /// @return As the other.
    static Optional<Map<String, Object>> of(final ModelSideCalls sideCalls,
                                            final String build,
                                            final Catalogue catalogue,
                                            final CatalogueCheckResult check,
                                            final EventSchema schema,
                                            final SideCallRun run) {
        final List<String> findings = new ArrayList<>();
        judged(sideCalls, build, catalogue, check, schema, run).forEach((type, verdict) ->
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
        return moves(sideCalls, build, catalogue, check, schema, new SideCallRun());
    }

    /// As [#moves(ModelSideCalls, String, Catalogue, CatalogueCheckResult, EventSchema)], within a tool call's side
    /// calls.
    ///
    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue checked.
    /// @param check     Its check.
    /// @param schema    The build's schema; null where not known.
    /// @param run       The tool call's side calls: one review a type in the call, whichever asks for it.
    /// @return As the other.
    static Map<String, List<Map<String, Object>>> moves(final ModelSideCalls sideCalls,
                                                       final String build,
                                                       final Catalogue catalogue,
                                                       final CatalogueCheckResult check,
                                                       final EventSchema schema,
                                                       final SideCallRun run) {
        final Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        judged(sideCalls, build, catalogue, check, schema, run).forEach((type, verdict) -> {
            if (asksAnotherElement(type, verdict)) {
                // Its paths are below the element it recommends, never applying below the type's own: none moved. The
                // question is the user's (worth a look); switched, the type is reviewed again below the new element.
                return;
            }
            final Map<String, String> now = placedNow(type);
            for (final Map<?, ?> field : confidentFields(verdict)) {
                final String to = FocusedLooks.pathOf(field.get("should_be"));
                final String name = String.valueOf(field.get("field"));
                if (!FocusedLooks.placed(to) || to.equals(now.get(name))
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

    /// The review's questions whether another action element fits an event type better than the one it is written as,
    /// kept until the set is put to the user ([CatalogueSummary#worthALook]): the agent may note one and not act on it.
    ///
    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue checked.
    /// @param check     Its check.
    /// @param schema    The build's schema; null where not known.
    /// @param run       The tool call's side calls: one review a type in the call, whichever asks for it.
    /// @return The event types reviewed, and the questions of those the review asks one of; none reviewed with no
    ///         model to call.
    static ActionQuestions actionQuestions(final ModelSideCalls sideCalls,
                                           final String build,
                                           final Catalogue catalogue,
                                           final CatalogueCheckResult check,
                                           final EventSchema schema,
                                           final SideCallRun run) {
        final Set<String> reviewed = new LinkedHashSet<>();
        final Map<String, CatalogueSummary.ReviewQuestion> questions = new LinkedHashMap<>();
        judged(sideCalls, build, catalogue, check, schema, run).forEach((type, verdict) -> {
            reviewed.add(type.typeId());
            if (asksAnotherElement(type, verdict) && verdict.get(ACTION_ELEMENT) instanceof final Map<?, ?> action) {
                final String other = elementNamed(action.get("should_be"));
                if (!other.isBlank()) {
                    questions.put(type.typeId(), new CatalogueSummary.ReviewQuestion(type.eventDetail(), other,
                            NullSafe.string(ToolText.str(action.get("why"))).strip()));
                }
            }
        });
        return new ActionQuestions(reviewed, questions);
    }

    /// The review's confident fixed true or false values for elements nothing writes (a failed logon's Outcome/Success,
    /// say, which the review says is false, is otherwise never written, as only its moves are applied).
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
        return fixedValues(sideCalls, build, catalogue, check, schema, new SideCallRun());
    }

    /// As [#fixedValues(ModelSideCalls, String, Catalogue, CatalogueCheckResult, EventSchema)], within a tool call's
    /// side calls.
    ///
    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the answers kept.
    /// @param catalogue The catalogue checked.
    /// @param check     Its check.
    /// @param schema    The build's schema; null where not known.
    /// @param run       The tool call's side calls: one review a type in the call, whichever asks for it.
    /// @return As the other.
    static Map<String, List<Map<String, Object>>> fixedValues(final ModelSideCalls sideCalls,
                                                             final String build,
                                                             final Catalogue catalogue,
                                                             final CatalogueCheckResult check,
                                                             final EventSchema schema,
                                                             final SideCallRun run) {
        final Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        judged(sideCalls, build, catalogue, check, schema, run).forEach((type, verdict) -> {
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

    // Whether a fixed outcome is one the type settles (otherwise Success=true, the schema's own default, may be fixed
    // for Teams messages and mail moves after the user removed it): never true, the schema's default when omitted;
    // false only where the type's name, or every way it is told, says it failed. Other true or false elements are as
    // the review gives them.
    static boolean outcomeSettled(final EventType type, final String path, final String value) {
        if (!DEFAULT_TRUE.contains(path)) {
            return true;
        }
        return "false".equals(value) && namesAFailure(type);
    }

    // An outcome given without its Outcome parent ("Permitted", say) read as the outcome; any other path as given.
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

    /// The value map for a field placed in an element that takes set values (a move into one with no map gets a side
    /// call asking for the map, and is applied only with one).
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
    /// @return `{map, default?}`, the field's values to the element's; empty with no model to call, or when the
    ///         answer gives no map.
    /// @throws ModelSideCalls.SideCallException if the map couldn't be had (no answer, or one that couldn't be read
    ///                                          twice), so that it is never taken (nor kept) as no map.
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
                                + "JSON object and nothing else: {\"map\": [{\"value\": <the field's value>, \"to\": "
                                + "<the element's value>}, ...], \"default\": <the element's value for any other "
                                + "value of the field, or \"\" for none>}, or {\"map\": [], \"default\": \"\"} if the "
                                + "field's values don't say which.";
        final Map<String, Object> answer = VALUE_MAPS.get(sideCalls.via() + "\n" + build + "\n" + question,
                key -> askValueMap(sideCalls, question));
        return answer.get(MAP) instanceof final Map<?, ?> map && !map.isEmpty()
                ? Optional.of(answer)
                : Optional.empty();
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
    /// says it is for, its Action values where it has them, then its other children (the schema's own words, rather
    /// than a list written for event-logging 4, so a forked schema's are right and the names, documentation and Action
    /// values tell the elements apart; with them the review moves far more group membership types' groups to
    /// AddGroups/RemoveGroups).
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
        // Each action element's objects named in its own line: said once as "an object" and listed apart, a model reads
        // the words as part of a path ('Authorise/<object: User>').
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
            if (objectsAt >= 0) {
                said.set(objectsAt, "one of " + String.join(", ", objects));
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

    // Each event type reviewed, in parallel, one side call a type, the answers kept by model, build and question. A
    // type whose review couldn't be had is recorded in the run and isn't asked again in it, so every part of one tool
    // call sees the same review of a type.
    private static Map<EventType, Map<?, ?>> judged(final ModelSideCalls sideCalls,
                                                    final String build,
                                                    final Catalogue catalogue,
                                                    final CatalogueCheckResult check,
                                                    final EventSchema schema,
                                                    final SideCallRun run) {
        final Map<EventType, Map<?, ?>> out = new LinkedHashMap<>();
        if (sideCalls == null || !sideCalls.available() || catalogue == null || check == null) {
            return out;
        }
        remember(build, check);
        final String actions = actionLines(schema);
        final Map<EventType, Callable<Map<?, ?>>> asks = new LinkedHashMap<>();
        for (final EventType type : catalogue.eventTypes()) {
            if (type.drop() || type.eventDetail() == null || asks.size() >= FocusedLooks.MOST_TYPES
                || run.failed(REVIEW, type.typeId()).isPresent()) {
                continue;
            }
            final String question = question(build, type, check, actions);
            asks.put(type, () -> run.answer(JUDGED, sideCalls.via() + "\n" + build + "\n" + question,
                    key -> ask(sideCalls, question)));
        }
        run.await(asks).forEach((type, answered) -> {
            final Map<?, ?> verdict = answered.value();
            if (verdict == null) {
                LOGGER.debug("No review of {}: {}", type.typeId(), answered.failure());
                run.fail(REVIEW, type.typeId(), Objects.requireNonNullElse(answered.failure(), "no answer"));
            } else if (!verdict.isEmpty()) {
                out.put(type, verdict);
            }
        });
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
        final List<String> fromLists = new ArrayList<>();
        for (final Placement placement : type.placements()) {
            final Map<String, Object> entry = placement.entry();
            final Object field = entry.get("field");
            final String said = entry.get("path") + (entry.get("map") != null
                    ? " (by a map: " + JsonUtil.writeValueAsString(entry.get("map")) + ")"
                    : "");
            if (field != null) {
                now.put(String.valueOf(field), said);
            } else if (entry.containsKey(Placement.VALUE)) {
                fixed.add(entry.get("path") + " = " + entry.get(Placement.VALUE));
            } else {
                fromLists.add(readSaid(entry));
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
        if (!fromLists.isEmpty()) {
            out.append("\nRead from lists: ").append(String.join("; ", fromLists));
        }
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

    // A placement reading no one field, said by what it reads (a pair by its list and name, a group by its list and
    // each item's key, a change by its list and name; any other as written): said as a fixed value, a pair read
    // 'Outcome/Description = null'.
    private static String readSaid(final Map<String, Object> entry) {
        if (entry.get(Placement.CHANGE) instanceof final Map<?, ?> change) {
            return change.get("list") + "[" + change.get("name") + "] (before and after) -> " + entry.get("path");
        }
        if (entry.containsKey(Placement.PAIR) || entry.containsKey(Placement.FOR_EACH)) {
            return SuggestedPlacements.said(entry);
        }
        return JsonUtil.writeValueAsString(entry, false);
    }

    // The review's answer: one that can't be read is asked once more, then a SideCallException (never kept as a
    // review that found nothing).
    private static Map<?, ?> ask(final ModelSideCalls sideCalls, final String question) {
        return sideCalls.askReadable(new ModelSideCalls.Question(SYSTEM, question, MOST_REVIEW_TOKENS, SCHEMA),
                FocusedJudge::readReview);
    }

    /// Reads a review's answer, each field's map read into an object of the field's values to the element's (as
    /// rows, as the schema asks for it, or as an object).
    ///
    /// @param text The answer.
    /// @return The review; null where it can't be read (no JSON object, or one with none of the review's keys). An
    ///         empty object finds nothing.
    static Map<String, Object> readReview(final String text) {
        final Map<String, Object> answer = SideCallJson.object(text);
        if (answer == null || !(answer.isEmpty() || answer.containsKey(ACTION_ELEMENT) || answer.containsKey(FIELDS)
                                || answer.containsKey(MISSING))) {
            return null;
        }
        if (answer.get(FIELDS) instanceof final List<?> fields) {
            final List<Object> read = new ArrayList<>();
            for (final Object item : fields) {
                if (item instanceof final Map<?, ?> field) {
                    final Map<String, Object> copied = new LinkedHashMap<>();
                    field.forEach((key, value) -> copied.put(String.valueOf(key), value));
                    final Map<String, String> map = SideCallJson.rows(field.get(MAP), "value", "to");
                    if (map == null || map.isEmpty()) {
                        copied.remove(MAP);
                    } else {
                        copied.put(MAP, map);
                    }
                    read.add(copied);
                }
            }
            answer.put(FIELDS, read);
        }
        return answer;
    }

    // The map and default the answer gives, as strings, the map empty where it gives none: an answer that can't be
    // read is asked once more, then a SideCallException (never kept as no map).
    private static Map<String, Object> askValueMap(final ModelSideCalls sideCalls, final String question) {
        return sideCalls.askReadable(new ModelSideCalls.Question(VALUE_MAP_SYSTEM, question, MOST_MAP_TOKENS,
                VALUE_MAP_SCHEMA), FocusedJudge::readValueMap);
    }

    /// @param text A value map's answer.
    /// @return `{map, default?}`, the map's values as strings and empty where it gives none, the default left out
    ///         where blank; null where it can't be read (no JSON object, or one with no map but not empty).
    static Map<String, Object> readValueMap(final String text) {
        final Map<String, Object> answer = SideCallJson.object(text);
        if (answer == null) {
            return null;
        }
        final Map<String, String> map = SideCallJson.rows(answer.get(MAP), "value", "to");
        if (map == null && !answer.isEmpty()) {
            return null;
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(MAP, Objects.requireNonNullElse(map, Map.of()));
        if (answer.get("default") != null && !String.valueOf(answer.get("default")).isBlank()) {
            out.put("default", String.valueOf(answer.get("default")));
        }
        return out;
    }

    // The schema of an object of the given properties, each required.
    private static String objectOf(final String properties, final String required) {
        return "{\"type\": \"object\", \"properties\": {" + properties + "}, \"required\": [" + required
               + "], \"additionalProperties\": false}";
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

    // Whether the review asks if another action element fits the type better than the one it is written as.
    private static boolean asksAnotherElement(final EventType type, final Map<?, ?> verdict) {
        return verdict.get(ACTION_ELEMENT) instanceof final Map<?, ?> action
               && "change".equals(action.get("verdict"))
               && action.get("should_be") != null
               && !String.valueOf(action.get("should_be")).isBlank()
               && !String.valueOf(action.get("should_be")).contains(type.eventDetail());
    }

    // The action element a review names, as an element's name: the path below EventDetail, anything said after it
    // ("Authorise (Action Modify)") left off.
    private static String elementNamed(final Object shouldBe) {
        final String path = ToolText.strip(FocusedLooks.pathOf(shouldBe), "/");
        final Matcher matcher = ELEMENT_NAME.matcher(path);
        return matcher.find()
                ? ToolText.strip(matcher.group(), "/")
                : path;
    }

    // Only changes: a type's action element first, then what nothing writes, then moves into typed elements; none to
    // Data, none repeating where a field already goes; MOST_A_TYPE a type at most.
    private static List<String> findings(final EventType type, final Map<?, ?> verdict) {
        final String typeId = type.typeId();
        final Map<String, String> now = placedNow(type);
        final List<String> out = new ArrayList<>();
        if (asksAnotherElement(type, verdict) && verdict.get(ACTION_ELEMENT) instanceof final Map<?, ?> action) {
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
            if (FocusedLooks.placed(to) && !to.equals(now.get(name))) {
                out.add(typeId + ": " + field.get("field") + " -> " + field.get("should_be") + " (" + field.get("why")
                        + ")");
            }
        }
        return out.subList(0, Math.min(MOST_A_TYPE, out.size()));
    }


    // --------------------------------------------------------------------------------


    /// The review's questions of a catalogue's action elements.
    ///
    /// @param reviewed  The TypeIds of the event types reviewed.
    /// @param questions By TypeId, of those reviewed, the question the review asks of its action element.
    record ActionQuestions(Set<String> reviewed, Map<String, CatalogueSummary.ReviewQuestion> questions) {

    }
}
