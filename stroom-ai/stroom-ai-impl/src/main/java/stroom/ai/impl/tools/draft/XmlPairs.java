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

package stroom.ai.impl.tools.draft;

import stroom.ai.impl.tools.ToolText;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// XML name/value lists (decided by the user 2026-12-01, extending [stroom.ai.impl.tools.sample.NameValueLists] to
/// XML element lists): siblings told apart by an attribute naming each (found by shape,
/// [stroom.ai.impl.tools.sample.XmlFields#layout]), each holding one value, its text or another attribute
/// (`<Data Name="TargetUserName">alice</Data>`, `<Item Name="UserId" Value="u1"/>`). The draft's Data entry per
/// keyed sibling (`EventData/Data[@Name='TargetUserName']`) becomes one Data per pair of the list, each named by its
/// pair's name: names the sample didn't show are written too. A sibling placed elsewhere by its key keeps that entry
/// and is left out of the pairs ([stroom.ai.impl.tools.generation.ListPair#nameReadBy]).
final class XmlPairs {

    // A keyed sibling's field: the list, the attribute naming it, its name, and the step to its value (none: its
    // text).
    private static final Pattern KEYED = Pattern.compile("^(?<list>.+)\\[(?<key>@(?:\\*:)?[\\w.-]+)=(?<q>['\"])"
                                                         + "(?<name>.*?)\\k<q>](?<value>/@(?:\\*:)?[\\w.-]+)?$");
    private static final String PATH = "path";
    private static final String FIELD = "field";
    private static final String FIELDS = "fields";
    // The fewest names a list's Data show for it to be drafted as pairs.
    private static final int MIN_NAMES = 2;

    private XmlPairs() {
        // Static only.
    }

    /// The Data entries of keyed siblings, each rule's (and the common ones) at one path, made a Data per pair of
    /// their list.
    ///
    /// @param mapping The draft's mapping, changed in place.
    /// @return The note to add to the draft, or null where no list was found.
    @SuppressWarnings("unchecked")
    static String apply(final Map<String, Object> mapping) {
        final Set<String> lists = new LinkedHashSet<>();
        if (mapping.get("common") instanceof final List<?> common) {
            lists.addAll(apply((List<Map<String, Object>>) common));
        }
        if (mapping.get("events") instanceof final List<?> rules) {
            for (final Object rule : rules) {
                if (rule instanceof final Map<?, ?> map && map.get(FIELDS) instanceof final List<?> fields) {
                    lists.addAll(apply((List<Map<String, Object>>) fields));
                }
            }
        }
        if (lists.isEmpty()) {
            return null;
        }
        return String.join(", ", lists.stream().map(ToolText::repr).toList()) + (lists.size() == 1
                ? " is a name/value list"
                : " are name/value lists") + " of XML elements (each named by an attribute, holding one value): "
               + "drafted as a Data per pair, each named by its pair's name, those the sample didn't show too. A "
               + "pair whose name means an element is placed there by its field (`<list>[@Name='...']`), and "
               + "written there only.";
    }

    // One list of entries: the keyed siblings' Data at one path, of one list, made one Data per pair. Returns the
    // lists so drafted.
    private static Set<String> apply(final List<Map<String, Object>> entries) {
        final Map<List<String>, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        for (final Map<String, Object> entry : entries) {
            if (!ListFields.isPlainData(entry)) {
                continue;
            }
            final Matcher keyed = KEYED.matcher((String) entry.get(FIELD));
            if (!keyed.matches()) {
                continue;
            }
            final String value = keyed.group("value") == null
                    ? "."
                    : keyed.group("value").substring(1);
            groups.computeIfAbsent(List.of((String) entry.get(PATH), keyed.group("list"), keyed.group("key"), value),
                    ignored -> new ArrayList<>()).add(entry);
        }
        final Set<String> drafted = new LinkedHashSet<>();
        groups.forEach((group, data) -> {
            if (data.size() < MIN_NAMES) {
                return;
            }
            final Map<String, Object> pair = new LinkedHashMap<>();
            pair.put("list", group.get(1));
            pair.put("name_key", group.get(2));
            pair.put("value_key", group.get(3));
            final Map<String, Object> first = data.getFirst();
            first.clear();
            first.put(PATH, group.get(0));
            first.put("pair", pair);
            data.subList(1, data.size()).forEach(entry -> entries.removeIf(other -> other == entry));
            drafted.add(group.get(1));
        });
        return drafted;
    }
}
