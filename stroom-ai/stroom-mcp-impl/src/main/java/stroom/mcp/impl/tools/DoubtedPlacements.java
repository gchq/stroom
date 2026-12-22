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

import stroom.ai.impl.tools.FormPlaceholders;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Placement;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// The suggested placements the vetting doubted and that were not applied ([SuggestedPlacements], kept in the
/// confirmation's marks as `placements_to_check`, by `<TypeId> <path>`): put to the user in one form once every set of
/// event types and the catch-all are confirmed, before the translation (applying all of them the default), and listed
/// in the Events documentation under their event types as suggested, not applied.
///
/// One is open while its event type is in the catalogue and neither places its field (or pair) nor keeps it as Data,
/// and the user hasn't left it as Data nor has applying it been refused. Those the build places by the time the
/// documentation is written are left out of it.
final class DoubtedPlacements {

    /// The key of an entry's placement as said (`<TypeId>: <field> -> <path>`).
    static final String PLACEMENT = "placement";
    /// The key of an entry's reason for the doubt, the vetting's words.
    static final String WHY = "why";
    /// The key of an entry's field of the records (a group's array, a pair's list).
    static final String FIELD = "field";
    /// The key of an entry's change proposal, applied as given where the user applies them.
    static final String CHANGE = "change";
    /// The key of an entry the user left as Data.
    static final String LEFT = "left_as_data";
    /// The key of why applying an entry was refused (by the check, or as it would leave events invalid).
    static final String NOT_APPLIED = "not_applied";
    /// The form's field, and the no-forms argument, for the user's answer.
    static final String ARG = "suggested_placements";
    /// The no-forms answer applying them.
    static final String APPLY = "apply";
    /// The no-forms answer leaving them as Data.
    static final String LEAVE = "leave";
    /// The form's question.
    static final String QUESTION = "Suggested placements in the table above?";
    /// The answer asking for corrections in the user's own words: it shows the box they type them in.
    static final String CORRECTIONS = "Give corrections";
    /// The answer showing the box for the user's corrections, its box required when it is chosen.
    static final Consent.Another CORRECTIONS_BOX = new Consent.Another(CORRECTIONS, FormPlaceholders.of(
            "Keep the first as Data, apply the rest", "your corrections"));
    /// The answer leaving them as Data.
    static final String LEAVE_AS_DATA = "Leave them as Data";

    private DoubtedPlacements() {
        // Static only.
    }

    /// @param doubted A placement the vetting doubted, not applied.
    /// @return Its entry for the confirmation's marks.
    static Map<String, Object> entry(final SuggestedPlacements.Doubted doubted) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(PLACEMENT, doubted.suggested().said());
        out.put(WHY, NullSafe.string(doubted.why()));
        out.put(FIELD, Objects.requireNonNullElse(SuggestedPlacements.fieldOf(doubted.suggested().placement()), ""));
        out.put(CHANGE, doubted.suggested().change());
        return out;
    }

    /// @param confirming The confirmation's marks.
    /// @return Every entry kept, in the order kept.
    static List<Doubted> all(final Map<String, Object> confirming) {
        final List<Doubted> out = new ArrayList<>();
        JsonValues.mapOrEmpty(confirming.get(CatalogueEventTypesTool.PLACEMENTS_TO_CHECK)).forEach((key, value) -> {
            final Map<String, Object> one = JsonValues.mapOrEmpty(value);
            final Map<String, Object> change = JsonValues.mapOrEmpty(one.get(CHANGE));
            if (!change.isEmpty()) {
                out.add(new Doubted(key, change, NullSafe.string(text(one.get(WHY))),
                        Boolean.TRUE.equals(one.get(LEFT)), text(one.get(NOT_APPLIED))));
            }
        });
        return out;
    }

    /// @param confirming The confirmation's marks.
    /// @param catalogue  The catalogue as it stands.
    /// @return Those still open, to put to the user: their event type's in the catalogue, which neither places their
    ///         field nor keeps it as Data, and they are undecided.
    static List<Doubted> open(final Map<String, Object> confirming, final Catalogue catalogue) {
        return all(confirming).stream()
                .filter(one -> !one.left() && one.notApplied() == null)
                .filter(one -> notPlaced(one, catalogue) && !keptAsData(one, catalogue))
                .toList();
    }

    /// @param confirming The confirmation's marks.
    /// @param catalogue  The catalogue as it stands.
    /// @return By TypeId, the lines the documentation lists under the event type as suggested, not applied: every
    ///         entry whose event type is in the catalogue and doesn't place its field, each `<field> -> <element>
    ///         (<why it's doubtful>)`, and why applying it was refused where it was.
    static Map<String, List<String>> notAppliedByType(final Map<String, Object> confirming,
                                                      final Catalogue catalogue) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        for (final Doubted one : all(confirming)) {
            if (notPlaced(one, catalogue)) {
                out.computeIfAbsent(one.typeId(), key -> new ArrayList<>()).add(one.field() + " -> " + one.element()
                        + " (" + ToolText.strip(one.why().strip(), ".") + (one.notApplied() == null
                        ? ""
                        : "; not applied: " + one.notApplied()) + ")");
            }
        }
        return out;
    }

    /// @param confirming The confirmation's marks.
    /// @param catalogue  The catalogue as it stands.
    /// @return By TypeId, the fields of the records read by the entries [#notAppliedByType] lists (a group's array, a
    ///         pair's list), so another list of the documentation doesn't name them again.
    static Map<String, Set<String>> notAppliedFieldsByType(final Map<String, Object> confirming,
                                                           final Catalogue catalogue) {
        final Map<String, Set<String>> out = new LinkedHashMap<>();
        for (final Doubted one : all(confirming)) {
            if (notPlaced(one, catalogue) && !one.source().isBlank()) {
                out.computeIfAbsent(one.typeId(), key -> new LinkedHashSet<>()).add(one.source());
            }
        }
        return out;
    }

    /// @param open The open ones.
    /// @return Them as the table shown before the form: event type, field, suggested element, and why doubtful.
    static String table(final List<Doubted> open) {
        final List<String> lines = new ArrayList<>();
        lines.add("**Suggested placements not applied** (" + open.size() + "): each was doubted when checked, so its "
                  + "field is still Data.");
        lines.add("");
        lines.add("| Event type | Field | Suggested element | Why it's doubtful |");
        lines.add("| --- | --- | --- | --- |");
        open.forEach(one -> lines.add("| `" + CatalogueTables.cell(one.typeId()) + "` | "
                                      + CatalogueTables.cell(one.field()) + " | "
                                      + CatalogueTables.cell(one.element()) + " | "
                                      + CatalogueTables.cell(one.why()) + " |"));
        return String.join("\n", lines);
    }

    /// @param count How many are open.
    /// @return The answer applying them all, the form's first and recommended.
    static String applyAll(final int count) {
        return count == 1
                ? "Apply it (recommended)"
                : "Apply all " + count + " (recommended)";
    }

    /// @param count How many are open.
    /// @return The form's message: what each answer does, in a few words (said for a client showing no buttons).
    static String message(final int count) {
        return (count == 1
                ? "Apply the suggested placement"
                : "Apply the " + count + " suggested placements") + " in the table above, leave them as Data, or "
               + "give corrections";
    }

    /// @param count How many are open.
    /// @return The form's answers, applying them first, giving corrections ([#CORRECTIONS_BOX]) last.
    static List<String> answers(final int count) {
        return List.of(applyAll(count), LEAVE_AS_DATA, CORRECTIONS);
    }

    /// @param confirming The confirmation's marks.
    /// @param keys       The keys of the entries the user left as Data.
    /// @return The marks with them so marked.
    static Map<String, Object> leftAsData(final Map<String, Object> confirming, final Collection<String> keys) {
        return withEach(confirming, keys, LEFT, true);
    }

    /// @param confirming The confirmation's marks.
    /// @param applied    The keys of the entries applied: taken out.
    /// @param refused    By key, why applying an entry was refused.
    /// @return The marks with them so marked.
    static Map<String, Object> applied(final Map<String, Object> confirming,
                                       final Collection<String> applied,
                                       final Map<String, String> refused) {
        final Map<String, Object> out = new LinkedHashMap<>(confirming);
        final Map<String, Object> entries = new LinkedHashMap<>(JsonValues.mapOrEmpty(
                confirming.get(CatalogueEventTypesTool.PLACEMENTS_TO_CHECK)));
        applied.forEach(entries::remove);
        refused.forEach((key, why) -> {
            if (entries.get(key) instanceof final Map<?, ?> entry) {
                final Map<String, Object> marked = new LinkedHashMap<>(JsonValues.map(entry));
                marked.put(NOT_APPLIED, why);
                entries.put(key, marked);
            }
        });
        out.put(CatalogueEventTypesTool.PLACEMENTS_TO_CHECK, entries);
        return out;
    }

    // The marks with each entry given marked so.
    private static Map<String, Object> withEach(final Map<String, Object> confirming,
                                                final Collection<String> keys,
                                                final String mark,
                                                final Object value) {
        final Map<String, Object> out = new LinkedHashMap<>(confirming);
        final Map<String, Object> entries = new LinkedHashMap<>(JsonValues.mapOrEmpty(
                confirming.get(CatalogueEventTypesTool.PLACEMENTS_TO_CHECK)));
        keys.forEach(key -> {
            if (entries.get(key) instanceof final Map<?, ?> entry) {
                final Map<String, Object> marked = new LinkedHashMap<>(JsonValues.map(entry));
                marked.put(mark, value);
                entries.put(key, marked);
            }
        });
        out.put(CatalogueEventTypesTool.PLACEMENTS_TO_CHECK, entries);
        return out;
    }

    // A text kept, or null for none.
    private static String text(final Object value) {
        return value instanceof final String text && !text.isBlank()
                ? text
                : null;
    }

    // Whether the entry's event type is in the catalogue (a drop rule aside) and places neither its field nor its
    // pair anywhere.
    private static boolean notPlaced(final Doubted one, final Catalogue catalogue) {
        final EventType type = catalogue == null
                ? null
                : catalogue.eventType(one.typeId());
        if (type == null || type.drop()) {
            return false;
        }
        final Map<String, Object> placement = one.placement();
        if (placement.get(Placement.PAIR) instanceof final Map<?, ?> pair) {
            return type.allPlacements().stream()
                    .map(Placement::pair)
                    .filter(Objects::nonNull)
                    .noneMatch(placed -> Objects.equals(placed.get("list"), pair.get("list"))
                                         && Objects.equals(placed.get("name"), pair.get("name")));
        }
        final String field = one.source();
        return field.isBlank() || type.allPlacements().stream()
                .noneMatch(placed -> field.equals(placed.field()) || placed.inputs().contains(field));
    }

    // Whether its event type keeps its field as Data, with why (the agent's decision, as the user asked, say).
    private static boolean keptAsData(final Doubted one, final Catalogue catalogue) {
        final EventType type = catalogue.eventType(one.typeId());
        return type != null && type.keptAsData() != null && type.keptAsData().containsKey(one.source());
    }


    // --------------------------------------------------------------------------------


    /// A doubted placement kept.
    ///
    /// @param key        Its key, `<TypeId> <path>`.
    /// @param change     Its change proposal: `{op: change, type_id, placements: [one]}`.
    /// @param why        Why it is doubtful.
    /// @param left       True where the user left it as Data.
    /// @param notApplied Why applying it was refused, or null.
    record Doubted(String key, Map<String, Object> change, String why, boolean left, String notApplied) {

        /// @return Its event type.
        String typeId() {
            return String.valueOf(change.get("type_id"));
        }

        /// @return Its one placement.
        Map<String, Object> placement() {
            final List<Map<String, Object>> placements = JsonValues.maps(change.get("placements"));
            return placements.isEmpty()
                    ? Map.of()
                    : placements.getFirst();
        }

        /// @return The field of the records it reads, as the table says it: a group's `<array>[]`, a pair's
        ///         `<list>[<name>]`.
        String field() {
            return SuggestedPlacements.reads(placement());
        }

        /// @return The field of the records it reads: a group's array, a pair's list; blank for none.
        String source() {
            return NullSafe.string(SuggestedPlacements.fieldOf(placement()));
        }

        /// @return The element it suggests, below the action element (a group's with its fields).
        String element() {
            final String said = SuggestedPlacements.said(placement());
            final int arrow = said.indexOf(" -> ");
            return arrow < 0
                    ? said
                    : said.substring(arrow + 4);
        }
    }
}
