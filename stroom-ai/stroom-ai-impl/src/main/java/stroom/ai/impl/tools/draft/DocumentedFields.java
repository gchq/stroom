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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.catalogue.DocumentedReconcile;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.sample.XmlTree;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The fields the build's vendor documentation has, by path as the records' fields are named: those its field labels
/// were aligned with in the catalogue's documented step ([SourceNotes#DOCUMENTED_LABEL_FIELDS]), and each example
/// event's (an XML element holding others, or a JSON object) found in the documents kept with the build
/// ([SourceNotes#DOCUMENT_TEXTS]) or given as a pristine example of a documented event type
/// ([SourceNotes#DOCUMENTED_EXAMPLES]). A draft reads them for an event
/// type no sampled record has, where the records can't say what its fields are.
public final class DocumentedFields {

    /// None: no documentation.
    static final DocumentedFields NONE = new DocumentedFields(List.of(), List.of(), null);

    private static final Pattern START_TAG = Pattern.compile("<([A-Za-z_][\\w.-]*)[\\s>]");
    // A path's last part named by its attribute (`EventData/Data[@Name='SubjectUserName']`).
    private static final Pattern NAMED_LAST = Pattern.compile("\\[@[\\w.-]+='([^']+)'\\]$");
    // An element step's namespace prefix or wildcard (`*:`, `ns:`), after the start or a slash.
    private static final Pattern PREFIX = Pattern.compile("(?<=^|/)(?:\\*|[A-Za-z_][\\w.-]*):");
    // The most example events looked for in one document: its text is the user's.
    private static final int MAX_TRIES = 200;

    // The example events' paths first: a name the dictionary gives bare is read at its path there.
    private final List<String> examplePaths;
    private final List<String> dictionaryPaths;
    // The fields the pristine examples name as the feed's records are read (the catalogue's documented step); null
    // where the build's documentation wasn't aligned, so nothing is checked against them.
    private final Set<String> exampleFields;

    private DocumentedFields(final List<String> examplePaths,
                             final List<String> dictionaryPaths,
                             final Set<String> exampleFields) {
        this.examplePaths = List.copyOf(examplePaths);
        this.dictionaryPaths = List.copyOf(dictionaryPaths);
        this.exampleFields = exampleFields == null
                ? null
                : Set.copyOf(exampleFields);
    }

    /// @param notes The source notes, or null.
    /// @return The fields their dictionary and kept documents' example events have.
    static DocumentedFields of(final Map<String, Object> notes) {
        if (notes == null) {
            return NONE;
        }
        // The fields the documentation's labels were aligned with (the catalogue's documented step), not its field
        // dictionary: a dictionary entry no label was aligned with may not be a field of the records at all.
        final Set<String> dictionary = new LinkedHashSet<>();
        JsonValues.strings(notes.get(SourceNotes.DOCUMENTED_LABEL_FIELDS)).forEach(field -> {
            if (!field.isBlank()) {
                dictionary.add(field.strip());
            }
        });
        final Set<String> examples = new LinkedHashSet<>();
        JsonValues.strings(notes.get(SourceNotes.DOCUMENT_TEXTS)).forEach(text -> examples.addAll(exampleFields(
                text)));
        JsonValues.strings(notes.get(SourceNotes.DOCUMENTED_EXAMPLES)).forEach(text -> examples.addAll(exampleFields(
                text)));
        final Set<String> named = notes.containsKey(SourceNotes.DOCUMENTED_EXAMPLE_FIELDS)
                ? new LinkedHashSet<>(JsonValues.strings(notes.get(SourceNotes.DOCUMENTED_EXAMPLE_FIELDS)))
                : null;
        return new DocumentedFields(List.copyOf(examples), List.copyOf(dictionary), named);
    }

    /// @return True where the build's documentation was aligned: a field an event type kept from it reads must be
    /// one the records or a pristine example name.
    boolean checks() {
        return exampleFields != null;
    }

    /// @param field A field an event type names.
    /// @return True when a pristine example names it, as the feed's records are read.
    boolean exampleNames(final String field) {
        return exampleFields != null && field != null && exampleFields.contains(field.strip());
    }

    /// @param field       A field neither the records nor a pristine example name.
    /// @param recordNames The records' fields.
    /// @return The fields it likely is, at most three: those ending in it as a path (`json.detail.revoked_by.name`
    /// for `detail.revoked_by.name`), else those whose last part is its last part (any case or punctuation).
    List<String> likely(final String field, final Collection<String> recordNames) {
        final Set<String> known = new LinkedHashSet<>(recordNames);
        if (exampleFields != null) {
            known.addAll(exampleFields);
        }
        final String given = field.strip();
        List<String> found = known.stream()
                .filter(name -> name.endsWith("." + given) || name.endsWith("/" + given))
                .toList();
        if (found.isEmpty()) {
            final String last = DocumentedReconcile.normalised(lastPart(given));
            found = last.isEmpty()
                    ? List.of()
                    : known.stream()
                            .filter(name -> DocumentedReconcile.normalised(lastPart(name)).equals(last))
                            .toList();
        }
        return found.stream().limit(3).toList();
    }


    /// @param name A field an event type names (its actor, or a placement's).
    /// @return Its path in the documentation: an example event's path that is the name (its elements' namespace
    /// prefixes aside), else the one whose last part it is; else the same of the dictionary's (`SubjectUserName` for
    /// `UserData/LogFileCleared/SubjectUserName`); null where the documentation hasn't it, or has it at more than one.
    String pathOf(final String name) {
        if (NullSafe.isBlankString(name)) {
            return null;
        }
        final String given = plain(name.strip());
        // An example's path first: a dictionary may give a field by its bare name.
        for (final List<String> paths : List.of(examplePaths, dictionaryPaths)) {
            final String same = paths.stream().filter(path -> plain(path).equals(given)).findFirst()
                    .orElseGet(() -> onlyEndingIn(paths, given));
            if (same != null) {
                return same;
            }
        }
        return null;
    }

    /// @return True when the documentation has no fields.
    boolean isEmpty() {
        return examplePaths.isEmpty() && dictionaryPaths.isEmpty();
    }

    // The one path whose last part is the name, else null.
    private static String onlyEndingIn(final List<String> paths, final String name) {
        final List<String> found = paths.stream().filter(path -> name.equals(lastPart(plain(path)))).toList();
        return found.size() == 1
                ? found.getFirst()
                : null;
    }

    /// @param path A field's path.
    /// @return It with its element steps by their local names: an element in another namespace than the record's is
    /// named `*:LogFileCleared` among the records' fields, and may be named without it.
    public static String plain(final String path) {
        return PREFIX.matcher(path).replaceAll("");
    }

    /// @param path A field's path, e.g. `EventData/Data[@Name='SubjectUserName']` or `detail.actor.name`.
    /// @return Its last part: the name its attribute gives (`SubjectUserName`), else its last step or key, without @.
    public static String lastPart(final String path) {
        final Matcher named = NAMED_LAST.matcher(path);
        if (named.find()) {
            return named.group(1);
        }
        final int cut = Math.max(path.lastIndexOf('/'), path.lastIndexOf('.'));
        final String last = path.substring(cut + 1);
        return last.startsWith("@")
                ? last.substring(1)
                : last;
    }

    // The fields of each example event in a document's text.
    static List<String> exampleFields(final String text) {
        final List<String> out = new ArrayList<>();
        if (NullSafe.isBlankString(text)) {
            return out;
        }
        xmlExamples(text, out);
        jsonExamples(text, out);
        return out;
    }

    // Each XML element holding others (an event, not a tag in the prose), its fields as an XML record's are named.
    private static void xmlExamples(final String text, final List<String> out) {
        final Matcher start = START_TAG.matcher(text);
        int from = 0;
        int tries = 0;
        while (tries < MAX_TRIES && start.find(from)) {
            tries++;
            final String name = start.group(1);
            final int close = text.indexOf("</" + name + ">", start.end());
            from = start.start() + 1;
            if (close < 0) {
                continue;
            }
            final int end = close + name.length() + 3;
            try {
                final XmlTree.Element root = XmlTree.parse(text.substring(start.start(), end));
                if (!root.elements().isEmpty()) {
                    out.addAll(LocalCheck.xmlFlat(root).keySet());
                    from = end;
                }
            } catch (final XmlTree.XmlException e) {
                // Not a whole element: prose, or a fragment of one.
            }
        }
    }

    // Each JSON object in the text, its keys flattened as a JSON record's fields are named.
    private static void jsonExamples(final String text, final List<String> out) {
        int from = text.indexOf('{');
        int tries = 0;
        while (from >= 0 && tries < MAX_TRIES) {
            tries++;
            final int end = objectEnd(text, from);
            if (end > from) {
                try {
                    if (ToolJson.loads(text.substring(from, end + 1)) instanceof final Map<?, ?> object
                        && !object.isEmpty()) {
                        out.addAll(SampleProfiler.flatten(object).keySet());
                        from = text.indexOf('{', end + 1);
                        continue;
                    }
                } catch (final ToolJson.JsonDecodeException e) {
                    // Not JSON: prose in braces.
                }
            }
            from = text.indexOf('{', from + 1);
        }
    }

    // Where the object starting at the brace ends (its closing brace), its strings' braces not counted; -1 for none.
    private static int objectEnd(final String text, final int start) {
        int depth = 0;
        boolean inString = false;
        for (int i = start; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
            } else if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }
}
