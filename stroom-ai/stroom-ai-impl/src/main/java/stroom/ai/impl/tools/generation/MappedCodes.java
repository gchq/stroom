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

package stroom.ai.impl.tools.generation;

import stroom.ai.impl.tools.validation.EventSchema;

import stroom.ai.impl.tools.ToolText;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// The source's code kept where a map sends values to its default (decided by the user 2026-12-02; eval case 137: a
/// logon's LogonType 5 mapped to Other, and the 5 lost). An entry reading one field through a map with a default
/// has the field's raw value written beside it as Data, named after the field (`LogonType`), for every event, not
/// only those whose value fell to the default: every event then carries the code alike, so a search or an index by
/// the code finds all of them, and the XSLT needs no test of whether the map knew the value. Not where the mapping
/// already writes the field, or a Data of that name.
///
/// Where the Data goes (decided by the user 2026-12-03): a code mapped inside EventDetail is kept as Data of the
/// rule's action element. A code mapped elsewhere (e.g. EventSource/System/Environment) is kept beside the element
/// it was mapped to: in the Data of its nearest ancestor the schema allows one (EventSource/System/Data in 4.1.0,
/// EventSource/Data in 3.5.2), once in the common entries for a common entry, else in the rule. Where no ancestor
/// takes a Data, the rule's action element is used, as for EventDetail.
///
/// The generator, the sample check and the documentation all see a mapping through
/// [#kept(TranslationMapping, EventSchema)], so the events the XSLT writes, what the check says of them and what the
/// documentation says they come from agree.
public final class MappedCodes {

    private static final String DATA = "/Data";
    private static final String EVENT_DETAIL = "EventDetail";

    private MappedCodes() {
        // Static only.
    }

    /// @param mapping A mapping.
    /// @param schema  The event-logging schema, or null (nothing is added without it).
    /// @return The mapping with its mapped codes kept as Data, or the mapping itself where none is added.
    public static TranslationMapping kept(final TranslationMapping mapping, final EventSchema schema) {
        return keep(mapping, schema).mapping();
    }

    /// [#kept(TranslationMapping, EventSchema)], with the entries it added.
    ///
    /// @param mapping A mapping.
    /// @param schema  The event-logging schema, or null (nothing is added without it).
    /// @return The mapping with its mapped codes kept, and each Data entry added (by identity) with the path of the
    /// element whose code it keeps.
    public static Kept keep(final TranslationMapping mapping, final EventSchema schema) {
        if (mapping == null || schema == null) {
            return new Kept(mapping, Map.of());
        }
        final Map<FieldMapping, String> mappedAt = new IdentityHashMap<>();
        final List<FieldMapping> common = new ArrayList<>(mapping.common());
        for (final FieldMapping entry : mapping.common()) {
            final String beside = lossy(entry)
                    ? besideHome(entry, schema)
                    : null;
            if (beside != null && !written(common, entry)) {
                final FieldMapping data = FieldMapping.data(beside, DataNames.itemName(entry.field()), entry.field());
                common.add(data);
                mappedAt.put(data, entry.strippedPath());
            }
        }
        final List<EventRule> rules = new ArrayList<>();
        boolean changed = common.size() != mapping.common().size();
        for (final EventRule rule : mapping.events()) {
            final EventRule kept = kept(rule, mapping.common(), common, schema, mappedAt);
            changed |= kept != rule;
            rules.add(kept);
        }
        if (!changed) {
            return new Kept(mapping, Map.of());
        }
        return new Kept(mapping.withCommonAndShared(common, mapping.shared()).withEvents(rules), mappedAt);
    }

    /// @param entry An entry of a mapping.
    /// @return True if it reads one field through a map with a default: a value the map doesn't hold is written as
    /// the default, and the field's own value is lost unless kept.
    public static boolean lossy(final FieldMapping entry) {
        return entry.hasMap() && entry.defaultValue() != null && entry.field() != null && !entry.field().isBlank()
               && !entry.repeat() && entry.scope() == null && entry.group() == null && entry.item() == null
               && entry.pair() == null && entry.change() == null;
    }

    // The rule with a Data for each field its own entries, and the common ones not kept in common, map lossily.
    private static EventRule kept(final EventRule rule,
                                  final List<FieldMapping> givenCommon,
                                  final List<FieldMapping> common,
                                  final EventSchema schema,
                                  final Map<FieldMapping, String> mappedAt) {
        if (rule.drop()) {
            return rule;
        }
        final String action = MappingFacts.actionHome(rule.fields().stream().map(FieldMapping::path).toList());
        final String actionData = action != null && schema.hasPath(action + DATA)
                ? action + DATA
                : null;
        final List<FieldMapping> all = new ArrayList<>(common);
        all.addAll(rule.fields());
        final List<FieldMapping> added = new ArrayList<>();
        for (final FieldMapping entry : givenCommon) {
            // A common code kept beside its element is in common already.
            if (lossy(entry) && besideHome(entry, schema) == null) {
                keep(entry, actionData, all, added, mappedAt);
            }
        }
        for (final FieldMapping entry : rule.fields()) {
            if (lossy(entry)) {
                keep(entry, Objects.requireNonNullElse(besideHome(entry, schema), actionData), all, added,
                        mappedAt);
            }
        }
        if (added.isEmpty()) {
            return rule;
        }
        final List<FieldMapping> fields = new ArrayList<>(rule.fields());
        fields.addAll(added);
        return rule.withFields(fields);
    }

    // Adds a Data keeping the lossy entry's field at the home given, unless there is none or it is written already.
    private static void keep(final FieldMapping entry,
                             final String home,
                             final List<FieldMapping> all,
                             final List<FieldMapping> added,
                             final Map<FieldMapping, String> mappedAt) {
        if (home == null || written(all, entry)) {
            return;
        }
        final FieldMapping data = FieldMapping.data(home, DataNames.itemName(entry.field()), entry.field());
        all.add(data);
        added.add(data);
        mappedAt.put(data, entry.strippedPath());
    }

    // The Data of the nearest ancestor of an entry outside EventDetail that the schema allows one, or null for an
    // entry inside EventDetail or one no ancestor of which takes a Data.
    private static String besideHome(final FieldMapping entry, final EventSchema schema) {
        final List<String> parts = ToolText.split(entry.strippedPath(), "/");
        if (parts.isEmpty() || EVENT_DETAIL.equals(parts.getFirst())) {
            return null;
        }
        for (int end = parts.size() - 1; end > 0; end--) {
            final String data = String.join("/", parts.subList(0, end)) + DATA;
            if (schema.hasPath(data)) {
                return data;
            }
        }
        return null;
    }

    // True if another of the entries writes the lossy entry's field as it is, or a Data of its name.
    private static boolean written(final List<FieldMapping> entries, final FieldMapping lossy) {
        final String name = DataNames.itemName(lossy.field());
        return entries.stream().anyMatch(other -> other != lossy && writes(other, lossy.field(), name));
    }

    // True if the entry writes the field as it is (no map), or a Data of that name.
    private static boolean writes(final FieldMapping entry, final String field, final String name) {
        return entry.dataName() != null && entry.dataName().equals(name)
               || Objects.equals(entry.field(), field) && !entry.hasMap() && entry.transform() == null;
    }

    /// A mapping with its mapped codes kept.
    ///
    /// @param mapping  The mapping, the codes' Data entries added.
    /// @param mappedAt Each Data entry added (by identity), with the path of the element whose code it keeps.
    public record Kept(TranslationMapping mapping, Map<FieldMapping, String> mappedAt) {
    }
}
