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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.CatalogueValidation.Problem;
import stroom.ai.impl.tools.sample.ToolJson;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// What the catalogue's check found ([CatalogueCheck]), as the contract's check JSON writes it: compact for the
/// tool's result ([#toJson()]), or in full for the listing the tool saves to the workspace ([#toFullJson()]).
///
/// @param counts       The records each event type recognises, and each of its ways, by TypeId in the catalogue's
///                     order.
/// @param overlaps     Records two event types recognise (refused), one a pair of event types: the first such record.
/// @param uncatalogued The records no event type recognises, by shape.
/// @param unparsed     The records whose held values, read by a condition, don't parse.
/// @param several      Event types whose records may be several event types.
/// @param problems     What is refused: the catalogue's own problems and those its records show.
/// @param notChecked   `not_checked`: conditions the check can't evaluate here (an xpath, a dictionary, a
///                     record-scope test, a field an extraction gives), and placements whose values it can't read (an
///                     xpath's, a lookup's), said and not refused.
/// @param order        The TypeIds in the catalogue's order (more specific first).
/// @param unplaced     The elements the schema requires of an event type's action element that nothing the
///                     catalogue gives writes ([PlacementCheck]): they refuse confirmation, not proposals.
/// @param typing       How many of each event type's fields are typed and kept as Data, by TypeId (those in the
///                     sample only).
/// @param worthALook   `worth_a_look`: what the check finds worth the user's look in an event type and never refuses,
///                     e.g. a TypeId whose verb is an action element other than the one its records are written as.
/// @param heldCuts     The conditions processing's string cut may decide otherwise than read whole ([HeldCut]'s
///                     kinds; each also said in `worth_a_look`): the user's choice for long values decides them.
public record CatalogueCheckResult(Map<String, Count> counts,
                                   List<Overlap> overlaps,
                                   Uncatalogued uncatalogued,
                                   Unparsed unparsed,
                                   List<Several> several,
                                   List<Problem> problems,
                                   List<Problem> notChecked,
                                   List<String> order,
                                   List<Problem> unplaced,
                                   Map<String, Typing> typing,
                                   List<Problem> worthALook,
                                   List<HeldCut> heldCuts) {

    /// The most overlaps the compact form lists.
    public static final int OVERLAPS_SHOWN = 10;
    /// The most shapes of uncatalogued records the compact form lists: the commonest, then the rarest.
    public static final int SHAPES_SHOWN = 10;
    /// Of [#SHAPES_SHOWN], how many are the rarest.
    public static final int RARE_SHAPES_SHOWN = 3;
    /// The most examples a shape has in the compact form.
    public static final int EXAMPLES_SHOWN = 2;
    /// The longest a record's text is in the compact form.
    public static final int EXCERPT = 300;
    /// The longest a record's text is in the full listing.
    public static final int FULL_EXCERPT = 2_000;
    /// The most reasons the compact form gives why held values don't parse.
    public static final int WHY_SHOWN = 5;
    /// The most values of a field the compact form lists for a type that may be several.
    public static final int VALUES_SHOWN = 10;
    /// The compact form's key for the schema's elements every event type with Data fields to account for has open
    /// (`schema`), said once in place of in each one's `to_account.schema`.
    public static final String ELEMENTS_ALL = "elements_all";
    /// The compact form's key for each action element's children, one line each, said once for the event types of
    /// that action element in place of in each one's `to_account`.
    public static final String ELEMENTS_BY_DETAIL = "elements_by_detail";
    /// The compact form's key for the objects the action elements may hold, each with its own leaves, and first what
    /// every object has: said once for the whole check.
    public static final String OBJECTS_ALL = "objects_all";
    /// How an action element's line naming the objects it holds one of starts, the names following, then
    /// [#OBJECTS_SAID_END].
    public static final String ONE_OF_THE_OBJECTS = "one of the objects ";
    /// How an element's line naming the objects it may hold one or more of says them, the names following, then
    /// [#OBJECTS_SAID_END].
    public static final String ONE_OR_MORE_OF_THE_OBJECTS = "one or more of the objects ";
    /// How a line naming objects ends: their leaves are said in [#OBJECTS_ALL].
    public static final String OBJECTS_SAID_END = " (each with its own leaves, in check." + OBJECTS_ALL + ")";
    /// The key in [#OBJECTS_ALL] of what every object has.
    public static final String EVERY_OBJECT = "(every object)";
    /// What an object with nothing of its own has, in [#OBJECTS_ALL].
    public static final String ONLY_WHAT_EVERY_OBJECT_HAS = "only what every object has";
    /// The key of an event type's Data fields to account for, in its typing.
    public static final String TO_ACCOUNT = "to_account";
    /// The most Data fields to account for the compact form lists whole: past it, the first [#DATA_FIELDS_CUT] and
    /// how many more (the saved listing lists every one).
    public static final int DATA_FIELDS_SHOWN = 20;
    /// The Data fields to account for the compact form lists of a longer list.
    public static final int DATA_FIELDS_CUT = 12;

    /// Copies the parts.
    public CatalogueCheckResult {
        counts = Map.copyOf(Objects.requireNonNullElse(counts, Map.of()));
        overlaps = List.copyOf(Objects.requireNonNullElse(overlaps, List.of()));
        several = List.copyOf(Objects.requireNonNullElse(several, List.of()));
        problems = List.copyOf(Objects.requireNonNullElse(problems, List.of()));
        notChecked = List.copyOf(Objects.requireNonNullElse(notChecked, List.of()));
        order = List.copyOf(Objects.requireNonNullElse(order, List.of()));
        unplaced = List.copyOf(Objects.requireNonNullElse(unplaced, List.of()));
        typing = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNullElse(typing, Map.of())));
        worthALook = List.copyOf(Objects.requireNonNullElse(worthALook, List.of()));
        heldCuts = List.copyOf(Objects.requireNonNullElse(heldCuts, List.of()));
    }

    /// A check with no condition read inside a held field the string cut leaves unreadable.
    ///
    /// @param counts       The records each event type recognises.
    /// @param overlaps     Records two event types recognise.
    /// @param uncatalogued The records no event type recognises.
    /// @param unparsed     The records whose held values don't parse.
    /// @param several      Event types whose records may be several.
    /// @param problems     What is refused.
    /// @param notChecked   Conditions not checked.
    /// @param order        The TypeIds in the catalogue's order.
    /// @param unplaced     The elements the schema requires that nothing writes.
    /// @param typing       How many of each event type's fields are typed and kept as Data.
    /// @param worthALook   What is worth the user's look.
    public CatalogueCheckResult(final Map<String, Count> counts,
                                final List<Overlap> overlaps,
                                final Uncatalogued uncatalogued,
                                final Unparsed unparsed,
                                final List<Several> several,
                                final List<Problem> problems,
                                final List<Problem> notChecked,
                                final List<String> order,
                                final List<Problem> unplaced,
                                final Map<String, Typing> typing,
                                final List<Problem> worthALook) {
        this(counts, overlaps, uncatalogued, unparsed, several, problems, notChecked, order, unplaced, typing,
                worthALook, List.of());
    }

    /// A check with nothing found worth a look beyond its typing.
    ///
    /// @param counts       The records each event type recognises.
    /// @param overlaps     Records two event types recognise.
    /// @param uncatalogued The records no event type recognises.
    /// @param unparsed     The records whose held values don't parse.
    /// @param several      Event types whose records may be several.
    /// @param problems     What is refused.
    /// @param notChecked   Conditions not checked.
    /// @param order        The TypeIds in the catalogue's order.
    /// @param unplaced     The elements the schema requires that nothing writes.
    /// @param typing       How many of each event type's fields are typed and kept as Data.
    public CatalogueCheckResult(final Map<String, Count> counts,
                                final List<Overlap> overlaps,
                                final Uncatalogued uncatalogued,
                                final Unparsed unparsed,
                                final List<Several> several,
                                final List<Problem> problems,
                                final List<Problem> notChecked,
                                final List<String> order,
                                final List<Problem> unplaced,
                                final Map<String, Typing> typing) {
        this(counts, overlaps, uncatalogued, unparsed, several, problems, notChecked, order, unplaced, typing,
                List.of());
    }

    /// A check with no placements checked (nothing unplaced, no typing).
    ///
    /// @param counts       The records each event type recognises.
    /// @param overlaps     Records two event types recognise.
    /// @param uncatalogued The records no event type recognises.
    /// @param unparsed     The records whose held values don't parse.
    /// @param several      Event types whose records may be several.
    /// @param problems     What is refused.
    /// @param notChecked   Conditions not checked.
    /// @param order        The TypeIds in the catalogue's order.
    public CatalogueCheckResult(final Map<String, Count> counts,
                                final List<Overlap> overlaps,
                                final Uncatalogued uncatalogued,
                                final Unparsed unparsed,
                                final List<Several> several,
                                final List<Problem> problems,
                                final List<Problem> notChecked,
                                final List<String> order) {
        this(counts, overlaps, uncatalogued, unparsed, several, problems, notChecked, order, List.of(), Map.of(),
                List.of());
    }

    /// @return True if the catalogue can't be confirmed as it is: a problem, an overlap, or a type that may be
    /// several whose warning blocks it. What is not checked doesn't refuse it, nor a high share of fields kept as
    /// Data; an element the schema requires that nothing is placed at refuses only its event type's set
    /// ([#unplacedOf]).
    public boolean refused() {
        return !problems.isEmpty() || !overlaps.isEmpty() || several.stream().anyMatch(Several::blocking);
    }

    /// @param typeIds Event types (a set put to the user), compared ignoring case.
    /// @return The elements the schema requires of their action elements that nothing is placed at: none when the
    /// set can be put to the user.
    public List<Problem> unplacedOf(final Collection<String> typeIds) {
        return unplaced.stream()
                .filter(problem -> typeIds.stream().anyMatch(typeId -> typeId != null
                                                                       && typeId.equalsIgnoreCase(problem.typeId())))
                .toList();
    }

    /// @param typeId An event type's TypeId, compared ignoring case.
    /// @return What the check finds worth a look in it, in words; none when nothing is.
    public List<String> worthALookOf(final String typeId) {
        return worthALook.stream()
                .filter(one -> typeId != null && typeId.equalsIgnoreCase(one.typeId()))
                .map(Problem::problem)
                .toList();
    }

    /// @return The check as the tool's result gives it: counts and problems, the lists cut short, and the schema's
    /// elements every event type with Data fields to account for has open said once ([#ELEMENTS_ALL]), not in each
    /// one's `to_account`.
    public Map<String, Object> toJson() {
        return json(false);
    }

    /// The check of some event types alone, as a long manual's section's proposals are given it: their counts,
    /// overlaps, problems, typing and order; the records no event type recognises, and what doesn't parse, left out.
    ///
    /// @param typeIds The event types' TypeIds.
    /// @return The check of those event types.
    public CatalogueCheckResult ofTypes(final Set<String> typeIds) {
        final Map<String, Count> countsOf = new LinkedHashMap<>();
        counts.forEach((typeId, count) -> {
            if (typeIds.contains(typeId)) {
                countsOf.put(typeId, count);
            }
        });
        final Map<String, Typing> typingOf = new LinkedHashMap<>();
        typing.forEach((typeId, one) -> {
            if (typeIds.contains(typeId)) {
                typingOf.put(typeId, one);
            }
        });
        return new CatalogueCheckResult(countsOf,
                overlaps.stream().filter(overlap -> overlap.typeIds().stream().anyMatch(typeIds::contains)).toList(),
                Uncatalogued.NONE,
                Unparsed.NONE,
                several.stream().filter(one -> typeIds.contains(one.typeId())).toList(),
                ofTypes(problems, typeIds),
                ofTypes(notChecked, typeIds),
                order.stream().filter(typeIds::contains).toList(),
                ofTypes(unplaced, typeIds),
                typingOf,
                ofTypes(worthALook, typeIds),
                heldCuts.stream().filter(cut -> typeIds.contains(cut.typeId())).toList());
    }

    private static List<Problem> ofTypes(final List<Problem> problems, final Set<String> typeIds) {
        return problems.stream()
                .filter(problem -> typeIds.contains(problem.typeId()))
                .toList();
    }

    /// @return The check in full, for the listing saved to the workspace.
    public Map<String, Object> toFullJson() {
        return json(true);
    }

    private Map<String, Object> json(final boolean full) {
        final Map<String, Object> out = new LinkedHashMap<>();
        final Map<String, Object> countsOut = new LinkedHashMap<>();
        for (final String typeId : order) {
            final Count count = counts.get(typeId);
            if (count != null) {
                countsOut.put(typeId, count.toJson());
            }
        }
        counts.forEach((typeId, count) -> countsOut.putIfAbsent(typeId, count.toJson()));
        out.put("counts", countsOut);
        out.put("overlaps", (full
                ? overlaps
                : overlaps.subList(0, Math.min(OVERLAPS_SHOWN, overlaps.size())))
                .stream().map(overlap -> overlap.toJson(full)).toList());
        out.put("uncatalogued", uncatalogued.toJson(full));
        out.put("unparsed", unparsed.toJson(full));
        out.put("several", several.stream().map(one -> one.toJson(full)).toList());
        out.put("problems", problems.stream().map(Problem::toJson).toList());
        if (!notChecked.isEmpty()) {
            out.put("not_checked", notChecked.stream().map(Problem::toJson).toList());
        }
        if (!unplaced.isEmpty()) {
            out.put("unplaced", unplaced.stream().map(Problem::toJson).toList());
        }
        if (!worthALook.isEmpty()) {
            out.put("worth_a_look", worthALook.stream().map(Problem::toJson).toList());
        }
        final Map<String, Typing> shown = new LinkedHashMap<>();
        typing.forEach((typeId, one) -> {
            if (full || one.toAccount() != null || !one.fill().isEmpty() || one.kept() > 0) {
                shown.put(typeId, one);
            }
        });
        final List<String> shared = full
                ? List.of()
                : sharedHomes(shown.values());
        if (!shared.isEmpty()) {
            final Map<String, Object> all = new LinkedHashMap<>();
            all.put("schema", String.join("; ", shared));
            all.put("said", "The schema's elements every event type in typing has open, said once here in place of "
                            + "in each one's " + TO_ACCOUNT + ".schema.");
            out.put(ELEMENTS_ALL, all);
        }
        final Map<String, Object> byDetail = new LinkedHashMap<>();
        shown.values().stream()
                .map(Typing::toAccount)
                .filter(account -> account != null && account.detail() != null && !account.elements().isEmpty())
                .forEach(account -> byDetail.putIfAbsent(account.detail(), account.elements()));
        if (!byDetail.isEmpty()) {
            out.put(ELEMENTS_BY_DETAIL, byDetail);
        }
        final Set<String> saidOnce = Set.copyOf(shared);
        final Map<String, Object> typed = new LinkedHashMap<>();
        shown.forEach((typeId, one) -> typed.put(typeId, one.toJson(typeId, saidOnce, full)));
        if (!typed.isEmpty()) {
            out.put("typing", typed);
        }
        // After the typing (said before it, the event types' own outcomes are boxed less often).
        final Map<String, String> objects = new LinkedHashMap<>();
        shown.values().stream()
                .map(Typing::toAccount)
                .filter(Objects::nonNull)
                .forEach(account -> account.objects().forEach(objects::putIfAbsent));
        if (!objects.isEmpty()) {
            out.put(OBJECTS_ALL, objects);
        }
        out.put("order", order);
        return out;
    }

    // The schema's elements every event type with Data fields to account for has open, in the first one's order,
    // when two or more have (otherwise EventSource's elements and the Outcome, some 370 characters, are repeated in
    // each event type's list, and the typing is cut after the first two in the chat's stub).
    private static List<String> sharedHomes(final Collection<Typing> shown) {
        final List<DataToAccount> could = shown.stream()
                .map(Typing::toAccount)
                .filter(Objects::nonNull)
                .toList();
        if (could.size() < 2) {
            return List.of();
        }
        return could.getFirst().homes().stream()
                .filter(home -> could.stream().allMatch(one -> one.homes().contains(home)))
                .distinct()
                .toList();
    }

    static String excerpt(final String text, final boolean full) {
        final int most = full
                ? FULL_EXCERPT
                : EXCERPT;
        return text == null || text.length() <= most
                ? text
                : text.substring(0, most) + "…";
    }


    // --------------------------------------------------------------------------------


    /// The records an event type recognises.
    ///
    /// @param records        How many, by any of its ways: those it surely recognises (every condition of a way
    ///                       holds), less those the build's mapping's own `drop_when` drops first.
    /// @param byWay          How many each way recognises, in its order (ways may overlap), counted so.
    /// @param mayBe          How many more it may recognise: a condition of its can't be told on them here, and none
    ///                       fails (counted apart, never as recognised or not).
    /// @param mayBeBecause   Why, in words (`a condition on usr can't be checked here`), or null for none.
    /// @param droppedFirst   How many records it recognises the build's mapping's own `drop_when` drops first, before
    ///                       any event rule (they are not in [#records]).
    /// @param droppedFirstBy The drop rules that drop them, in words, or null for none.
    public record Count(int records,
                        List<Integer> byWay,
                        int mayBe,
                        String mayBeBecause,
                        int droppedFirst,
                        String droppedFirstBy) {

        /// Copies the list.
        public Count {
            byWay = List.copyOf(byWay);
        }

        /// The records an event type recognises, every one told.
        ///
        /// @param records How many, by any of its ways.
        /// @param byWay   How many each way recognises, in its order.
        public Count(final int records, final List<Integer> byWay) {
            this(records, byWay, 0, null, 0, null);
        }

        /// @return True if no record is recognised, nor may be: the event type is not in the sample.
        public boolean none() {
            return records == 0 && mayBe == 0;
        }

        Map<String, Object> toJson() {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("records", records);
            out.put("by_way", byWay);
            if (mayBe > 0) {
                out.put("may_be", mayBe);
                out.put("may_be_because", mayBeBecause);
            }
            if (droppedFirst > 0) {
                out.put("dropped_first", droppedFirst);
                out.put("dropped_first_by", droppedFirstBy);
            }
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// A record two (or more) event types recognise: refused, with the fields whose values tell their other records
    /// apart, so one can be tightened, and the condition that tells them apart where one does.
    ///
    /// @param record        The first such record's index in the scope's records (from 0).
    /// @param text          Its text.
    /// @param typeIds       The two event types, in the catalogue's order.
    /// @param tellingFields The fields whose values tell the two types' other records apart, best first.
    /// @param records       How many records both recognise.
    /// @param fix           The negated condition to add to the broader type, or null when none tells them apart.
    public record Overlap(int record, String text, List<String> typeIds, List<TellingField> tellingFields,
                          int records, Fix fix) {

        /// Copies the lists.
        public Overlap {
            typeIds = List.copyOf(typeIds);
            tellingFields = List.copyOf(tellingFields);
        }

        /// An overlap with no condition found to tell the two apart.
        ///
        /// @param record        The first such record's index.
        /// @param text          Its text.
        /// @param typeIds       The two event types.
        /// @param tellingFields The fields whose values tell their other records apart.
        /// @param records       How many records both recognise.
        public Overlap(final int record,
                       final String text,
                       final List<String> typeIds,
                       final List<TellingField> tellingFields,
                       final int records) {
            this(record, text, typeIds, tellingFields, records, null);
        }

        Map<String, Object> toJson(final boolean full) {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("record", record);
            out.put("text", excerpt(text, full));
            out.put("type_ids", typeIds);
            out.put("telling_fields", tellingFields.stream().map(TellingField::toJson).toList());
            if (fix != null) {
                out.put("fix", fix.toJson());
            }
            if (full) {
                out.put("records", records);
            }
            return out;
        }

        /// The condition that tells two overlapping event types apart: added to the broader one's every way, it
        /// recognises none of the records they share, and still all of its own.
        ///
        /// @param typeId    The broader event type's TypeId.
        /// @param condition The condition to add, negated (`not: true`).
        public record Fix(String typeId, Map<String, Object> condition) {

            /// Copies the condition.
            public Fix {
                condition = Collections.unmodifiableMap(new LinkedHashMap<>(condition));
            }

            /// @return It said for the agent: the type, and the condition to add to each of its ways.
            public String said() {
                return "add " + ToolJson.dumps(condition) + " to each way of " + typeId;
            }

            Map<String, Object> toJson() {
                final Map<String, Object> out = new LinkedHashMap<>();
                out.put("type_id", typeId);
                out.put("add_condition", condition);
                return out;
            }
        }
    }


    // --------------------------------------------------------------------------------


    /// A field whose values tell two event types' records apart.
    ///
    /// @param field  The field, as the records spell it.
    /// @param values A few of its values in each type's other records, by TypeId (none where they don't have it).
    public record TellingField(String field, Map<String, List<String>> values) {

        /// Copies the values, in order.
        public TellingField {
            values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }

        Map<String, Object> toJson() {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("field", field);
            out.putAll(values);
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// The records no event type recognises, nor may: the catch-all translates them, but those the build's mapping's
    /// own drop rules drop.
    ///
    /// @param records             How many: those whose held values don't parse among them, as processing writes
    ///                            them to the catch-all too.
    /// @param shapes              Their shapes, commonest first.
    /// @param dropped             How many of them the build's mapping's own drop rules (`drop_when`, events rules
    ///                            with `drop: true`) drop: the rest become Unknown ([#unknown]).
    /// @param mayBeDropped        How many more of them those drop rules may drop: a condition of theirs can't be told
    ///                            on them here.
    /// @param mayBeDroppedBecause Why, in words, or null for none.
    /// @param unparsed            How many of them have held values (JSON or XML a field holds) that don't parse.
    /// @param mayBe               The records no event type surely recognises that some may (a condition of its can't
    ///                            be told on them here), by event type: not among [#records].
    /// @param common              The fields every one of them has, in name order: said once, before their groups.
    public record Uncatalogued(int records,
                               List<Shape> shapes,
                               int dropped,
                               int mayBeDropped,
                               String mayBeDroppedBecause,
                               int unparsed,
                               List<MayBe> mayBe,
                               List<String> common) {

        /// None.
        public static final Uncatalogued NONE = new Uncatalogued(0, List.of());

        /// Copies the lists.
        public Uncatalogued {
            shapes = List.copyOf(shapes);
            mayBe = List.copyOf(Objects.requireNonNullElse(mayBe, List.of()));
            common = List.copyOf(Objects.requireNonNullElse(common, List.of()));
        }

        /// Records no event type recognises, every one told, none of them dropped by the build's mapping.
        ///
        /// @param records How many.
        /// @param shapes  Their shapes, commonest first.
        public Uncatalogued(final int records, final List<Shape> shapes) {
            this(records, shapes, 0);
        }

        /// Records no event type recognises, every one told.
        ///
        /// @param records How many.
        /// @param shapes  Their shapes, commonest first.
        /// @param dropped How many of them the build's mapping's own drop rules drop.
        public Uncatalogued(final int records, final List<Shape> shapes, final int dropped) {
            this(records, shapes, dropped, 0, null, 0, List.of(), List.of());
        }

        /// @return How many of them the catch-all surely writes (as Unknown, or as the event the user said): those
        /// the build's mapping doesn't drop, nor may.
        public int unknown() {
            return records - dropped - mayBeDropped;
        }

        Map<String, Object> toJson(final boolean full) {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("records", records);
            if (dropped > 0) {
                out.put("dropped_by_mapping", dropped);
            }
            if (mayBeDropped > 0) {
                out.put("may_be_dropped_by_mapping", mayBeDropped);
                out.put("may_be_dropped_because", mayBeDroppedBecause);
            }
            if (unparsed > 0) {
                out.put("held_values_unparsed", unparsed);
            }
            if (!mayBe.isEmpty()) {
                out.put("may_be", mayBe.stream().map(MayBe::toJson).toList());
            }
            if (!common.isEmpty()) {
                out.put("in_every_record", full
                        ? common
                        : KindGroups.listed(common));
            }
            out.put("shapes", shown(full).stream().map(shape -> shape.toJson(full)).toList());
            return out;
        }

        // The shapes shown: every one in full; else the commonest, then the rarest (seen once or twice, always
        // among them).
        private List<Shape> shown(final boolean full) {
            if (full || shapes.size() <= SHAPES_SHOWN) {
                return shapes;
            }
            final List<Shape> out = new ArrayList<>(shapes.subList(0, SHAPES_SHOWN - RARE_SHAPES_SHOWN));
            out.addAll(shapes.subList(shapes.size() - RARE_SHAPES_SHOWN, shapes.size()));
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// Records no event type surely recognises that one may: a condition of its can't be told on them here (an
    /// xpath, a dictionary, a record-scope test, a field an extraction gives).
    ///
    /// @param typeId  The event type.
    /// @param records How many.
    /// @param because Why, in words: `a condition on usr can't be checked here`.
    public record MayBe(String typeId, int records, String because) {

        Map<String, Object> toJson() {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("type_id", typeId);
            out.put("records", records);
            out.put("because", because);
            return out;
        }

        /// @return It in words: `3 may be Authenticate-Logon (a condition on usr can't be checked here)`.
        public String said() {
            return records + " may be " + typeId + " (" + because + ")";
        }
    }


    // --------------------------------------------------------------------------------


    /// Records of one kind ([KindGroups]): those with one kind value, or with no kind value, one set of fields.
    ///
    /// @param signature Their key: their kind key (`Operation=Set-Mailbox`), or their fields' signature (as the
    ///                  survey's shapes sign records) where they have no kind value. The catch-all's `caught` keeps
    ///                  it.
    /// @param records   How many.
    /// @param examples  Their texts, the records that differ most first.
    /// @param byKind    True if they are told by a kind value; false by their fields.
    /// @param always    The fields each of them has, beyond those every uncatalogued record has, in name order.
    /// @param sometimes The fields some of them have, with how many, the commonest first.
    public record Shape(String signature,
                        int records,
                        List<String> examples,
                        boolean byKind,
                        List<String> always,
                        Map<String, Integer> sometimes) {

        /// Copies the lists.
        public Shape {
            examples = List.copyOf(examples);
            always = List.copyOf(Objects.requireNonNullElse(always, List.of()));
            sometimes = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNullElse(sometimes,
                    Map.of())));
        }

        /// Records of one set of fields, its fields not said apart.
        ///
        /// @param signature Their fields' signature.
        /// @param records   How many.
        /// @param examples  Their texts.
        public Shape(final String signature, final int records, final List<String> examples) {
            this(signature, records, examples, false, List.of(), Map.of());
        }

        /// @return Them said for the user, short: `4 with Operation=Set-Mailbox; always MailboxGuid; sometimes
        /// ClientIP (3)`, each list at most [KindGroups#FIELDS_SHOWN] fields; records with no kind value `with no
        /// kind value`, what their message field holds, and their fields beyond those every record has.
        public String said() {
            final StringBuilder out = new StringBuilder().append(records).append(" with ").append(shownSignature());
            if (!always.isEmpty()) {
                out.append("; always ").append(KindGroups.listed(always));
            }
            if (!sometimes.isEmpty()) {
                out.append("; sometimes ").append(KindGroups.counted(sometimes));
            }
            return out.toString();
        }

        // The key as shown: a kind key whole; for records with no kind value, their fields being listed apart
        // (always, sometimes), what their message field holds.
        private String shownSignature() {
            if (byKind) {
                return signature;
            }
            final int message = signature.indexOf(" > ");
            return "no kind value" + (message < 0
                    ? ""
                    : ToolText.head(signature.substring(message), KindGroups.LONGEST_KEY));
        }

        Map<String, Object> toJson(final boolean full) {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("signature", full
                    ? signature
                    : shownSignature());
            out.put("records", records);
            if (!always.isEmpty()) {
                out.put("always", full
                        ? always
                        : KindGroups.listed(always));
            }
            if (!sometimes.isEmpty()) {
                out.put("sometimes", full
                        ? sometimes
                        : KindGroups.counted(sometimes));
            }
            out.put("examples", (full
                    ? examples
                    : examples.subList(0, Math.min(EXAMPLES_SHOWN, examples.size())))
                    .stream().map(text -> excerpt(text, full)).toList());
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// The records whose held values, read by a condition, don't parse: no condition inside them holds (but a
    /// `not`), as in processing.
    ///
    /// @param records How many.
    /// @param why     Why, each reason once.
    public record Unparsed(int records, List<String> why) {

        /// None.
        public static final Unparsed NONE = new Unparsed(0, List.of());

        /// Copies the list.
        public Unparsed {
            why = List.copyOf(why);
        }

        Map<String, Object> toJson(final boolean full) {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("records", records);
            out.put("why", full
                    ? why
                    : why.subList(0, Math.min(WHY_SHOWN, why.size())));
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// An event type whose records may be several event types: they split by a field of their own, or come in
    /// clearly different shapes.
    ///
    /// @param typeId   The event type.
    /// @param byField  The field they split by, or null.
    /// @param shapes   Their clearly different shapes, or none.
    /// @param blocking True when it can't be confirmed until it is split or said to be one (`one_type_because`): the
    ///                 draft's seed.
    public record Several(String typeId, ByField byField, List<ShapeCount> shapes, boolean blocking) {

        /// Copies the list.
        public Several {
            shapes = List.copyOf(shapes);
        }

        Map<String, Object> toJson(final boolean full) {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("type_id", typeId);
            out.put("by_field", byField == null
                    ? null
                    : byField.toJson(full));
            out.put("shapes", shapes.stream().map(ShapeCount::toJson).toList());
            out.put("blocking", blocking);
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// A field an event type's records split by, and how many records have each of its values.
    ///
    /// @param field  The field.
    /// @param values Its values and their records, commonest first.
    public record ByField(String field, Map<String, Integer> values) {

        /// Copies the values, in order.
        public ByField {
            values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }

        Map<String, Object> toJson(final boolean full) {
            final Map<String, Object> shown = new LinkedHashMap<>();
            values.entrySet().stream()
                    .limit(full
                            ? Long.MAX_VALUE
                            : VALUES_SHOWN)
                    .forEach(entry -> shown.put(entry.getKey(), entry.getValue()));
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("field", field);
            out.put("values", shown);
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// One of an event type's shapes, and how many of its records have it.
    ///
    /// @param signature The shape's signature.
    /// @param records   How many.
    public record ShapeCount(String signature, int records) {

        Map<String, Object> toJson() {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("signature", signature);
            out.put("records", records);
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// How an event type's records are written: how many of their fields are typed (its placements, who acted, its
    /// outcome, and what the rule its translation starts from writes at elements of their own) and how many kept as
    /// Data (the rest its records hold, but those common to every event and the vendor's code).
    ///
    /// @param typed     The fields typed.
    /// @param data      The fields kept as Data.
    /// @param fill      Each placed field's fill rate in the type's records, e.g. `7 of 9`.
    /// @param kept      How many of the Data fields the event type keeps as Data with why (`kept_as_data`).
    /// @param toAccount The Data fields not yet accounted for (placed, or kept as Data with why), with the schema's
    ///                  elements, or null when every one is: told to the agent in the check's result, never to the
    ///                  user, and never refusing anything.
    /// @param values    Each of the type's fields' distinct values in its records (placed and Data), at most
    ///                  [#MOST_VALUES] and one more where it holds more: what a value map must cover (a map asked from
    ///                  one example can leave a value the records hold, e.g. "Partial Success", unmapped, and its
    ///                  events without an outcome). Never in the JSON.
    public record Typing(int typed, int data, Map<String, String> fill, int kept, DataToAccount toAccount,
                         Map<String, List<String>> values) {

        /// The most distinct values a field's are kept by; one more says it holds more.
        public static final int MOST_VALUES = 12;

        /// The key a name/value list's pair is said by, in [#fill()] and [#values()]: its list and its name, as a
        /// pair typed is said.
        ///
        /// @param list The list, e.g. `event.Parameters`.
        /// @param name The pair's name, e.g. `MoveToFolder`.
        /// @return E.g. `event.Parameters (MoveToFolder)`.
        public static String pairKey(final Object list, final Object name) {
            return list + " (" + name + ")";
        }

        /// The key an array of objects' items' key is said by in [#values()]: what a group's field reading that key
        /// writes.
        ///
        /// @param array The array, e.g. `event.Folders`.
        /// @param key   A key of its items, e.g. `Path`.
        /// @return E.g. `event.Folders[].Path`.
        public static String itemKey(final Object array, final Object key) {
            return array + "[]." + key;
        }

        /// Copies the fill rates and values, in order.
        public Typing {
            fill = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNullElse(fill, Map.of())));
            final Map<String, List<String>> copied = new LinkedHashMap<>();
            Objects.requireNonNullElse(values, Map.<String, List<String>>of())
                    .forEach((field, held) -> copied.put(field, List.copyOf(held)));
            values = Collections.unmodifiableMap(copied);
        }

        /// As the canonical constructor, with no fields' values.
        ///
        /// @param typed     The fields typed.
        /// @param data      The fields kept as Data.
        /// @param fill      Each placed field's fill rate.
        /// @param kept      How many Data fields are kept as Data with why.
        /// @param toAccount The Data fields not yet accounted for, or null.
        public Typing(final int typed,
                      final int data,
                      final Map<String, String> fill,
                      final int kept,
                      final DataToAccount toAccount) {
            this(typed, data, fill, kept, toAccount, Map.of());
        }

        // As JSON, the schema's elements said once for every event type ([#ELEMENTS_ALL]) left out, and a long list of
        // Data fields to account for cut unless in full.
        Map<String, Object> toJson(final String typeId, final Set<String> saidOnce, final boolean full) {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("typed", typed);
            out.put("data", data);
            if (!fill.isEmpty()) {
                out.put("fill", fill);
            }
            if (kept > 0) {
                out.put("kept_as_data", kept);
            }
            if (toAccount != null) {
                out.put(TO_ACCOUNT, toAccount.toJson(typeId, saidOnce, full));
            }
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// An event type's Data fields not yet accounted for (the agent accounts for each, placed at the element that means
    /// it or kept as Data with why; keeping one as Data is as good an answer, and nothing is refused for them): the
    /// fields, and the schema's elements below its action element and in EventSource for the agent to judge by.
    /// Generic: no field is matched to an element by its name; the agent says what it knows of the source.
    ///
    /// @param data   Every one of the fields, the event type's own first, each with its fill rate and an example
    ///               value, e.g. `event.Subject (3/3, e.g. 'Report 1')`: the compact form cuts a list longer than
    /// [#DATA_FIELDS_SHOWN], the saved listing never does.
    /// @param homes  The schema's elements below the action element: those under the objects the event type writes,
    ///               then its action element's other children (capped), e.g. `Email: Id, Subject, From/EmailAddress`.
    /// @param arrays Those whose values are lists, with their items' keys (capped; e.g. a team's members), the
    ///               name/value lists with their pairs' names, and the old/new lists with their properties' names.
    /// @param detail   Its action element, whose children are said once in [#ELEMENTS_BY_DETAIL].
    /// @param elements The action element's children, one line each.
    /// @param objects  The objects the action element may hold, each with its own leaves (said once in [#OBJECTS_ALL]).
    public record DataToAccount(List<String> data, List<String> homes, List<String> arrays, String detail,
                                List<String> elements, Map<String, String> objects) {

        /// Copies the lists.
        public DataToAccount {
            data = List.copyOf(Objects.requireNonNullElse(data, List.of()));
            homes = List.copyOf(Objects.requireNonNullElse(homes, List.of()));
            arrays = List.copyOf(Objects.requireNonNullElse(arrays, List.of()));
            elements = List.copyOf(Objects.requireNonNullElse(elements, List.of()));
            objects = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNullElse(objects, Map.of())));
        }

        /// @param data   The fields.
        /// @param homes  The schema's elements in EventSource.
        /// @param arrays The lists of things.
        public DataToAccount(final List<String> data, final List<String> homes, final List<String> arrays) {
            this(data, homes, arrays, null, List.of(), Map.of());
        }

        // As JSON, the elements said once for every event type left out (and the schema with them, when that is
        // all), and a list longer than DATA_FIELDS_SHOWN cut unless in full, saying where every one is.
        Map<String, Object> toJson(final String typeId, final Set<String> saidOnce, final boolean full) {
            final Map<String, Object> out = new LinkedHashMap<>();
            if (full || data.size() <= DATA_FIELDS_SHOWN) {
                out.put("data", data);
            } else {
                final List<String> cut = new ArrayList<>(data.subList(0, DATA_FIELDS_CUT));
                cut.add("… " + (data.size() - DATA_FIELDS_CUT) + " more: the saved listing (the result's listing, or "
                        + "proposed_listing) lists every one at check.typing." + typeId + "." + TO_ACCOUNT + ".data");
                out.put("data", cut);
            }
            if (detail != null && !elements.isEmpty()) {
                out.put("event_detail", detail + " (its elements: " + (full
                        ? String.join("; ", elements)
                        : "check." + ELEMENTS_BY_DETAIL + "." + detail) + ")");
                if (full && !objects.isEmpty()) {
                    out.put(OBJECTS_ALL, objects);
                }
            }
            final List<String> own = homes.stream()
                    .filter(home -> !saidOnce.contains(home))
                    .toList();
            if (!own.isEmpty()) {
                out.put("schema", String.join("; ", own));
            }
            if (!arrays.isEmpty()) {
                out.put("arrays", arrays);
            }
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// A condition processing's string cut may decide otherwise than read whole: recorded, worth a look, never refused,
    /// the user's choice for long values deciding it.
    ///
    /// @param typeId     The event type's (or drop rule's) TypeId.
    /// @param way        The way of recognising it, from 0.
    /// @param field      The condition's field.
    /// @param held       The held field it is read inside.
    /// @param records    The sample records the held field is cut on, where the condition can't be read.
    /// @param decided    Of those, the records the condition goes otherwise on than read whole.
    /// @param holdsOnCut Whether the condition holds on them as processing reads them (a negated one does).
    /// @param drop       True for a drop rule's condition.
    /// @param kind       What the cut does: [#HELD] (inside a held field it leaves unreadable), [#CUT] (a value it
    ///                   shortens, the verdict going otherwise) or [#MAY] (it can read past the cut on a field that
    ///                   may hold such values, though no sampled verdict changes).
    public record HeldCut(String typeId, int way, String field, String held, int records, int decided,
                          boolean holdsOnCut, boolean drop, String kind) {

        /// Read inside a held field the cut leaves unreadable.
        public static final String HELD = "held";
        /// On a value the cut shortens, the verdict on some record going otherwise.
        public static final String CUT = "cut";
        /// May depend on what lies past the cut, no sampled verdict going otherwise.
        public static final String MAY = "may";

        /// A condition read inside a held field.
        ///
        /// @param typeId     The event type's (or drop rule's) TypeId.
        /// @param way        The way of recognising it, from 0.
        /// @param field      The condition's field.
        /// @param held       The held field it is read inside.
        /// @param records    The sample records the held field is cut on.
        /// @param decided    Of those, the records the condition goes otherwise on.
        /// @param holdsOnCut Whether the condition holds on them as processing reads them.
        /// @param drop       True for a drop rule's condition.
        public HeldCut(final String typeId, final int way, final String field, final String held, final int records,
                       final int decided, final boolean holdsOnCut, final boolean drop) {
            this(typeId, way, field, held, records, decided, holdsOnCut, drop, HELD);
        }

    }
}
