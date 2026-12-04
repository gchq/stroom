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

package stroom.ai.impl.tools.query;

import stroom.ai.api.ElasticDocumentPages;
import stroom.ai.api.ElasticDocumentPages.Page;
import stroom.ai.api.ElasticDocumentPages.PageRequest;
import stroom.ai.api.ElasticDocumentPages.Sort;
import stroom.docref.DocRef;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/// Which fields of an Elastic Index are leaves of an array of objects, and whether the index keeps their pairing
/// (decided by the user 2026-11-27): a `nested` field's objects are each indexed apart, so a search's conditions on
/// two of its leaves match within one object; an ordinary object array is flattened by Elasticsearch, each leaf
/// holding the values of every object, so they may match different objects. The mapping says which fields are
/// `nested`; it can't tell an ordinary object array from one object, so a small sample of documents is read for
/// those ([#SAMPLE_DOCUMENTS], their source as held), and only where the index has object fields that aren't nested.
public class ObjectArrays {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ObjectArrays.class);

    /// The documents read to find the ordinary object arrays.
    static final int SAMPLE_DOCUMENTS = 100;
    /// How long the sample may take.
    static final Duration SAMPLE_TIME = Duration.ofSeconds(10);

    private final Provider<ElasticDocumentPages> documentsProvider;

    /// @param documentsProvider Reads an Elastic Index's nested fields and a sample of its documents.
    @Inject
    public ObjectArrays(final Provider<ElasticDocumentPages> documentsProvider) {
        this.documentsProvider = documentsProvider;
    }

    /// Works out an index's arrays of objects.
    ///
    /// @param index   The Elastic Index document (Use already checked).
    /// @param fields  Its fields' names, as Stroom lists them (e.g. `Email.Recipients.Name`).
    /// @param only    The object fields worth sampling (e.g. those holding two fields a search names), or null for
    ///                any; none sampled where empty.
    /// @param stopped True once the caller wants the read stopped.
    /// @return Its arrays of objects, each nested or flattened, and what was sampled.
    public Shape shape(final DocRef index,
                       final Collection<String> fields,
                       final Collection<String> only,
                       final BooleanSupplier stopped) {
        final ElasticDocumentPages documents = documentsProvider.get();
        final Set<String> nested;
        try {
            nested = NullSafe.set(documents.nestedFields(index));
        } catch (final ElasticDocumentPages.Refusal | PermissionException e) {
            LOGGER.debug("No nested fields read of {}: {}", index, e.getMessage());
            return new Shape(Map.of(), -1, e.getMessage(), List.of());
        }
        final Map<String, Kind> arrays = new LinkedHashMap<>();
        nested.stream().sorted().forEach(path -> arrays.put(path, Kind.NESTED));
        final List<String> objects = containers(fields, nested).stream()
                .filter(path -> !nested.contains(path))
                .filter(path -> only == null || only.contains(path))
                .toList();
        if (objects.isEmpty()) {
            return new Shape(arrays, 0, null, List.of());
        }
        final Set<String> tops = new LinkedHashSet<>();
        objects.forEach(path -> tops.add(path.contains(".")
                ? path.substring(0, path.indexOf('.'))
                : path));
        final Page page;
        try {
            page = documents.page(PageRequest.builder()
                    .index(index)
                    .fields(List.copyOf(tops))
                    .sort(List.of(new Sort(ElasticDocumentPages.DOC_ORDER, false)))
                    .size(SAMPLE_DOCUMENTS)
                    .timeLimit(SAMPLE_TIME)
                    .stopped(stopped)
                    .build());
        } catch (final ElasticDocumentPages.Refusal | PermissionException e) {
            LOGGER.debug("No sample read of {}: {}", index, e.getMessage());
            return new Shape(arrays, -1, e.getMessage(), objects);
        }
        final List<ElasticDocumentPages.Hit> hits = page == null
                ? List.of()
                : page.hits();
        final Set<String> seen = new LinkedHashSet<>();
        hits.forEach(hit -> seen.addAll(arraysIn(hit.source())));
        seen.stream()
                .filter(objects::contains)
                .sorted()
                .forEach(path -> arrays.putIfAbsent(path, Kind.FLATTENED));
        return new Shape(arrays, hits.size(), null, objects);
    }

    /// What a search of an index says of the arrays of objects it names two or more leaves of ([#warnings]); nothing
    /// is read unless it does (a search naming at most one field of each object field costs nothing).
    ///
    /// @param index    The index searched (Use already checked); nothing for one that isn't an Elastic Index.
    /// @param searched The fields the search names.
    /// @param stopped  True once the caller wants the read stopped.
    /// @return A line per such array, or empty for none.
    public List<String> searchWarnings(final DocRef index,
                                       final Collection<String> searched,
                                       final BooleanSupplier stopped) {
        if (index == null || !ElasticIndexDoc.TYPE.equals(index.getType())) {
            return List.of();
        }
        final Set<String> shared = shared(searched);
        if (shared.isEmpty()) {
            return List.of();
        }
        return warnings(shape(index, searched, shared, stopped), searched);
    }

    /// The object fields two or more of a search's fields are in: only these can hold leaves of one array.
    ///
    /// @param searched The fields a search names.
    /// @return The dotted prefixes shared by at least two of them, e.g. `Email` and `Email.Recipients` of
    /// `Email.Recipients.Name` and `Email.Recipients.Type`.
    public static Set<String> shared(final Collection<String> searched) {
        final Map<String, Set<String>> byPrefix = new LinkedHashMap<>();
        for (final String field : new LinkedHashSet<>(NullSafe.collection(searched))) {
            int dot = field.indexOf('.');
            while (dot > 0) {
                byPrefix.computeIfAbsent(field.substring(0, dot), k -> new LinkedHashSet<>()).add(field);
                dot = field.indexOf('.', dot + 1);
            }
        }
        final Set<String> out = new LinkedHashSet<>();
        byPrefix.forEach((prefix, holding) -> {
            if (holding.size() > 1) {
                out.add(prefix);
            }
        });
        return out;
    }

    /// What a search's result says where it names two or more leaves of one array of objects: on an ordinary object
    /// array, that they may match different objects and where pairing is kept (Events XML); on a nested one, that
    /// conditions joined by AND match within one object. Two fields are leaves of the innermost array holding both,
    /// at whatever depth below it, so a folder's path and an entry of the folder's nested Acl are leaves of the
    /// folders.
    ///
    /// @param shape    The index's arrays of objects.
    /// @param searched The fields the search names.
    /// @return A line per array, or empty for none.
    public static List<String> warnings(final Shape shape, final Collection<String> searched) {
        final List<String> fields = List.copyOf(new LinkedHashSet<>(NullSafe.collection(searched)));
        final Map<String, Set<String>> byArray = new LinkedHashMap<>();
        for (int i = 0; i < fields.size(); i++) {
            for (int j = i + 1; j < fields.size(); j++) {
                final String array = shape.arrayOf(fields.get(i), fields.get(j));
                if (array != null) {
                    final Set<String> leaves = byArray.computeIfAbsent(array, k -> new LinkedHashSet<>());
                    leaves.add(fields.get(i));
                    leaves.add(fields.get(j));
                }
            }
        }
        final List<String> out = new ArrayList<>();
        byArray.forEach((array, leaves) -> {
            if (leaves.size() < 2) {
                return;
            }
            final String named = String.join(" and ", leaves);
            if (shape.flattened(array)) {
                out.add(named + " are leaves of " + array + ", an ordinary object array Elasticsearch flattens: "
                        + "they may match different objects, and this index can't pair them. Where they must hold "
                        + "in one object, read the events' Events XML (fetch_events, then search_events xpath), "
                        + "which keeps each object whole.");
            } else {
                out.add(named + " are leaves of the nested field " + array + ": conditions on them joined by AND "
                        + "match within one object.");
            }
        });
        return out;
    }

    /// What describe_data_source says of an index's arrays of objects: each with its leaves, whether its pairing
    /// is kept, and what wasn't sampled.
    ///
    /// @param shape  The index's arrays of objects.
    /// @param fields The index's fields' names.
    /// @return The note, on lines of its own; empty where it has none and nothing went unread.
    public static String note(final Shape shape, final Collection<String> fields) {
        final StringBuilder sb = new StringBuilder();
        if (!shape.arrays().isEmpty()) {
            sb.append("\nArrays of objects (from the mapping's nested fields");
            if (shape.sampled() > 0) {
                sb.append(" and a sample of ").append(shape.sampled()).append(" documents");
            }
            sb.append("), each with its leaves:\n");
            shape.leaves(fields).forEach((array, leaves) -> {
                sb.append("- ").append(array).append(shape.flattened(array)
                        ? ": an ordinary object array, flattened (conditions on two of its leaves may match "
                          + "different objects; Events XML keeps each object whole)"
                        : ": nested (conditions on its leaves joined by AND match within one object)");
                if (!leaves.isEmpty()) {
                    sb.append(": ").append(String.join(", ", leaves));
                }
                sb.append('\n');
            });
        }
        if (shape.sampled() < 0 && !shape.objects().isEmpty()) {
            sb.append("\nWhether ").append(String.join(", ", shape.objects())).append(" hold arrays of objects "
                                                                                       + "isn't known: no sample "
                                                                                       + "was read (")
                    .append(NullSafe.string(shape.unread())).append(").\n");
        }
        return sb.toString();
    }

    /// The object fields of an index: each dotted prefix of a field's name (`Email` and `Email.Recipients` of
    /// `Email.Recipients.Name`) that isn't a field of its own (as `Name` of a multi-field `Name.keyword` is), or
    /// is a nested field.
    ///
    /// @param fields The fields' names.
    /// @param nested The nested fields.
    /// @return The object fields, in the order first met.
    public static List<String> containers(final Collection<String> fields, final Set<String> nested) {
        final Set<String> names = new LinkedHashSet<>(NullSafe.collection(fields));
        final Set<String> out = new LinkedHashSet<>();
        for (final String name : names) {
            int dot = name.indexOf('.');
            while (dot > 0) {
                final String prefix = name.substring(0, dot);
                if (!names.contains(prefix) || NullSafe.set(nested).contains(prefix)) {
                    out.add(prefix);
                }
                dot = name.indexOf('.', dot + 1);
            }
        }
        return List.copyOf(out);
    }

    /// The paths of a document's source that hold an array with an object in it, e.g. `Email.Recipients` of
    /// `{"Email": {"Recipients": [{"Name": "bob"}]}}`; an array's objects are walked under the array's own path.
    ///
    /// @param source A document's source, as held.
    /// @return The paths.
    static Set<String> arraysIn(final Map<String, Object> source) {
        final Set<String> out = new LinkedHashSet<>();
        walk("", source, out);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void walk(final String path, final Object value, final Set<String> out) {
        if (value instanceof final Map<?, ?> map) {
            map.forEach((key, child) -> walk(path.isEmpty()
                    ? String.valueOf(key)
                    : path + "." + key, child, out));
        } else if (value instanceof final List<?> list) {
            boolean objects = false;
            for (final Object item : list) {
                if (item instanceof Map<?, ?>) {
                    objects = true;
                    walk(path, item, out);
                } else if (item instanceof List<?>) {
                    walk(path, item, out);
                }
            }
            if (objects && !path.isEmpty()) {
                out.add(path);
            }
        }
    }


    // --------------------------------------------------------------------------------


    /// Whether an array of objects keeps which values belong together.
    public enum Kind {
        /// A `nested` field: each object indexed apart, its leaves paired.
        NESTED,
        /// An ordinary object array, flattened by Elasticsearch: its leaves' values aren't paired.
        FLATTENED
    }


    // --------------------------------------------------------------------------------


    /// An index's arrays of objects.
    ///
    /// @param arrays  Each array's path, nested or flattened; nested first.
    /// @param sampled The documents sampled, or -1 if the sample couldn't be read.
    /// @param unread  Why the mapping or sample couldn't be read, or null.
    /// @param objects The object fields sampled (those that aren't nested), whether or not found to be arrays.
    public record Shape(Map<String, Kind> arrays, int sampled, String unread, List<String> objects) {

        /// Nothing known.
        public static final Shape NONE = new Shape(Map.of(), 0, null, List.of());

        /// Copies the collections.
        public Shape {
            arrays = Collections.unmodifiableMap(new LinkedHashMap<>(NullSafe.map(arrays)));
            objects = List.copyOf(NullSafe.list(objects));
        }

        /// @param field A field's name.
        /// @return The innermost array of objects holding it (`Email.Recipients` of `Email.Recipients.Name`), or
        /// null if none does.
        public String arrayOf(final String field) {
            if (field == null) {
                return null;
            }
            String found = null;
            for (final String path : arrays.keySet()) {
                if (field.startsWith(path + ".") && (found == null || path.length() > found.length())) {
                    found = path;
                }
            }
            return found;
        }

        /// @param field A field's name.
        /// @param other Another field's name.
        /// @return The innermost array of objects holding both (`Folders` of `Folders.Path` and
        /// `Folders.Acl.User`), or null if none does.
        public String arrayOf(final String field, final String other) {
            if (field == null || other == null) {
                return null;
            }
            String found = null;
            for (final String path : arrays.keySet()) {
                if (field.startsWith(path + ".") && other.startsWith(path + ".")
                    && (found == null || path.length() > found.length())) {
                    found = path;
                }
            }
            return found;
        }

        /// @param path An array's path.
        /// @return True if it is an ordinary (flattened) object array.
        public boolean flattened(final String path) {
            return arrays.get(path) == Kind.FLATTENED;
        }

        /// @param fields The index's fields' names.
        /// @return Each array's leaves, by the array's path, each named below it (`Name` of
        /// `Email.Recipients.Name`); a leaf of an array inside another is the inner one's.
        public Map<String, List<String>> leaves(final Collection<String> fields) {
            final Map<String, List<String>> out = new LinkedHashMap<>();
            arrays.keySet().forEach(path -> out.put(path, new ArrayList<>()));
            final Set<String> names = new LinkedHashSet<>(NullSafe.collection(fields));
            for (final String field : names) {
                final String array = arrayOf(field);
                final int dot = field.lastIndexOf('.');
                // A multi-field (`Name.keyword`) is its parent's.
                final boolean multiField = dot > 0 && names.contains(field.substring(0, dot))
                                           && !arrays.containsKey(field.substring(0, dot));
                if (array != null && !arrays.containsKey(field) && !multiField) {
                    out.get(array).add(field.substring(array.length() + 1));
                }
            }
            return out;
        }
    }
}
