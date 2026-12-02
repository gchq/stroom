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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/// The source's code kept where a map sends values to its default (decided by the user 2026-12-02; eval case 137: a
/// logon's LogonType 5 mapped to Other, and the 5 lost). An entry reading one field through a map with a default
/// has the field's raw value written beside it as Data of the rule's action element, named after the field
/// (`LogonType`), for every event, not only those whose value fell to the default: every event of the rule then
/// carries the code alike, so a search or an index by the code finds all of them, and the XSLT needs no test of
/// whether the map knew the value. Not where the rule already writes the field, or a Data of that name.
///
/// The generator and the sample check both see a mapping through [#kept(TranslationMapping, EventSchema)], so the
/// events the XSLT writes and what the check says of them agree.
public final class MappedCodes {

    private static final String DATA = "/Data";

    private MappedCodes() {
        // Static only.
    }

    /// @param mapping A mapping.
    /// @param schema  The event-logging schema, or null (nothing is added without it).
    /// @return The mapping with each rule's mapped codes kept as Data, or the mapping itself where none is added.
    public static TranslationMapping kept(final TranslationMapping mapping, final EventSchema schema) {
        if (mapping == null || schema == null) {
            return mapping;
        }
        final List<EventRule> rules = new ArrayList<>();
        boolean changed = false;
        for (final EventRule rule : mapping.events()) {
            final EventRule kept = kept(rule, mapping.common(), schema);
            changed |= kept != rule;
            rules.add(kept);
        }
        return changed
                ? mapping.withEvents(rules)
                : mapping;
    }

    /// @param entry An entry of a mapping.
    /// @return True if it reads one field through a map with a default: a value the map doesn't hold is written as
    /// the default, and the field's own value is lost unless kept.
    public static boolean lossy(final FieldMapping entry) {
        return entry.hasMap() && entry.defaultValue() != null && entry.field() != null && !entry.field().isBlank()
               && !entry.repeat() && entry.scope() == null && entry.group() == null && entry.item() == null
               && entry.pair() == null && entry.change() == null;
    }

    // The rule with a Data for each field its own entries and the common ones map lossily.
    private static EventRule kept(final EventRule rule, final List<FieldMapping> common, final EventSchema schema) {
        if (rule.drop()) {
            return rule;
        }
        final String home = MappingFacts.actionHome(rule.fields().stream().map(FieldMapping::path).toList());
        if (home == null || !schema.hasPath(home + DATA)) {
            return rule;
        }
        final List<FieldMapping> all = new ArrayList<>(common);
        all.addAll(rule.fields());
        final List<FieldMapping> added = new ArrayList<>();
        for (final FieldMapping entry : all) {
            if (!lossy(entry)) {
                continue;
            }
            final String name = DataNames.itemName(entry.field());
            final boolean written = all.stream().anyMatch(other -> other != entry && writes(other, entry.field(),
                    name)) || added.stream().anyMatch(other -> writes(other, entry.field(), name));
            if (!written) {
                added.add(FieldMapping.data(home + DATA, name, entry.field()));
            }
        }
        if (added.isEmpty()) {
            return rule;
        }
        final List<FieldMapping> fields = new ArrayList<>(rule.fields());
        fields.addAll(added);
        return rule.withFields(fields);
    }

    // True if the entry writes the field as it is (no map), or a Data of that name.
    private static boolean writes(final FieldMapping entry, final String field, final String name) {
        return entry.dataName() != null && entry.dataName().equals(name)
               || Objects.equals(entry.field(), field) && !entry.hasMap() && entry.transform() == null;
    }
}
