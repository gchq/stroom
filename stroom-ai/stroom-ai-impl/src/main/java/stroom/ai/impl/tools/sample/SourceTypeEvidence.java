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

package stroom.ai.impl.tools.sample;

import stroom.ai.impl.tools.ToolText;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/// What tells a source type field candidate's values apart, said plainly for the user and the agent: the fields that
/// only the records of some of its values have, and the message formats that only some of its values' records hold.
/// Read from the records the candidates were chosen from ([SourceTypeFields#candidates]), so nothing more is read.
///
/// A field counts for a value where at least half of that value's records have it, and against a value where none
/// of its records do; a field some but under half of a value's records have says nothing either way, and is left
/// out. A message format counts for a value where at least a tenth of its records hold it (a source's messages may
/// mix formats), and against one where none do.
public final class SourceTypeEvidence {

    // The share of a value's records that must have a field for the field to be the value's.
    static final double FIELD_SHARE = 0.5;
    // The share of a value's records that must hold a message format for the format to be the value's.
    static final double FORMAT_SHARE = 0.1;
    // The most groups of values said in a form's line, and the most fields or formats said of each.
    static final int FORM_GROUPS = 3;
    static final int FORM_NAMES = 3;
    // The most groups given the agent, and the most fields or formats given of each.
    static final int AGENT_GROUPS = 6;
    static final int AGENT_NAMES = 8;
    // The most of a group's values said.
    private static final int VALUES_SAID = 3;

    private final List<Group> fields;
    private final List<Group> formats;

    private SourceTypeEvidence(final List<Group> fields, final List<Group> formats) {
        this.fields = List.copyOf(fields);
        this.formats = List.copyOf(formats);
    }

    /// The evidence for one candidate.
    ///
    /// @param records The records the candidates were chosen from, parsed (flattened to dotted names); nulls are
    ///                skipped.
    /// @param field   The candidate's field or reading ([SourceTypeFields#valueOf]).
    /// @return What tells its values apart: empty where the records of each value have the same fields and message
    /// formats (they differ in their messages' wording alone, or not at all).
    public static SourceTypeEvidence of(final List<Map<String, Object>> records, final String field) {
        final Set<String> excluded = new HashSet<>();
        excluded.add(field);
        if (SourceTypeReading.isCombination(field)) {
            excluded.addAll(SourceTypeReading.splitParts(field));
        }
        final Map<String, Integer> recordsByValue = new HashMap<>();
        final Map<String, Map<String, Integer>> fieldCounts = new HashMap<>();
        final Map<String, Map<String, Integer>> formatCounts = new HashMap<>();
        for (final Map<String, Object> record : records) {
            if (record == null) {
                continue;
            }
            final String value = SourceTypeFields.valueOf(record, field);
            if (value == null) {
                continue;
            }
            recordsByValue.merge(value, 1, Integer::sum);
            final Map<String, Integer> fieldsOfValue = fieldCounts.computeIfAbsent(value, k -> new HashMap<>());
            for (final String name : namesOf(record)) {
                if (!excluded.contains(name)) {
                    fieldsOfValue.merge(name, 1, Integer::sum);
                }
            }
            // A record with no message has no message format: its fields tell it apart.
            final SourceTypeFields.Held held = SourceTypeFields.held(record);
            if (!SourceTypeFields.NO_MESSAGE.equals(held.format())) {
                formatCounts.computeIfAbsent(value, k -> new HashMap<>()).merge(held.named(), 1, Integer::sum);
            }
        }
        if (recordsByValue.size() < 2) {
            return new SourceTypeEvidence(List.of(), List.of());
        }
        return new SourceTypeEvidence(groups(recordsByValue, fieldCounts, FIELD_SHARE),
                groups(recordsByValue, formatCounts, FORMAT_SHARE));
    }

    /// @return True if anything tells the values apart: a field or a message format only some of them have.
    public boolean found() {
        return !fields.isEmpty() || !formats.isEmpty();
    }

    /// @return The fields only some of the values' records have, grouped by the values that have them, the group
    /// with the most fields first.
    public List<Group> fields() {
        return fields;
    }

    /// @return The message formats only some of the values' records hold, grouped as [#fields()] are.
    public List<Group> formats() {
        return formats;
    }

    /// @return One short plain line for a form, e.g. `Told apart by: ObjectId, SiteUrl, +4 more only in SharePoint,
    /// OneDrive; text, xml html messages only in ExchangeOnline.`; empty where nothing tells the values apart.
    public String said() {
        return found()
                ? "Told apart by: " + listed() + "."
                : "";
    }

    /// @return What tells the values apart, as a table's cell shows it, e.g. `ObjectId, SiteUrl, +4 more only in
    /// SharePoint, OneDrive; text, xml html messages only in ExchangeOnline`; empty where nothing does.
    public String listed() {
        if (!found()) {
            return "";
        }
        final List<String> parts = new ArrayList<>();
        final int fieldGroups = Math.min(FORM_GROUPS, fields.size());
        fields.stream().limit(fieldGroups).forEach(group -> parts.add(listed(group.names(), FORM_NAMES)
                                                                      + " only in "
                                                                      + listed(group.values(), VALUES_SAID)));
        // At least one group of formats, where there is one: a format is a strong sign of another source.
        final int formatGroups = Math.max(1, FORM_GROUPS - fieldGroups);
        formats.stream().limit(formatGroups).forEach(group -> parts.add(listed(group.names(), FORM_NAMES)
                                                                        + " messages only in "
                                                                        + listed(group.values(), VALUES_SAID)));
        return String.join("; ", parts);
    }

    /// @return The evidence as the agent is given it (survey_feed's `told_apart_by`): `fields_only_in` and
    /// `message_formats_only_in`, each a list of `{values, fields|formats, more}`; or `none` where nothing but the
    /// messages' wording tells the values apart.
    public Object json() {
        if (!found()) {
            return "none: the records of each value have the same fields and message formats; only their messages' "
                   + "wording differs";
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        if (!fields.isEmpty()) {
            out.put("fields_only_in", groupsJson(fields, "fields"));
        }
        if (!formats.isEmpty()) {
            out.put("message_formats_only_in", groupsJson(formats, "formats"));
        }
        return out;
    }

    // A record's names: its own fields, and the fields of the JSON its message holds, read as `<message>>key`.
    private static Set<String> namesOf(final Map<String, Object> record) {
        final Set<String> names = new HashSet<>(record.keySet());
        final String message = SourceTypeFields.messageField(record);
        if (message != null) {
            SourceTypeFields.held(record).fields().keySet().forEach(key -> names.add(message + ">" + key));
        }
        return names;
    }

    // The names (fields or formats) each value has, grouped by the values that have them: only names every value
    // either has (at the share given) or lacks entirely, and that some values lack.
    private static List<Group> groups(final Map<String, Integer> recordsByValue,
                                      final Map<String, Map<String, Integer>> counts,
                                      final double share) {
        final Set<String> names = new TreeSet<>(ToolText::compare);
        counts.values().forEach(byName -> names.addAll(byName.keySet()));
        final Map<List<String>, List<String>> namesByValues = new TreeMap<>(Comparator.comparing(Object::toString));
        for (final String name : names) {
            final List<String> having = new ArrayList<>();
            boolean clear = true;
            for (final Map.Entry<String, Integer> entry : recordsByValue.entrySet()) {
                final int held = counts.getOrDefault(entry.getKey(), Map.of()).getOrDefault(name, 0);
                if (held >= share * entry.getValue()) {
                    having.add(entry.getKey());
                } else if (held > 0) {
                    clear = false;
                    break;
                }
            }
            if (clear && !having.isEmpty() && having.size() < recordsByValue.size()) {
                having.sort(Comparator.comparingInt((String value) -> recordsByValue.get(value)).reversed()
                        .thenComparing(ToolText::compare));
                namesByValues.computeIfAbsent(List.copyOf(having), k -> new ArrayList<>()).add(name);
            }
        }
        return namesByValues.entrySet().stream()
                .map(entry -> new Group(entry.getKey(), List.copyOf(entry.getValue())))
                .sorted(Comparator.comparingInt((Group group) -> group.names().size()).reversed()
                        .thenComparing(group -> group.values().toString()))
                .toList();
    }

    private static List<Map<String, Object>> groupsJson(final List<Group> groups, final String key) {
        return groups.stream().limit(AGENT_GROUPS).map(group -> {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("values", group.values());
            out.put(key, group.names().subList(0, Math.min(AGENT_NAMES, group.names().size())));
            if (group.names().size() > AGENT_NAMES) {
                out.put("more", group.names().size() - AGENT_NAMES);
            }
            return out;
        }).toList();
    }

    // The first items, joined, and how many more.
    private static String listed(final List<String> items, final int most) {
        final String shown = String.join(", ", items.subList(0, Math.min(most, items.size())));
        return items.size() > most
                ? shown + ", +" + (items.size() - most) + " more"
                : shown;
    }

    // --------------------------------------------------------------------------------

    /// Fields (or message formats) that only the records of some of a candidate's values have.
    ///
    /// @param values The values whose records have them, the commonest first.
    /// @param names  The fields (or formats), in name order.
    public record Group(List<String> values, List<String> names) {

    }
}
