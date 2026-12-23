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
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.sample.SplitterSpec;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/// The documented event types the sample has no record of, laid beside the catalogue's confirmed event types once
/// those are confirmed: a documented type whose condition value is a value the sample holds in the same field once
/// both are normalised (case, spaces, punctuation and CamelCase aside: `Open Document` is `OpenDocument`) is the
/// same event type as the confirmed one recognising those records ([#exactMatches]); the rest are laid out for the
/// agent to align ([#layout]), with the values closest to theirs. A documented example is checked as a record of the
/// feed ([#checkExample]): never counted as seen data.
public final class DocumentedReconcile {

    private static final String DESCRIPTION = "EventDetail/Description";
    // The most record fields laid out, and values said of each.
    private static final int FIELDS_LAID_OUT = 200;
    private static final int VALUES_A_FIELD = 3;
    private static final int VALUE_CHARS = 80;

    private DocumentedReconcile() {
    }

    /// @param text A value or name, or null.
    /// @return It normalised: lower case, letters and digits only (so a CamelCase split, spaces and punctuation are
    /// all one); empty for null.
    public static String normalised(final String text) {
        if (text == null) {
            return "";
        }
        final StringBuilder sb = new StringBuilder();
        text.codePoints()
                .filter(Character::isLetterOrDigit)
                .map(Character::toLowerCase)
                .forEach(sb::appendCodePoint);
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    /// The documented event types that are confirmed ones by another spelling: each of a documented type's
    /// `equals` (or `one_of`) values that isn't a value the sample holds in its field, but is one once both are
    /// normalised, where every sampled record holding that value is recognised by the same one confirmed event type.
    ///
    /// @param documented The documented event types the sample has no record of.
    /// @param confirmed  The confirmed event types.
    /// @param sample     The build's sample, as the catalogue reads it.
    /// @return Each match, one at most a documented type, in the order given.
    public static List<Match> exactMatches(final List<EventType> documented,
                                           final List<EventType> confirmed,
                                           final CatalogueSample sample) {
        final List<Match> out = new ArrayList<>();
        if (documented.isEmpty() || confirmed.isEmpty() || sample == null) {
            return out;
        }
        final RecordIndex index = new RecordIndex(sample);
        final List<BitSet> recognised = CatalogueCheck.recognised(index, confirmed);
        for (final EventType type : documented) {
            final Match match = exactMatch(type, confirmed, index, recognised);
            if (match != null) {
                out.add(match);
            }
        }
        return out;
    }

    /// The documented types laid beside the confirmed ones, for the agent to align: each documented type's
    /// conditions with the sampled values closest to theirs (and the confirmed type each belongs to), and the
    /// records' fields with a few of their values, for the documentation's field labels.
    ///
    /// @param documented The documented event types still unmatched.
    /// @param confirmed  The confirmed event types.
    /// @param sample     The build's sample, as the catalogue reads it.
    /// @return `documented` (a line a type) and `record_fields` (a line a field).
    public static Map<String, Object> layout(final List<EventType> documented,
                                             final List<EventType> confirmed,
                                             final CatalogueSample sample) {
        final Map<String, Object> out = new LinkedHashMap<>();
        if (sample == null) {
            out.put("documented", documented.stream().map(EventType::typeId).toList());
            return out;
        }
        final RecordIndex index = new RecordIndex(sample);
        final List<BitSet> recognised = CatalogueCheck.recognised(index, confirmed);
        final DocumentedMatches matches = new DocumentedMatches(documented);
        matches.match(sample);
        final List<String> lines = new ArrayList<>();
        for (final EventType type : documented) {
            final List<String> said = new ArrayList<>();
            for (final Map<String, Object> near : matches.nearMisses(type, List.of())) {
                said.add(DocumentedMatches.said(near) + ownersSaid(String.valueOf(near.get(DocumentedMatches.FIELD)),
                        near, index, confirmed, recognised));
            }
            lines.add(type.typeId() + titleSaid(type) + (said.isEmpty()
                    ? ""
                    : ": " + String.join("; ", said)));
        }
        out.put("documented", lines);
        final List<String> fields = new ArrayList<>();
        for (final String field : index.fieldNames()) {
            if (fields.size() >= FIELDS_LAID_OUT) {
                break;
            }
            final Set<String> values = new LinkedHashSet<>();
            for (final List<String> held : index.values(field)) {
                if (held == RecordIndex.UNTOLD) {
                    continue;
                }
                held.stream().filter(value -> !value.isBlank()).forEach(value -> {
                    if (values.size() < VALUES_A_FIELD) {
                        values.add(cut(value));
                    }
                });
                if (values.size() >= VALUES_A_FIELD) {
                    break;
                }
            }
            fields.add(field + (values.isEmpty()
                    ? ""
                    : ": " + String.join(" | ", values)));
        }
        out.put("record_fields", fields);
        return out;
    }

    /// A documented example checked as a record of the feed: whether it was read as one (pristine), and if so
    /// whether its event type's conditions recognise it and which of its placements' fields it hasn't.
    ///
    /// @param type   The documented event type the example is of.
    /// @param sample The example read as the build reads its records; null where it couldn't be read.
    /// @return The check.
    public static ExampleCheck checkExample(final EventType type, final CatalogueSample sample) {
        if (sample == null || sample.records().isEmpty() || (sample.unread() != null && !sample.unread().isBlank())) {
            return new ExampleCheck(false, false, List.of(), List.of());
        }
        final RecordIndex index = new RecordIndex(sample);
        if (index.fieldNames().contains(SplitterSpec.UNPARSED)) {
            // Kept by the splitter's catch-all (prose, say), or some of it: not read by the parts the records are.
            return new ExampleCheck(false, false, List.of(), List.of());
        }
        final BitSet recognised = CatalogueCheck.recognised(index, List.of(type)).getFirst();
        final List<String> missing = new ArrayList<>();
        for (final Placement placement : type.allPlacements()) {
            final String field = placement.field();
            if (field != null && !field.isBlank() && !held(index, field) && !missing.contains(field)) {
                missing.add(field);
            }
        }
        return new ExampleCheck(true, recognised.cardinality() == sample.records().size(), missing,
                List.copyOf(index.fieldNames()));
    }

    /// Where a confirmed event type's Description comes from in the translation drafted from the catalogue, as that
    /// writes it: a field of the records holding each event's own message (in the plain draft's rule taking most of
    /// the type's records, else its common entries, else a field of free text a person wrote), else the type's
    /// description as fixed text (also where none of the type's records holds the message).
    ///
    /// @param type    A confirmed event type.
    /// @param sample  The build's sample, as the catalogue reads it; null for none.
    /// @param mapping The plain draft's mapping (`common` and `events`), or null.
    /// @return Where its Description comes from, with the value logged where every record of the type has the same
    /// one (a record lacking the message given the type's description, as the translation gives it).
    public static DescriptionSource descriptionSource(final EventType type,
                                                      final CatalogueSample sample,
                                                      final Map<String, Object> mapping) {
        if (sample == null || sample.records().isEmpty()) {
            return DescriptionSource.FIXED;
        }
        final RecordIndex index = new RecordIndex(sample);
        final BitSet own = CatalogueCheck.recognised(index, List.of(type)).getFirst();
        if (own.isEmpty()) {
            return DescriptionSource.FIXED;
        }
        final Map<String, Object> json = mapping == null
                ? Map.of()
                : mapping;
        Map<String, Object> message = messageEntry(covering(type, index, own, json));
        if (message == null) {
            message = messageEntry(JsonValues.maps(json.get("common")));
        }
        final List<String> fields = new ArrayList<>();
        if (message == null) {
            index.fieldNames().stream()
                    .filter(name -> DraftMapping.FREE_TEXT.matcher(name).matches()
                                    && own.stream().anyMatch(n -> heldText(index, List.of(name), n) != null))
                    .findFirst()
                    .ifPresent(fields::add);
        } else if (message.get("field") instanceof final String field && !field.isBlank()) {
            fields.add(field);
        } else if (JsonValues.truthy(message.get("any_of"))) {
            fields.addAll(JsonValues.strings(message.get("any_of")));
        } else {
            // Read by an xpath: its values aren't told apart here, so taken as varying, never compared.
            return new DescriptionSource(ToolText.str(message.get("xpath")), null, true);
        }
        if (fields.isEmpty() || own.stream().noneMatch(n -> heldText(index, fields, n) != null)) {
            return DescriptionSource.FIXED;
        }
        final Set<String> logged = new LinkedHashSet<>();
        for (int n = own.nextSetBit(0); n >= 0 && logged.size() < 2; n = own.nextSetBit(n + 1)) {
            final String held = heldText(index, fields, n);
            if (held != null) {
                logged.add(held);
            } else if (type.description() != null && !type.description().isBlank()) {
                logged.add(type.description());
            }
        }
        return logged.size() == 1
                ? new DescriptionSource(fields.getFirst(), logged.iterator().next(), false)
                : new DescriptionSource(fields.getFirst(), null, true);
    }

    // The fields of the plain draft's rule taking most of the type's records (each record taken by the first rule
    // recognising it), or none.
    private static List<Map<String, Object>> covering(final EventType type,
                                                      final RecordIndex index,
                                                      final BitSet own,
                                                      final Map<String, Object> mapping) {
        final List<Map<String, Object>> rules = new ArrayList<>();
        final List<EventType> asTypes = new ArrayList<>();
        for (final Map<String, Object> rule : JsonValues.maps(mapping.get("events"))) {
            final List<Map<String, Object>> when = JsonValues.maps(rule.get("when"));
            if (when.isEmpty()) {
                continue;
            }
            try {
                asTypes.add(type.withRecognisedBy(List.of(new Way(when.stream().map(Condition::fromJson).toList(),
                        List.of()))));
                rules.add(rule);
            } catch (final IllegalArgumentException e) {
                // A rule whose conditions don't read takes no records.
            }
        }
        if (rules.isEmpty()) {
            return List.of();
        }
        final List<BitSet> taken = CatalogueCheck.recognised(index, asTypes);
        final int[] counts = new int[rules.size()];
        own.stream().forEach(n -> {
            for (int r = 0; r < taken.size(); r++) {
                if (taken.get(r).get(n)) {
                    counts[r]++;
                    return;
                }
            }
        });
        int best = -1;
        for (int r = 0; r < counts.length; r++) {
            if (counts[r] > 0 && (best < 0 || counts[r] > counts[best])) {
                best = r;
            }
        }
        return best < 0
                ? List.of()
                : JsonValues.maps(rules.get(best).get("fields"));
    }

    // The entry writing the Description from the records (a field, any of several, or an xpath), or null.
    private static Map<String, Object> messageEntry(final List<Map<String, Object>> entries) {
        return entries.stream()
                .filter(entry -> DESCRIPTION.equals(ToolText.strip(ToolText.str(entry.get("path")), "/"))
                                 && (JsonValues.truthy(entry.get("field")) || JsonValues.truthy(entry.get("xpath"))
                                     || JsonValues.truthy(entry.get("any_of"))))
                .findFirst()
                .orElse(null);
    }

    // The first of the fields a record holds text in, or null.
    private static String heldText(final RecordIndex index, final List<String> fields, final int record) {
        for (final String field : fields) {
            final List<String> held = index.values(field).get(record);
            if (held == null || held == RecordIndex.UNTOLD) {
                continue;
            }
            final String text = held.stream().filter(value -> !value.isBlank()).findFirst().orElse(null);
            if (text != null) {
                return text;
            }
        }
        return null;
    }

    // A documented type's match among the confirmed ones, or null.
    private static Match exactMatch(final EventType type,
                                    final List<EventType> confirmed,
                                    final RecordIndex index,
                                    final List<BitSet> recognised) {
        for (final Way way : type.recognisedBy()) {
            for (final Condition c : way.when()) {
                if (c.field() == null || c.not()) {
                    continue;
                }
                final List<String> expected = c.equalTo() != null
                        ? List.of(c.equalTo())
                        : c.oneOf() == null
                                ? List.of()
                                : c.oneOf();
                for (final String want : expected) {
                    final Match match = matchOf(type, c.field(), want, confirmed, index, recognised);
                    if (match != null) {
                        return match;
                    }
                }
            }
        }
        return null;
    }

    private static Match matchOf(final EventType type,
                                 final String field,
                                 final String want,
                                 final List<EventType> confirmed,
                                 final RecordIndex index,
                                 final List<BitSet> recognised) {
        final String plain = normalised(want);
        if (plain.isEmpty()) {
            return null;
        }
        final List<List<String>> values = index.values(field);
        String logged = null;
        final Set<Integer> owners = new LinkedHashSet<>();
        for (int n = 0; n < values.size(); n++) {
            final List<String> held = values.get(n);
            if (held == RecordIndex.UNTOLD || held == null) {
                continue;
            }
            for (final String value : held) {
                if (value.equals(want)) {
                    // The sample holds it as documented: not another spelling.
                    return null;
                }
                if (plain.equals(normalised(value))) {
                    if (logged != null && !logged.equals(value)) {
                        // Several spellings: not certain.
                        return null;
                    }
                    logged = value;
                    owners.add(ownerOf(n, recognised));
                }
            }
        }
        if (logged == null || owners.size() != 1 || owners.contains(-1)) {
            return null;
        }
        final EventType owner = confirmed.get(owners.iterator().next());
        return new Match(type.typeId(), owner.typeId(), field, want, logged);
    }

    // The confirmed type recognising a record (its place), -1 for none or several.
    private static int ownerOf(final int record, final List<BitSet> recognised) {
        int owner = -1;
        for (int t = 0; t < recognised.size(); t++) {
            if (recognised.get(t).get(record)) {
                if (owner >= 0) {
                    return -1;
                }
                owner = t;
            }
        }
        return owner;
    }

    // The confirmed types whose records hold a near miss's closest values, said after it.
    private static String ownersSaid(final String field,
                                     final Map<String, Object> near,
                                     final RecordIndex index,
                                     final List<EventType> confirmed,
                                     final List<BitSet> recognised) {
        final Set<String> closest = new LinkedHashSet<>();
        if (near.get(DocumentedMatches.CLOSEST_VALUES) instanceof final List<?> list) {
            list.forEach(entry -> {
                if (entry instanceof final Map<?, ?> map && map.get("value") != null) {
                    closest.add(String.valueOf(map.get("value")));
                }
            });
        }
        if (closest.isEmpty()) {
            return "";
        }
        final Set<String> owners = new LinkedHashSet<>();
        final List<List<String>> values = index.values(field);
        for (int n = 0; n < values.size(); n++) {
            final List<String> held = values.get(n);
            if (held == RecordIndex.UNTOLD || held == null || held.stream().noneMatch(closest::contains)) {
                continue;
            }
            final int owner = ownerOf(n, recognised);
            if (owner >= 0) {
                owners.add(confirmed.get(owner).typeId());
            }
        }
        return owners.isEmpty()
                ? ""
                : " (confirmed as " + String.join(", ", owners) + ")";
    }

    private static boolean held(final RecordIndex index, final String field) {
        if (index.fieldNames().contains(field)) {
            return true;
        }
        return index.values(field).stream().anyMatch(held -> held != null && held != RecordIndex.UNTOLD
                                                            && !held.isEmpty());
    }

    private static String titleSaid(final EventType type) {
        return type.title() == null || type.title().isBlank()
                ? ""
                : " (" + type.title() + ")";
    }

    private static String cut(final String value) {
        return value.length() > VALUE_CHARS
                ? value.substring(0, VALUE_CHARS) + "…"
                : value;
    }


    // --------------------------------------------------------------------------------


    /// A documented event type that is a confirmed one by another spelling.
    ///
    /// @param documented The documented type's TypeId.
    /// @param sampled    The confirmed type's TypeId.
    /// @param field      The field compared.
    /// @param value      The documented value.
    /// @param logged     The value the records hold.
    public record Match(String documented, String sampled, String field, String value, String logged) {

        /// @return It in words.
        public String said() {
            return documented + " is " + sampled + " (" + field + ": documented '" + value + "', logged '" + logged
                   + "')";
        }
    }


    // --------------------------------------------------------------------------------


    /// Where a confirmed event type's Description comes from ([DocumentedReconcile#descriptionSource]).
    ///
    /// @param field  The field of the records holding each event's message (an xpath where it is read by one); null
    ///               where the Description is the type's description, fixed.
    /// @param value  The message every record of the type has, where they all have the same one; else null.
    /// @param varies True where the records' messages differ (or can't be told here).
    public record DescriptionSource(String field, String value, boolean varies) {

        /// The type's description, as fixed text.
        public static final DescriptionSource FIXED = new DescriptionSource(null, null, false);

        /// @return True where the Description is the type's description, fixed.
        public boolean fixed() {
            return field == null;
        }
    }


    // --------------------------------------------------------------------------------


    /// A documented example checked as a record of the feed.
    ///
    /// @param pristine     True if it was read as a record of the feed, as the build's parser reads its records.
    /// @param recognised   True if its event type's conditions recognise it.
    /// @param missingFields The fields its event type's placements read that it hasn't.
    /// @param fields       Its fields, where pristine.
    public record ExampleCheck(boolean pristine, boolean recognised, List<String> missingFields, List<String> fields) {

    }
}
