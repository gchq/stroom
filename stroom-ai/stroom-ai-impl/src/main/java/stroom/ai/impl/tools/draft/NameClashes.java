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
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.FieldNames;
import stroom.ai.impl.tools.sample.SampleProfiler;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Record fields whose names normalise alike (decided by the user 2026-12-13): JSON keys `" user "` and `"user"`, CSV
/// headings `Host Name` and `Host  Name`, a padded and an unpadded regex name. The readers keep the one already so
/// spelt (else the first) under the normalised name and each other under its own spelling ([FieldNames#names]); the
/// draft reads each other one under the name the user gave it (`field_renames`, kept with the build), else one it
/// proposes (`user_2`), and writes the clash into the mapping's `raw_names`, so the XSLT reads each field by its own
/// spelling ([stroom.ai.impl.tools.generation.RawName]).
public final class NameClashes {

    /// The source notes' key for the user's renames: each field's name as read (its own spelling) to the name the
    /// user gave it. Put there by the draft's tool from the build's record.
    public static final String FIELD_RENAMES = "field_renames";
    /// The draft result's key for its clashes: each field keeping its own spelling (`field`), the normalised name
    /// (`name`), the clash's spellings, the name it is read as (`read_as`), and whether the user gave that name.
    public static final String CLASHES = "name_clashes";

    private NameClashes() {
        // Static only.
    }

    /// @param read The records as read.
    /// @return Their fields whose names normalise alike, by the normalised name, in the order first seen.
    public static List<FieldNames.Clash> of(final DraftMapping.Records read) {
        if (read.spec() == null && !json(read)) {
            // XML: an element's or attribute's name holds no white space.
            return List.of();
        }
        final Set<String> names = new LinkedHashSet<>();
        read.records().forEach(record -> names.addAll(record.keySet()));
        return FieldNames.clashes(names, json(read));
    }

    /// @param notes The source notes, or null.
    /// @return The user's renames in them ([#FIELD_RENAMES]): a field's own spelling to its new name.
    public static Map<String, String> renames(final Map<String, Object> notes) {
        final Map<String, String> out = new LinkedHashMap<>();
        if (notes != null && notes.get(FIELD_RENAMES) instanceof final Map<?, ?> given) {
            given.forEach((raw, name) -> {
                if (name instanceof final String text && !text.isBlank()) {
                    out.put(String.valueOf(raw), FieldNames.normalise(text));
                }
            });
        }
        return out;
    }

    /// @param notes   The source notes, or null.
    /// @param renames The user's renames: a field's own spelling to its new name.
    /// @return The notes with the renames ([#FIELD_RENAMES]) for the draft to follow; as given where there are none.
    public static Map<String, Object> withRenames(final Map<String, Object> notes, final Map<String, String> renames) {
        if (renames.isEmpty()) {
            return notes;
        }
        final Map<String, Object> out = notes == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(notes);
        out.put(FIELD_RENAMES, new LinkedHashMap<>(renames));
        return out;
    }

    /// The name each field of a clash that keeps its own spelling is read under: the user's rename, else the
    /// normalised name with the first free `_2`, `_3`... after it.
    ///
    /// @param clashes The clashes.
    /// @param renames The user's renames.
    /// @param taken   The names the records' fields have already.
    /// @return Each such field's own spelling to its name.
    public static Map<String, String> names(final List<FieldNames.Clash> clashes,
                                            final Map<String, String> renames,
                                            final Set<String> taken) {
        final Set<String> used = new LinkedHashSet<>(taken);
        final Map<String, String> out = new LinkedHashMap<>();
        for (final FieldNames.Clash clash : clashes) {
            for (final String spelling : clash.spellings().subList(1, clash.spellings().size())) {
                final String given = renames.get(spelling);
                final String name = given != null
                        ? given
                        : proposed(clash.name(), used);
                used.add(name);
                out.put(spelling, name);
            }
        }
        return out;
    }

    /// @param name A field's normalised name.
    /// @param used The names in use.
    /// @return The name with the first `_n` (from 2) after it that is free.
    public static String proposed(final String name, final Set<String> used) {
        int n = 2;
        while (used.contains(name + "_" + n)) {
            n++;
        }
        return name + "_" + n;
    }

    /// The draft's records, each field of a clash keeping its own spelling read under its name.
    ///
    /// @param read  The records as read.
    /// @param names Each such field's own spelling to its name ([#names]).
    /// @return The records so named; as read where there are none.
    public static DraftMapping.Records renamed(final DraftMapping.Records read, final Map<String, String> names) {
        if (names.isEmpty()) {
            return read;
        }
        final List<Map<String, Object>> records = new ArrayList<>();
        read.records().forEach(record -> records.add(FieldNames.renamed(record, names)));
        return new DraftMapping.Records(read.info(), records, read.spec());
    }

    /// The draft's result with the mapping's `raw_names` for the clashes, and the note saying how they are read.
    ///
    /// @param drafted The draft's result.
    /// @param read    The records as read (before renaming).
    /// @param clashes The clashes.
    /// @param names   Each field keeping its own spelling to its name.
    /// @param renames The user's renames.
    /// @return The result, changed in place.
    @SuppressWarnings("unchecked")
    public static Map<String, Object> noted(final Map<String, Object> drafted,
                                            final DraftMapping.Records read,
                                            final List<FieldNames.Clash> clashes,
                                            final Map<String, String> names,
                                            final Map<String, String> renames) {
        if (clashes.isEmpty()) {
            return drafted;
        }
        if (drafted.get("mapping") instanceof final Map<?, ?> mapping) {
            ((Map<String, Object>) mapping).put(TranslationMapping.RAW_NAMES, rawNames(read, clashes, names));
        }
        final List<Map<String, Object>> said = new ArrayList<>();
        for (final FieldNames.Clash clash : clashes) {
            for (final String spelling : clash.spellings().subList(1, clash.spellings().size())) {
                final Map<String, Object> one = new LinkedHashMap<>();
                one.put("name", clash.name());
                one.put("spellings", clash.spellings());
                one.put("field", spelling);
                one.put("read_as", names.get(spelling));
                one.put("renamed_by_user", renames.containsKey(spelling));
                said.add(one);
            }
        }
        drafted.put(CLASHES, said);
        final List<Object> notes = new ArrayList<>(drafted.get("notes") instanceof final List<?> given
                ? given
                : List.of());
        notes.addFirst(note(clashes, names, renames));
        drafted.put("notes", notes);
        return drafted;
    }

    /// The mapping's `raw_names` for the clashes: each of a clash's fields, under its name in the mapping, with its
    /// own spelling, in the order the records hold them (by which a Data Splitter's names alike once trimmed are told
    /// apart).
    ///
    /// @param read    The records as read (before renaming).
    /// @param clashes The clashes.
    /// @param names   Each field keeping its own spelling to its name ([#names]).
    /// @return The entries, as JSON.
    public static List<Map<String, Object>> rawNames(final DraftMapping.Records read,
                                                     final List<FieldNames.Clash> clashes,
                                                     final Map<String, String> names) {
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final FieldNames.Clash clash : clashes) {
            final List<String> keys = read.records().stream()
                    .map(record -> List.copyOf(record.keySet()))
                    .max(Comparator.comparingLong(held -> clash.spellings().stream().filter(held::contains)
                            .count()))
                    .orElse(List.of());
            final List<String> ordered = new ArrayList<>(clash.spellings());
            ordered.sort(Comparator.comparingInt(spelling -> keys.contains(spelling)
                    ? keys.indexOf(spelling)
                    : Integer.MAX_VALUE));
            for (final String spelling : ordered) {
                final Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("field", names.getOrDefault(spelling, spelling));
                entry.put("raw", spelling);
                out.add(entry);
            }
        }
        return out;
    }

    /// The note telling the agent of the clashes and how they are read.
    ///
    /// @param clashes The clashes.
    /// @param names   Each field keeping its own spelling to its name.
    /// @param renames The user's renames.
    /// @return The note, or null for no clash.
    public static String note(final List<FieldNames.Clash> clashes,
                              final Map<String, String> names,
                              final Map<String, String> renames) {
        if (clashes.isEmpty()) {
            return null;
        }
        final List<String> said = new ArrayList<>();
        for (final FieldNames.Clash clash : clashes) {
            final List<String> others = new ArrayList<>();
            clash.spellings().subList(1, clash.spellings().size()).forEach(spelling -> others.add(
                    ToolText.repr(spelling) + " as '" + names.get(spelling) + "'" + (renames.containsKey(spelling)
                            ? " (the user's name)"
                            : " (proposed)")));
            said.add(clash.spellings().stream().map(ToolText::repr).toList() + " are one name once white space is "
                     + "normalised: " + ToolText.repr(clash.spellings().getFirst()) + " is read as '" + clash.name()
                     + "', " + String.join(", ", others));
        }
        return String.join("; ", said) + ". Each is read by its own spelling (the mapping's " + TranslationMapping
                .RAW_NAMES + "); keep raw_names as drafted.";
    }

    /// The survey's note of the clashes among the records it read (decided by the user 2026-12-13): it names them and
    /// asks nothing, the draft asking the user to rename one of each, or stop.
    ///
    /// @param clashes The clashes.
    /// @return The note, or null for no clash.
    public static String surveyNote(final List<FieldNames.Clash> clashes) {
        if (clashes.isEmpty()) {
            return null;
        }
        final List<String> said = new ArrayList<>();
        for (final FieldNames.Clash clash : clashes) {
            said.add(clash.spellings().stream().map(ToolText::repr).toList() + " are one name, "
                     + ToolText.repr(clash.name()) + (said.isEmpty()
                    ? ", once white space is normalised"
                    : ""));
        }
        return "Record fields " + String.join("; ", said) + ". The draft asks the user to rename one of each, or "
               + "stop.";
    }

    // Whether the records are a JSON input's: their fields are named by keys, each normalised on its own.
    private static boolean json(final DraftMapping.Records read) {
        final Object format = read.info().get("format");
        return read.spec() == null && (SampleProfiler.JSON_ARRAY.equals(format)
                                       || SampleProfiler.JSON_LINES.equals(format)
                                       || SampleProfiler.JSON_OBJECT.equals(format));
    }
}
