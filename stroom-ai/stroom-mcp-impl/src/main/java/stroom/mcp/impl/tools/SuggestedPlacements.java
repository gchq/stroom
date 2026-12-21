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
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// The placements applied for the agent after its own proposals: the focused look's for fields not yet accounted for
/// ([FocusedLooks]) and the review's confident moves into typed elements ([FocusedJudge]). Raised as advice, the agent
/// seldom acts on them; applied, they are placed every time. Each placement is a change of its own, so that one the
/// check refuses holds back no other. A placement into an element that takes set values (true or false, a listed
/// value) with no value map gets one asked of a side call, and is held back without one (said, with why): placed
/// unmapped, a field's values aren't the element's, and nothing is written.
final class SuggestedPlacements {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SuggestedPlacements.class);

    /// The op of a change proposal.
    static final String CHANGE = "change";
    private static final String BOOLEAN = "boolean";
    private static final String MAP = "map";
    private static final String DEFAULT = "default";
    private static final String VALUE = Placement.VALUE;
    private static final String TRUE_OR_FALSE = "true or false";
    /// The most placements put to the user to check for a set of event types.
    static final int MOST_TO_CHECK_A_SET = 5;
    // The most event types a set put to the user holds.
    private static final int SET_SIZE = 10;

    private SuggestedPlacements() {
    }

    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the side calls' answers kept.
    /// @param catalogue The catalogue as the agent's proposals leave it.
    /// @param check     Its check.
    /// @param schema    The build's schema; null where it can't be read (no value maps are then asked, and no
    ///                  placement into an element that takes set values is applied without one).
    /// @return The changes to apply, one a placement, each with what it places said.
    static List<Suggested> of(final ModelSideCalls sideCalls,
                              final String build,
                              final Catalogue catalogue,
                              final CatalogueCheckResult check,
                              final EventSchema schema) {
        if (sideCalls == null || !sideCalls.available() || catalogue == null || check == null) {
            return List.of();
        }
        return vetted(sideCalls, build, catalogue, check, schema).applied();
    }

    /// The suggestions, vetted: the look's placements the review didn't reach on its own are put to a side call, which
    /// keeps each, puts it to the user, or rejects it; at most [#MOST_TO_CHECK_A_SET] a set of event types put to the
    /// user, the rest applied.
    ///
    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the side calls' answers kept.
    /// @param catalogue The catalogue as the agent's proposals leave it.
    /// @param check     Its check.
    /// @param schema    The build's schema; null where it can't be read.
    /// @return Those to apply, to put to the user, rejected, not vetted, and held back.
    static Suggestions vetted(final ModelSideCalls sideCalls,
                              final String build,
                              final Catalogue catalogue,
                              final CatalogueCheckResult check,
                              final EventSchema schema) {
        return vetted(sideCalls, build, catalogue, check, schema, new SideCallRun());
    }

    /// As [#vetted(ModelSideCalls, String, Catalogue, CatalogueCheckResult, EventSchema)], within a tool call's side
    /// calls. A placement the vetting gives no verdict on (it couldn't be had, or its answer left the placement out
    /// or gave it no known verdict) is held back as not vetted, never applied unvetted.
    ///
    /// @param sideCalls The session's side calls.
    /// @param build     The build, scoping the side calls' answers kept.
    /// @param catalogue The catalogue as the agent's proposals leave it.
    /// @param check     Its check.
    /// @param schema    The build's schema; null where it can't be read.
    /// @param run       The tool call's side calls, where what couldn't be had is recorded.
    /// @return Those to apply, to put to the user, rejected, not vetted, and held back.
    static Suggestions vetted(final ModelSideCalls sideCalls,
                              final String build,
                              final Catalogue catalogue,
                              final CatalogueCheckResult check,
                              final EventSchema schema,
                              final SideCallRun run) {
        if (sideCalls == null || !sideCalls.available() || catalogue == null || check == null) {
            return Suggestions.NONE;
        }
        final List<String> heldBack = new ArrayList<>();
        final List<Suggested> all = suggested(sideCalls, build, catalogue, check, schema, run, heldBack);
        final Map<String, List<Map<String, Object>>> toVet = new LinkedHashMap<>();
        all.stream().filter(Suggested::vetted).forEach(one ->
                toVet.computeIfAbsent(one.typeId(), key -> new ArrayList<>()).add(one.placement()));
        final Map<String, Map<String, PlacementVetting.Verdict>> verdicts = PlacementVetting.vetted(sideCalls, build,
                catalogue, check, toVet, run);
        final List<Suggested> applied = new ArrayList<>();
        final List<Doubted> toCheck = new ArrayList<>();
        final List<Doubted> rejected = new ArrayList<>();
        final List<Suggested> notVetted = new ArrayList<>();
        for (final Suggested one : all) {
            final PlacementVetting.Verdict verdict = verdictOf(verdicts, one);
            if (verdict == null && one.vetted()) {
                // Unvetted, about a third of the look's placements are doubtful or wrong.
                notVetted.add(one);
            } else if (verdict != null && verdict.kind() == PlacementVetting.Kind.REJECT) {
                rejected.add(new Doubted(one, verdict.reason(), false));
            } else if (verdict != null && verdict.kind() == PlacementVetting.Kind.CHECK) {
                toCheck.add(new Doubted(one, verdict.reason(), false));
            } else {
                applied.add(one);
            }
        }
        // Past the cap (at most 5 a set), applied unvetted, treated as unflagged.
        final long open = catalogue.eventTypes().stream().filter(type -> !type.confirmed()).count();
        final int most = MOST_TO_CHECK_A_SET * (int) Math.max(1, (open + SET_SIZE - 1) / SET_SIZE);
        final List<Doubted> shown = List.copyOf(toCheck.subList(0, Math.min(most, toCheck.size())));
        final List<Doubted> over = List.copyOf(toCheck.subList(shown.size(), toCheck.size()));
        over.forEach(one -> applied.add(one.suggested()));
        return new Suggestions(List.copyOf(applied), shown, List.copyOf(rejected), over, List.copyOf(notVetted),
                List.copyOf(heldBack));
    }

    private static PlacementVetting.Verdict verdictOf(final Map<String, Map<String, PlacementVetting.Verdict>> by,
                                                     final Suggested one) {
        final Map<String, PlacementVetting.Verdict> ofType = by.get(one.typeId());
        return ofType == null
                ? null
                : ofType.get(String.valueOf(one.placement().get("path")));
    }

    // Every suggestion, unvetted: the look's, then the review's moves and fixed values, one a path. One left out for
    // want of a value map is said in heldBack, with why.
    private static List<Suggested> suggested(final ModelSideCalls sideCalls,
                                             final String build,
                                             final Catalogue catalogue,
                                             final CatalogueCheckResult check,
                                             final EventSchema schema,
                                             final SideCallRun run,
                                             final List<String> heldBack) {
        final Map<String, List<Map<String, Object>>> byType = new LinkedHashMap<>();
        final Map<String, List<Map<String, Object>>> looked = FocusedLooks.placements(sideCalls, build, catalogue,
                check, run);
        final Map<String, List<Map<String, Object>>> moved = FocusedJudge.moves(sideCalls, build, catalogue, check,
                schema, run);
        looked.forEach((typeId, placements) ->
                byType.computeIfAbsent(typeId, key -> new ArrayList<>()).addAll(placements));
        moved.forEach((typeId, placements) ->
                byType.computeIfAbsent(typeId, key -> new ArrayList<>()).addAll(placements));
        FocusedJudge.fixedValues(sideCalls, build, catalogue, check, schema, run).forEach((typeId, placements) ->
                byType.computeIfAbsent(typeId, key -> new ArrayList<>()).addAll(placements));
        final List<Suggested> out = new ArrayList<>();
        byType.forEach((typeId, placements) -> {
            final EventType type = catalogue.eventTypes().stream()
                    .filter(one -> typeId.equals(one.typeId()))
                    .findFirst()
                    .orElse(null);
            final String detail = type == null
                    ? null
                    : type.eventDetail();
            if (detail == null) {
                return;
            }
            // Never over a path the type writes (e.g. the review's OBJECTID -> After/Object/Id would replace the
            // agent's own EBELN there, a path taking one placement).
            final Set<String> written = new HashSet<>();
            type.placements().forEach(placement -> written.add(String.valueOf(placement.entry().get("path"))));
            // One a path: the look's first, then the review's moves, then its fixed values.
            final Map<String, Map<String, Object>> byPath = new LinkedHashMap<>();
            for (final Map<String, Object> given : placements) {
                final String path = FocusedLooks.pathUnder(schema, detail, given.get("path"));
                final Map<String, Object> placement = new LinkedHashMap<>(given);
                placement.put("path", path);
                if (!written.contains(path) && !byPath.containsKey(path)
                    && leaves(placement).stream().noneMatch(written::contains)
                    && mapped(sideCalls, build, typeId, detail, placement, schema,
                        valuesOf(check, typeId, placement), heldBack)) {
                    byPath.put(path, placement);
                }
            }
            // A change a placement, so that one the check refuses holds back no other.
            byPath.values().forEach(placement -> {
                final Map<String, Object> change = new LinkedHashMap<>();
                change.put("op", CHANGE);
                change.put("type_id", typeId);
                change.put("placements", List.of(placement));
                out.add(new Suggested(change, typeId + ": " + said(placement), origin(placement,
                        pathsByField(looked.get(typeId), schema, detail),
                        pathsByField(moved.get(typeId), schema, detail))));
            });
        });
        return out;
    }

    // Where a placement came from, for tuning the low-confidence flags: the look, the review, both at its path, or both
    // at different paths (each said), or the review's fixed value.
    static String origin(final Map<String, Object> placement,
                         final Map<String, String> byLook,
                         final Map<String, String> byReview) {
        if (placement.containsKey(VALUE)) {
            return "review: fixed value";
        }
        final String field = reads(placement);
        final String path = String.valueOf(placement.get("path"));
        final String look = byLook.get(field);
        final String review = byReview.get(field);
        if (look != null && review != null) {
            return look.equals(review)
                    ? "look and review"
                    : "look " + look + ", review " + review;
        }
        return look != null && look.equals(path)
                ? "look"
                : "review";
    }

    // Each field's path as the side call placed it, resolved below the action element.
    private static Map<String, String> pathsByField(final List<Map<String, Object>> placements,
                                                    final EventSchema schema,
                                                    final String detail) {
        final Map<String, String> out = new HashMap<>();
        if (placements != null) {
            placements.forEach(placement -> out.putIfAbsent(reads(placement),
                    FocusedLooks.pathUnder(schema, detail, placement.get("path"))));
        }
        return out;
    }

    /// @param element An element's declaration.
    /// @param schema  The schema it is in.
    /// @return What the element takes where it takes only set values ("true or false", "one of a, b"), else empty.
    static Optional<String> setValues(final Element element, final EventSchema schema) {
        final List<String> allowed = schema.enumeration(element);
        if (allowed != null && !allowed.isEmpty()) {
            return Optional.of("one of " + String.join(", ", allowed));
        }
        if (BOOLEAN.equals(schema.baseType(element))) {
            return Optional.of("true or false");
        }
        return Optional.empty();
    }

    // The field's distinct values in the type's records, as the check read them; null where not known.
    private static List<String> valuesOf(final CatalogueCheckResult check,
                                         final String typeId,
                                         final Map<String, Object> placement) {
        final CatalogueCheckResult.Typing typing = check.typing() == null
                ? null
                : check.typing().get(typeId);
        return typing == null
                ? null
                : typing.values().get(String.valueOf(placement.get("field")));
    }

    // Whether the placement can be applied: its element takes any value, or it has a map covering every value its
    // field holds in the type's records, its own or one a side call gives (put on the placement). Otherwise the look's
    // {"Success": true} applied would write the records' "Partial Success" with no outcome. One left out for want of
    // a value map is said in heldBack, with why.
    private static boolean mapped(final ModelSideCalls sideCalls,
                                  final String build,
                                  final String typeId,
                                  final String detail,
                                  final Map<String, Object> placement,
                                  final EventSchema schema,
                                  final List<String> values,
                                  final List<String> heldBack) {
        if (schema == null) {
            return true;
        }
        final String path = String.valueOf(placement.get("path"));
        final Optional<String> takes;
        try {
            final List<EventSchema.Child> chain = schema.resolve("EventDetail/" + detail + "/" + path);
            takes = chain.isEmpty()
                    ? Optional.empty()
                    : setValues(chain.getLast().decl(), schema);
        } catch (final RuntimeException e) {
            // A path the schema doesn't have: left for the check to refuse, and said there.
            LOGGER.debug("No element at {} for {}: {}", path, typeId, e.getMessage());
            return true;
        }
        if (placement.containsKey(VALUE)) {
            // A fixed value: only true or false, into an element that takes just those.
            return takes.filter(TRUE_OR_FALSE::equals).isPresent();
        }
        if (placement.containsKey(Placement.PAIR)) {
            // No value map for a pair in this version: one into an element taking set values is left out.
            return takes.isEmpty();
        }
        if (placement.containsKey(Placement.FOR_EACH)) {
            return groupFieldsFree(typeId, detail, placement, schema);
        }
        if (takes.isEmpty() || covers(placement, values)) {
            return true;
        }
        placement.remove(MAP);
        placement.remove(DEFAULT);
        final String held = typeId + ": " + said(placement) + " (held back: its element takes only " + takes.get();
        final Optional<Map<String, Object>> map;
        try {
            map = FocusedJudge.valueMap(sideCalls, build, typeId, String.valueOf(placement.get("field")), path,
                    takes.get(), values);
        } catch (final RuntimeException e) {
            SideCallRun.stopping(e);
            heldBack.add(held + ", and its value map couldn't be had: " + SideCallRun.why(e) + ")");
            return false;
        }
        if (map.isEmpty()) {
            heldBack.add(held + ", and no value map could be given for its field's values)");
            return false;
        }
        if (!covers(map.get(), values)) {
            heldBack.add(held + ", and the value map given doesn't cover every value its field holds)");
            return false;
        }
        placement.putAll(map.get());
        return true;
    }

    // A group's fields left with those whose element takes any value (no value map for a group's field in this
    // version); whether any is left.
    private static boolean groupFieldsFree(final String typeId,
                                           final String detail,
                                           final Map<String, Object> placement,
                                           final EventSchema schema) {
        final String path = String.valueOf(placement.get("path"));
        final List<Map<String, Object>> free = new ArrayList<>();
        for (final Map<String, Object> field : JsonValues.maps(placement.get(Placement.FIELDS))) {
            try {
                final List<EventSchema.Child> chain = schema.resolve("EventDetail/" + detail + "/" + path + "/"
                                                                     + field.get("path"));
                if (chain.isEmpty() || setValues(chain.getLast().decl(), schema).isEmpty()) {
                    free.add(field);
                }
            } catch (final RuntimeException e) {
                // A path the schema doesn't have: left for the check to refuse, and said there.
                LOGGER.debug("No element at {}/{} for {}: {}", path, field.get("path"), typeId, e.getMessage());
                free.add(field);
            }
        }
        placement.put(Placement.FIELDS, free);
        return !free.isEmpty();
    }

    /// @param placement A suggested placement.
    /// @return What it reads, telling it apart from the type's other suggestions: its field; a group's list with
    ///         `[]` (`event.Members[]`); a pair's list with its name (`event.Parameters[Name]`).
    static String reads(final Map<String, Object> placement) {
        if (placement.get(Placement.FOR_EACH) instanceof final Map<?, ?> forEach) {
            return forEach.get("array") + "[]";
        }
        if (placement.get(Placement.PAIR) instanceof final Map<?, ?> pair) {
            return pair.get("list") + "[" + pair.get("name") + "]";
        }
        return String.valueOf(placement.get(Placement.FIELD));
    }

    /// @param placement A suggested placement.
    /// @return The field of the records it reads: its field, a group's list or a pair's list; null for a fixed
    ///         value.
    static String fieldOf(final Map<String, Object> placement) {
        if (placement.get(Placement.FOR_EACH) instanceof final Map<?, ?> forEach) {
            return ToolText.str(forEach.get("array"));
        }
        if (placement.get(Placement.PAIR) instanceof final Map<?, ?> pair) {
            return ToolText.str(pair.get("list"));
        }
        return ToolText.str(placement.get(Placement.FIELD));
    }

    /// @param placement A suggested placement.
    /// @return It said: `<field> -> <path>`, `the fixed value <value> -> <path>`, a pair's
    ///         `event.Parameters[Name] -> Configuration/Name`, or a group's with its fields,
    ///         `event.Members[] -> Add/User (UPN -> EmailAddress, DisplayName -> Name)`.
    static String said(final Map<String, Object> placement) {
        final String head = (placement.containsKey(VALUE)
                ? "the fixed value " + placement.get(VALUE)
                : reads(placement)) + " -> " + placement.get("path");
        if (!placement.containsKey(Placement.FOR_EACH)) {
            return head;
        }
        return head + " (" + String.join(", ", JsonValues.maps(placement.get(Placement.FIELDS)).stream()
                .map(field -> field.get("field") + " -> " + field.get("path"))
                .toList()) + ")";
    }

    // A group's leaves below the action element (its element's path and each field's); none for another placement.
    private static List<String> leaves(final Map<String, Object> placement) {
        if (!placement.containsKey(Placement.FOR_EACH)) {
            return List.of();
        }
        return JsonValues.maps(placement.get(Placement.FIELDS)).stream()
                .map(field -> placement.get("path") + "/" + field.get("path"))
                .toList();
    }

    /// @param mapping A placement, or a value map's answer: its `map` and `default`.
    /// @param values  The field's distinct values in the records, one more than
    ///                [CatalogueCheckResult.Typing#MOST_VALUES] where it holds more; null where not known.
    /// @return Whether its map gives every value an element value: a default does; else each value in the map
    ///         (where the values aren't known, any map does; where there are more than are kept, only a default).
    static boolean covers(final Map<String, Object> mapping, final List<String> values) {
        if (!(mapping.get(MAP) instanceof final Map<?, ?> map) || map.isEmpty()) {
            return false;
        }
        if (mapping.get(DEFAULT) != null || values == null) {
            return true;
        }
        if (values.size() > CatalogueCheckResult.Typing.MOST_VALUES) {
            return false;
        }
        return values.stream().allMatch(value -> map.containsKey(value) || map.containsKey(value.strip()));
    }

    /// A change applied for the agent: one placement.
    ///
    /// @param change The change proposal: `{op: change, type_id, placements: [one]}`.
    /// @param said   What it places (`<TypeId>: <field> -> <path>`).
    /// @param origin Where it came from: the look, the review, both (agreeing or not), or the review's fixed value.
    record Suggested(Map<String, Object> change, String said, String origin) {

        /// Copies the change.
        Suggested {
            change = Map.copyOf(change);
        }

        /// @return Its event type.
        String typeId() {
            return String.valueOf(change.get("type_id"));
        }

        /// @return Its one placement.
        @SuppressWarnings("unchecked")
        Map<String, Object> placement() {
            return change.get("placements") instanceof final List<?> list && !list.isEmpty()
                   && list.getFirst() instanceof final Map<?, ?> placement
                    ? (Map<String, Object>) placement
                    : Map.of();
        }

        /// @return Whether the vetting is asked of it: the look's alone, or the look's where the review placed the
        ///         field elsewhere; never one the review reached on its own, nor its moves and fixed values.
        boolean vetted() {
            return "look".equals(origin) || origin.startsWith("look ") && origin.contains(", review ");
        }

        /// @return What it places, for telling it applied before: `<TypeId> <path>`.
        String key() {
            final Object placements = change.get("placements");
            final Object path = placements instanceof final List<?> list && !list.isEmpty()
                                && list.getFirst() instanceof final Map<?, ?> placement
                    ? placement.get("path")
                    : null;
            return change.get("type_id") + " " + path;
        }
    }

    /// The suggestions, vetted.
    ///
    /// @param applied   Those to apply.
    /// @param toCheck   Those put to the user, not applied unless they keep them.
    /// @param rejected  Those not applied, said to the agent.
    /// @param over      Those doubted past the cap, applied (among `applied`), counted to the user in one line.
    /// @param notVetted Those the vetting gave no verdict on (it couldn't be had, or its answer left them out): not
    ///                  applied, said to the agent to place only if sure.
    /// @param heldBack  Those left out for want of a value map, each said with why.
    record Suggestions(List<Suggested> applied,
                       List<Doubted> toCheck,
                       List<Doubted> rejected,
                       List<Doubted> over,
                       List<Suggested> notVetted,
                       List<String> heldBack) {

        /// None.
        static final Suggestions NONE = new Suggestions(List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of());
    }

    /// A suggestion the vetting doubted.
    ///
    /// @param suggested The suggestion.
    /// @param why       Why, in the side call's words.
    /// @param required  True where it alone fills an element the schema requires, so it is applied and still put to
    ///                  the user (left as Data, every event of its type would be invalid).
    record Doubted(Suggested suggested, String why, boolean required) {

    }
}
