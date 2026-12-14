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

import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.CatalogueValidation;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.sample.KindFields;
import stroom.ai.impl.tools.sample.UnreadItems;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// The evidence `catalogue_event_types` gives the agent to propose a source's event types from, over the build's
/// scope (its source type group): no proposals of its own (product knowledge is the agent's; exact checking the
/// tools').
///
/// * **Fields that would tell records apart** ([KindFields]' value checks, with their exclusions: hosts, nodes,
///   severities, shippers, times), each with its values and their counts, the commonest first, then the rarest
///   (decided by the user, 2026-12-04: a rare logger's records were cut from the top ten and never proposed); never
///   the build's source type field, whose value is one source type's in every record of it. A kind field's values
///   far commoner in the survey than here ([SurveyKindCounts]) are always shown, each with the survey's count
///   (`survey_counts`), and a record of each is among the examples (decided by the user, 2026-12-09).
/// * **Record shapes**: the records by kind value (the check's kinds, over a catalogue with no event types:
///   [stroom.ai.impl.tools.catalogue.KindGroups]), each with its records and the fields it always and sometimes has
///   beyond those every record has (`in_every_record`); records with no kind value by their set of fields.
/// * **Example records**: per shape, those that differ most; rare records (a telling field's value seen once or
///   twice) always among them.
/// * **The seed** ([stroom.ai.impl.tools.catalogue.CatalogueSeed]): the draft's own rules as event types, marked as
///   the draft's (basis `draft`), for the agent to correct rather than start from nothing: nothing of it enters the
///   catalogue by itself.
/// * **Unread items**: each text field (held ones too) whose values list items written `word:value`, no space after
///   the colon, that no pairs reading reads ([UnreadItems]), said with an example.
final class CatalogueEvidence {

    /// The evidence's key for the text fields whose values list items written `word:value` that no pairs reading
    /// reads ([UnreadItems]).
    static final String UNREAD_ITEMS = "unread_items";
    // The commonest values said of a field, before its rarest.
    private static final int VALUES_SHOWN = 10;
    // The most values said of one of the survey's kind fields, the commonest and the rarest.
    private static final int KIND_VALUES_SHOWN = 100;
    // The most of a field's rarest values said after its commonest, of a field not a kind field.
    private static final int RARE_VALUES_SHOWN = 20;
    // A value seen this often or less is rare: its record is always an example.
    private static final int RARE = 2;
    // The most rare records given as examples.
    private static final int RARE_SHOWN = 8;
    // The most of a record's fields, and of a value's characters, an example shows.
    private static final int EXAMPLE_FIELDS = 20;
    private static final int EXAMPLE_VALUE = 100;

    private CatalogueEvidence() {
        // Static only.
    }

    /// @param records         The scope's records as the draft reads them, the fields inside held values among them.
    /// @param asIs            The check of a catalogue with no event types over the scope's records: every record
    ///                        uncatalogued, by kind.
    /// @param seed            The draft's seed.
    /// @param sourceTypeField The build's source type field, or null.
    /// @return The evidence: `fields`, `shapes`, `examples` and `seed`.
    static Map<String, Object> of(final List<Map<String, Object>> records,
                                  final CatalogueCheckResult asIs,
                                  final List<EventType> seed,
                                  final String sourceTypeField) {
        return of(records, asIs, seed, sourceTypeField, Set.of(), null, SurveyKindCounts.Commoner.NONE);
    }

    /// As [#of(List, CatalogueCheckResult, List, String)], the survey's kind fields given up to
    /// [#KIND_VALUES_SHOWN] values, the others [#VALUES_SHOWN] and [#RARE_VALUES_SHOWN] more.
    ///
    /// @param records         The scope's records as the draft reads them, the fields inside held values among them.
    /// @param asIs            The check of a catalogue with no event types over the scope's records.
    /// @param seed            The draft's seed.
    /// @param sourceTypeField The build's source type field, or null.
    /// @param kindFields      The fields the survey found telling the kinds of event apart.
    /// @param surveyDoc       The survey document's name, pointed to for the values not shown, or null.
    /// @param commoner        The kind fields' values far commoner in the survey than in these records.
    /// @return The evidence: `fields`, `shapes`, `examples`, `seed`, `values_said` where values were left out,
    /// `unread_items` where a text field lists items no pairs reading reads, and `commoner_in_survey` where values
    /// are far commoner in the survey.
    @SuppressWarnings("unchecked")
    static Map<String, Object> of(final List<Map<String, Object>> records,
                                  final CatalogueCheckResult asIs,
                                  final List<EventType> seed,
                                  final String sourceTypeField,
                                  final Set<String> kindFields,
                                  final String surveyDoc,
                                  final SurveyKindCounts.Commoner commoner) {
        final List<Map<String, Object>> telling = withoutSourceType(records, sourceTypeField);
        final List<KindFields.Candidate> candidates = KindFields.candidates(telling).candidates();
        final List<Map<String, Object>> fields = new ArrayList<>();
        final Set<Integer> rare = new LinkedHashSet<>();
        final Set<Integer> commonerThere = new LinkedHashSet<>();
        final Set<String> commonerFields = new LinkedHashSet<>(commoner.values().keySet());
        boolean leftOut = false;
        for (final KindFields.Candidate candidate : candidates) {
            final Map<String, Integer> counts = counts(telling, candidate.field());
            final Map<String, Object> field = new LinkedHashMap<>();
            field.put("field", candidate.field());
            field.put("records", candidate.records());
            final Map<String, Long> surveyed = commoner.values().getOrDefault(candidate.field(), Map.of());
            commonerFields.remove(candidate.field());
            final Map<String, Integer> shown = withCommoner(shown(counts, kindFields.contains(candidate.field())
                    ? KIND_VALUES_SHOWN
                    : VALUES_SHOWN + RARE_VALUES_SHOWN), counts, surveyed);
            field.put("values", shown);
            if (!surveyed.isEmpty()) {
                field.put("survey_counts", surveyed);
            }
            if (counts.size() > shown.size()) {
                field.put("more_values", counts.size() - shown.size());
                leftOut = true;
            }
            fields.add(field);
            surveyed.keySet().forEach(value -> firstWith(telling, candidate.field(), value)
                    .ifPresent(commonerThere::add));
            counts.forEach((value, count) -> {
                if (count <= RARE) {
                    firstWith(telling, candidate.field(), value).ifPresent(rare::add);
                }
            });
        }
        // A field the survey signs records by with values commoner there, not among those that would tell these
        // records apart: its values so, all the same.
        for (final String name : commonerFields) {
            final Map<String, Integer> counts = counts(telling, name);
            final Map<String, Long> surveyed = commoner.values().get(name);
            final Map<String, Object> field = new LinkedHashMap<>();
            field.put("field", name);
            field.put("records", counts.values().stream().mapToInt(Integer::intValue).sum());
            field.put("values", withCommoner(Map.of(), counts, surveyed));
            field.put("survey_counts", surveyed);
            fields.add(field);
            surveyed.keySet().forEach(value -> firstWith(telling, name, value).ifPresent(commonerThere::add));
        }
        final Map<String, Object> uncatalogued = (Map<String, Object>) asIs.toJson().get("uncatalogued");
        final List<Map<String, Object>> shapes = new ArrayList<>();
        final List<String> examples = new ArrayList<>();
        for (final Object item : (List<Object>) uncatalogued.getOrDefault("shapes", List.of())) {
            final Map<String, Object> shape = (Map<String, Object>) item;
            final Map<String, Object> kept = new LinkedHashMap<>();
            kept.put("signature", shape.get("signature"));
            kept.put("records", shape.get("records"));
            if (shape.containsKey("always")) {
                kept.put("always", shape.get("always"));
            }
            if (shape.containsKey("sometimes")) {
                kept.put("sometimes", shape.get("sometimes"));
            }
            shapes.add(kept);
            for (final Object example : (List<Object>) shape.getOrDefault("examples", List.of())) {
                if (!examples.contains(String.valueOf(example))) {
                    examples.add(String.valueOf(example));
                }
            }
        }
        // A record of each value commoner in the survey first, then the rare ones.
        commonerThere.stream().limit(RARE_SHOWN).forEach(index -> {
            final String said = said(records.get(index));
            if (!examples.contains(said)) {
                examples.add(said);
            }
        });
        rare.stream().filter(index -> !commonerThere.contains(index)).limit(RARE_SHOWN).forEach(index -> {
            final String said = said(records.get(index));
            if (!examples.contains(said)) {
                examples.add(said);
            }
        });
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("fields", fields);
        if (leftOut) {
            out.put("values_said", "Each field's " + VALUES_SHOWN + " commonest values, then its rarest (up to "
                                   + KIND_VALUES_SHOWN + " in all for the survey's kind fields, " + RARE_VALUES_SHOWN
                                   + " more for the others), with their records; more_values counts those not "
                                   + "shown" + (surveyDoc == null
                    ? ""
                    : ": the survey doc '" + surveyDoc + "' has the kinds of event the survey found") + ".");
        }
        // A text field listing items written word:value, no space after the colon: read by no pairs reading, so
        // said (decided by the user 2026-12-09).
        final List<String> unreadItems = UnreadItems.notes(records);
        if (!unreadItems.isEmpty()) {
            out.put(UNREAD_ITEMS, unreadItems);
        }
        if (!commoner.isEmpty()) {
            out.put("commoner_in_survey", commonerSaid(commoner));
        }
        if (uncatalogued.containsKey("in_every_record")) {
            out.put("in_every_record", uncatalogued.get("in_every_record"));
        }
        out.put("shapes", shapes);
        out.put("examples", examples);
        out.put("seed", seed.stream().map(EventType::toJson).toList());
        return out;
    }

    // The records without the build's source type field, as the records spell it.
    private static List<Map<String, Object>> withoutSourceType(final List<Map<String, Object>> records,
                                                               final String sourceTypeField) {
        if (sourceTypeField == null) {
            return records;
        }
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final Map<String, Object> record : records) {
            final Map<String, Object> copy = new LinkedHashMap<>(record);
            copy.keySet().removeIf(field -> CatalogueValidation.onSourceTypeField(sourceTypeField, field));
            out.add(copy);
        }
        return out;
    }

    // The values said of a field, at most the given: its commonest, then the rest rarest first, each with its records.
    private static Map<String, Integer> shown(final Map<String, Integer> counts, final int most) {
        final List<Map.Entry<String, Integer>> byCount = counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .toList();
        final Map<String, Integer> out = new LinkedHashMap<>();
        byCount.stream().limit(VALUES_SHOWN).forEach(entry -> out.put(entry.getKey(), entry.getValue()));
        if (byCount.size() > VALUES_SHOWN) {
            byCount.subList(VALUES_SHOWN, byCount.size()).stream()
                    .sorted(Map.Entry.comparingByValue())
                    .limit(Math.max(0, most - VALUES_SHOWN))
                    .forEach(entry -> out.put(entry.getKey(), entry.getValue()));
        }
        return out;
    }

    // The values shown, with every value commoner in the survey among them (at its count here, none for one the
    // records lack), in the order shown, then the commoner ones not shown.
    private static Map<String, Integer> withCommoner(final Map<String, Integer> shown,
                                                     final Map<String, Integer> counts,
                                                     final Map<String, Long> surveyed) {
        if (surveyed.isEmpty()) {
            return shown;
        }
        final Map<String, Integer> out = new LinkedHashMap<>(shown);
        surveyed.keySet().forEach(value -> out.putIfAbsent(value, counts.getOrDefault(value, 0)));
        return out;
    }

    // What is said of the values commoner in the survey: how many, of which fields, and the records weighed.
    private static String commonerSaid(final SurveyKindCounts.Commoner commoner) {
        final int size = commoner.size();
        return size + (size == 1
                ? " value"
                : " values") + " of " + String.join(", ", commoner.values().keySet()) + " " + (size == 1
                ? "is"
                : "are") + " at least " + SurveyKindCounts.TIMES + " times commoner in the survey's "
               + commoner.surveyRecords() + " records than in these " + commoner.sampleRecords()
               + " (the survey's count scaled to these records): the survey's counts are in survey_counts beside "
               + "values, and a record of each is among the examples where these records hold one.";
    }

    // Each value of the field, with the records holding it.
    private static Map<String, Integer> counts(final List<Map<String, Object>> records, final String field) {
        final Map<String, Integer> out = new LinkedHashMap<>();
        for (final Map<String, Object> record : records) {
            final Object value = record.get(field);
            if (value != null && !String.valueOf(value).isBlank()) {
                out.merge(String.valueOf(value), 1, Integer::sum);
            }
        }
        return out;
    }

    private static Optional<Integer> firstWith(final List<Map<String, Object>> records,
                                                         final String field,
                                                         final String value) {
        for (int i = 0; i < records.size(); i++) {
            if (value.equals(String.valueOf(records.get(i).get(field)))) {
                return Optional.of(i);
            }
        }
        return Optional.empty();
    }

    // A record as `field=value` pairs, its first fields, each value cut short.
    private static String said(final Map<String, Object> record) {
        final List<String> pairs = new ArrayList<>();
        for (final Map.Entry<String, Object> entry : record.entrySet()) {
            final String value = entry.getValue() == null
                    ? ""
                    : String.valueOf(entry.getValue());
            if (value.isBlank()) {
                continue;
            }
            pairs.add(entry.getKey() + "=" + (value.length() <= EXAMPLE_VALUE
                    ? value
                    : value.substring(0, EXAMPLE_VALUE) + "…"));
            if (pairs.size() == EXAMPLE_FIELDS) {
                break;
            }
        }
        return String.join(" ", pairs);
    }
}
