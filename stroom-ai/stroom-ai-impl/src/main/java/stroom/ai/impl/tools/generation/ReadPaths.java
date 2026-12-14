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

import stroom.ai.impl.tools.sample.JsonFieldNames;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/// The fields of a JSON record a translation mapping reads, each as the dotted path of its keys from the record
/// (`event.Item.Subject`), a group's item keys under its array (`event.Folders.Id` for a group over `event.Folders`
/// reading each item's `Id`), spelt as [JsonFieldNames] spells a field (`value['@odata.id']`), as the check spells
/// the record's: what the translation's check of fields no rule reads compares a nested field with
/// (chat 211: only the record's own keys were checked, against every key name any template read, so a folder's items
/// and a member's role, in no Event, were never reported). A path reads everything below it (a list read whole, an
/// item read whole).
public final class ReadPaths {

    private ReadPaths() {
        // Static only.
    }

    /// @param mapping A translation mapping.
    /// @return The paths it reads: its entries' (common's and every rule's, groups' within them), its conditions',
    /// its extractions' sources (fields and xpaths) and its ignored_fields.
    public static Set<String> of(final TranslationMapping mapping) {
        final Set<String> out = new TreeSet<>(mapping.ignoredFields());
        final List<String> heldJson = mapping.jsonFields();
        for (final FieldMapping entry : mapping.allEntries()) {
            entry(entry, "", new HashMap<>(), heldJson, out);
        }
        mapping.events().forEach(rule -> conditions(rule.when(), heldJson, out));
        mapping.dropWhen().forEach(rule -> conditions(rule.when(), heldJson, out));
        for (final Extraction extraction : mapping.extract()) {
            add(out, "", extraction.field());
            XPathFieldReads.fields(extraction.xpath(), heldJson).forEach(field -> add(out, "", field));
        }
        return out;
    }

    /// @param paths The paths read, spelt as [JsonFieldNames] spells them.
    /// @return The record's keys (as the record holds them, not spelt: `x.y` of `['x.y'].c`) some path reads below
    /// but none reads whole: those whose nested fields are checked one by one.
    public static Set<String> partlyRead(final Collection<String> paths) {
        final Set<String> out = new TreeSet<>();
        for (final String path : paths) {
            final List<String> keys = JsonFieldNames.keys(path);
            if (keys.size() > 1 && !paths.contains(JsonFieldNames.of(keys.subList(0, 1)))) {
                out.add(keys.getFirst());
            }
        }
        return out;
    }

    // An entry's reads under the prefix (its group's item's path; empty for the record), the items of outer groups
    // by their names.
    private static void entry(final FieldMapping entry,
                              final String prefix,
                              final Map<String, String> frames,
                              final Collection<String> heldJson,
                              final Set<String> out) {
        if (entry.isGroup()) {
            final ItemSource source = entry.group().forEach();
            final String base = source.readsRecord()
                    ? ""
                    : source.item() != null
                            ? frames.getOrDefault(source.item(), prefix)
                            : prefix;
            if (source.array() == null) {
                // A split's or zip's items are text, read whole.
                source.fields().forEach(field -> add(out, base, field));
                return;
            }
            // An array's items are read by the group's fields (each item whole only by a field reading it so): the
            // array itself is no read of what its items hold.
            final String itemPrefix = JsonFieldNames.join(base, source.array());
            final Map<String, String> inner = new HashMap<>(frames);
            inner.put(entry.group().itemName(), itemPrefix);
            entry.group().fields().forEach(field -> entry(field, itemPrefix, inner, heldJson, out));
            return;
        }
        final String own;
        if ("record".equals(entry.scope())) {
            own = "";
        } else if (entry.item() != null && !entry.item().isEmpty()) {
            own = frames.getOrDefault(entry.item(), prefix);
        } else {
            own = prefix;
        }
        if (entry.item() != null && entry.field() == null && !own.isEmpty()) {
            // The item itself.
            out.add(own);
        }
        add(out, own, entry.field());
        if (entry.anyOf() != null) {
            entry.anyOf().forEach(field -> add(out, own, field));
        }
        if (entry.join() != null) {
            entry.join().forEach(field -> add(out, own, field));
        }
        lookup(entry.lookup(), own, heldJson, out);
        if (entry.maskNames() != null) {
            lookup(entry.maskNames().lookup(), own, heldJson, out);
        }
        if (entry.fillTemplate() != null) {
            add(out, own, entry.fillTemplate().valuesField());
            XPathFieldReads.fields(entry.fillTemplate().xpath(), heldJson).forEach(field -> add(out, own, field));
        }
        if (entry.zoneSource() != null) {
            add(out, own, entry.zoneSource().field());
        }
        if (entry.pair() != null) {
            add(out, own, entry.pair().list());
        }
        if (entry.change() != null) {
            add(out, own, entry.change().list());
        }
        XPathFieldReads.fields(entry.xpath(), heldJson).forEach(field -> add(out, own, field));
    }

    // A lookup's key: its key fields, or what its xpath reads.
    private static void lookup(final Lookup lookup,
                               final String own,
                               final Collection<String> heldJson,
                               final Set<String> out) {
        if (lookup != null) {
            lookup.keyFieldNames().forEach(field -> add(out, own, field));
            XPathFieldReads.fields(lookup.xpath(), heldJson).forEach(field -> add(out, own, field));
        }
    }

    private static void conditions(final List<Condition> conditions,
                                   final Collection<String> heldJson,
                                   final Set<String> out) {
        for (final Condition condition : conditions) {
            add(out, "", condition.field());
            XPathFieldReads.fields(condition.xpath(), heldJson).forEach(field -> add(out, "", field));
        }
    }

    private static void add(final Set<String> out, final String prefix, final String field) {
        if (field != null && !field.isBlank()) {
            out.add(JsonFieldNames.join(prefix, field));
        }
    }
}
