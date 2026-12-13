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

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/// Record field names in one spelling (decided by the user 2026-12-13): white space at either end taken off, and each
/// run of white space inside made one space, as XPath's `normalize-space()` makes it (XML's white space: space, tab,
/// new line and carriage return). Case is kept. The sample readers name a record's fields so, so every tool sees one
/// name for a field however the records pad or space it (` user ` is `user`, `Host  Name` is `Host Name`); every
/// argument naming a record field is normalised the same way before it is compared or kept ([#normalise(String)]).
///
/// Two names a record (or a JSON object) holds that normalise alike clash: the one already so spelt (else the first)
/// takes the normalised name, and each other keeps its own spelling ([#names(Collection)]), so neither's value is
/// lost and the draft can ask the user which to rename ([#clashes(Collection, boolean)]).
public final class FieldNames {

    private static final Pattern XML_SPACE_RUN = Pattern.compile("[ \\t\\n\\r]+");

    private FieldNames() {
        // Static only.
    }

    /// @param name A field name, or null.
    /// @return It without white space at either end, each run of white space inside it one space (as XPath's
    /// `normalize-space()`); null for null.
    public static String normalise(final String name) {
        if (name == null) {
            return null;
        }
        final String collapsed = XML_SPACE_RUN.matcher(name).replaceAll(" ");
        final int start = collapsed.startsWith(" ")
                ? 1
                : 0;
        final int end = collapsed.length() > start && collapsed.endsWith(" ")
                ? collapsed.length() - 1
                : collapsed.length();
        return collapsed.substring(start, end);
    }

    /// @param name A field name, or null.
    /// @return True if it is spelt as [#normalise(String)] spells it (null is).
    public static boolean isNormal(final String name) {
        return name == null || name.equals(normalise(name));
    }

    /// @param name A JSON field's name, its keys dotted ([JsonFieldNames]).
    /// @return It with each of its keys normalised ([#normalise(String)]).
    public static String normaliseJson(final String name) {
        if (name == null) {
            return null;
        }
        final List<String> keys = JsonFieldNames.keys(name);
        // Spelt as given where every key is normal already (a name read from XML, say, is no JSON keys' spelling).
        return keys.stream().allMatch(FieldNames::isNormal)
                ? name
                : JsonFieldNames.of(keys.stream().map(FieldNames::normalise).toList());
    }

    /// @param name A field's name.
    /// @param json True for a JSON field's name (each of its keys normalised), false for a Data Splitter's (the
    ///             name whole).
    /// @return True if it is spelt as the readers name a field whose name clashes with no other.
    public static boolean isNormalField(final String name, final boolean json) {
        return json
                ? name.equals(normaliseJson(name))
                : isNormal(name);
    }

    /// The name each of a record's (or a JSON object's) names is read under: its normalised spelling, except where
    /// two normalise alike, when the one already so spelt (else the first) takes it and each other keeps its own
    /// spelling.
    ///
    /// @param names The names as written, in order.
    /// @return Each name as written to the name it is read under, in the same order.
    public static Map<String, String> names(final Collection<String> names) {
        final Set<String> exact = new LinkedHashSet<>();
        names.forEach(name -> {
            if (isNormal(name)) {
                exact.add(name);
            }
        });
        final Set<String> taken = new LinkedHashSet<>(exact);
        final Map<String, String> out = new LinkedHashMap<>();
        for (final String name : names) {
            if (exact.contains(name)) {
                out.put(name, name);
                continue;
            }
            final String normal = normalise(name);
            out.put(name, taken.add(normal)
                    ? normal
                    : name);
        }
        return out;
    }

    /// @param fields A record's fields by their names as written.
    /// @param <V>    The values' type.
    /// @return The fields by the names they are read under ([#names(Collection)]), in the same order.
    public static <V> Map<String, V> normalised(final Map<String, V> fields) {
        final Map<String, String> named = names(fields.keySet());
        final Map<String, V> out = new LinkedHashMap<>();
        fields.forEach((name, value) -> out.putIfAbsent(named.get(name), value));
        return out;
    }

    /// @param fields A record's fields by their names as written.
    /// @return True if reading them changes a name ([#names(Collection)]).
    public static boolean renamesAny(final Collection<String> fields) {
        return fields.stream().anyMatch(name -> !isNormal(name));
    }

    /// The clashes among the names the records' fields are read under: each name that kept its own spelling because
    /// another took its normalised name ([#names(Collection)]).
    ///
    /// @param fields The records' field names, as read, in order.
    /// @param json   True for a JSON input's field names (each key normalised), false for a Data Splitter's.
    /// @return Each clash, by its normalised name, in the order first seen.
    public static List<Clash> clashes(final Collection<String> fields, final boolean json) {
        final Map<String, Set<String>> spellings = new LinkedHashMap<>();
        for (final String field : fields) {
            if (!isNormalField(field, json)) {
                final String normal = json
                        ? normaliseJson(field)
                        : normalise(field);
                spellings.computeIfAbsent(normal, name -> new LinkedHashSet<>(List.of(name))).add(field);
            }
        }
        final List<Clash> out = new ArrayList<>();
        spellings.forEach((name, spelt) -> out.add(new Clash(name, List.copyOf(spelt))));
        return out;
    }

    /// The clashes among one record's (or one JSON object's) field names: those that are one name once normalised,
    /// each named as the readers name it ([#names(Collection)]; a JSON input's names are read so already, each key
    /// on its own).
    ///
    /// @param names A record's field names, as written or as read, in order.
    /// @param json  True for a JSON input's field names (each key normalised), false for a Data Splitter's.
    /// @return Each clash, by its normalised name, in the order first seen; none where every name is normal.
    public static List<Clash> clashesOf(final Collection<String> names, final boolean json) {
        // Most names hold no white space, and so are normal: told without normalising them.
        if (names.stream().allMatch(name -> !holdsSpace(name) || isNormalField(name, json))) {
            return List.of();
        }
        return clashes(json
                ? names
                : names(names).values(), json);
    }

    /// @param record  A record's fields by name, as read.
    /// @param renames The new name of each field (by its name as read) the user renamed.
    /// @param <V>     The values' type.
    /// @return The record with each renamed field (and, for a JSON object, each field below it) under its new name,
    /// in the same order; the record itself when none is renamed.
    public static <V> Map<String, V> renamed(final Map<String, V> record, final Map<String, String> renames) {
        if (renames == null || renames.isEmpty()) {
            return record;
        }
        final Map<String, V> out = new LinkedHashMap<>();
        record.forEach((name, value) -> out.put(renamedName(name, renames), value));
        return out;
    }

    /// @param name    A field's name, as read.
    /// @param renames The new name of each field the user renamed.
    /// @return Its new name: renamed itself, or below a renamed JSON field; else as it is.
    public static String renamedName(final String name, final Map<String, String> renames) {
        final String own = renames.get(name);
        if (own != null) {
            return own;
        }
        for (final Map.Entry<String, String> rename : renames.entrySet()) {
            final String below = JsonFieldNames.below(rename.getKey(), name);
            if (below != null) {
                return JsonFieldNames.join(rename.getValue(), below);
            }
        }
        return name;
    }

    // Whether a name holds any of XML's white space.
    private static boolean holdsSpace(final String name) {
        for (int i = 0; i < name.length(); i++) {
            final char c = name.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                return true;
            }
        }
        return false;
    }



    // --------------------------------------------------------------------------------


    /// Fields whose names normalise alike.
    ///
    /// @param name      The normalised name they share.
    /// @param spellings Their names as read: the one under the normalised name first, then those keeping their own
    ///                  spelling.
    public record Clash(String name, List<String> spellings) {

    }
}
