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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.generation.Condition;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/// Documented event types (`basis: documentation`) the build's sample has no record of, looked for in records read
/// from outside the sample (the documented search, decided by the user 2026-12-05): the records each recognises, as
/// the catalogue's check counts them, and, for those not found, the near misses of their conditions, as the
/// conditions were written from the documentation and may be wrong: the values of each condition's field closest to
/// the value it expects (its commonest values for a test with no expected value), or, where no record has the field,
/// the nearest field names the records have.
///
/// A matcher is made for one call's search and observes every batch of records it matches; the near misses an
/// earlier call kept are merged in when they are said ([#nearMisses]).
public final class DocumentedMatches {

    /// The most values (or field names) said of a condition.
    public static final int CLOSEST = 3;
    /// A near miss's field.
    public static final String FIELD = "field";
    /// A near miss's test, in words.
    public static final String TEST = "test";
    /// A near miss's count of the records read that hold its field.
    public static final String RECORDS_WITH_FIELD = "records_with_field";
    /// A near miss's closest values, each `value`, `records` and `how` (how it differs).
    public static final String CLOSEST_VALUES = "closest";
    /// A near miss's nearest field names, where no record read has its field.
    public static final String NEAREST_FIELDS = "nearest_fields";

    // The most distinct values counted a condition, and field names kept: a search reads many streams.
    private static final int VALUES_KEPT = 2_000;
    private static final int FIELDS_KEPT = 2_000;
    // The longest value kept, and compared.
    private static final int VALUE_CHARS = 200;
    private static final String RECORDS = "records";
    private static final String VALUE = "value";
    private static final String HOW = "how";

    private final List<EventType> types;
    // By TypeId, then by the condition's key (its field and test): what the records read hold of its field.
    private final Map<String, Map<String, Tally>> tallies = new LinkedHashMap<>();
    private final Set<String> fieldNames = new LinkedHashSet<>();

    /// @param types The documented event types looked for.
    public DocumentedMatches(final List<EventType> types) {
        this.types = List.copyOf(types);
    }

    /// The records each event type recognises over a batch of records, as the catalogue's check counts them, the
    /// batch observed for the near misses.
    ///
    /// @param sample A batch of records, read as processing reads them.
    /// @return The records each recognises, by its place in the types given.
    public List<BitSet> match(final CatalogueSample sample) {
        final RecordIndex index = new RecordIndex(sample);
        final List<BitSet> out = CatalogueCheck.recognised(index, types);
        observe(index);
        return out;
    }

    /// The records each event type recognises over a batch of records, nothing observed.
    ///
    /// @param sample A batch of records, read as processing reads them.
    /// @param types  The event types.
    /// @return The records each recognises, by its place in `types`.
    public static List<BitSet> recognised(final CatalogueSample sample, final List<EventType> types) {
        return CatalogueCheck.recognised(new RecordIndex(sample), types);
    }

    /// The near misses of an event type's conditions over every batch observed, an earlier call's merged in: one
    /// entry a condition on a field (a negated one, or one by XPath, aside), with the records read that hold the
    /// field and its values closest to the one expected, or the nearest field names where none does.
    ///
    /// @param type    The event type.
    /// @param earlier Its near misses as an earlier call said them, or none.
    /// @return Its near misses, each [#FIELD], [#TEST], [#RECORDS_WITH_FIELD], and [#CLOSEST_VALUES] or
    /// [#NEAREST_FIELDS].
    public List<Map<String, Object>> nearMisses(final EventType type, final List<Map<String, Object>> earlier) {
        final Map<String, Tally> kept = tallies.getOrDefault(type.typeId(), Map.of());
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final Condition c : conditions(type)) {
            final String key = key(c);
            final Tally tally = new Tally();
            final Tally now = kept.get(key);
            if (now != null) {
                tally.add(now);
            }
            final Set<String> nearestBefore = new LinkedHashSet<>();
            earlier.stream()
                    .filter(entry -> c.field().equals(entry.get(FIELD)) && test(c).equals(entry.get(TEST)))
                    .forEach(entry -> {
                        tally.recordsWithField += number(entry.get(RECORDS_WITH_FIELD));
                        JsonValues.maps(entry.get(CLOSEST_VALUES)).forEach(value -> tally.count(
                                JsonValues.text(value.get(VALUE)), number(value.get(RECORDS))));
                        nearestBefore.addAll(JsonValues.strings(entry.get(NEAREST_FIELDS)));
                    });
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put(FIELD, c.field());
            entry.put(TEST, test(c));
            entry.put(RECORDS_WITH_FIELD, tally.recordsWithField);
            if (tally.recordsWithField == 0) {
                final Set<String> names = new LinkedHashSet<>(fieldNames);
                names.addAll(nearestBefore);
                entry.put(NEAREST_FIELDS, nearestFields(c.field(), names));
            } else {
                entry.put(CLOSEST_VALUES, closest(c, tally));
            }
            out.add(entry);
        }
        return out;
    }

    /// A near miss said in a line, for the user: `action (equals 'logon'): closest 'Logon' (12 records, differs only
    /// in case)`, or `action (equals 'logon'): no record read has it; nearest fields: act, actions`.
    ///
    /// @param nearMiss A near miss, as [#nearMisses] gives it.
    /// @return It in words.
    public static String said(final Map<String, Object> nearMiss) {
        final String head = nearMiss.get(FIELD) + " (" + nearMiss.get(TEST) + ")";
        if (number(nearMiss.get(RECORDS_WITH_FIELD)) == 0) {
            final List<String> nearest = JsonValues.strings(nearMiss.get(NEAREST_FIELDS));
            return head + ": no record read has it" + (nearest.isEmpty()
                    ? ""
                    : "; nearest fields: " + String.join(", ", nearest));
        }
        final List<String> values = new ArrayList<>();
        JsonValues.maps(nearMiss.get(CLOSEST_VALUES)).forEach(value -> values.add("'" + value.get(VALUE) + "' ("
                                                                                  + value.get(RECORDS)
                                                                                  + " records, " + value.get(HOW)
                                                                                  + ")"));
        return head + ": closest " + String.join(", ", values);
    }

    // The records' values of each condition's field counted, and the field names they have.
    private void observe(final RecordIndex index) {
        for (final String name : index.fieldNames()) {
            if (fieldNames.size() >= FIELDS_KEPT) {
                break;
            }
            fieldNames.add(name);
        }
        for (final EventType type : types) {
            final Map<String, Tally> byCondition = tallies.computeIfAbsent(type.typeId(), k -> new LinkedHashMap<>());
            for (final Condition c : conditions(type)) {
                final Tally tally = byCondition.computeIfAbsent(key(c), k -> new Tally());
                for (final List<String> held : index.values(c.field())) {
                    if (held == RecordIndex.UNTOLD) {
                        continue;
                    }
                    final Set<String> distinct = new LinkedHashSet<>();
                    held.stream().filter(value -> !value.isBlank()).forEach(distinct::add);
                    if (!distinct.isEmpty()) {
                        tally.recordsWithField++;
                    }
                    distinct.forEach(value -> tally.count(value, 1));
                }
            }
        }
    }

    // The conditions of an event type's ways a near miss is said of: on a field, not negated, each once.
    private static List<Condition> conditions(final EventType type) {
        final Map<String, Condition> out = new LinkedHashMap<>();
        type.recognisedBy().forEach(way -> way.when().stream()
                .filter(c -> c.field() != null && !c.field().isBlank() && !c.not())
                .forEach(c -> out.putIfAbsent(key(c), c)));
        return List.copyOf(out.values());
    }

    private static String key(final Condition c) {
        return c.field() + "\n" + test(c);
    }

    // A condition's test in words, e.g. `equals 'logon'`.
    private static String test(final Condition c) {
        if (c.equalTo() != null) {
            return "equals '" + c.equalTo() + "'";
        }
        if (c.oneOf() != null) {
            return "one of " + c.oneOf().stream().map(value -> "'" + value + "'").toList();
        }
        if (c.startsWith() != null) {
            return "starts with '" + c.startsWith() + "'";
        }
        if (c.contains() != null) {
            return "contains '" + c.contains() + "'";
        }
        if (c.matches() != null) {
            return "matches '" + c.matches() + "'";
        }
        if (c.inDictionary() != null) {
            return "in dictionary '" + c.inDictionary() + "'";
        }
        return Boolean.FALSE.equals(c.present())
                ? "absent"
                : "present";
    }

    // The values expected of a condition (none for a regex, a dictionary or presence).
    private static List<String> expected(final Condition c) {
        if (c.equalTo() != null) {
            return List.of(c.equalTo());
        }
        if (c.oneOf() != null) {
            return c.oneOf();
        }
        if (c.startsWith() != null) {
            return List.of(c.startsWith());
        }
        if (c.contains() != null) {
            return List.of(c.contains());
        }
        return List.of();
    }

    // The values closest to the expected ones (the commonest where none is expected), closest first, then commonest.
    private static List<Map<String, Object>> closest(final Condition c, final Tally tally) {
        final List<String> expected = expected(c);
        final List<Map<String, Object>> ranked = new ArrayList<>();
        tally.values.forEach((value, records) -> {
            final Closeness closeness = expected.isEmpty()
                    ? new Closeness(0, "one of the commonest")
                    : expected.stream()
                            .map(want -> closeness(c, value, want))
                            .min(Comparator.comparingDouble(Closeness::score))
                            .orElseThrow();
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put(VALUE, value);
            entry.put(RECORDS, records);
            entry.put(HOW, closeness.how());
            entry.put("score", closeness.score());
            ranked.add(entry);
        });
        ranked.sort(Comparator.comparingDouble((Map<String, Object> entry) -> (double) entry.get("score"))
                .thenComparing(entry -> -number(entry.get(RECORDS)))
                .thenComparing(entry -> String.valueOf(entry.get(VALUE))));
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final Map<String, Object> entry : ranked.subList(0, Math.min(CLOSEST, ranked.size()))) {
            entry.remove("score");
            out.add(entry);
        }
        return out;
    }

    // How close a value is to the one expected: 0 only in case, 1 only in spaces or punctuation, 2 one holding the
    // other, 3 and more by the edits between them (lower case), over the longer's length.
    private static Closeness closeness(final Condition c, final String value, final String want) {
        final String compared = c.startsWith() != null && value.length() > want.length()
                ? value.substring(0, want.length())
                : value;
        if (compared.equals(want)) {
            // Another condition of its way fails on it.
            return new Closeness(0, "the value expected");
        }
        final String a = compared.toLowerCase(Locale.ROOT);
        final String b = want.toLowerCase(Locale.ROOT);
        if (a.equals(b)) {
            return new Closeness(0, c.startsWith() != null
                    ? "starts so in another case"
                    : c.contains() != null && !value.equalsIgnoreCase(want)
                            ? "holds it in another case"
                            : "differs only in case");
        }
        if (c.contains() != null && a.contains(b)) {
            return new Closeness(0, "holds it in another case");
        }
        final String plainA = plain(a);
        if (!plainA.isEmpty() && plainA.equals(plain(b))) {
            return new Closeness(1, "differs only in spaces or punctuation");
        }
        final int longer = Math.max(1, Math.max(a.length(), b.length()));
        if (!a.isEmpty() && !b.isEmpty() && (a.contains(b) || b.contains(a))) {
            return new Closeness(2 + (double) Math.abs(a.length() - b.length()) / longer, a.contains(b)
                    ? "holds it"
                    : "is part of it");
        }
        final int edits = edits(a, b);
        return new Closeness(3 + (double) edits / longer, edits + " edit(s) away");
    }

    // The nearest field names to a field: by their last part's edits, then the whole name's.
    private static List<String> nearestFields(final String field, final Set<String> names) {
        final String last = lastPart(field).toLowerCase(Locale.ROOT);
        return names.stream()
                .filter(name -> !name.equals(field))
                .sorted(Comparator.comparingInt((String name) -> edits(lastPart(name).toLowerCase(Locale.ROOT),
                                last))
                        .thenComparingInt(name -> edits(name.toLowerCase(Locale.ROOT), field.toLowerCase(Locale.ROOT)))
                        .thenComparing(name -> name))
                .limit(CLOSEST)
                .toList();
    }

    private static String lastPart(final String field) {
        final int dot = Math.max(field.lastIndexOf('.'), field.lastIndexOf('/'));
        return dot < 0
                ? field
                : field.substring(dot + 1);
    }

    // Letters and digits only.
    private static String plain(final String text) {
        final StringBuilder sb = new StringBuilder();
        text.codePoints().filter(Character::isLetterOrDigit).forEach(sb::appendCodePoint);
        return sb.toString();
    }

    // The edits (insertions, deletions, substitutions) between two texts, each cut to the longest compared.
    static int edits(final String first, final String second) {
        final String a = first.length() > VALUE_CHARS
                ? first.substring(0, VALUE_CHARS)
                : first;
        final String b = second.length() > VALUE_CHARS
                ? second.substring(0, VALUE_CHARS)
                : second;
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                final int substitution = previous[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1)
                        ? 0
                        : 1);
                current[j] = Math.min(substitution, Math.min(previous[j] + 1, current[j - 1] + 1));
            }
            final int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }

    private static long number(final Object value) {
        return value instanceof final Number number
                ? number.longValue()
                : 0;
    }


    // --------------------------------------------------------------------------------


    // What the records read hold of a condition's field: how many hold it, and its values' counts (the first
    // VALUES_KEPT distinct values; later ones only where already counted).
    private static final class Tally {

        private final Map<String, Long> values = new LinkedHashMap<>();
        private long recordsWithField;

        private void count(final String value, final long records) {
            final String kept = value.length() > VALUE_CHARS
                    ? value.substring(0, VALUE_CHARS)
                    : value;
            if (values.containsKey(kept) || values.size() < VALUES_KEPT) {
                values.merge(kept, records, Long::sum);
            }
        }

        private void add(final Tally other) {
            recordsWithField += other.recordsWithField;
            other.values.forEach(this::count);
        }
    }


    // --------------------------------------------------------------------------------


    // How close a value is, lower closer, and how it differs in words.
    private record Closeness(double score, String how) {

    }
}
