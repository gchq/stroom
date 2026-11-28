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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.catalogue.TimelinePeriod;
import stroom.ai.impl.tools.catalogue.TimelineRoles;
import stroom.ai.impl.tools.generation.XmlElement;
import stroom.ai.impl.tools.generation.XmlParser;
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Classified;
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Route;
import stroom.ai.impl.tools.timeline.EventXmlFacts.Fact;
import stroom.ai.impl.tools.timeline.TimelineSessions.Role;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/// The Events XML facts of the events a timeline has read ([EventXmlFacts]: each event's classification and its
/// values at the paths asked), kept in the chat's workspace beside the characterisation's cache, by StreamId and
/// EventId, so a rerun or a longer period reads the XML of events not seen before alone (decided by the user
/// 2026-11-28).
///
/// - A stream's events never change (reprocessing writes a new stream, with a new id), so an event's facts stay
///   true for as long as the code working them out is the same: the file's first line names that code
///   ([#VERSION], a digest of the classes that work them out), and a file written by other code is read as empty.
/// - Bounded: at most [#MAX_ENTRIES] events and the bytes given, those used least recently dropped first.
/// - Only the facts are kept, never the XML, and only where the user may view data: a fact is no more than the
///   timeline built from it shows.
///
/// Within a run, the XML read is held in memory too, so a later step wanting other paths of an event read earlier
/// needn't read it again.
final class TimelineXmlCache {

    /// The file, in the timeline's folder.
    static final String FILE = "events-xml-cache.jsonl";
    /// The most events kept.
    static final int MAX_ENTRIES = 100_000;
    /// The most bytes the file holds, whatever the workspace allows.
    static final long MAX_BYTES = 16L * 1024 * 1024;
    /// The code working out the facts: a digest of the classes that do (any change to them changes it), so facts
    /// worked out by other code are never reused.
    static final String VERSION = digest(List.of(EventXmlFacts.class, Fact.class, EventXmlClassifier.class,
            Classified.class, Route.class, EventXmlPaths.class, TimelineRoles.class, TimelinePeriod.class, Role.class,
            XmlParser.class, XmlElement.class, TimelineXmlCache.class));

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TimelineXmlCache.class);
    private static final String VERSION_KEY = "version";
    private static final String KEY = "k";
    private static final String CLASSIFIED = "c";
    private static final String VALUES = "v";
    private static final String NO_VALUE = "n";

    // Least recently used first.
    private final Map<String, Fact> entries = new LinkedHashMap<>(16, 0.75F, true);
    private final Set<String> earlier = new LinkedHashSet<>();
    private final Map<String, String> texts = new LinkedHashMap<>();
    private final boolean kept;
    private boolean changed;

    private TimelineXmlCache(final boolean kept) {
        this.kept = kept;
    }

    /// @return A cache for this run alone, kept nowhere: for a user who may not view data.
    static TimelineXmlCache forThisRun() {
        return new TimelineXmlCache(false);
    }

    /// @param workspace The chat's workspace.
    /// @param path      The file.
    /// @param version   The code working out the facts ([#VERSION]).
    /// @return The facts kept by earlier runs: none if there is no file, it can't be read, or other code wrote it.
    static TimelineXmlCache load(final SessionWorkspace workspace, final WorkspacePath path, final String version) {
        final TimelineXmlCache cache = new TimelineXmlCache(true);
        try {
            if (workspace.find(path).isEmpty()) {
                return cache;
            }
            final List<String> lines = workspace.readLines(path, 0, Integer.MAX_VALUE);
            if (lines.isEmpty() || !version.equals(JsonUtil.readValue(lines.getFirst(), Map.class).get(VERSION_KEY))) {
                return cache;
            }
            for (final String line : lines.subList(1, lines.size())) {
                if (!line.isBlank()) {
                    cache.read(JsonUtil.readValue(line, Map.class));
                }
            }
        } catch (final RuntimeException e) {
            // A cache that can't be read is read again from the XML.
            LOGGER.debug(() -> LogUtil.message("The Events XML cache {} wasn't read: {}", path, e.getMessage()), e);
            cache.entries.clear();
            cache.earlier.clear();
        }
        return cache;
    }

    /// Finds what is known of events already: kept by an earlier run, or read earlier in this one.
    ///
    /// @param ids       The events wanted: each stream's event ids.
    /// @param pathLists The path lists whose values are wanted of each.
    /// @return Their facts known, the events whose XML is to be read, and how many an earlier run classified.
    Lookup lookup(final Map<Long, List<Long>> ids, final Collection<List<String>> pathLists) {
        final Map<String, Fact> known = new LinkedHashMap<>();
        final Map<Long, List<Long>> unread = new TreeMap<>();
        int reused = 0;
        int wanted = 0;
        for (final Map.Entry<Long, List<Long>> stream : ids.entrySet()) {
            for (final Long eventId : stream.getValue()) {
                wanted++;
                final String key = stream.getKey() + ":" + eventId;
                final Fact fact = entries.get(key);
                final String text = texts.get(key);
                if (fact != null && fact.holds(pathLists)) {
                    known.put(key, fact);
                    if (earlier.contains(key)) {
                        reused++;
                    }
                } else if (text != null) {
                    known.put(key, put(key, text, pathLists));
                } else {
                    unread.computeIfAbsent(stream.getKey(), k -> new ArrayList<>()).add(eventId);
                }
            }
        }
        return new Lookup(new EventXmlFacts(known), unread, reused, wanted);
    }

    /// @param key       An event's `streamId:eventId`.
    /// @param pathLists The path lists whose values are wanted.
    /// @return True if its facts are known without reading its XML.
    boolean knows(final String key, final Collection<List<String>> pathLists) {
        final Fact fact = entries.get(key);
        return (fact != null && fact.holds(pathLists)) || texts.containsKey(key);
    }

    /// @param lookup    What was known before the XML was read.
    /// @param xml       The XML read of the events not known, by `streamId:eventId`.
    /// @param pathLists The path lists whose values are wanted of each.
    /// @return The facts of every event wanted whose XML was read, now or before.
    EventXmlFacts complete(final Lookup lookup,
                           final Map<String, String> xml,
                           final Collection<List<String>> pathLists) {
        final Map<String, Fact> read = new LinkedHashMap<>();
        xml.forEach((key, text) -> {
            texts.put(key, text);
            read.put(key, put(key, text, pathLists));
        });
        return lookup.known().with(new EventXmlFacts(read));
    }

    /// Writes the facts for the next run, those used least recently dropped first past the bounds; nothing where
    /// nothing changed or the cache is for this run alone. A file that can't be written is left as it was.
    ///
    /// @param workspace The chat's workspace.
    /// @param path      The file.
    /// @param version   The code working out the facts ([#VERSION]).
    /// @param maxBytes  The most bytes the file may hold.
    void write(final SessionWorkspace workspace,
               final WorkspacePath path,
               final String version,
               final long maxBytes) {
        if (!kept || !changed) {
            return;
        }
        final String header = JsonUtil.writeValueAsString(Map.of(VERSION_KEY, version), false);
        final Deque<String> lines = new ArrayDeque<>();
        long bytes = bytes(header);
        // Newest first, so the oldest are those left out.
        final List<Map.Entry<String, Fact>> newestFirst = new ArrayList<>(entries.entrySet()).reversed();
        for (final Map.Entry<String, Fact> entry : newestFirst) {
            final String line = JsonUtil.writeValueAsString(json(entry.getKey(), entry.getValue()), false);
            final long size = bytes(line);
            if (lines.size() >= MAX_ENTRIES || bytes + size > maxBytes) {
                break;
            }
            lines.addFirst(line);
            bytes += size;
        }
        lines.addFirst(header);
        try {
            workspace.write(path, String.join("\n", lines) + "\n", null);
            changed = false;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The Events XML cache {} wasn't written: {}", path, e.getMessage()),
                    e);
        }
    }

    private Fact put(final String key, final String text, final Collection<List<String>> pathLists) {
        final Fact had = entries.get(key);
        final Fact fact = had == null
                ? Fact.of(text, pathLists)
                : had.withValues(text, pathLists);
        if (!fact.equals(had)) {
            entries.put(key, fact);
            changed = true;
        }
        return fact;
    }

    private void read(final Map<?, ?> line) {
        final String key = NullSafe.get(line.get(KEY), String::valueOf);
        if (key == null) {
            return;
        }
        final Map<String, String> values = new LinkedHashMap<>();
        if (line.get(VALUES) instanceof final Map<?, ?> given) {
            given.forEach((paths, value) -> values.put(String.valueOf(paths), String.valueOf(value)));
        }
        if (line.get(NO_VALUE) instanceof final List<?> none) {
            none.forEach(paths -> values.put(String.valueOf(paths), null));
        }
        final Classified classified = line.get(CLASSIFIED) instanceof final Map<?, ?> map
                ? classified(map)
                : null;
        entries.put(key, new Fact(classified, values));
        earlier.add(key);
    }

    private static Map<String, Object> json(final String key, final Fact fact) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put(KEY, key);
        NullSafe.consume(fact.classified(), classified -> map.put(CLASSIFIED, json(classified)));
        final Map<String, String> values = new TreeMap<>();
        final List<String> none = new ArrayList<>();
        fact.values().forEach((paths, value) -> {
            if (value == null) {
                none.add(paths);
            } else {
                values.put(paths, value);
            }
        });
        if (!values.isEmpty()) {
            map.put(VALUES, values);
        }
        if (!none.isEmpty()) {
            map.put(NO_VALUE, none.stream().sorted().toList());
        }
        return map;
    }

    private static Map<String, Object> json(final Classified classified) {
        final Map<String, Object> map = new LinkedHashMap<>();
        putIfSet(map, "element", classified.element());
        putIfSet(map, "action", classified.action());
        putIfSet(map, "typeId", classified.typeId());
        putIfSet(map, "role", NullSafe.get(classified.role(), Role::name));
        putIfSet(map, "kind", classified.kind());
        putIfSet(map, "application", classified.application());
        putIfSet(map, "object", classified.object());
        putIfSet(map, "host", classified.host());
        if (!classified.keys().isEmpty()) {
            map.put("keys", new TreeMap<>(classified.keys()));
        }
        putIfSet(map, "route", NullSafe.get(classified.route(), Route::name));
        if (classified.period() != null) {
            final Map<String, Object> period = new LinkedHashMap<>();
            putIfSet(period, "kind", classified.period().kind());
            putIfSet(period, "key", classified.period().key());
            map.put("period", period);
        }
        return map;
    }

    private static Classified classified(final Map<?, ?> map) {
        final Map<String, String> keys = new LinkedHashMap<>();
        if (map.get("keys") instanceof final Map<?, ?> given) {
            given.forEach((key, value) -> keys.put(String.valueOf(key), String.valueOf(value)));
        }
        final TimelinePeriod period = map.get("period") instanceof final Map<?, ?> given
                ? new TimelinePeriod(text(given, "kind"), text(given, "key"))
                : null;
        return new Classified(text(map, "element"), text(map, "action"), text(map, "typeId"),
                NullSafe.get(text(map, "role"), Role::valueOf), text(map, "kind"), text(map, "application"),
                text(map, "object"), text(map, "host"), keys, NullSafe.get(text(map, "route"), Route::valueOf),
                period);
    }

    private static String text(final Map<?, ?> map, final String key) {
        final Object value = map.get(key);
        return value == null
                ? null
                : String.valueOf(value);
    }

    private static void putIfSet(final Map<String, Object> map, final String key, final String value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    private static long bytes(final String line) {
        // With its line break.
        return line.getBytes(StandardCharsets.UTF_8).length + 1L;
    }

    // A digest of the classes' bytes; where one can't be read, one no file can name, so nothing is reused.
    private static String digest(final List<Class<?>> classes) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (final Class<?> type : classes) {
                final String resource = type.getName().replace('.', '/') + ".class";
                try (final InputStream in = type.getClassLoader().getResourceAsStream(resource)) {
                    if (in == null) {
                        return "unknown-" + System.nanoTime();
                    }
                    digest.update(in.readAllBytes());
                }
            }
            return HexFormat.of().formatHex(digest.digest(), 0, 16);
        } catch (final IOException | NoSuchAlgorithmException | RuntimeException e) {
            LOGGER.debug(() -> "The Events XML cache's version wasn't worked out: " + e.getMessage(), e);
            return "unknown-" + System.nanoTime();
        }
    }


    // --------------------------------------------------------------------------------


    /// What was known of the events wanted before their XML was read.
    ///
    /// @param known  The facts of those known.
    /// @param unread The events whose XML is to be read: each stream's event ids.
    /// @param reused How many of those known an earlier run classified.
    /// @param wanted How many events were wanted.
    record Lookup(EventXmlFacts known, Map<Long, List<Long>> unread, int reused, int wanted) {

        /// @return How many events' XML is to be read.
        int toRead() {
            return unread.values().stream().mapToInt(List::size).sum();
        }
    }
}
